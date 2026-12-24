package com.markfoundry.gallery.ui.editor

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.edit.EditOp
import com.markfoundry.gallery.edit.EditPreview
import com.markfoundry.gallery.edit.EditSource
import com.markfoundry.gallery.edit.EditStack
import com.markfoundry.gallery.edit.EditState
import com.markfoundry.gallery.edit.IntRaster
import com.markfoundry.gallery.edit.Resample
import com.markfoundry.gallery.edit.SaveFailedException
import com.markfoundry.gallery.edit.SaveNote
import com.markfoundry.gallery.edit.SaveRules
import com.markfoundry.gallery.edit.SavedCopy
import com.markfoundry.gallery.edit.Saver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The photo the editor works on, once decoded. */
internal sealed interface EditorLoad {
    data object Loading : EditorLoad
    data object Failed : EditorLoad

    /** [original] is the unedited photo at preview size (press and hold); [thumbSource] a 128 px proxy for filter previews. */
    class Ready(val preview: EditPreview, val original: ImageBitmap, val thumbSource: IntRaster) : EditorLoad
}

/** How a save ended. */
internal sealed interface SaveResult {
    class Saved(val copy: SavedCopy) : SaveResult
    data object Failed : SaveResult
}

/**
 * One editing session, kept across rotation by the editor's navigation entry: the edit history, the decoded preview and
 * a save in progress (a save started before a rotation finishes after it). For process death only the history is
 * kept, and only while it is small enough for saved state ([MAX_SAVED_CHARS]); a bigger one (about a hundred long strokes) is
 * still kept across rotation, but not across the system killing the app.
 */
internal class EditorSession(handle: SavedStateHandle) : ViewModel() {
    var stack by mutableStateOf(restore(handle))
        private set

    /** A slider or drag in progress: shown, not recorded (the stack records it on release). */
    var pending by mutableStateOf<EditOp?>(null)

    var load by mutableStateOf<EditorLoad>(EditorLoad.Loading)
        private set

    /** 0..1 while saving, else null. */
    var saving by mutableStateOf<Float?>(null)
        private set

    /** The last save's outcome until the screen has handled it ([consumeResult]). */
    var result by mutableStateOf<SaveResult?>(null)
        private set

    /** The notes (5.11: format, HDR, motion) already shown in this session: each is shown once. */
    var notesShown by mutableStateOf(emptySet<SaveNote>())
        private set

    private var loadJob: Job? = null

    /** Markup's mode, colour, width and drafts live here too, so they survive rotation. */
    val markup = MarkupController(push = ::push, setPending = { pending = it }, nextId = { stack.nextMarkId() }, marks = { state.marks })

    init {
        handle.setSavedStateProvider(KEY) {
            val json = stack.toJson()
            Bundle().apply { if (json.length <= MAX_SAVED_CHARS) putString(JSON, json) }
        }
    }

    val state: EditState get() = stack.preview(pending)

    fun push(op: EditOp) {
        pending = null
        stack = stack.push(op)
    }

    fun undo() {
        pending = null
        stack = stack.undo()
    }

    fun redo() {
        pending = null
        stack = stack.redo()
    }

    fun markNotesShown(notes: Collection<SaveNote>) {
        notesShown = notesShown + notes
    }

    fun load(context: Context, item: MediaItem) {
        if (loadJob != null) return
        val resolver = context.applicationContext.contentResolver
        loadJob = viewModelScope.launch {
            load = try {
                withContext(Dispatchers.IO) {
                    val p = EditSource.loadPreview(resolver, item.uri, item.mime, PreviewRender.PREVIEW_SIDE)
                    val (tw, th) = Resample.fit(p.raster.width, p.raster.height, PreviewRender.THUMB_SIDE)
                    val thumbs = if (tw == p.raster.width && th == p.raster.height) p.raster else Resample.downscale(p.raster, tw, th)
                    EditorLoad.Ready(p, PreviewRender.output(p, EditState(), PreviewRender.PREVIEW_SIDE).image, thumbs)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "EditorSession.load: could not open ${item.id} (${item.mime})", e)
                EditorLoad.Failed
            }
        }
    }

    /** The notes that apply to the current edit of [item] (5.11), whether shown yet or not. */
    fun notes(context: Context, item: MediaItem): List<SaveNote> {
        val ready = load as? EditorLoad.Ready ?: return emptyList()
        val canLocate = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        return SaveRules.notes(item.mime, ready.preview.features, stack.state, ready.preview.hasAlpha, canLocate)
    }

    fun save(context: Context, item: MediaItem) {
        if (saving != null || load !is EditorLoad.Ready || !stack.state.isEdited) return
        val app = context.applicationContext
        val target = stack.state
        saving = 0f
        viewModelScope.launch {
            result = try {
                SaveResult.Saved(Saver.saveCopy(app, item, target) { p -> saving = p.coerceIn(0f, 1f) })
            } catch (e: SaveFailedException) {
                Log.w(TAG, "EditorSession.save: save failed for ${item.id}", e)
                SaveResult.Failed
            } finally {
                saving = null
            }
        }
    }

    fun consumeResult() {
        result = null
    }

    companion object {
        private const val TAG = "EditorSession"
        private const val KEY = "editor.stack"
        private const val JSON = "json"

        /** Saved state shares one ~1 MB binder transaction with the whole app: keep the editor's part well under. */
        const val MAX_SAVED_CHARS = 100_000

        private fun restore(handle: SavedStateHandle): EditStack =
            EditStack.fromJson(handle.get<Bundle>(KEY)?.getString(JSON)) ?: EditStack()
    }
}
