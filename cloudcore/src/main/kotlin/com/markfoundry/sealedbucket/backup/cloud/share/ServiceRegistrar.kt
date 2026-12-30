package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.StrictJson
import com.markfoundry.sealedbucket.backup.cloud.Utf8
import com.markfoundry.sealedbucket.net.NetError
import com.markfoundry.sealedbucket.net.RequestStopped
import com.markfoundry.sealedbucket.net.ShareAnswer
import com.markfoundry.sealedbucket.net.ShareDoor
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Why the share service did not take a call, as the screens say it. */
enum class ServiceWhy {
    /** Connecting to the service is not allowed (no consent for its host, or an address the app may not use): nothing was sent. */
    NOT_ALLOWED,

    /** No owner token is saved (or not one the service could take): nothing was sent. */
    NO_TOKEN,

    /** The connection failed or broke. */
    UNREACHABLE,

    /** Something answered at that address, but not as a share service (404 for an owner call, or a 200 that is not the service's). */
    NOT_A_SERVICE,

    /** The service refused the owner token (401). */
    TOKEN_REFUSED,

    /** A share with that id is registered already (409). */
    ID_EXISTS,

    /** The service found the call not valid (400). */
    INVALID,

    /** The service failed (5xx), redirected, or answered in a way that cannot be used. */
    SERVICE_ERROR,

    /** Stop or Back ended the call. */
    STOPPED,

    /**
     * The service could not register this id now (`503 {"error":"retry"}`: its clock is at or behind the last Cancel all). The caller tries again with a
     * **new** id and `S`, a couple of times, never the same id.
     */
    RETRY,
}

/** The share service did not take a call, for [why]. */
class ServiceFailed(val why: ServiceWhy) : IOException("the share service did not take the call: $why")

/**
 * The owner calls of the share service (docs/WEB_SHARING.md section 6, API version 2) over [ShareDoor], the one way to it: [ping], [register], [cancel],
 * [cancelAll]. Each expects exactly the status of the contract and maps anything else to a plain [ServiceFailed]. **Nothing is tried again**: a `PUT` whose
 * answer was lost would come back as "exists", so the caller decides (a new id, or a tier 1 link). Logs say the call and the status only, never the token,
 * an id or a key ([log] is the app's log; the tests read it).
 */
class ServiceRegistrar @SealedBucketInternal constructor(private val gateway: ShareDoor, private val log: CoreLog = CoreLog.None) : ShareRegistrar {
    override val host: String get() = gateway.host

    /** Ends the call that is waiting (Stop, Back) and refuses the ones after it. */
    fun stop() = gateway.cancel()

    /** `GET /api/owner/ping`: the service is there, takes the token, and speaks version 2 (`{"ok":true,"v":2}`). */
    @Throws(ServiceFailed::class)
    fun ping() {
        val a = call("ping") { gateway.send("GET", "/api/owner/ping") }
        if (a.code != 200) throw ServiceFailed(failure(a.code))
        if (!isPong(a.body)) throw ServiceFailed(ServiceWhy.NOT_A_SERVICE)
    }

    @Throws(ServiceFailed::class)
    override fun register(id: ShareId, expMs: Long, keys: List<String>) {
        require(expMs >= 0 && keys.size in 1..ShareRegistrar.MAX_KEYS && keys.first() == id.objectName)
        val body = JSONObject().put("exp", expMs).put("keys", JSONArray(keys)).toString().toByteArray(Charsets.UTF_8)
        val a = call("register") { gateway.send("PUT", "/api/owner/shares/${id.hex}", body) }
        if (a.code == 503 && isRetry(a.body)) throw ServiceFailed(ServiceWhy.RETRY)
        if (a.code != 201) throw ServiceFailed(failure(a.code))
    }

    @Throws(ServiceFailed::class)
    override fun cancel(id: ShareId) {
        val a = call("cancel") { gateway.send("DELETE", "/api/owner/shares/${id.hex}") }
        if (a.code != 204) throw ServiceFailed(failure(a.code))
    }

    @Throws(ServiceFailed::class)
    override fun cancelAll() {
        val a = call("cancelAll") { gateway.send("DELETE", "/api/owner/shares") }
        if (a.code != 204) throw ServiceFailed(failure(a.code))
    }

    private inline fun call(op: String, send: () -> ShareAnswer): ShareAnswer {
        val answer = try {
            send()
        } catch (e: RequestStopped) {
            log.i(TAG, "$op: stopped")
            throw ServiceFailed(ServiceWhy.STOPPED)
        } catch (e: NetError) {
            log.i(TAG, "$op: ${e.javaClass.simpleName}")
            throw ServiceFailed(reasonOf(e))
        }
        val status = answer.code
        log.i(TAG, "$op: $status")
        return answer
    }

    companion object {
        private const val TAG = "ServiceRegistrar"

        /** What a status other than the one expected means. */
        fun failure(code: Int): ServiceWhy = when (code) {
            400, 413 -> ServiceWhy.INVALID
            401, 403 -> ServiceWhy.TOKEN_REFUSED
            404 -> ServiceWhy.NOT_A_SERVICE
            409 -> ServiceWhy.ID_EXISTS
            else -> ServiceWhy.SERVICE_ERROR
        }

        fun reasonOf(e: NetError): ServiceWhy = when (e) {
            is NetError.ConsentRequired, is NetError.HostNotAllowed, is NetError.InsecureUrl, is NetError.BadUrl -> ServiceWhy.NOT_ALLOWED
            is NetError.BadRequestHeader -> ServiceWhy.NO_TOKEN
            is NetError.Unreachable, is NetError.CertificateDates -> ServiceWhy.UNREACHABLE
            else -> ServiceWhy.SERVICE_ERROR
        }

        /** Exactly `{"error":"retry"}` in strict JSON: the one 503 a new id can get past. */
        internal fun isRetry(body: ByteArray): Boolean {
            val text = Utf8.strict(body) ?: return false
            if (!StrictJson.isValid(text)) return false
            return try {
                val o = JSONObject(text)
                o.length() == 1 && o.opt("error") == "retry"
            } catch (_: JSONException) {
                false
            }
        }

        /** Exactly `{"ok":true,"v":2}` in strict JSON (any order, no other key). */
        internal fun isPong(body: ByteArray): Boolean {
            val text = Utf8.strict(body) ?: return false
            if (!StrictJson.isValid(text)) return false
            return try {
                val o = JSONObject(text)
                o.length() == 2 && o.opt("ok") == true && o.opt("v") == 2
            } catch (_: JSONException) {
                false
            }
        }
    }
}
