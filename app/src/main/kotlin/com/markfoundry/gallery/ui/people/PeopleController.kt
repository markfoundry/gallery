package com.markfoundry.gallery.ui.people

import android.app.Application
import com.markfoundry.gallery.log.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.ml.FaceRef
import com.markfoundry.gallery.ml.LibraryView
import com.markfoundry.gallery.ml.ModelStatus
import com.markfoundry.gallery.ml.PeoplePrefs
import com.markfoundry.gallery.ml.PeopleRuntime
import com.markfoundry.gallery.ml.PersonDetail
import com.markfoundry.gallery.ml.PersonSummary
import com.markfoundry.gallery.ml.ScanBanner
import com.markfoundry.gallery.ml.ScanBannerModel
import com.markfoundry.gallery.ml.ScanPhase
import com.markfoundry.gallery.ml.ScanProgress
import com.markfoundry.gallery.ml.ScanRules
import com.markfoundry.gallery.ml.ScanScheduler
import com.markfoundry.gallery.ml.ScanWorkState
import com.markfoundry.gallery.ml.Suggestion
import com.markfoundry.gallery.ml.UndoToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The library as the app shell has it: [items] newest first, the Trash, and the access level. */
/** [volumes]: the volumes mounted when [items] was read (`ConfirmedLibrary`), null when unknown. */
data class LibraryInput(val items: List<MediaItem>, val trashed: List<MediaItem>, val access: Access, val volumes: Set<String>? = null)

/** A snackbar after an action: [message] and, when it can be undone, the token ([more] for actions on several people). */
data class PeopleNotice(val message: String, val undo: UndoToken? = null, val id: Long = System.nanoTime(), val more: List<UndoToken> = emptyList()) {
    val canUndo: Boolean get() = undo != null || more.isNotEmpty()
}

/**
 * Everything the People grid shows at once. [people] is null while loading. [missing]: photos People kept although
 * they vanished (see `ForgetGuard`). [loadFailed]: People's data could not be read; the screens show the error page.
 */
data class PeopleState(
    val prefs: PeoplePrefs = PeoplePrefs(),
    val models: ModelStatus? = null,
    val people: List<PersonSummary>? = null,
    val hidden: List<PersonSummary> = emptyList(),
    val banner: ScanBannerModel? = null,
    /** A scan is running now (the banner's live dot under Dot); false while it is paused, queued or waiting. */
    val scanRunning: Boolean = false,
    val scanComplete: Boolean = false,
    val modelFailed: Boolean = false,
    val storageBytes: Long = 0,
    val missing: MissingPhotos? = null,
    val loadFailed: Boolean = false,
)

/**
 * The state holder behind [PeopleEntry]: reads the shared engine, runs actions off the main thread, and
 * keeps the last undo. The People screens are its only users; AppRoot only needs [PeopleEntry].
 * Nothing it runs can crash the app: a failed read shows the error page, a failed action a snackbar, both logged.
 */
class PeopleController(app: Application) : AndroidViewModel(app) {
    private val rt = PeopleRuntime.get(app)
    /** Null until the shell has loaded the library: nothing is reconciled against an empty list by mistake. */
    private val library = MutableStateFlow<LibraryInput?>(null)
    /** Bumped by "Try again" to read everything again. */
    private val retry = MutableStateFlow(0)
    /** The view of the last refresh, so "Forget them" acts on what the banner counted. */
    @Volatile
    private var lastView: LibraryView? = null

    // Start from the stored consent, so an enabled People never flashes the consent screen.
    private val _state = MutableStateFlow(PeopleState(prefs = rt.prefs.value))
    val state: StateFlow<PeopleState> = _state.asStateFlow()

    private val _notice = MutableStateFlow<PeopleNotice?>(null)
    val notice: StateFlow<PeopleNotice?> = _notice.asStateFlow()

    private val work: StateFlow<ScanWorkState> = ScanScheduler.state(app).stateIn(viewModelScope, SharingStarted.Eagerly, ScanWorkState(false, false))

    init {
        viewModelScope.launch {
            // Hiding or showing an album changes what People may show, so it is an input too.
            val libraryAndAlbums = combine(library, OrganizeStores.albumPrefs(app).flow, retry) { lib, albums, _ -> lib to albums.hidden }
            combine(rt.prefs.flow, rt.engine.version, rt.engine.progress, work, libraryAndAlbums) { p, _, progress, w, (lib, hidden) ->
                Inputs(p, progress, w, lib, hidden)
            }.collectLatest { i ->
                // Caught per refresh, so one failure does not end the collection: the next change or "Try again" reads again.
                PeopleTasks.guarded({ e ->
                    Log.w(TAG, "refresh: People data could not be read", e)
                    _state.value = PeopleState(prefs = i.prefs, models = _state.value.models, people = emptyList(), loadFailed = true)
                }) { refresh(i) }
            }
        }
    }

    private class Inputs(val prefs: PeoplePrefs, val progress: ScanProgress, val work: ScanWorkState, val library: LibraryInput?, val hiddenAlbums: Set<String>)

    /** The screens pass the library in (null while it loads), so counts and photos match what the app shows. */
    fun setLibrary(input: LibraryInput?) {
        library.value = input
    }

    private suspend fun refresh(i: Inputs) = withContext(Dispatchers.IO) {
        if (!i.prefs.enabled) {
            _state.value = PeopleState(prefs = i.prefs, people = emptyList())
            return@withContext
        }
        val models = rt.models.status()
        // Trashed, hidden or vaulted photos leave People now, not at the next charging pass.
        val view = i.library?.takeIf { it.access != Access.NONE }?.let {
            // The volumes of the read that made the list, not read now: a card ejected since must not look mounted-and-empty.
            ScanRules.view(it.items, it.trashed, i.hiddenAlbums, emptySet(), full = it.access == Access.FULL, volumes = it.volumes)
        }
        lastView = view
        // The shell's list is empty after a failed read too: the engine's guard keeps those faces (P0 3, review 25 Dec).
        val plan = rt.engine.reconcile(rt.engine.epoch, view)
        // The worker's progress while it runs; otherwise what is stored against the current library.
        val progress = if (i.work.running && i.progress.phase == ScanPhase.RUNNING) i.progress
        else ScanProgress(ScanPhase.IDLE, plan?.done ?: 0, plan?.total ?: 0, i.work.manual)
        _state.value = PeopleState(
            prefs = i.prefs,
            models = models,
            people = PeopleOrder.sort(rt.engine.people()),
            hidden = PeopleOrder.sort(rt.engine.hiddenPeople()),
            banner = if (models == ModelStatus.READY) ScanBanner.of(progress.copy(manual = i.work.manual), i.work.running, i.prefs.onlyWhileCharging, waiting = i.work.waiting) else null,
            scanRunning = i.work.running,
            scanComplete = plan?.toScan?.isEmpty() == true,
            modelFailed = models == ModelStatus.BROKEN || i.progress.phase == ScanPhase.MODEL_FAILED,
            storageBytes = rt.storageBytes(),
            missing = plan?.hold?.let { MissingPhotos(plan.held.size, it, partial = view?.full == false) },
        )
    }

    // ---- Consent and scanning ----

    fun turnOn() = io { rt.turnOn() }

    fun notNow() = io { rt.notNow() }

    fun scanNow() = io { rt.scanNow() }

    fun pause() = io { rt.pause() }

    fun setOnlyWhileCharging(on: Boolean) = io { rt.setOnlyWhileCharging(on) }

    /** The error page's "Try again": read everything again, and restart a scan whose models failed. */
    fun tryAgain() {
        retry.value++
        if (_state.value.modelFailed) scanNow()
    }

    /** "Forget them" on the missing-photos banner, after the confirm: lets go of exactly what the guard held. */
    fun forgetMissing() = io {
        val plan = rt.engine.reconcile(rt.engine.epoch, lastView ?: return@io, forgetHeld = true)
        _notice.value = PeopleNotice(PeopleText.forgotMissing(plan?.toForget?.size ?: 0))
    }

    /** "Delete all face data" and turning the switch off. [message] is the snackbar after it; [onDone] runs even on failure. */
    fun deleteAll(message: String = "Face data deleted", onDone: () -> Unit = {}) = io(PeopleText.DELETE_FAILED) {
        try {
            rt.deleteAll()
            _notice.value = PeopleNotice(message)
        } finally {
            // NonCancellable first, the dispatcher inside it (the same shape as ActionEngine.finish).
            withContext(NonCancellable) { withContext(Dispatchers.Main) { onDone() } }
        }
    }

    // ---- Reading (call from a coroutine; they hop to IO) ----

    suspend fun person(id: Long): PersonDetail? = withContext(Dispatchers.IO) { rt.engine.person(id) }

    suspend fun suggestions(id: Long): List<Suggestion> = withContext(Dispatchers.IO) { rt.engine.suggestions(id) }

    suspend fun face(faceId: Long): FaceRef? = withContext(Dispatchers.IO) { rt.engine.face(faceId) }

    suspend fun namedPeople(): List<PersonSummary> = withContext(Dispatchers.IO) { rt.engine.namedPeople() }

    suspend fun findByName(name: String, excluding: Long?): PersonSummary? = withContext(Dispatchers.IO) { rt.engine.findByName(name, excluding) }

    /** Changes whenever People data changes; screens key their reads on it. */
    val version: StateFlow<Long> get() = rt.engine.version

    // ---- Actions (DESIGN 5.24 to 5.26 copy) ----

    fun rename(id: Long, name: String) = io { rt.engine.rename(id, name) }

    fun merge(target: Long, sources: Collection<Long>, targetName: String?) = io {
        val u = rt.engine.merge(target, sources)
        _notice.value = PeopleNotice(PeopleText.merged(targetName), u)
    }

    fun notThisPerson(id: Long, photoIds: Collection<Long>, name: String?) = io {
        val u = rt.engine.notThisPerson(id, photoIds)
        _notice.value = PeopleNotice(PeopleText.removedPhotos(photoIds.size, name), u)
    }

    fun moveToPerson(id: Long, photoIds: Collection<Long>, to: Long?, toName: String?) = io {
        val u = rt.engine.moveToPerson(id, photoIds, to)
        _notice.value = PeopleNotice(if (toName != null) "Moved to $toName" else "Moved to a new person", u)
    }

    fun answer(id: Long, faceId: Long, yes: Boolean, name: String? = null) = io {
        val u = if (yes) rt.engine.accept(id, faceId) else rt.engine.reject(id, faceId)
        _notice.value = PeopleNotice(PeopleText.answered(yes, name), u)
    }

    fun setHidden(id: Long, hidden: Boolean) = setHidden(listOf(id), hidden)

    /** Hides (or shows) several people at once; one Undo brings them all back. */
    fun setHidden(ids: Collection<Long>, hidden: Boolean) = io {
        val tokens = ids.mapNotNull { rt.engine.setHidden(it, hidden) }
        _notice.value = PeopleNotice(if (hidden) PeopleText.hidden(ids.size) else "Person shown", tokens.lastOrNull(), more = tokens.dropLast(1))
    }

    fun setCover(id: Long, faceId: Long) = io {
        val u = rt.engine.setCover(id, faceId)
        _notice.value = PeopleNotice("Cover photo changed", u)
    }

    fun removePerson(id: Long) = io {
        val u = rt.engine.removePerson(id)
        _notice.value = PeopleNotice("Person removed", u)
    }

    fun undo(n: PeopleNotice) = io {
        // Newest first, so several changes unwind in the order they were made.
        n.undo?.let(rt.engine::undo)
        n.more.asReversed().forEach(rt.engine::undo)
        if (_notice.value?.id == n.id) _notice.value = null
    }

    fun clearNotice(n: PeopleNotice) {
        if (_notice.value?.id == n.id) _notice.value = null
    }

    fun notify(message: String) {
        _notice.value = PeopleNotice(message)
    }

    /** Off the main thread; a failure is logged and shown as [failure] instead of crashing the app. */
    private fun io(failure: String = PeopleText.ACTION_FAILED, block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            PeopleTasks.guarded({ e ->
                Log.w(TAG, "io: People action failed", e)
                _notice.value = PeopleNotice(failure)
            }) { block() }
        }
    }

    private companion object {
        const val TAG = "People"
    }
}
