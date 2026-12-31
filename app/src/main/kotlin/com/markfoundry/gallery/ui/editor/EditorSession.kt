package com.markfoundry.gallery.ui.editor

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import com.markfoundry.gallery.log.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.markfoundry.gallery.actions.OriginalWrites
import com.markfoundry.gallery.actions.ReplaceOutcome
import com.markfoundry.gallery.actions.ReplaceProblem
import com.markfoundry.gallery.data.DateOverrideStore
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.edit.DecodeBudget
import com.markfoundry.gallery.edit.EditOp
import com.markfoundry.gallery.edit.EditPreview
import com.markfoundry.gallery.edit.EditSource
import com.markfoundry.gallery.edit.EditStack
import com.markfoundry.gallery.edit.EditState
import com.markfoundry.gallery.edit.ImageTooLargeException
import com.markfoundry.gallery.edit.IntRaster
import com.markfoundry.gallery.edit.ReplaceBlock
import com.markfoundry.gallery.edit.ReplaceRules
import com.markfoundry.gallery.edit.Replacement
import com.markfoundry.gallery.edit.Resample
import com.markfoundry.gallery.edit.SaveFailedException
import com.markfoundry.gallery.edit.SaveNote
import com.markfoundry.gallery.edit.SaveRules
import com.markfoundry.gallery.edit.SavedCopy
import com.markfoundry.gallery.edit.Saver
import com.markfoundry.gallery.settings.SaveEditMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The photo the editor works on, once decoded. */
internal sealed interface EditorLoad {
    data object Loading : EditorLoad
    data object Failed : EditorLoad

    /** Above this phone's decode budget, or out of memory while decoding (HEIC, AVIF and GIF are decoded whole). */
    data object TooLarge : EditorLoad

    /** [original] is the unedited photo at preview size (press and hold); [thumbSource] a 128 px proxy for filter previews. */
    class Ready(val preview: EditPreview, val original: ImageBitmap, val thumbSource: IntRaster) : EditorLoad
}

/** How a save ended. */
internal sealed interface SaveResult {
    class Saved(val copy: SavedCopy) : SaveResult
    data object Failed : SaveResult

    /** The photo does not fit in memory for the export: the edit stays, nothing was written. */
    data object TooLarge : SaveResult

    /** The edit was written over the original ([undoable]: its old bytes are kept for an hour). */
    class Replaced(val item: MediaItem, val undoable: Boolean) : SaveResult

    /** The system's dialog said no: nothing changed, the edit stays. */
    data object Declined : SaveResult

    /** The replace (or with [restoring], "Restore original") did not happen or was undone; [problem] says what is true now. */
    class ReplaceFailed(val problem: ReplaceProblem, val restoring: Boolean = false) : SaveResult

    /** "Restore original" put the bytes from before the last replace back; [all]: later changes chained onto it went too. */
    class Restored(val all: Boolean = false) : SaveResult

    /** A replace or restore ended in an error nothing expected: the photo is checked and put right when the app next starts. */
    data object Unfinished : SaveResult

    companion object {
        /** What a failed save tells the user: out of memory and the decode budget are "too large", the rest "failed". */
        fun of(error: Throwable): SaveResult = when {
            error is OutOfMemoryError || error is ImageTooLargeException -> TooLarge
            error is SaveFailedException && error.tooLarge -> TooLarge
            else -> Failed
        }
    }
}

/** What Save does first (owner request 12-25): save a copy, replace the original, or ask which. */
internal enum class SaveFlow {
    COPY, REPLACE, ASK;

    companion object {
        /** "Always replace" on a photo that cannot be replaced asks, so the reason is seen and the copy is the choice. */
        fun start(mode: SaveEditMode, replaceBlocked: Boolean): SaveFlow = when (mode) {
            SaveEditMode.ASK -> ASK
            SaveEditMode.COPY -> COPY
            SaveEditMode.REPLACE -> if (replaceBlocked) ASK else REPLACE
        }

        /**
         * Whether the choice sheet offers "Always do this". Not while the only reason for a copy is the one-hour backup: ticking it
         * there would switch the setting for good because of something that is over in an hour.
         */
        fun canRemember(settingsReachable: Boolean, block: ReplaceBlock?): Boolean = settingsReachable && block?.temporary != true
    }
}

/** What a failed load shows (5.46): "too large" for the budget and out of memory, else "could not be opened". */
internal fun loadFailure(error: Throwable): EditorLoad =
    if (error is OutOfMemoryError || error is ImageTooLargeException || error.cause is ImageTooLargeException) EditorLoad.TooLarge else EditorLoad.Failed

/**
 * System back in the editor (review P1 #8). While a save runs, back is held, not passed on: passing it would leave the
 * screen, clear the session and cancel the save with no message.
 */
internal enum class EditorBack {
    IGNORE, ASK_DISCARD, CLOSE;

    companion object {
        fun of(saving: Boolean, edited: Boolean): EditorBack = when {
            saving -> IGNORE
            edited -> ASK_DISCARD
            else -> CLOSE
        }
    }
}

/**
 * The end of a replace, run from its `finally` and so also in a coroutine that was cancelled (the screen went away, the activity was
 * destroyed): the render folder is deleted ([deleteRender], on [io]) and then the progress is cleared ([clearSaving]). `NonCancellable`
 * comes WITHOUT a dispatcher: `withContext(NonCancellable + Dispatchers.IO)` changes the dispatcher, and switching back from a cancelled
 * coroutine throws on the way, so [clearSaving] would never run (the same trap as `ActionEngine.finish`).
 */
/**
 * How a replace that wrote the original ends. Keeping the date in Photos ([keepDate], for a photo dated only by its file's last
 * change) is best effort: the photo is already written, so a date store that cannot be written (a full disk) is logged and the
 * replace still ends as replaced, never as a crash.
 */
internal fun replacedResult(item: MediaItem, undoable: Boolean, keepDate: (Long) -> Unit): SaveResult {
    ReplaceRules.keepDate(item)?.let { ms ->
        runCatching { keepDate(ms) }.onFailure { Log.w("EditorSession", "replacedResult: could not keep the date", it) }
    }
    return SaveResult.Replaced(item, undoable)
}

internal suspend fun finishReplace(io: CoroutineDispatcher = Dispatchers.IO, deleteRender: () -> Unit, clearSaving: () -> Unit) {
    withContext(NonCancellable) {
        withContext(io) { deleteRender() }
        clearSaving()
    }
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
        val budget = DecodeBudget.forTotalMemory(Saver.totalMemory(context))
        loadJob = viewModelScope.launch {
            load = try {
                withContext(Dispatchers.IO) {
                    // Known too large from the library's size: say so before decoding anything.
                    DecodeBudget.checkBefore(item.mime, item.width, item.height, budget)
                    val p = EditSource.loadPreview(resolver, item.uri, item.mime, PreviewRender.PREVIEW_SIDE, budget)
                    val (tw, th) = Resample.fit(p.raster.width, p.raster.height, PreviewRender.THUMB_SIDE)
                    val thumbs = if (tw == p.raster.width && th == p.raster.height) p.raster else Resample.downscale(p.raster, tw, th)
                    EditorLoad.Ready(p, PreviewRender.output(p, EditState(), PreviewRender.PREVIEW_SIDE).image, thumbs)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "EditorSession.load: could not open ${item.id} (${item.mime})", e)
                loadFailure(e)
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "EditorSession.load: out of memory for ${item.id} (${item.width} x ${item.height})", e)
                loadFailure(e)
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
                Log.w(TAG, "EditorSession.save: save failed for ${item.id} (tooLarge=${e.tooLarge})", e)
                SaveResult.of(e)
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "EditorSession.save: out of memory for ${item.id}", e)
                SaveResult.of(e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // This scope has no handler: anything else would end the app instead of saying the save failed.
                Log.w(TAG, "EditorSession.save: failed", e)
                SaveResult.Failed
            } finally {
                saving = null
            }
        }
    }

    /**
     * "Replace original": the edit rendered in the photo's own format ([Saver.renderReplacement]), then written over
     * the original by [writes] (backup, checked write, the old bytes back on any failure). A photo whose date came only
     * from the file's last change keeps that date in Photos ([ReplaceRules.keepDate]), so it stays where it was.
     */
    fun replace(context: Context, item: MediaItem, writes: OriginalWrites) {
        if (saving != null || load !is EditorLoad.Ready || !stack.state.isEdited) return
        val app = context.applicationContext
        val target = stack.state
        saving = 0f
        viewModelScope.launch {
            var rendered: Replacement? = null
            result = try {
                val r = Saver.renderReplacement(app, item, target) { p -> saving = (p * RENDER_SHARE).coerceIn(0f, 1f) }
                rendered = r
                saving = RENDER_SHARE
                when (val out = writes.replace(item, r.file)) {
                    is ReplaceOutcome.Replaced -> replacedResult(item, out.undoable) { ms ->
                        DateOverrideStore.get(app).set(listOf(item to ms), estimated = setOf(item.id))
                    }
                    ReplaceOutcome.Declined, ReplaceOutcome.NeedsAccess -> SaveResult.Declined
                    is ReplaceOutcome.Failed -> SaveResult.ReplaceFailed(out.problem)
                }
            } catch (e: SaveFailedException) {
                Log.w(TAG, "EditorSession.replace: render failed for ${item.id} (tooLarge=${e.tooLarge})", e)
                SaveResult.of(e)
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "EditorSession.replace: out of memory for ${item.id}", e)
                SaveResult.of(e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "EditorSession.replace: failed (rendered=${rendered != null})", e)
                // Before the write nothing was touched; after it the write's own note puts the photo right at the next start.
                if (rendered == null) SaveResult.Failed else SaveResult.Unfinished
            } finally {
                finishReplace(deleteRender = { rendered?.dir?.deleteRecursively() }, clearSaving = { saving = null })
            }
        }
    }

    /** "Restore original": the bytes kept by the last replace of [item] go back ([OriginalWrites.undoReplace]). */
    fun restore(item: MediaItem, writes: OriginalWrites) {
        if (saving != null) return
        saving = 0f
        viewModelScope.launch {
            result = try {
                when (val out = writes.undoReplace(item)) {
                    is ReplaceOutcome.Replaced -> SaveResult.Restored(out.pastEarlierReplace)
                    ReplaceOutcome.Declined, ReplaceOutcome.NeedsAccess -> SaveResult.Declined
                    is ReplaceOutcome.Failed -> SaveResult.ReplaceFailed(out.problem, restoring = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "EditorSession.restore: failed", e)
                SaveResult.Unfinished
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

        /** The share of the progress ring the render takes in a replace; the checked write takes the rest. */
        private const val RENDER_SHARE = 0.8f

        private fun restore(handle: SavedStateHandle): EditStack =
            EditStack.fromJson(handle.get<Bundle>(KEY)?.getString(JSON)) ?: EditStack()
    }
}
