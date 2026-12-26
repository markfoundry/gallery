package com.markfoundry.gallery.ui.open

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.MediaItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A library item another app asked to open ("Open with" on a MediaStore photo or video while the app sees the whole
 * library): [OpenWithActivity] leaves it here and brings the main screen up, which opens it in the library's own
 * pager ([LibraryOpenRequests]). In-process only: no other app can put anything here.
 */
object PendingOpen {
    data class Request(val id: Long, val uri: String, val mime: String?)

    private val pending = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = pending.asStateFlow()

    fun request(id: Long, uri: String, mime: String?) {
        pending.value = Request(id, uri, mime)
    }

    /** Takes [r] if it is still the pending one (a newer request is left for its own turn). */
    fun take(r: Request): Boolean = pending.compareAndSet(r, null)
}

/**
 * formats: called once by the shell. When the library is loaded and an "Open with" item waits, it opens in the
 * library's pager at its place (swipe through the whole library); an item the library does not show (trashed, in a
 * hidden folder, not synced yet) opens in the standalone viewer instead.
 */
@Composable
fun LibraryOpenRequests(items: List<MediaItem>?, open: (List<MediaItem>, Int) -> Unit) {
    val context = LocalContext.current
    val pending by PendingOpen.request.collectAsStateWithLifecycle()
    LaunchedEffect(pending, items) {
        val r = pending ?: return@LaunchedEffect
        val list = items ?: return@LaunchedEffect
        if (!PendingOpen.take(r)) return@LaunchedEffect
        val index = list.indexOfFirst { it.id == r.id }
        if (index >= 0) open(list, index) else runCatching { context.startActivity(standalone(context, r)) }
    }
}

private fun standalone(context: Context, r: PendingOpen.Request): Intent =
    Intent(context, OpenWithActivity::class.java)
        .setAction(Intent.ACTION_VIEW)
        .setDataAndType(Uri.parse(r.uri), r.mime)
        .putExtra(OpenWithActivity.EXTRA_STANDALONE, true)
