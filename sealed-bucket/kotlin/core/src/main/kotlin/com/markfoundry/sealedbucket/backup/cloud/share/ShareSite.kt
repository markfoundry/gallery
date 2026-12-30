package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.SecretWrap
import com.markfoundry.sealedbucket.net.ShareAddress
import com.markfoundry.sealedbucket.net.ShareDoor
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import org.json.JSONException
import org.json.JSONObject

/**
 * The share site of one destination (spec/WEB_SHARING.md section 7, Share links > Set up): the viewer's [viewer] origin (`https://<host>`, the address every
 * link starts with), the optional owner token of the share service, which answers on the same host, and the host the user allowed it at ([consentHost],
 * empty for none). A tier 1 link needs the viewer address only and makes no request to that host; a tier 2 link needs the token and consent for this very
 * host ([serviceReady]). Changing the address to another host clears the consent, so a changed host asks again. [targetId] is the destination
 * ([com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud]) it belongs to. [toString] says nothing.
 */
class ShareSite(val viewer: String, token: String?, val consentHost: String, val targetId: String) {
    // The token as bytes, wiped by [wipe]; a String made from it for a header cannot be (the JVM gives no way to).
    private val token: ByteArray? = token?.toByteArray(Charsets.US_ASCII)

    init {
        require(ShareAddress.viewer(viewer) == viewer && (token == null || ShareDoor.TOKEN.matches(token)))
    }

    /** The host of the viewer and of the share service. */
    val host: String get() = ShareAddress.host(viewer)!!

    val hasToken: Boolean get() = token != null

    /** The user allowed the share service at [host], and it is this site's own host. */
    fun consents(host: String): Boolean = host.isNotEmpty() && host == consentHost && host == this.host

    /** Links can go through the share service: a token, and consent for this site's host. */
    val serviceReady: Boolean get() = hasToken && consents(host)

    /** The token for the one request that sends it. */
    fun tokenText(): String? = token?.let { String(it, Charsets.US_ASCII) }

    /** Another address: the consent stays only when the host is the same. */
    fun withViewer(origin: String): ShareSite =
        ShareSite(origin, tokenText(), if (ShareAddress.host(origin) == host) consentHost else "", targetId)

    /** Another token, or none. The consent is the host's and stays. */
    fun withToken(text: String?): ShareSite = ShareSite(viewer, text, consentHost, targetId)

    fun withConsent(on: Boolean): ShareSite = ShareSite(viewer, tokenText(), if (on) host else "", targetId)

    fun wipe() {
        token?.fill(0)
    }

    override fun toString(): String = "ShareSite(hidden)"
}

/**
 * The share site, in one file in the no-backup folder (`no_backup/share-site.bin`) sealed by the same Android Keystore key as the bucket's secrets
 * ([com.markfoundry.sealedbucket.backup.cloud.CloudSecrets] style, its own authenticated data): the address, the consented host, the owner token and the
 * destination it is for. Never logged, never in a backup of the phone. A site of another destination reads as none. It goes with Stop using.
 */
class ShareSiteStore(private val file: File, private val deviceKey: SecretWrap) {
    /** The site of [targetId], or null when none is saved, it is another destination's, or the phone's key cannot open it. Blocking. */
    fun load(targetId: String): ShareSite? {
        if (!file.isFile) return null
        val plain = try {
            deviceKey.open(file.readBytes(), AD)
        } catch (_: GeneralSecurityException) {
            return null
        } catch (_: ProviderException) {
            return null
        } catch (_: IOException) {
            return null
        }
        return try {
            val o = JSONObject(String(plain, Charsets.UTF_8))
            if (o.opt("v") != 1 || o.optString("t") != targetId) return null
            ShareSite(o.getString("viewer"), o.opt("token") as? String, o.optString("consent"), targetId)
        } catch (_: JSONException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } finally {
            plain.fill(0)
        }
    }

    @Throws(IOException::class)
    fun save(site: ShareSite) {
        val o = JSONObject().put("v", 1).put("viewer", site.viewer).put("consent", site.consentHost).put("t", site.targetId)
        site.tokenText()?.let { o.put("token", it) }
        val json = o.toString().toByteArray(Charsets.UTF_8)
        val sealed = try {
            deviceKey.seal(json, AD)
        } catch (e: GeneralSecurityException) {
            throw IOException("could not seal the share site", e)
        } catch (e: ProviderException) {
            throw IOException("could not seal the share site", e)
        } finally {
            json.fill(0)
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use {
            it.write(sealed)
            it.fd.sync()
        }
        if (!tmp.renameTo(file)) throw IOException("could not save the share site")
    }

    fun clear() {
        file.delete()
        File(file.parentFile, file.name + ".tmp").delete()
    }

    companion object {
        /** The file's name in the no-backup folder. */
        const val FILE = "share-site.bin"
        private val AD = "gcb1/share-site".toByteArray()
    }
}
