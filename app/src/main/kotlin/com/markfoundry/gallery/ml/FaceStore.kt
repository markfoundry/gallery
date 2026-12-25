package com.markfoundry.gallery.ml

/** One photo the scan has looked at: its [version] when scanned, and whether it could be read. */
data class PhotoMarker(val photoId: Long, val version: Long, val faces: Int, val failed: Boolean = false)

/** A face row as stored. [template] is the sealed float16 embedding. */
class FaceRow(
    val id: Long,
    val photoId: Long,
    val box: Box,
    val score: Float,
    val yaw: Float,
    val personId: Long?,
    val userAssigned: Boolean,
    val confidence: Float,
    val template: ByteArray,
)

/** The columns of a face that change when it moves between people. */
data class FaceAssignment(val id: Long, val personId: Long?, val userAssigned: Boolean, val confidence: Float)

/** A person row as stored. [name] is sealed. */
class PersonRow(
    val id: Long,
    val name: ByteArray?,
    val hidden: Boolean,
    val userCreated: Boolean,
    val coverFaceId: Long?,
    val exemplars: List<Long>,
)

/**
 * The tables behind [FaceStore]. Android: [SqliteFaceTables] in noBackupFilesDir. Tests: an in-memory fake.
 * Rows only; no logic. Calls inside [transaction] commit together or not at all.
 */
interface FaceTables : AutoCloseable {
    fun <T> transaction(block: () -> T): T
    fun meta(key: String): String?
    fun setMeta(key: String, value: String?)
    fun photos(): List<PhotoMarker>
    fun putPhotos(rows: Collection<PhotoMarker>)
    fun deletePhotos(ids: Collection<Long>)
    /** heicconv: face rows of photo `from` now belong to photo `to` (their ids and everything else stay). */
    fun moveFaces(moves: Map<Long, Long>)
    fun faces(): List<FaceRow>
    fun insertFaces(rows: Collection<FaceRow>)
    fun updateAssignments(rows: Collection<FaceAssignment>)
    fun deleteFaces(ids: Collection<Long>)
    fun persons(): List<PersonRow>
    fun putPersons(rows: Collection<PersonRow>)
    fun deletePersons(ids: Collection<Long>)
    fun cannotLinks(): List<CannotLink>
    fun replaceCannotLinks(rows: Collection<CannotLink>)
    fun notSame(): List<PersonPair>
    fun replaceNotSame(rows: Collection<PersonPair>)
    /** Every row of every table. */
    fun clear()
}

/**
 * Face data at rest. Embeddings are float16 (256 bytes for 128 values) sealed with AES-GCM (284 bytes
 * stored); names are sealed too. Photo ids, boxes and scores stay plain so rows can be queried.
 */
class FaceStore(private val tables: FaceTables, private val cipher: FaceCipher) : AutoCloseable {
    class Loaded(val markers: Map<Long, PhotoMarker>, val unreadableFaces: Int)

    /** Fills [into] from the tables. A face that fails to open is dropped and its photo queued for a rescan. */
    fun load(into: Clusterer): Loaded {
        val markers = tables.photos().associateByTo(HashMap()) { it.photoId }
        val faces = ArrayList<FaceRecord>()
        val broken = ArrayList<Long>()
        val brokenPhotos = HashSet<Long>()
        for (r in tables.faces()) {
            val e = try {
                Float16.decode(cipher.open(r.template, templateAad(r.id)))
            } catch (_: Exception) {
                null
            }
            if (e == null) {
                broken += r.id
                brokenPhotos += r.photoId
                continue
            }
            faces += FaceRecord(r.id, r.photoId, r.box, r.score, r.yaw, e, r.personId, r.userAssigned, r.confidence)
        }
        val persons = tables.persons().map { r ->
            PersonRecord(r.id, r.name?.let { openName(r.id, it) }, r.hidden, r.userCreated, r.coverFaceId, r.exemplars)
        }
        into.load(faces, persons, tables.cannotLinks(), tables.notSame())
        if (broken.isNotEmpty()) {
            tables.transaction {
                tables.deleteFaces(broken)
                tables.deletePhotos(brokenPhotos)
            }
            brokenPhotos.forEach(markers::remove)
        }
        // Loading can drop empty people and re-place orphans: persist that now.
        commit(into.drainChanges())
        return Loaded(markers, broken.size)
    }

    /** Writes one operation's changes, plus scan markers, in a single transaction. */
    fun commit(changes: ClusterChanges, markers: Collection<PhotoMarker> = emptyList(), forgottenPhotos: Collection<Long> = emptyList()) {
        if (changes.isEmpty && markers.isEmpty() && forgottenPhotos.isEmpty()) return
        tables.transaction {
            if (changes.deletedFaces.isNotEmpty()) tables.deleteFaces(changes.deletedFaces)
            if (changes.deletedPersons.isNotEmpty()) tables.deletePersons(changes.deletedPersons)
            if (changes.persons.isNotEmpty()) tables.putPersons(changes.persons.map(::personRow))
            if (changes.newFaces.isNotEmpty()) tables.insertFaces(changes.newFaces.map(::faceRow))
            if (changes.updatedFaces.isNotEmpty()) {
                tables.updateAssignments(changes.updatedFaces.map { FaceAssignment(it.id, it.personId, it.userAssigned, it.confidence) })
            }
            changes.links?.let(tables::replaceCannotLinks)
            changes.notSame?.let(tables::replaceNotSame)
            if (forgottenPhotos.isNotEmpty()) tables.deletePhotos(forgottenPhotos)
            if (markers.isNotEmpty()) tables.putPhotos(markers)
        }
    }

    /**
     * heicconv: [moves] (photo `from` is now `to`) with the cluster [changes] they made (cannot-links), in one
     * transaction: face rows move, the old photos' markers go and [markers] (the new photos' versions) come in.
     */
    fun movePhotos(changes: ClusterChanges, moves: Map<Long, Long>, markers: Collection<PhotoMarker>) {
        if (moves.isEmpty()) return
        tables.transaction {
            commit(changes)
            tables.moveFaces(moves)
            tables.deletePhotos(moves.keys)
            if (markers.isNotEmpty()) tables.putPhotos(markers)
        }
    }

    var modelFingerprint: String?
        get() = tables.meta(META_MODEL)
        set(value) = tables.setMeta(META_MODEL, value)

    /**
     * Since when (epoch ms) each stored photo has been out of sight ([ScanPlan.missingSince]). Kept in
     * one meta row, so it needs no schema change (a schema change drops every table, names included).
     */
    var missingSince: Map<Long, Long>
        get() = decodeMissing(tables.meta(META_MISSING))
        set(value) = tables.setMeta(META_MISSING, if (value.isEmpty()) null else encodeMissing(value))

    /**
     * The external volumes People has seen photos on ([ScanPlan.volumes]): one of them not mounted holds every missing
     * photo (a memory card that is out). One meta row, like [missingSince]; volume names hold no line breaks.
     */
    var knownVolumes: Set<String>
        get() = tables.meta(META_VOLUMES)?.split('\n')?.filter { it.isNotEmpty() }?.toSet().orEmpty()
        set(value) = tables.setMeta(META_VOLUMES, if (value.isEmpty()) null else value.sorted().joinToString("\n"))

    /** Empties every table (another model). Delete-all removes the files instead. */
    fun clear() = tables.transaction { tables.clear() }

    override fun close() = tables.close()

    private fun faceRow(f: FaceRecord) = FaceRow(
        f.id, f.photoId, f.box, f.score, f.yaw, f.personId, f.userAssigned, f.confidence,
        cipher.seal(Float16.encode(f.embedding), templateAad(f.id)),
    )

    private fun personRow(p: PersonRecord) = PersonRow(
        p.id, p.name?.let { cipher.seal(it.toByteArray(Charsets.UTF_8), nameAad(p.id)) }, p.hidden, p.userCreated, p.coverFaceId, p.exemplars,
    )

    private fun openName(id: Long, blob: ByteArray): String? = try {
        String(cipher.open(blob, nameAad(id)), Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }

    companion object {
        const val META_MODEL = "model"
        const val META_MISSING = "partial_missing"
        const val META_VOLUMES = "volumes"
        fun templateAad(faceId: Long) = "face/$faceId/template"
        fun nameAad(personId: Long) = "person/$personId/name"

        /** "id:ms,id:ms". */
        fun encodeMissing(m: Map<Long, Long>): String = m.entries.joinToString(",") { "${it.key}:${it.value}" }

        /** The reverse of [encodeMissing]; a damaged entry is skipped (its timer simply starts again). */
        fun decodeMissing(text: String?): Map<Long, Long> {
            if (text.isNullOrEmpty()) return emptyMap()
            val out = HashMap<Long, Long>()
            for (part in text.split(',')) {
                val id = part.substringBefore(':', "").toLongOrNull() ?: continue
                val since = part.substringAfter(':', "").toLongOrNull() ?: continue
                out[id] = since
            }
            return out
        }
    }
}
