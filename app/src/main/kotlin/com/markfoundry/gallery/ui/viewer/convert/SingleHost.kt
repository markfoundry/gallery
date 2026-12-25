package com.markfoundry.gallery.ui.viewer.convert

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.convert.HeicSupport
import com.markfoundry.gallery.convert.SingleRules
import com.markfoundry.gallery.convert.SingleEngine
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Which single-photo tool a screen opens, for which photos (by id: a rotation or a reload keeps them). */
enum class SingleKind { CONVERT, COMPRESS }

data class SingleRequest(val kind: SingleKind, val ids: List<Long>)

/** What a screen asks before showing the menu entries: only JPEG stills convert, and only when this phone can make HEIC. */
object SingleMenu {
    private val compressible = setOf("image/jpeg", "image/jpg", "image/png", "image/webp")

    private fun still(item: MediaItem) = !item.isVideo && item.source == null && item.expiresSec == 0L

    fun canConvert(item: MediaItem) = still(item) && SingleRules.isJpeg(item.mime)

    fun canCompress(item: MediaItem) = still(item) && item.mime.lowercase() in compressible
}

/**
 * The sheet of [request] over [items] (the ones with its ids). The run belongs to [SingleEngine], which needs the
 * screen's [MediaActions] for the system's Trash and Restore requests and for replacing an original.
 */
@Composable
fun SingleSheetHost(request: SingleRequest, items: List<MediaItem>, settings: AppSettings, actions: MediaActions, onStarted: () -> Unit = {}, onClose: () -> Unit) {
    val context = LocalContext.current
    val engine = SingleEngine.get(context)
    // Held weakly by the engine: a screen that is gone is not kept alive, and a run started from this one still finds it when the sheet is closed.
    SideEffect { engine.bind(actions) }
    val wanted = request.ids.toHashSet()
    val chosen = items.filter { it.id in wanted }
    // The photos are gone from the library (a run that trashed them ended): nothing is left to ask about.
    LaunchedEffect(chosen.isEmpty()) { if (chosen.isEmpty()) onClose() }
    if (chosen.isEmpty()) return
    when (request.kind) {
        SingleKind.CONVERT -> ConvertSheet(chosen, engine, onStarted, onClose)
        SingleKind.COMPRESS -> CompressSheet(chosen, settings.saveEditMode, engine, onStarted, onClose)
    }
}

/**
 * Whether this phone is known unable to make HEIC (the menu then leaves "Convert to HEIC..." out). Read from the answer kept per
 * app version, off the main thread; the self-test itself runs when a sheet is opened, never as the viewer opens.
 */
@Composable
fun rememberHeicUnavailable(): Boolean {
    val context = LocalContext.current.applicationContext
    val unavailable by produceState(false) { value = withContext(Dispatchers.IO) { HeicSupport.cached(context) == false } }
    return unavailable
}
