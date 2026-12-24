package com.markfoundry.gallery.ui.people

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.ml.FaceRef
import com.markfoundry.gallery.ml.ModelStatus
import com.markfoundry.gallery.ml.PeoplePrefs
import com.markfoundry.gallery.ml.PeopleRuntime
import com.markfoundry.gallery.ml.PersonDetail
import com.markfoundry.gallery.ml.PersonSummary
import com.markfoundry.gallery.ml.ScanBanner
import com.markfoundry.gallery.ml.ScanBannerModel
import com.markfoundry.gallery.ml.ScanPhase
import com.markfoundry.gallery.ml.ScanPlanner
import com.markfoundry.gallery.ml.ScanProgress
import com.markfoundry.gallery.ml.ScanRules
import com.markfoundry.gallery.ml.ScanScheduler
import com.markfoundry.gallery.ml.ScanWorkState
import com.markfoundry.gallery.ml.Suggestion
import com.markfoundry.gallery.ml.UndoToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A snackbar after an action: [message] and, when it can be undone, the token. */
data class PeopleNotice(val message: String, val undo: UndoToken? = null, val id: Long = System.nanoTime())

/** Everything the People grid shows at once. [people] is null while loading. */
data class PeopleState(
    val prefs: PeoplePrefs = PeoplePrefs(),
    val models: ModelStatus? = null,
    val people: List<PersonSummary>? = null,
    val hidden: List<PersonSummary> = emptyList(),
    val banner: ScanBannerModel? = null,
    val scanComplete: Boolean = false,
    val modelFailed: Boolean = false,
    val storageBytes: Long = 0,
)

/**
 * The state holder behind [PeopleEntry]: reads the shared engine, runs actions off the main thread, and
 * keeps the last undo. The People screens are its only users; AppRoot only needs [PeopleEntry].
 */
class PeopleController(app: Application) : AndroidViewModel(app) {
    private val rt = PeopleRuntime.get(app)
    private val library = MutableStateFlow<List<MediaItem>>(emptyList())

    // Start from the stored consent, so an enabled People never flashes the consent screen.
    private val _state = MutableStateFlow(PeopleState(prefs = rt.prefs.value))
    val state: StateFlow<PeopleState> = _state.asStateFlow()

    private val _notice = MutableStateFlow<PeopleNotice?>(null)
    val notice: StateFlow<PeopleNotice?> = _notice.asStateFlow()

    private val work: StateFlow<ScanWorkState> = ScanScheduler.state(app).stateIn(viewModelScope, SharingStarted.Eagerly, ScanWorkState(false, false))

    init {
        viewModelScope.launch {
            combine(rt.prefs.flow, rt.engine.version, rt.engine.progress, work, library) { p, _, progress, w, lib -> Inputs(p, progress, w, lib) }
                .collectLatest { refresh(it) }
        }
    }

    private class Inputs(val prefs: PeoplePrefs, val progress: ScanProgress, val work: ScanWorkState, val library: List<MediaItem>)

    /** The screens pass the library in (newest first), so counts and photos match what the app shows. */
    fun setLibrary(items: List<MediaItem>) {
        library.value = items
    }

    private suspend fun refresh(i: Inputs) = withContext(Dispatchers.IO) {
        if (!i.prefs.enabled) {
            _state.value = PeopleState(prefs = i.prefs, people = emptyList())
            return@withContext
        }
        val models = rt.models.status()
        val hiddenAlbums = OrganizeStores.albumPrefs(getApplication()).flow.value.hidden
        val plan = ScanPlanner.plan(ScanRules.eligible(i.library, hiddenAlbums, emptySet()), rt.engine.markers())
        // The worker's progress while it runs; otherwise what is stored against the current library.
        val progress = if (i.work.running && i.progress.phase == ScanPhase.RUNNING) i.progress else ScanProgress(ScanPhase.IDLE, plan.done, plan.total, i.work.manual)
        _state.value = PeopleState(
            prefs = i.prefs,
            models = models,
            people = rt.engine.people(),
            hidden = rt.engine.hiddenPeople(),
            banner = if (models == ModelStatus.READY) ScanBanner.of(progress.copy(manual = i.work.manual), i.work.running, i.prefs.onlyWhileCharging) else null,
            scanComplete = plan.toScan.isEmpty(),
            modelFailed = models == ModelStatus.BROKEN || i.progress.phase == ScanPhase.MODEL_FAILED,
            storageBytes = rt.storageBytes(),
        )
    }

    // ---- Consent and scanning ----

    fun turnOn() = io { rt.turnOn() }

    fun notNow() = io { rt.notNow() }

    fun scanNow() = io { rt.scanNow() }

    fun pause() = io { rt.pause() }

    fun setOnlyWhileCharging(on: Boolean) = io { rt.setOnlyWhileCharging(on) }

    /** "Delete all face data" and turning the switch off. */
    fun deleteAll(onDone: () -> Unit = {}) = io {
        rt.deleteAll()
        _notice.value = PeopleNotice("Face data deleted")
        withContext(Dispatchers.Main) { onDone() }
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
        _notice.value = PeopleNotice(if (targetName != null) "Merged with $targetName" else "Merged", u)
    }

    fun notThisPerson(id: Long, photoIds: Collection<Long>, name: String?) = io {
        val u = rt.engine.notThisPerson(id, photoIds)
        val n = photoIds.size
        val what = if (n == 1) "1 photo" else "$n photos"
        _notice.value = PeopleNotice(if (name != null) "Removed $what from $name" else "Removed $what", u)
    }

    fun moveToPerson(id: Long, photoIds: Collection<Long>, to: Long?, toName: String?) = io {
        val u = rt.engine.moveToPerson(id, photoIds, to)
        _notice.value = PeopleNotice(if (toName != null) "Moved to $toName" else "Moved to a new person", u)
    }

    fun answer(id: Long, faceId: Long, yes: Boolean) = io {
        val u = if (yes) rt.engine.accept(id, faceId) else rt.engine.reject(id, faceId)
        _notice.value = PeopleNotice(if (yes) "Added" else "Removed", u)
    }

    fun setHidden(id: Long, hidden: Boolean) = io {
        val u = rt.engine.setHidden(id, hidden)
        _notice.value = PeopleNotice(if (hidden) "Person hidden" else "Person shown", u)
    }

    fun setCover(id: Long, faceId: Long) = io { rt.engine.setCover(id, faceId) }

    fun removePerson(id: Long) = io {
        val u = rt.engine.removePerson(id)
        _notice.value = PeopleNotice("Person removed", u)
    }

    fun undo(n: PeopleNotice) = io {
        n.undo?.let(rt.engine::undo)
        if (_notice.value?.id == n.id) _notice.value = null
    }

    fun clearNotice(n: PeopleNotice) {
        if (_notice.value?.id == n.id) _notice.value = null
    }

    fun notify(message: String) {
        _notice.value = PeopleNotice(message)
    }

    private fun io(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) { block() }
    }
}
