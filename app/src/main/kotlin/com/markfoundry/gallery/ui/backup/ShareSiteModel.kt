package com.markfoundry.gallery.ui.backup

import android.content.Context
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.cloud.ShareStores
import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.backup.cloud.ShareLinks
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceFailed
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceRegistrar
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceWhy
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSite
import com.markfoundry.sealedbucket.net.ShareAddress
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the share site page asks of the phone. Every call blocks: off the main thread. */
interface SiteParts {
    /** Whether the sealed site can be read at all in this process; false is never "no site". */
    fun usable(): Boolean = true

    /** The destination set up now; null without one. */
    fun targetId(): String?

    fun load(targetId: String): ShareSite?

    @Throws(IOException::class)
    fun save(site: ShareSite)

    /** A new registrar of the site saved for [targetId]; null when it has no token. */
    fun registrar(targetId: String): ServiceRegistrar?
}

/** The phone's share site over [ShareStores.links], for the destination its saved choices name now. */
fun phoneSiteParts(context: Context): SiteParts {
    val app = context.applicationContext
    // Made at the first call, off the main thread: the page builds its parts while composing.
    val links by lazy { ShareStores.links(app) }
    return siteParts({ links }) { CloudSession.destinationOf(CloudStores.config(app).flow.value)?.targetId }
}

/**
 * [SiteParts] over [links] for the destination [current] names: the site and the service of the [targetId] asked only, so a destination set up
 * between two calls of one operation reads as none, as the store reads another destination's.
 */
internal fun siteParts(links: () -> ShareLinks, current: () -> String?): SiteParts = object : SiteParts {
    override fun usable(): Boolean = links().usable()

    override fun targetId(): String? = current()

    override fun load(targetId: String): ShareSite? {
        val site = links().site() ?: return null
        if (site.targetId == targetId) return site
        site.wipe()
        return null
    }

    override fun save(site: ShareSite) = links().saveSite(site)

    override fun registrar(targetId: String): ServiceRegistrar? = if (current() == targetId) links().service() else null
}

/** What the page typed, checked: the viewer's origin and a token (null to keep the saved one), or what is wrong with each field. */
sealed interface SiteCheck {
    class Ok(val viewer: String, val token: String?) : SiteCheck {
        override fun toString(): String = "Ok(hidden)"
    }

    data class Problems(val address: String?, val token: String?) : SiteCheck
}

/** What the share site page shows; never the token. [asking] is the host the consent sheet names. */
data class SiteState(
    val reading: Boolean = true,
    val destination: Boolean = true,
    /** The sealed site cannot be read in this process: nothing is shown as not set up, and nothing can be saved. */
    val unusable: Boolean = false,
    val facts: SiteFacts? = null,
    val busy: Boolean = false,
    val asking: String? = null,
    val message: String? = null,
    val addressProblem: String? = null,
    val tokenProblem: String? = null,
)

/**
 * Back up photos > Share links > Share site (sealed-bucket/spec/WEB_SHARING.md section 7): the address (https, a DNS name, no path or query) and the optional owner
 * token, sealed for the destination set up now. Nothing is sent to the share service before the consent sheet that names its exact host: a saved
 * token on a host not allowed yet asks, and Test connection asks first when it was not. Changing the address to another host asks again
 * ([ShareSite.withViewer]); turning the service off saves at once, which stops the next request. Every call is on [io].
 */
class ShareSiteModel(
    private val parts: SiteParts,
    private val scope: CoroutineScope,
    private val io: kotlin.coroutines.CoroutineContext = Dispatchers.IO,
) {
    private val _state = MutableStateFlow(SiteState())
    val state: StateFlow<SiteState> = _state.asStateFlow()

    // Test connection waits for the sheet's Allow when it opened the sheet.
    private var testAfter = false
    private var running: ServiceRegistrar? = null

    fun load() {
        scope.launch {
            if (!withContext(io) { parts.usable() }) {
                _state.value = SiteState(reading = false, destination = false, unusable = true)
                return@launch
            }
            val read = withContext(io) { parts.targetId()?.let { id -> parts.load(id)?.let { site -> site.facts().also { site.wipe() } } to id } }
            _state.value = SiteState(reading = false, destination = read != null, facts = read?.first)
        }
    }

    /** Save: true when what was typed is right and is being saved (the page clears its token field), false with the problems shown. */
    fun save(address: String, token: String): Boolean {
        val now = _state.value
        if (now.reading || now.busy || !now.destination) return false
        return when (val c = check(address, token)) {
            is SiteCheck.Problems -> {
                _state.value = now.copy(addressProblem = c.address, tokenProblem = c.token, message = null)
                false
            }
            is SiteCheck.Ok -> {
                work(SAVED) { id, old -> merged(old, c, id) }
                true
            }
        }
    }

    fun removeToken() = work(ShareLinksText.TOKEN_REMOVED) { _, old -> old?.withToken(null) }

    /** The switch: off is saved at once; on opens the consent sheet. */
    fun setService(on: Boolean) {
        val facts = _state.value.facts ?: return
        if (on) ask(facts.host, test = false) else work(null) { _, old -> old?.withConsent(false) }
    }

    /** The sheet's Allow: consent for the host it named, only if the site is still at that host, then the test it was opened for. */
    fun allow() {
        val host = _state.value.asking ?: return
        _state.value = _state.value.copy(asking = null)
        val test = testAfter
        testAfter = false
        work(null, then = { if (test) test() }) { _, old -> old?.takeIf { it.host == host }?.withConsent(true) }
    }

    fun notNow() {
        testAfter = false
        _state.value = _state.value.copy(asking = null)
    }

    /** Test connection: the consent sheet first when the service is not allowed, then a ping. */
    fun test() {
        val now = _state.value
        val facts = now.facts ?: return
        if (now.busy) return
        if (!facts.hasToken) {
            _state.value = now.copy(message = ShareLinksText.tested(ServiceWhy.NO_TOKEN))
            return
        }
        if (!facts.serviceReady) return ask(facts.host, test = true)
        _state.value = now.copy(busy = true, message = ShareLinksText.TESTING)
        scope.launch {
            val why = withContext(io) {
                try {
                    val id = parts.targetId() ?: throw ServiceFailed(ServiceWhy.NO_TOKEN)
                    val service = parts.registrar(id) ?: throw ServiceFailed(ServiceWhy.NO_TOKEN)
                    running = service
                    service.ping()
                    null
                } catch (e: IOException) {
                    (e as? ServiceFailed)?.why ?: ServiceWhy.UNREACHABLE
                } finally {
                    running = null
                }
            }
            _state.value = _state.value.copy(busy = false, message = ShareLinksText.tested(why))
        }
    }

    /** Leaving the page ends a test that is waiting for an answer. */
    fun stop() {
        running?.stop()
    }

    private fun ask(host: String, test: Boolean) {
        testAfter = test
        _state.value = _state.value.copy(asking = host, message = null)
    }

    /** Reads the saved site, saves what [change] makes of it (nothing when it gives null), then shows the site as saved and [said]. */
    private fun work(said: String?, then: () -> Unit = {}, change: (targetId: String, old: ShareSite?) -> ShareSite?) {
        val now = _state.value
        if (now.busy || now.reading) return
        _state.value = now.copy(busy = true, message = null, addressProblem = null, tokenProblem = null)
        scope.launch {
            val (facts, message) = withContext(io) {
                val id = parts.targetId() ?: return@withContext null to ShareLinksText.NO_KEYS
                val old = parts.load(id)
                val next = change(id, old)
                try {
                    if (next != null) parts.save(next)
                    (next ?: old)?.facts() to said
                } catch (e: IOException) {
                    Log.w(TAG, "work: not saved, ${e.javaClass.simpleName}")
                    old?.facts() to SAVE_FAILED
                } finally {
                    old?.wipe()
                    next?.wipe()
                }
            }
            _state.value = _state.value.copy(busy = false, facts = facts, message = message)
            // A token saved for a host that is not allowed yet: the sheet asks, and the test follows an Allow.
            if (message == SAVED && facts != null && facts.hasToken && !facts.serviceReady) ask(facts.host, test = true)
            if (message != SAVE_FAILED) then()
        }
    }

    companion object {
        private const val TAG = "ShareSite"
        const val SAVED = ShareLinksText.SAVED
        const val SAVE_FAILED = ShareLinksText.SAVE_FAILED

        /** The address must be the site's own origin; a token typed must have the service's shape. An empty token keeps the saved one. */
        fun check(address: String, token: String): SiteCheck {
            val typed = address.trim()
            val viewer = ShareAddress.viewer(typed)
            val t = token.trim()
            val addressProblem = when {
                typed.isEmpty() -> ShareLinksText.ADDRESS_EMPTY
                viewer == null -> ShareLinksText.ADDRESS_BAD
                else -> null
            }
            val tokenProblem = if (t.isNotEmpty() && !ShareSite.TOKEN.matches(t)) ShareLinksText.TOKEN_BAD else null
            return if (viewer == null || tokenProblem != null) SiteCheck.Problems(addressProblem, tokenProblem) else SiteCheck.Ok(viewer, t.ifEmpty { null })
        }

        /** The new site: the typed address, the typed token or the saved one, and the saved consent only while the host is the same. */
        fun merged(old: ShareSite?, ok: SiteCheck.Ok, targetId: String): ShareSite {
            val token = ok.token ?: old?.tokenText()
            val consent = old?.takeIf { it.host == ShareAddress.host(ok.viewer) }?.consentHost.orEmpty()
            return ShareSite(ok.viewer, token, consent, targetId)
        }
    }
}
