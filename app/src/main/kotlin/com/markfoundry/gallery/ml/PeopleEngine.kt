package com.markfoundry.gallery.ml

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One photo's scan result: its accepted faces, or null when the photo could not be read. */
class PhotoOutcome(val item: ScanItem, val faces: List<FaceResult>?)

/** A person page: the summary, distinct photos (scan order), and which face of theirs is in each photo. */
data class PersonDetail(val summary: PersonSummary, val photoIds: List<Long>, val faceIdByPhoto: Map<Long, Long>, val suggestionCount: Int)

/** A face the UI can crop: which photo and where (0..1 of the photo). */
data class FaceRef(val faceId: Long, val photoId: Long, val box: Box)

/** Undo for one user action; useless after "Delete all face data". */
class UndoToken internal constructor(internal val undo: Undo, internal val epoch: Long)

/**
 * The one door to People's data, for the scan worker and the screens alike (same process). Opens the
 * face store lazily and only while People is enabled, so nothing is created before consent. Serialises
 * every read and write; the slow work (decoding, models) happens outside, in [Scanner].
 *
 * Scan writes carry the [epoch] they started in: after [wipe] the epoch moves on and late batches are
 * refused, so a worker still finishing a photo cannot recreate the database.
 *
 * [clock] times the grace ([ForgetGuard]); [log] gets one line when a pass starts or stops holding
 * back photos it would have forgotten (counts only, never a name or an id). [onLoaded] is told each time the
 * store was loaded into memory, so the owner can [release] it again when it is not used.
 */
class PeopleEngine(
    private val enabled: () -> Boolean,
    private val openStore: () -> FaceStore,
    val config: ClusterConfig = ClusterConfig(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
    private val onLoaded: () -> Unit = {},
) {
    private val lock = Any()
    private var store: FaceStore? = null
    private var clusterer: Clusterer? = null
    private var markers = HashMap<Long, PhotoMarker>()
    private var missing: Map<Long, Long> = emptyMap()
    private var volumes: Set<String> = emptySet()
    private var lastHold: Pair<HoldReason, Int>? = null
    private var lastUsedMs = 0L

    @Volatile
    var epoch: Long = 0
        private set

    private val _version = MutableStateFlow(0L)
    /** Bumps after every change; screens re-read when it moves. */
    val version: StateFlow<Long> = _version.asStateFlow()

    private val _progress = MutableStateFlow(ScanProgress.IDLE)
    val progress: StateFlow<ScanProgress> = _progress.asStateFlow()

    fun publish(p: ScanProgress) {
        _progress.value = p
    }

    /** True when the store is open in this process (for tests and the storage line). */
    val isOpen: Boolean get() = synchronized(lock) { store != null }

    // ---- Scan side ----

    fun markers(): Map<Long, PhotoMarker> = read(emptyMap()) { HashMap(markers) }

    /** Starts over (vectors, people, names) when the embedding model is not the one the data came from. */
    fun ensureModel(epoch: Long, fingerprint: String): Boolean = mutate(epoch) { c, s ->
        val stored = s.modelFingerprint
        var changed = false
        if (stored != null && stored != fingerprint) {
            c.reset()
            c.drainChanges()
            s.clear()
            s.missingSince = emptyMap()
            s.knownVolumes = emptySet()
            markers.clear()
            missing = emptyMap()
            volumes = emptySet()
            changed = true
        }
        if (stored != fingerprint) s.modelFingerprint = fingerprint
        changed
    }

    /**
     * Forgets the faces of photos that left [view] (see [ScanPlanner.plan] and [ForgetGuard]) and returns what is
     * left to scan. Null when [view] is null (library not loaded yet, unreadable, or no access: nothing is forgotten
     * then) or when [epoch] is stale. The screens call it on every library change, so a trashed or hidden photo
     * leaves People at once, not at the next charging pass. Photos the guard holds stay until a call with
     * [forgetHeld] (the user's "Forget them").
     */
    fun reconcile(epoch: Long, view: LibraryView?, forgetHeld: Boolean = false): ScanPlan? {
        if (view == null) return null
        synchronized(lock) {
            if (epoch != this.epoch) return null
            // People off or models not ready: nothing is stored, so there is nothing to forget either.
            val c = state() ?: return ScanPlanner.plan(view, emptyMap())
            val s = store!!
            val plan = ScanPlanner.plan(view, markers, missing, clock(), forgetHeld, volumes)
            noteHold(plan, forgetHeld)
            if (plan.missingSince != missing) {
                s.missingSince = plan.missingSince
                missing = plan.missingSince
            }
            if (plan.volumes != volumes) {
                s.knownVolumes = plan.volumes
                volumes = plan.volumes
            }
            if (plan.toForget.isNotEmpty()) {
                c.forgetPhotos(plan.toForget)
                s.commit(c.drainChanges(), forgottenPhotos = plan.toForget)
                plan.toForget.forEach(markers::remove)
                changed()
            }
            return plan
        }
    }

    private fun noteHold(plan: ScanPlan, forgetHeld: Boolean) {
        val now = plan.hold?.let { it to plan.held.size }
        if (now == lastHold) return
        when {
            now != null -> log("reconcile: kept the faces of ${now.second} of ${markers.size} stored photos that are missing (${now.first})")
            forgetHeld -> log("reconcile: forgot missing photos on request (${plan.toForget.size} photos)")
            else -> log("reconcile: no missing photos held any more")
        }
        lastHold = now
    }

    fun forget(epoch: Long, photoIds: Collection<Long>): Boolean = mutate(epoch) { c, s ->
        if (photoIds.isEmpty()) return@mutate false
        c.forgetPhotos(photoIds)
        s.commit(c.drainChanges(), forgottenPhotos = photoIds)
        photoIds.forEach(markers::remove)
        true
    }

    /**
     * heicconv: JPGs replaced by their HEIC (Cleanup "Save space: JPG to HEIC", and its Undo all). Each photo's faces,
     * names and cannot-links move to the new id and its scan marker takes the new file's version, so the planner does
     * not scan it again (a rescan would drop faces assigned by hand). Photos People never looked at are left alone.
     * False when nothing moved, People is off or [epoch] is stale.
     */
    fun movePhotos(epoch: Long, moves: List<PhotoMove>): Boolean = synchronized(lock) {
        if (epoch != this.epoch) return false
        val c = state() ?: return false
        val known = moves.filter { it.from != it.to && markers.containsKey(it.from) }
        if (known.isEmpty()) return false
        val map = known.associate { it.from to it.to }
        c.movePhotos(map)
        val newMarkers = known.map { m -> markers.getValue(m.from).copy(photoId = m.to, version = m.toVersion) }
        store!!.movePhotos(c.drainChanges(), map, newMarkers)
        known.forEach { markers.remove(it.from) }
        newMarkers.forEach { markers[it.photoId] = it }
        changed()
        true
    }

    /** Places the faces of a batch and stores them with the batch's markers in one transaction (the checkpoint). */
    fun applyBatch(epoch: Long, results: List<PhotoOutcome>): Boolean = mutate(epoch) { c, s ->
        val newMarkers = results.map { r ->
            val faces = r.faces
            if (faces == null) {
                c.forgetPhotos(listOf(r.item.photoId))
                PhotoMarker(r.item.photoId, r.item.version, 0, failed = true)
            } else {
                c.addPhoto(r.item.photoId, faces)
                PhotoMarker(r.item.photoId, r.item.version, faces.size)
            }
        }
        s.commit(c.drainChanges(), markers = newMarkers)
        newMarkers.forEach { markers[it.photoId] = it }
        results.isNotEmpty()
    }

    fun mergePass(epoch: Long): Boolean = mutate(epoch) { c, s ->
        val n = c.mergePass()
        s.commit(c.drainChanges())
        n > 0
    }

    // ---- Reading ----

    fun people(): List<PersonSummary> = read(emptyList()) { it.visiblePeople() }

    fun hiddenPeople(): List<PersonSummary> = read(emptyList()) { it.hiddenPeople() }

    /** Named people, for "Add name" autocomplete and the merge picker. */
    fun namedPeople(): List<PersonSummary> = read(emptyList()) { c -> c.summaries().filter { it.name != null } }

    fun findByName(name: String, excluding: Long? = null): PersonSummary? = read(null) { c ->
        c.findByName(name, excluding)?.let { c.summary(it.id) }
    }

    fun person(id: Long): PersonDetail? = read(null) { c ->
        val s = c.summary(id) ?: return@read null
        val faces = c.facesOf(id)
        val byPhoto = LinkedHashMap<Long, Long>()
        for (f in faces) byPhoto.putIfAbsent(f.photoId, f.id)
        PersonDetail(s, byPhoto.keys.toList(), byPhoto, c.suggestions(id).size)
    }

    fun suggestions(personId: Long): List<Suggestion> = read(emptyList()) { it.suggestions(personId) }

    fun face(faceId: Long): FaceRef? = read(null) { c -> c.face(faceId)?.let { FaceRef(it.id, it.photoId, it.box) } }

    /** The photos of a person (for Search: "photos of Asha"). */
    fun photosOfPerson(id: Long): Set<Long> = read(emptySet()) { it.photosOf(id) }

    /** Visible people in one photo, for the info sheet. Hidden people and small unnamed groups are left out. */
    fun peopleInPhoto(photoId: Long): List<PersonSummary> = read(emptyList()) { c ->
        c.facesInPhoto(photoId).mapNotNull { it.personId }.distinct().filter(c::isVisible).mapNotNull(c::summary)
    }

    // ---- User actions ----

    fun rename(id: Long, name: String?) = action { it.rename(id, name) }

    fun merge(target: Long, sources: Collection<Long>) = action { it.merge(target, sources) }

    /** "Not {name}" for photos selected on the person page. */
    fun notThisPerson(id: Long, photoIds: Collection<Long>) = action { it.notThisPerson(id, it.facesInPhotos(id, photoIds)) }

    /** "Move to another person..."; [to] null = "New person". */
    fun moveToPerson(id: Long, photoIds: Collection<Long>, to: Long?) = action { it.moveFaces(it.facesInPhotos(id, photoIds), to) }

    fun accept(id: Long, faceId: Long) = action { it.acceptSuggestion(id, faceId) }

    fun reject(id: Long, faceId: Long) = action { it.rejectSuggestion(id, faceId) }

    fun setHidden(id: Long, hidden: Boolean) = action { it.setHidden(id, hidden) }

    fun setCover(id: Long, faceId: Long) = action { it.setCover(id, faceId) }

    fun removePerson(id: Long) = action { it.removePerson(id) }

    fun undo(token: UndoToken): Boolean = synchronized(lock) {
        if (token.epoch != epoch) return false
        val c = state() ?: return false
        c.undo(token.undo)
        store?.commit(c.drainChanges())
        changed()
        true
    }

    // ---- Delete all ----

    /**
     * Refuses every later scan write (new epoch), closes the store, then runs [deleteFiles] (database,
     * wrapped key, Keystore key). The caller turns consent off first, so nothing reopens it.
     */
    fun wipe(deleteFiles: () -> Unit) = synchronized(lock) {
        epoch++
        try {
            store?.close()
        } catch (_: Exception) {
            // Closing a broken database must not stop the delete.
        }
        store = null
        clusterer = null
        markers = HashMap()
        missing = emptyMap()
        volumes = emptySet()
        lastHold = null
        deleteFiles()
        _progress.value = ScanProgress(ScanPhase.NOT_ENABLED)
        changed()
    }

    // ---- Memory ----

    /**
     * Lets go of what [state] loaded: the grouping (every face's vector and six maps, 15 to 25 MB of heap at 15,000 photos, held
     * for the life of the process before) and the open store. Everything in it is in the store after each write, so the next
     * read or write loads it again, the same. Only when nothing used it for [idleMs] (0: now, memory is short). True when
     * nothing is held afterwards.
     */
    fun release(idleMs: Long = 0): Boolean = synchronized(lock) {
        if (clusterer == null) return true
        if (clock() - lastUsedMs < idleMs) return false
        try {
            store?.close()
        } catch (_: Exception) {
            // A store that will not close is dropped all the same: the next use opens a new one.
        }
        store = null
        clusterer = null
        markers = HashMap()
        missing = emptyMap()
        volumes = emptySet()
        true
    }

    // ---- Internals ----

    private fun state(): Clusterer? {
        if (!enabled()) return null
        lastUsedMs = clock()
        clusterer?.let { return it }
        val s = openStore()
        val c = Clusterer(config)
        val loaded = try {
            s.load(c)
        } catch (e: Exception) {
            s.close()
            throw e
        }
        store = s
        clusterer = c
        markers = HashMap(loaded.markers)
        missing = s.missingSince
        volumes = s.knownVolumes
        onLoaded()
        return c
    }

    private fun changed() {
        _version.value = _version.value + 1
    }

    private inline fun <T> read(fallback: T, block: (Clusterer) -> T): T = synchronized(lock) {
        val c = state() ?: return fallback
        block(c)
    }

    /** False when [epoch] is stale (a wipe happened) or People is off; nothing is written then. */
    private inline fun mutate(epoch: Long, block: (Clusterer, FaceStore) -> Boolean): Boolean = synchronized(lock) {
        if (epoch != this.epoch) return false
        val c = state() ?: return false
        if (block(c, store!!)) changed()
        true
    }

    private inline fun action(op: (Clusterer) -> Undo): UndoToken? = synchronized(lock) {
        val c = state() ?: return null
        val u = op(c)
        store?.commit(c.drainChanges())
        changed()
        UndoToken(u, epoch)
    }
}
