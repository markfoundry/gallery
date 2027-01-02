package com.markfoundry.gallery.ui.backup

import android.content.Context
import com.markfoundry.gallery.backup.cloud.ShareStores
import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.backup.cloud.ShareLinks
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceFailed
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceRegistrar
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceWhy
import com.markfoundry.sealedbucket.backup.cloud.share.ShareId
import com.markfoundry.sealedbucket.backup.cloud.share.ShareList
import com.markfoundry.sealedbucket.backup.cloud.share.ShareRecord
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSite
import com.markfoundry.sealedbucket.backup.cloud.share.ShareState
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The links of the destination set up now, and its share site. */
class LinksNow(val records: List<ShareRecord>, val unreadable: Boolean, val site: SiteFacts?)

/** What the links page asks of the phone. Every call blocks: off the main thread. */
interface LinksParts {
    /** Whether the sealed list can be read at all in this process; false is never "no keys". */
    fun usable(): Boolean = true

    /** The list and the site; null when the destination's keys are not on this phone. */
    fun load(): LinksNow?

    /** [block] with the list (its keys made for this call and wiped after); null without the keys. */
    fun <T> edit(block: (ShareList) -> T): T?

    /** A new registrar of the share site saved now; null when it has no token. */
    fun registrar(): ServiceRegistrar?
}

/** What the links page shows. */
sealed interface LinksState {
    data object Reading : LinksState
    data object NoKeys : LinksState

    /** The list cannot be read in this process, whatever it holds. */
    data object Unusable : LinksState
    data class Ready(val records: List<ShareRecord>, val unreadable: Boolean, val site: SiteFacts?, val busy: Boolean = false, val message: String? = null) : LinksState
}

/** The facts of a site for the screens: never its token. */
fun ShareSite.facts(): SiteFacts = SiteFacts(viewer, host, hasToken, serviceReady)

/** The phone's links: the sealed list of the destination set up now ([ShareLinks.list]) and its sealed share site. */
fun phoneLinksParts(context: Context): LinksParts {
    val app = context.applicationContext
    // Made at the first call, off the main thread: the page builds its parts while composing.
    val links by lazy { ShareStores.links(app) }
    return object : LinksParts {
        override fun usable(): Boolean = links.usable()

        override fun load(): LinksNow? = links.list { list ->
            val site = links.site()
            LinksNow(list.all(), list.unreadable(), site?.facts()).also { site?.wipe() }
        }

        override fun <T> edit(block: (ShareList) -> T): T? = links.list(block)

        override fun registrar(): ServiceRegistrar? = links.service()
    }
}

/**
 * Back up photos > Share links (sealed-bucket/spec/WEB_SHARING.md section 7): the list newest first; Cancel link only for a live tier 2 link of the service consented now
 * ([ShareLinksText.canCancel]), marked cancelled only once the service said 204; Cancel all links, which marks this list's links of that service cancelled;
 * Remove from list; Start a new list when the list cannot be read. Every call is on [io].
 */
class ShareLinksModel(
    private val parts: LinksParts,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val io: kotlin.coroutines.CoroutineContext = Dispatchers.IO,
) {
    private val _state = MutableStateFlow<LinksState>(LinksState.Reading)
    val state: StateFlow<LinksState> = _state.asStateFlow()

    fun reload(message: String? = null) {
        scope.launch {
            _state.value = withContext(io) {
                if (!parts.usable()) return@withContext LinksState.Unusable
                val read = parts.load() ?: return@withContext LinksState.NoKeys
                LinksState.Ready(read.records.sortedByDescending { r -> r.createdMs }, read.unreadable, read.site, message = message)
            }
        }
    }

    // The registrar of the call that is waiting: Stop and leaving the page end it.
    @Volatile private var running: ServiceRegistrar? = null

    /** Stop, or the page left: a request to the service that is waiting ends at once. */
    fun stop() {
        running?.stop()
    }

    private fun busy(work: suspend (LinksState.Ready) -> String?) {
        val ready = _state.value as? LinksState.Ready ?: return
        if (ready.busy) return
        _state.value = ready.copy(busy = true, message = null)
        scope.launch {
            val said = try {
                work(ready)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServiceFailed) {
                Log.w(TAG, "busy: not done, ${e.why}")
                if (e.why == ServiceWhy.STOPPED) ShareLinksText.STOPPED else ShareLinksText.cancelFailed(e.why)
            } catch (e: Exception) {
                // A list that cannot be saved, a key that fails: said in words, and the page is never left busy.
                Log.w(TAG, "busy: not done, ${e.javaClass.simpleName}")
                ShareLinksText.NOT_DONE
            } finally {
                running = null
            }
            reload(said)
        }
    }

    /** The service took the call: [mark] the list, and if it cannot be saved, say the service did it all the same. */
    private inline fun afterService(said: String, mark: () -> Unit): String = try {
        mark()
        said
    } catch (e: Exception) {
        Log.w(TAG, "afterService: list not changed, ${e.javaClass.simpleName}")
        ShareLinksText.LIST_NOT_UPDATED
    }

    private fun service(): ServiceRegistrar = (parts.registrar() ?: throw ServiceFailed(ServiceWhy.NO_TOKEN)).also { running = it }

    /** Cancel link: the service first, then the list (a cancel the service did not take changes nothing here). */
    fun cancel(id: ShareId) = busy { ready ->
        val r = ready.records.firstOrNull { it.id == id }?.takeIf { ShareLinksText.canCancel(it, ready.site, now()) } ?: return@busy null
        withContext(io) {
            service().cancel(r.id)
            afterService(ShareLinksText.CANCELLED) { parts.edit { it.markCancelled(r.id) } }
        }
    }

    /** Cancel all links: the service ends every link it made before now; this list's links of that service are marked cancelled. */
    fun cancelAll() = busy { ready ->
        val site = ready.site?.takeIf { it.serviceReady } ?: return@busy null
        withContext(io) {
            service().cancelAll()
            afterService(ShareLinksText.CANCELLED_ALL) {
                parts.edit { list -> list.all().filter { it.tier == ShareTier.SERVICE && it.serviceHost == site.host && !it.cancelled }.forEach { list.markCancelled(it.id) } }
            }
        }
    }

    fun remove(id: ShareId) = busy {
        withContext(io) { parts.edit { it.remove(id) } }
        null
    }

    /** Start a new list: only for the list that cannot be read (its links are no longer listed and keep working until they end). */
    fun startOver() = busy { ready ->
        if (!ready.unreadable) return@busy null
        withContext(io) { parts.edit { it.startOver() } }
        ShareLinksText.STARTED_OVER
    }

    companion object {
        private const val TAG = "ShareLinks"

        /** How many links of [records] through the service at [host] still work: Cancel all's question. */
        fun liveThrough(records: List<ShareRecord>, host: String?, nowMs: Long): Int =
            records.count { it.tier == ShareTier.SERVICE && it.serviceHost == host && it.state(nowMs) == ShareState.LIVE }
    }
}
