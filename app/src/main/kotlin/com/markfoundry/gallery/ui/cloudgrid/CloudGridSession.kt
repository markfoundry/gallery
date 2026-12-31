package com.markfoundry.gallery.ui.cloudgrid

import android.content.Context
import androidx.compose.runtime.IntState
import androidx.compose.runtime.mutableIntStateOf
import coil3.fetch.Fetcher
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.cloudgrid.CloudTileIndex
import com.markfoundry.gallery.cloudgrid.PreviewKeeper
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.cloudlib.CloudThumb
import com.markfoundry.gallery.ui.cloudlib.CloudThumbFetcher
import com.markfoundry.gallery.ui.cloudlib.CloudThumbs
import com.markfoundry.gallery.ui.cloudlib.LaneGate
import com.markfoundry.gallery.ui.cloudlib.phoneLibraryHost
import com.markfoundry.sealedbucket.backup.cloud.LibraryHost
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryVisit
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbResult
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbSource

/**
 * What the Photos grid's cloud tiles are drawn from (docs/MOVE_TO_CLOUD.md 3.1): the sealed thumbnails kept on this phone, opened in memory by a
 * read-only session of the bucket in use.
 *
 * - **No request is ever made for a tile of Photos.** The session is told the phone is offline ([Link.NONE]), so a thumbnail that is kept opens and
 *   one that is not is the calm placeholder; it is fetched when the user opens the Cloud library or the photo, under their rules.
 * - **The session, and with it the bucket's master material in memory, is held only while a Photos grid with cloud tiles is on screen**
 *   ([started] to [stopped]); it is made at the first tile that asks, off the main thread.
 * - The object id of a tile is looked up in [CloudTileIndex], never carried by the item.
 */
object CloudGridSession {
    /** How the session's visit is made: the phone's own, offline. A test or a debug harness puts its own here. */
    @Volatile var visitOf: (Context) -> LibraryVisit = { context -> CloudSession.phoneRepository(context).library(offline(phoneLibraryHost(context))) }

    /**
     * The visit the previews of a move are kept through ([com.markfoundry.gallery.cloudgrid.MovePreviews]): online, and with no phone
     * library either, so opening it reads neither MediaStore nor the ledger.
     */
    @Volatile var previewVisitOf: (Context) -> LibraryVisit = { context -> CloudSession.phoneRepository(context).library(online(phoneLibraryHost(context))) }

    /** A tile's picture was not kept on this phone. */
    @Volatile var onMiss: (Context, String) -> Unit = { context, id -> PreviewKeeper.phone(context).missed(id) }

    private val lock = Any()
    private var visit: LibraryVisit? = null
    private var screens = 0
    private var counted = false
    private val _epoch = mutableIntStateOf(0)

    /** Goes up each time a grid with cloud tiles comes on, and when previews were kept: a tile asked before then draws again. */
    val epoch: IntState get() = _epoch

    /**
     * [host] with the network always off and no phone library ([NoPhone], [NoLedger]): what is kept on this phone opens, nothing is asked of
     * the bucket, and the session's first look reads neither MediaStore nor the ledger.
     */
    internal fun offline(host: LibraryHost): LibraryHost = LibraryHost({ Link.NONE }, { NoPhone }, NoLedger, host.uriOf, host.privateFolder, host.savedCap)

    /** [host] as it is connected, with no phone library. */
    internal fun online(host: LibraryHost): LibraryHost = LibraryHost(host.link, { NoPhone }, NoLedger, host.uriOf, host.privateFolder, host.savedCap)

    /** Previews of moved photos were kept just now: the tiles on screen that drew "not saved on this phone" ask again. Any thread. */
    fun previewsKept() {
        _epoch.intValue++
    }

    /** A Photos grid with cloud tiles came on. */
    fun started() {
        synchronized(lock) {
            screens++
            sync()
        }
        _epoch.intValue++
    }

    /** It went off: with none on, the session closes and its keys are wiped. */
    fun stopped() {
        synchronized(lock) {
            screens = (screens - 1).coerceAtLeast(0)
            sync()
        }
    }

    /** The visit counts one screen exactly while a grid is on. Under [lock]. */
    private fun sync() {
        val v = visit ?: return
        val want = screens > 0
        if (want == counted) return
        counted = want
        if (want) v.screenStarted() else v.screenStopped()
    }

    private fun current(context: Context): LibraryVisit? = synchronized(lock) {
        if (screens == 0) return null
        (visit ?: visitOf(context.applicationContext).also { visit = it }).also { sync() }
    }

    /** The fetcher of the app's image loader for [CloudThumb] requests: a kept thumbnail, or "not now". Never the phone's own file, never the bucket. */
    fun fetcher(context: Context): Fetcher.Factory<CloudThumb> {
        val source = object : ThumbSource {
            override suspend fun jpeg(id: String, allowMetered: Boolean): ThumbResult {
                val visit = current(context) ?: return ThumbResult.Unavailable(OpenWhy.CLOSED)
                val result = visit.thumbs.jpeg(id, false)
                // A tile on screen with no kept picture: the keeper is asked for it (it fetches on Wi-Fi only, and not for every tile).
                if (result is ThumbResult.Unavailable && id.isNotEmpty()) onMiss(context, id)
                return result
            }
        }
        return CloudThumbFetcher.Factory(source, allowMetered = false, gate = LaneGate(CloudThumbs.lanes(false)), awake = { synchronized(lock) { screens > 0 } }, phoneThumb = { _, _ -> null })
    }

    /**
     * The request for the tile of the moved photo [item]: its object id from [CloudTileIndex] (an id they do not know draws the placeholder), blurred when
     * its folder is, with the cloud mark (and the lost one), in the theme's colours.
     */
    fun thumbOf(item: MediaItem, sizePx: Int, blurred: Boolean, paper: Int, ink: Int, wake: Int): CloudThumb {
        val id = CloudTileIndex.objectOf(item.id)
        val marks = CloudThumbs.MARK_CLOUD or (if (item.cloud?.lost == true) CloudThumbs.MARK_LOST else 0)
        return CloudThumb(id ?: "", sizePx, isPrivate = blurred, video = item.isVideo, hasThumb = id != null, paper = paper, ink = ink, marks = marks, wake = wake, phone = false)
    }
}
