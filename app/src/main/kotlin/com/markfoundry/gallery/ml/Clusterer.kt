package com.markfoundry.gallery.ml

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.max

/**
 * Thresholds are cosine similarities of unit SFace vectors. They are strict on purpose: a split person is
 * one tap to fix (merge), a wrong merge puts a stranger on someone's page. All of them are calibration
 * constants; the plan is to tune them on about 500 labelled personal faces (docs/models.md).
 */
data class ClusterConfig(
    /** A face joins a person when its match score is at least this. */
    val matchThreshold: Float = 0.50f,
    /** ...and its similarity to the person's centroid is at least this (stops chaining through one odd exemplar). */
    val centroidFloor: Float = 0.35f,
    /**
     * The best of several exemplars is an optimistic number, so it counts this much less than the centroid:
     * score = max(centroid, bestExemplar - exemplarMargin).
     */
    val exemplarMargin: Float = 0.12f,
    /** Automatic joins below this are kept, flagged for review and never used as exemplars. */
    val confidentThreshold: Float = 0.58f,
    /** Faces outside a person scoring at least this (but under [matchThreshold]) are offered as suggestions. */
    val suggestThreshold: Float = 0.40f,
    /** Two groups merge when the average similarity between their exemplars is at least this. */
    val mergeThreshold: Float = 0.45f,
    /** Group pairs whose centroids are less similar than this are not compared in the merge pass. */
    val mergePrefilter: Float = 0.30f,
    val maxExemplars: Int = 8,
    /** Photos a group needs before it is shown. Named and user-made groups are exempt. */
    val minPhotosToShow: Int = 3,
)

/** A face as the clusterer sees it. [box] is 0..1 of the photo; [embedding] is unit length and never changes. */
data class FaceRecord(
    val id: Long,
    val photoId: Long,
    val box: Box,
    val score: Float,
    val yaw: Float,
    val embedding: FloatArray,
    val personId: Long? = null,
    /** Placed or confirmed by the user. */
    val userAssigned: Boolean = false,
    /** Match score when it joined automatically; 1 for user-placed and founding faces. */
    val confidence: Float = 1f,
)

/** What is known about a person. Counts and centroids are derived from the faces, never stored. */
data class PersonRecord(
    val id: Long,
    val name: String? = null,
    val hidden: Boolean = false,
    /** Made by the user ("New person"): shown even under the minimum. */
    val userCreated: Boolean = false,
    val coverFaceId: Long? = null,
    val exemplars: List<Long> = emptyList(),
) {
    val userMade: Boolean get() = userCreated || name != null
}

/** "This face is not that person". Keyed by photo and box (not face id), so it survives a rescan of the photo. */
data class CannotLink(val photoId: Long, val box: Box, val personId: Long)

/** Two people the user said are different (a split); the merge pass never joins them. */
data class PersonPair(val a: Long, val b: Long) {
    init {
        require(a <= b) { "PersonPair: use PersonPair.of" }
    }

    companion object {
        fun of(x: Long, y: Long) = if (x <= y) PersonPair(x, y) else PersonPair(y, x)
    }
}

data class PersonSummary(
    val id: Long,
    val name: String?,
    val photoCount: Int,
    val hidden: Boolean,
    val userMade: Boolean,
    val coverFaceId: Long?,
    val reviewCount: Int,
)

/** "Is this {name}?": a doubtful member ([member]) or a near face from a small group outside the person. */
data class Suggestion(val faceId: Long, val photoId: Long, val similarity: Float, val member: Boolean)

/** Rows to write after an operation. [links] / [notSame] are whole-table replacements when non-null. */
class ClusterChanges(
    val newFaces: List<FaceRecord>,
    val updatedFaces: List<FaceRecord>,
    val deletedFaces: Set<Long>,
    val persons: List<PersonRecord>,
    val deletedPersons: Set<Long>,
    val links: List<CannotLink>?,
    val notSame: Set<PersonPair>?,
) {
    val isEmpty: Boolean
        get() = newFaces.isEmpty() && updatedFaces.isEmpty() && deletedFaces.isEmpty() && persons.isEmpty() &&
            deletedPersons.isEmpty() && links == null && notSame == null
}

/** The state before one user action. Pass it to [Clusterer.undo]; only the grouping is restored. */
class Undo internal constructor(
    internal val persons: Map<Long, PersonRecord?>,
    internal val faces: Map<Long, FaceRecord?>,
    internal val deletedByOp: Set<Long>,
    internal val links: List<CannotLink>,
    internal val notSame: Set<PersonPair>,
)

/**
 * Groups faces into people, in memory. Incremental nearest-centroid with exemplars for new faces, a
 * periodic average-linkage merge pass, cannot-links from the user's corrections, and "two faces in one
 * photo are two people". Pure Kotlin; persistence reads [drainChanges] after each operation.
 * Not thread-safe: the engine serialises access.
 */
class Clusterer(val config: ClusterConfig = ClusterConfig()) {
    private val faces = HashMap<Long, FaceRecord>()
    private val persons = HashMap<Long, PersonRecord>()
    private val members = HashMap<Long, LinkedHashSet<Long>>()
    private val sums = HashMap<Long, FloatArray>()
    private val byPhoto = HashMap<Long, MutableList<Long>>()
    private val links = HashMap<Long, MutableList<CannotLink>>()
    private val notSame = HashSet<PersonPair>()
    private var nextFaceId = 1L
    private var nextPersonId = 1L

    private val newFaces = LinkedHashSet<Long>()
    private val dirtyFaces = LinkedHashSet<Long>()
    private val deletedFaces = LinkedHashSet<Long>()
    private val dirtyPersons = LinkedHashSet<Long>()
    private val deletedPersons = LinkedHashSet<Long>()
    private var linksDirty = false
    private var notSameDirty = false

    private class Journal(val links: List<CannotLink>, val notSame: Set<PersonPair>) {
        val persons = HashMap<Long, PersonRecord?>()
        val faces = HashMap<Long, FaceRecord?>()
        val deletedByOp = HashSet<Long>()
    }

    private var journal: Journal? = null

    /** People whose faces, exemplars or constraints changed since the last merge pass. */
    private val changedSinceMerge = HashSet<Long>()

    /** Group pairs the last merge pass compared (for tests: passes are incremental). */
    internal var lastMergeComparisons = 0
        private set

    // ---- Loading and reading ----

    /** Replaces everything with stored rows. Faces pointing at unknown people are placed again. */
    fun load(faceRows: Collection<FaceRecord>, personRows: Collection<PersonRecord>, linkRows: Collection<CannotLink>, pairs: Collection<PersonPair>) {
        clearAll()
        for (p in personRows) persons[p.id] = p
        for (f in faceRows) {
            val rec = if (f.personId != null && f.personId !in persons) f.copy(personId = null) else f
            faces[rec.id] = rec
            index(rec)
        }
        for (l in linkRows) links.getOrPut(l.photoId) { ArrayList() } += l
        notSame += pairs
        nextFaceId = (faces.keys.maxOrNull() ?: 0L) + 1
        nextPersonId = (persons.keys.maxOrNull() ?: 0L) + 1
        for (pid in persons.keys.toList()) {
            val m = members[pid]
            if (m.isNullOrEmpty()) {
                persons.remove(pid)
                deletedPersons += pid
            } else {
                val p = persons.getValue(pid)
                val valid = p.exemplars.filter { it in m }
                if (valid.isEmpty()) rebuildExemplars(pid) else if (valid.size != p.exemplars.size) persons[pid] = p.copy(exemplars = valid)
            }
        }
        for (f in faces.values.filter { it.personId == null }.sortedBy { it.id }) assignAuto(f.id)
    }

    fun face(id: Long): FaceRecord? = faces[id]

    fun person(id: Long): PersonRecord? = persons[id]

    val faceCount: Int get() = faces.size

    val personCount: Int get() = persons.size

    fun allFaces(): Collection<FaceRecord> = faces.values

    fun allPersons(): Collection<PersonRecord> = persons.values

    fun cannotLinks(): List<CannotLink> = links.values.flatten()

    fun notSamePairs(): Set<PersonPair> = notSame.toSet()

    fun facesOf(personId: Long): List<FaceRecord> = members[personId].orEmpty().mapNotNull { faces[it] }

    fun facesInPhoto(photoId: Long): List<FaceRecord> = byPhoto[photoId].orEmpty().mapNotNull { faces[it] }

    /** Distinct photos of a person: what the grid counts and the person page shows. */
    fun photosOf(personId: Long): Set<Long> = members[personId].orEmpty().mapNotNullTo(LinkedHashSet()) { faces[it]?.photoId }

    fun isVisible(personId: Long): Boolean {
        val p = persons[personId] ?: return false
        return !p.hidden && (p.userMade || photosOf(personId).size >= config.minPhotosToShow)
    }

    fun summary(personId: Long): PersonSummary? {
        val p = persons[personId] ?: return null
        val faceList = facesOf(personId)
        return PersonSummary(
            id = p.id, name = p.name, photoCount = faceList.mapTo(HashSet()) { it.photoId }.size, hidden = p.hidden,
            userMade = p.userMade, coverFaceId = coverOf(p, faceList),
            reviewCount = faceList.count { !it.userAssigned && it.confidence < config.confidentThreshold },
        )
    }

    /** Everyone, most photographed first; named before unnamed on ties. */
    fun summaries(): List<PersonSummary> = persons.keys.mapNotNull(::summary)
        .sortedWith(compareByDescending<PersonSummary> { it.photoCount }.thenBy { if (it.name != null) 0 else 1 }.thenBy { it.id })

    /** What the People grid shows: not hidden, and big enough or made by the user. */
    fun visiblePeople(): List<PersonSummary> = summaries().filter { isVisible(it.id) }

    fun hiddenPeople(): List<PersonSummary> = summaries().filter { it.hidden }

    /** A person with this name (case and spaces ignored), other than [excluding]. */
    fun findByName(name: String, excluding: Long? = null): PersonRecord? {
        val key = normalizeName(name) ?: return null
        return persons.values.firstOrNull { it.id != excluding && it.name?.let(::normalizeName) == key }
    }

    /** The match score of a vector against a person, and its centroid part. */
    fun score(embedding: FloatArray, personId: Long): Pair<Float, Float> {
        val sum = sums[personId] ?: return 0f to 0f
        val n = Vec.norm(sum)
        val c = if (n == 0f) 0f else Vec.dot(embedding, sum) / n
        var best = -1f
        for (id in persons[personId]?.exemplars.orEmpty()) faces[id]?.let { best = max(best, Vec.dot(embedding, it.embedding)) }
        return max(c, best - config.exemplarMargin) to c
    }

    fun suggestions(personId: Long, limit: Int = 50): List<Suggestion> {
        if (personId !in persons) return emptyList()
        val own = facesOf(personId)
            .filter { !it.userAssigned && it.confidence < config.confidentThreshold }
            .sortedBy { it.confidence }
            .map { Suggestion(it.id, it.photoId, it.confidence, member = true) }
        val near = ArrayList<Suggestion>()
        for (f in faces.values) {
            if (f.personId == personId || f.userAssigned || blocked(f, personId)) continue
            val owner = f.personId?.let { persons[it] }
            if (owner != null && (owner.userMade || photosOf(owner.id).size >= config.minPhotosToShow)) continue
            val (s, c) = score(f.embedding, personId)
            if (s >= config.suggestThreshold && s < config.matchThreshold && c >= config.centroidFloor) {
                near += Suggestion(f.id, f.photoId, s, member = false)
            }
        }
        near.sortWith(compareByDescending<Suggestion> { it.similarity }.thenBy { it.faceId })
        return (own + near).take(limit)
    }

    // ---- Scanning ----

    /** Replaces the faces of one photo with [results] and places each new face. Returns the new face ids. */
    fun addPhoto(photoId: Long, results: List<FaceResult>): List<Long> {
        forgetPhotos(listOf(photoId))
        val ids = ArrayList<Long>()
        for (r in results.sortedByDescending { it.score * it.box.area }) {
            val id = nextFaceId++
            writeFace(id, FaceRecord(id, photoId, r.box, r.score, r.yaw, r.embedding))
            ids += id
            assignAuto(id)
        }
        return ids
    }

    /**
     * heicconv: photo `from` is now the file `to` (a JPG converted to HEIC, or its Undo). Faces keep their ids, people
     * and names; only the photo they are in changes, and cannot-links follow. Returns the moves that had faces or
     * links. The face rows' photo ids are written by [FaceStore.movePhotos], not through [drainChanges].
     */
    fun movePhotos(moves: Map<Long, Long>): Map<Long, Long> {
        val done = LinkedHashMap<Long, Long>()
        for ((from, to) in moves) {
            if (from == to) continue
            val ids = byPhoto.remove(from)
            if (ids != null) {
                for (id in ids) faces[id]?.let { faces[id] = it.copy(photoId = to) }
                byPhoto.getOrPut(to) { ArrayList() } += ids
                done[from] = to
            }
            val moved = links.remove(from)
            if (moved != null) {
                links.getOrPut(to) { ArrayList() } += moved.map { it.copy(photoId = to) }
                linksDirty = true
                done[from] = to
            }
        }
        return done
    }

    /** Drops every face of these photos (deleted, trashed, hidden or vaulted). Cannot-links are kept. */
    fun forgetPhotos(photoIds: Collection<Long>) {
        val touched = HashSet<Long>()
        for (photo in photoIds) {
            for (id in byPhoto[photo]?.toList().orEmpty()) {
                faces[id]?.personId?.let(touched::add)
                writeFace(id, null)
            }
        }
        settle(touched)
    }

    /**
     * Average-linkage merge of groups that are clearly one person. Never merges two user-made people,
     * hidden people, a split pair, two groups that share a photo, or across a cannot-link. Returns merges.
     */
    fun mergePass(): Int {
        val ids = persons.keys.filter { !persons.getValue(it).hidden && !members[it].isNullOrEmpty() }.sorted()
        // Only pairs with a group that changed since the last pass: the others were already compared.
        val changed = ids.filterTo(HashSet()) { it in changedSinceMerge }
        val version = HashMap<Long, Int>()
        val queue = PriorityQueue<MergeCandidate>()
        val units = HashMap<Long, FloatArray>(ids.size * 2)
        for (id in ids) units[id] = Vec.normalized(sums.getValue(id))
        var comparisons = 0
        for (a in changed.sorted()) {
            val ua = units.getValue(a)
            for (b in ids) {
                if (b == a || (b in changed && b < a)) continue
                comparisons++
                if (Vec.dot(ua, units.getValue(b)) < config.mergePrefilter) continue
                candidate(minOf(a, b), maxOf(a, b), version)?.let(queue::add)
            }
        }
        lastMergeComparisons = comparisons
        var merges = 0
        while (queue.isNotEmpty()) {
            val c = queue.poll()
            if (c.a !in persons || c.b !in persons) continue
            if (version.getOrDefault(c.a, 0) != c.va || version.getOrDefault(c.b, 0) != c.vb) {
                candidate(c.a, c.b, version)?.let(queue::add)
                continue
            }
            val (keep, gone) = survivor(c.a, c.b)
            mergeInto(keep, gone, userChoice = false)
            merges++
            version[keep] = version.getOrDefault(keep, 0) + 1
            val ku = Vec.normalized(sums.getValue(keep))
            for (other in persons.keys) {
                if (other == keep || persons.getValue(other).hidden) continue
                val s = sums[other] ?: continue
                val n = Vec.norm(s)
                if (n == 0f || Vec.dot(ku, s) / n < config.mergePrefilter) continue
                val (x, y) = if (keep < other) keep to other else other to keep
                candidate(x, y, version)?.let(queue::add)
            }
        }
        changedSinceMerge.clear()
        return merges
    }

    /** Forgets everything (another embedding model, or delete-all). */
    fun reset() {
        for (id in faces.keys.toList()) writeFace(id, null)
        for (id in persons.keys.toList()) writePerson(id, null)
        setLinks(emptyList())
        setNotSame(emptySet())
    }

    // ---- User actions: each returns an Undo ----

    fun rename(personId: Long, name: String?): Undo = userOp {
        persons[personId]?.let { writePerson(personId, it.copy(name = name?.let(::cleanName))) }
    }

    fun setHidden(personId: Long, hidden: Boolean): Undo = userOp {
        persons[personId]?.let { writePerson(personId, it.copy(hidden = hidden)) }
    }

    fun setCover(personId: Long, faceId: Long): Undo = userOp {
        val p = persons[personId]
        if (p != null && faces[faceId]?.personId == personId) writePerson(personId, p.copy(coverFaceId = faceId))
    }

    /** The user says these are one person: everything moves to [target], and their corrections between them go. */
    fun merge(target: Long, sources: Collection<Long>): Undo = userOp {
        if (target !in persons) return@userOp
        for (s in sources.distinct()) if (s != target && s in persons) mergeInto(target, s, userChoice = true)
    }

    /** "Not {name}": the faces leave the person for good (a cannot-link) and are placed again elsewhere. */
    fun notThisPerson(personId: Long, faceIds: Collection<Long>): Undo = userOp {
        val moved = faceIds.mapNotNull { faces[it] }.filter { it.personId == personId }
        if (moved.isEmpty()) return@userOp
        addLinks(moved.map { CannotLink(it.photoId, it.box, personId) })
        for (f in moved) writeFace(f.id, f.copy(personId = null, userAssigned = false, confidence = 0f))
        settle(setOf(personId))
        for (f in moved) assignAuto(f.id)
    }

    /** The faces of [personId] in these photos. */
    fun facesInPhotos(personId: Long, photoIds: Collection<Long>): List<Long> {
        val set = photoIds.toHashSet()
        return facesOf(personId).filter { it.photoId in set }.map { it.id }
    }

    /**
     * "Move to another person": the faces go to [toPerson], or to a new user-made person when null (exempt
     * from the minimum). Their old people get a cannot-link, and a new person is never auto-merged back.
     */
    fun moveFaces(faceIds: Collection<Long>, toPerson: Long?): Undo = userOp {
        val moving = faceIds.mapNotNull { faces[it] }
        if (moving.isEmpty() || (toPerson != null && toPerson !in persons)) return@userOp
        val target = toPerson ?: newPerson(userCreated = true)
        val olds = HashSet<Long>()
        val newLinks = ArrayList<CannotLink>()
        for (f in moving) {
            val old = f.personId
            if (old == target) continue
            if (old != null) {
                olds += old
                newLinks += CannotLink(f.photoId, f.box, old)
            }
            writeFace(f.id, f.copy(personId = target, userAssigned = true, confidence = 1f))
        }
        addLinks(newLinks)
        if (toPerson == null) setNotSame(notSame + olds.map { PersonPair.of(it, target) })
        rebuildExemplars(target)
        settle(olds)
    }

    /** "Yes" in review: a doubtful member is confirmed, or a near face joins. */
    fun acceptSuggestion(personId: Long, faceId: Long): Undo {
        val f = faces[faceId] ?: return userOp {}
        if (f.personId != personId) return moveFaces(listOf(faceId), personId)
        return userOp {
            writeFace(faceId, f.copy(userAssigned = true, confidence = 1f))
            rebuildExemplars(personId)
        }
    }

    /** "No" in review: a member leaves; a near face just stops being suggested. */
    fun rejectSuggestion(personId: Long, faceId: Long): Undo {
        val f = faces[faceId] ?: return userOp {}
        if (f.personId == personId) return notThisPerson(personId, listOf(faceId))
        return userOp { addLinks(listOf(CannotLink(f.photoId, f.box, personId))) }
    }

    /** "Remove person": the group and its face data go; the photos and every other face stay. */
    fun removePerson(personId: Long): Undo = userOp {
        if (personId !in persons) return@userOp
        for (id in members[personId]?.toList().orEmpty()) writeFace(id, null)
        writePerson(personId, null)
        dropReferences(personId)
    }

    /** Puts the grouping back as it was before [u]. Faces added since then stay where they are. */
    fun undo(u: Undo) {
        val touched = HashSet<Long>()
        for ((pid, before) in u.persons) if (before != null) {
            writePerson(pid, before)
            touched += pid
        }
        for ((id, before) in u.faces) {
            val now = faces[id]
            now?.personId?.let(touched::add)
            when {
                before == null -> if (now != null) writeFace(id, null)
                now != null || id in u.deletedByOp -> {
                    writeFace(id, before)
                    before.personId?.let(touched::add)
                }
            }
        }
        for ((pid, before) in u.persons) if (before == null && pid in persons) {
            for (id in members[pid]?.toList().orEmpty()) faces[id]?.let { writeFace(id, it.copy(personId = null)) }
            writePerson(pid, null)
        }
        setLinks(u.links)
        setNotSame(u.notSame)
        for (pid in touched) if (pid in persons) {
            val p = persons.getValue(pid)
            val m = members[pid].orEmpty()
            val valid = p.exemplars.filter { it in m }
            if (valid.isEmpty()) rebuildExemplars(pid) else if (valid.size != p.exemplars.size) writePerson(pid, p.copy(exemplars = valid))
        }
        settle(touched)
        for (f in faces.values.filter { it.personId == null }.sortedBy { it.id }) assignAuto(f.id)
    }

    // ---- Persistence ----

    /** Rows changed since the last call. */
    fun drainChanges(): ClusterChanges {
        val c = ClusterChanges(
            newFaces = newFaces.mapNotNull { faces[it] },
            updatedFaces = dirtyFaces.filter { it !in newFaces }.mapNotNull { faces[it] },
            deletedFaces = deletedFaces.toSet(),
            persons = dirtyPersons.mapNotNull { persons[it] },
            deletedPersons = deletedPersons.toSet(),
            links = if (linksDirty) cannotLinks() else null,
            notSame = if (notSameDirty) notSame.toSet() else null,
        )
        newFaces.clear(); dirtyFaces.clear(); deletedFaces.clear(); dirtyPersons.clear(); deletedPersons.clear()
        linksDirty = false
        notSameDirty = false
        return c
    }

    // ---- Internals ----

    private class MergeCandidate(val link: Float, val a: Long, val b: Long, val va: Int, val vb: Int) : Comparable<MergeCandidate> {
        override fun compareTo(other: MergeCandidate): Int {
            val byLink = other.link.compareTo(link)
            if (byLink != 0) return byLink
            val byA = a.compareTo(other.a)
            return if (byA != 0) byA else b.compareTo(other.b)
        }
    }

    private fun candidate(a: Long, b: Long, version: Map<Long, Int>): MergeCandidate? {
        if (!canAutoMerge(a, b)) return null
        val link = averageLinkage(a, b)
        return if (link >= config.mergeThreshold) MergeCandidate(link, a, b, version.getOrDefault(a, 0), version.getOrDefault(b, 0)) else null
    }

    private fun canAutoMerge(a: Long, b: Long): Boolean {
        val pa = persons[a] ?: return false
        val pb = persons[b] ?: return false
        if (pa.hidden || pb.hidden || (pa.userMade && pb.userMade)) return false
        if (PersonPair.of(a, b) in notSame) return false
        val photosA = photosOf(a)
        if (members[b].orEmpty().any { faces[it]?.photoId in photosA }) return false
        return !crossLinked(a, b) && !crossLinked(b, a)
    }

    /** True when a face of [a] has a cannot-link to [b]. */
    private fun crossLinked(a: Long, b: Long): Boolean = members[a].orEmpty().any { id ->
        val f = faces[id]
        f != null && hasLink(f.photoId, f.box, b)
    }

    internal fun averageLinkage(a: Long, b: Long): Float {
        val ea = exemplarVectors(a)
        val eb = exemplarVectors(b)
        if (ea.isEmpty() || eb.isEmpty()) return -1f
        var s = 0f
        for (x in ea) for (y in eb) s += Vec.dot(x, y)
        return s / (ea.size * eb.size)
    }

    private fun exemplarVectors(pid: Long): List<FloatArray> =
        persons[pid]?.exemplars.orEmpty().mapNotNull { faces[it]?.embedding }

    private fun survivor(a: Long, b: Long): Pair<Long, Long> {
        val pa = persons.getValue(a)
        val pb = persons.getValue(b)
        val ka = Triple(if (pa.name != null) 1 else 0, if (pa.userCreated) 1 else 0, members[a].orEmpty().size)
        val kb = Triple(if (pb.name != null) 1 else 0, if (pb.userCreated) 1 else 0, members[b].orEmpty().size)
        val aWins = compareValuesBy(ka, kb, { it.first }, { it.second }, { it.third }).let { if (it == 0) a < b else it > 0 }
        return if (aWins) a to b else b to a
    }

    private fun mergeInto(keep: Long, gone: Long, userChoice: Boolean) {
        val k = persons.getValue(keep)
        val g = persons.getValue(gone)
        for (id in members[gone]?.toList().orEmpty()) faces[id]?.let { writeFace(id, it.copy(personId = keep)) }
        writePerson(keep, k.copy(name = k.name ?: g.name, userCreated = k.userCreated || g.userCreated, coverFaceId = k.coverFaceId ?: g.coverFaceId))
        writePerson(gone, null)
        // Corrections against the merged-away person now apply to the survivor...
        val repointed = cannotLinks().map { if (it.personId == gone) it.copy(personId = keep) else it }
        // ...except, when the user merges, the ones that contradict the merge itself.
        val m = members[keep].orEmpty()
        setLinks(if (!userChoice) repointed else repointed.filterNot { l -> l.personId == keep && m.any { id -> faces[id]?.let { linkMatches(l, it) } == true } })
        setNotSame(notSame.mapNotNull { p ->
            val x = if (p.a == gone) keep else p.a
            val y = if (p.b == gone) keep else p.b
            if (x == y) null else PersonPair.of(x, y)
        }.toSet())
        rebuildExemplars(keep)
    }

    private fun assignAuto(faceId: Long) {
        val f = faces[faceId] ?: return
        var bestPid = -1L
        var bestScore = -2f
        var bestCentroid = -2f
        for (pid in persons.keys) {
            val sum = sums[pid] ?: continue
            val n = Vec.norm(sum)
            if (n == 0f) continue
            val c = Vec.dot(f.embedding, sum) / n
            if (c < config.centroidFloor || blocked(f, pid)) continue
            var ex = -1f
            for (id in persons.getValue(pid).exemplars) faces[id]?.let { ex = max(ex, Vec.dot(f.embedding, it.embedding)) }
            val s = max(c, ex - config.exemplarMargin)
            if (s > bestScore || (s == bestScore && (c > bestCentroid || (c == bestCentroid && pid < bestPid)))) {
                bestPid = pid
                bestScore = s
                bestCentroid = c
            }
        }
        if (bestPid >= 0 && bestScore >= config.matchThreshold) {
            writeFace(faceId, f.copy(personId = bestPid, userAssigned = false, confidence = bestScore))
            offerExemplar(bestPid, faceId)
        } else {
            val pid = newPerson(userCreated = false)
            writeFace(faceId, f.copy(personId = pid, userAssigned = false, confidence = 1f))
            writePerson(pid, persons.getValue(pid).copy(exemplars = listOf(faceId)))
        }
    }

    /** Cannot join [pid]: a cannot-link says so, or the person already has a face in this photo. */
    private fun blocked(f: FaceRecord, pid: Long): Boolean =
        hasLink(f.photoId, f.box, pid) || byPhoto[f.photoId].orEmpty().any { it != f.id && faces[it]?.personId == pid }

    private fun hasLink(photoId: Long, box: Box, pid: Long): Boolean =
        links[photoId].orEmpty().any { it.personId == pid && it.box.iou(box) >= LINK_IOU }

    private fun linkMatches(l: CannotLink, f: FaceRecord) = l.photoId == f.photoId && l.box.iou(f.box) >= LINK_IOU

    private fun exemplarEligible(f: FaceRecord) = f.userAssigned || f.confidence >= config.confidentThreshold

    private fun offerExemplar(pid: Long, faceId: Long) {
        val f = faces[faceId] ?: return
        if (!exemplarEligible(f)) return
        val p = persons[pid] ?: return
        if (p.exemplars.size < config.maxExemplars) {
            writePerson(pid, p.copy(exemplars = p.exemplars + faceId))
            return
        }
        // Keep the set diverse: drop whichever is most like another one (possibly the newcomer).
        val all = p.exemplars + faceId
        val vectors = all.map { faces[it]?.embedding }
        var worst = -1
        var worstRedundancy = -2f
        for (i in all.indices) {
            val vi = vectors[i] ?: continue
            var r = -2f
            for (j in all.indices) if (i != j) vectors[j]?.let { r = max(r, Vec.dot(vi, it)) }
            if (r > worstRedundancy) {
                worstRedundancy = r
                worst = i
            }
        }
        if (worst >= 0 && all[worst] != faceId) writePerson(pid, p.copy(exemplars = all - all[worst]))
    }

    /** Diverse exemplars: the member nearest the centroid, then repeatedly the one least like those chosen. */
    private fun rebuildExemplars(pid: Long) {
        val p = persons[pid] ?: return
        val all = facesOf(pid).sortedBy { it.id }
        if (all.isEmpty()) return
        val pool = all.filter(::exemplarEligible).ifEmpty { all }
        val centre = Vec.normalized(sums.getValue(pid))
        val chosen = ArrayList<FaceRecord>()
        chosen += pool.maxWith(compareBy<FaceRecord> { Vec.dot(it.embedding, centre) }.thenByDescending { it.id })
        val closest = FloatArray(pool.size) { Vec.dot(pool[it].embedding, chosen[0].embedding) }
        val used = BooleanArray(pool.size) { pool[it].id == chosen[0].id }
        while (chosen.size < config.maxExemplars) {
            var pick = -1
            for (i in pool.indices) if (!used[i] && (pick < 0 || closest[i] < closest[pick])) pick = i
            if (pick < 0) break
            used[pick] = true
            chosen += pool[pick]
            for (i in pool.indices) if (!used[i]) closest[i] = max(closest[i], Vec.dot(pool[i].embedding, pool[pick].embedding))
        }
        writePerson(pid, p.copy(exemplars = chosen.map { it.id }))
    }

    /** After faces left these people: drop the empty ones, refresh exemplars of the rest. */
    private fun settle(pids: Collection<Long>) {
        for (pid in pids) {
            val p = persons[pid] ?: continue
            if (members[pid].isNullOrEmpty()) {
                writePerson(pid, null)
                dropReferences(pid)
            } else if (p.exemplars.any { faces[it]?.personId != pid } || p.coverFaceId?.let { faces[it]?.personId != pid } == true) {
                writePerson(pid, p.copy(coverFaceId = p.coverFaceId?.takeIf { faces[it]?.personId == pid }))
                rebuildExemplars(pid)
            }
        }
    }

    private fun dropReferences(pid: Long) {
        if (cannotLinks().any { it.personId == pid }) setLinks(cannotLinks().filter { it.personId != pid })
        if (notSame.any { it.a == pid || it.b == pid }) setNotSame(notSame.filterTo(HashSet()) { it.a != pid && it.b != pid })
    }

    private fun coverOf(p: PersonRecord, list: List<FaceRecord>): Long? {
        p.coverFaceId?.let { id -> if (list.any { it.id == id }) return id }
        return list.maxWithOrNull(
            compareBy<FaceRecord> { if (it.userAssigned) 1 else 0 }
                .thenBy { -abs(it.yaw) }
                .thenBy { it.box.area * it.score }
                .thenByDescending { it.id },
        )?.id
    }

    private fun newPerson(userCreated: Boolean): Long {
        val id = nextPersonId++
        writePerson(id, PersonRecord(id, userCreated = userCreated))
        return id
    }

    private fun addLinks(add: List<CannotLink>) {
        if (add.isNotEmpty()) setLinks(cannotLinks() + add)
    }

    // The only places state changes: each records the before-image for undo and marks rows dirty.

    private fun writeFace(id: Long, rec: FaceRecord?) {
        val old = faces[id]
        journal?.let { j ->
            if (id !in j.faces) j.faces[id] = old
            if (rec == null && old != null) j.deletedByOp += id
        }
        if (old != null) unindex(old)
        if (rec == null) {
            faces.remove(id)
            if (!newFaces.remove(id)) deletedFaces += id
            dirtyFaces.remove(id)
        } else {
            faces[id] = rec
            index(rec)
            if (old == null) {
                if (!deletedFaces.remove(id)) newFaces += id else dirtyFaces += id
            } else {
                dirtyFaces += id
            }
        }
    }

    private fun writePerson(id: Long, rec: PersonRecord?) {
        val old = persons[id]
        journal?.let { j -> if (id !in j.persons) j.persons[id] = old }
        if (rec == null) {
            persons.remove(id)
            members.remove(id)
            sums.remove(id)
            dirtyPersons.remove(id)
            deletedPersons += id
            changedSinceMerge -= id
        } else {
            persons[id] = rec
            dirtyPersons += id
            deletedPersons.remove(id)
            changedSinceMerge += id
            if (id >= nextPersonId) nextPersonId = id + 1
        }
    }

    private fun setLinks(all: List<CannotLink>) {
        for (l in links.values.flatten() + all) if (l.personId in persons) changedSinceMerge += l.personId
        links.clear()
        for (l in all) links.getOrPut(l.photoId) { ArrayList() } += l
        linksDirty = true
    }

    private fun setNotSame(all: Set<PersonPair>) {
        for (p in notSame + all) {
            if (p.a in persons) changedSinceMerge += p.a
            if (p.b in persons) changedSinceMerge += p.b
        }
        notSame.clear()
        notSame += all
        notSameDirty = true
    }

    private fun index(f: FaceRecord) {
        byPhoto.getOrPut(f.photoId) { ArrayList() } += f.id
        val pid = f.personId ?: return
        changedSinceMerge += pid
        members.getOrPut(pid) { LinkedHashSet() } += f.id
        Vec.addInto(sums.getOrPut(pid) { FloatArray(f.embedding.size) }, f.embedding)
    }

    private fun unindex(f: FaceRecord) {
        byPhoto[f.photoId]?.let {
            it.remove(f.id)
            if (it.isEmpty()) byPhoto.remove(f.photoId)
        }
        val pid = f.personId ?: return
        changedSinceMerge += pid
        members[pid]?.remove(f.id)
        sums[pid]?.let { Vec.addInto(it, f.embedding, -1f) }
    }

    private inline fun userOp(block: () -> Unit): Undo {
        check(journal == null) { "Clusterer: nested user action" }
        val j = Journal(cannotLinks(), notSame.toSet())
        journal = j
        try {
            block()
        } finally {
            journal = null
        }
        return Undo(j.persons.toMap(), j.faces.toMap(), j.deletedByOp.toSet(), j.links, j.notSame)
    }

    private fun clearAll() {
        faces.clear(); persons.clear(); members.clear(); sums.clear(); byPhoto.clear(); links.clear(); notSame.clear()
        changedSinceMerge.clear()
        newFaces.clear(); dirtyFaces.clear(); deletedFaces.clear(); dirtyPersons.clear(); deletedPersons.clear()
        linksDirty = false
        notSameDirty = false
        nextFaceId = 1
        nextPersonId = 1
    }

    companion object {
        /** A stored cannot-link applies to a face in the same photo whose box overlaps it this much. */
        const val LINK_IOU = 0.5f

        fun cleanName(raw: String): String? = raw.trim().replace(Regex("\\s+"), " ").ifEmpty { null }

        private fun normalizeName(raw: String): String? = cleanName(raw)?.lowercase()
    }
}
