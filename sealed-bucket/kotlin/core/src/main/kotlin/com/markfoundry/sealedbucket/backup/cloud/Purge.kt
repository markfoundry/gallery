package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.rust.RustReaders

/**
 * One version of an object as the provider lists it. [id]: its version id **as listed**, null where the provider lists no versions at all. The id
 * `"null"` (S3 and MinIO give it to what was written while no versions were kept) is kept as it is and sent with the erase: on a bucket whose versioning
 * was turned on later, an erase of the name alone would only put a delete marker over that version.
 * [modifiedMs]: the provider's own last-modified time. [marker]: a delete marker (a hide), which is no write of the object. [latest]: the one a plain read answers.
 */
@SealedBucketInternal
class ObjectVersion(val id: String?, val modifiedMs: Long, val marker: Boolean, val latest: Boolean = false) {
    /** No id of its own: written again, the object is listed exactly as before (no id, or `"null"`), so "the same id as before" proves nothing. */
    val unversioned: Boolean get() = id == null || id == "null"
}

/** A segment of the index as a purge needs it: what it holds, and when the provider says it was written. */
@SealedBucketInternal
class SegmentAt(val segment: Segment2, val modifiedMs: Long)

/** The two kinds of object an erase can name. Nothing else in a bucket has a kind here. */
@SealedBucketInternal
enum class ErasableKind(val folder: String) { ORIGINAL("o/"), THUMB("t/") }

/** What the bucket did with one erase. */
@SealedBucketInternal
enum class Erased {
    /** The version is gone (or was gone already: a `404` is taken as done). */
    GONE,

    /** The key may not erase a version: the name was hidden instead (a delete marker). The bytes are still stored. */
    HIDDEN,

    /** The key may neither erase nor hide. Nothing changed. */
    REFUSED,
}

/** The bucket as the purge sees it. On the phone it is [BucketPurge]; a test hands in what a listing would say. */
@SealedBucketInternal
interface PurgeBucket {
    /** Every version of exactly this object, from the listing made for this purge (it may be minutes old by the time an id is reached). */
    fun listed(kind: ErasableKind, id: String): List<ObjectVersion>

    /** The same, asked now. */
    fun now(kind: ErasableKind, id: String): List<ObjectVersion>

    /** Erases one version ([version] null: the name itself, where the provider lists no versions; `"null"`: the version of that name). The only way anything leaves a bucket. */
    fun erase(kind: ErasableKind, id: String, version: String?): Erased

    /** Hides the name (a delete by name on a bucket that keeps versions): for a key already known to be unable to erase. */
    fun hide(kind: ErasableKind, id: String): Erased
}

@SealedBucketInternal
enum class PurgePause {
    /** No valid time from the bucket yet in this process. */
    CLOCK,

    /** The marker is not an accepted 2 with a raise time at least a day old. */
    MARKER,

    /** Part of the list cannot be read, or holds a line of a later format. */
    INDEX,
}

@SealedBucketInternal
class PurgeResult(
    /** Ids whose objects are gone now: erased here, or found with nothing left to erase. */
    val erased: List<String> = emptyList(),
    /** Ids left alone because something of theirs was written as late as the tombstone's segment, each with the tombstone it was kept under. */
    val kept: Map<String, Tombstone> = emptyMap(),
    val paused: PurgePause? = null,
    /** Ids whose names could only be hidden, or were found hidden: still stored. */
    val hidden: Int = 0,
    /** This key cannot erase a version: known before this run, or found in it. */
    val cannotErase: Boolean = false,
    /** Versions erased, in the order they went: `t/<id>` before `o/<id>` for each id. */
    val requests: Int = 0,
)

/**
 * The purge (spec/CLOUD_DELETE.md section 6; `vectors/lines2/purge.json`): **the only code that takes anything out of a bucket**, and it can name nothing but
 * `o/<id>` and `t/<id>` of an id that a tombstone decides, that has been due for a whole day in a list read whole and without damage, under a marker that has
 * said 2 for a day, and whose every data version was written before the segment that holds the tombstone. Any doubt keeps the object.
 */
@SealedBucketInternal
object Purge {
    /**
     * [clockMs]: the purge clock, the earlier of the phone's and the bucket's (null: the bucket has given no time yet). [marker]: `repo.json` as read in this run.
     * [view] and [segments]: the index read whole from the bucket in this run. [already]: ids this phone recorded as erased (nothing is asked about them).
     * [cannotErase]: this key is known to be unable to erase a version. [stop] is asked before each id.
     */
    fun run(
        clockMs: Long?,
        marker: RustReaders.Marker?,
        view: IndexView,
        segments: List<SegmentAt>,
        bucket: PurgeBucket,
        already: Set<String> = emptySet(),
        cannotErase: Boolean = false,
        stop: () -> Boolean = { false },
    ): PurgeResult {
        if (clockMs == null) return PurgeResult(paused = PurgePause.CLOCK)
        val raised = (marker as? RustReaders.Marker.Accepted)?.takeIf { it.version == CloudFormat.MARKER_MAX }?.raisedMs
        if (raised == null || clockMs < raised || clockMs - raised < IndexView.DAY_MS) return PurgeResult(paused = PurgePause.MARKER)
        if (view.paused) return PurgeResult(paused = PurgePause.INDEX)
        val replaced = segments.flatMapTo(HashSet()) { s -> s.segment.replaces.filter { it != s.segment.seq } }
        val read = segments.filter { it.segment.seq !in replaced }
        val erased = ArrayList<String>()
        val kept = LinkedHashMap<String, Tombstone>()
        var hidden = 0
        var refused = cannotErase
        var requests = 0
        for (id in view.purgeable(clockMs).sorted()) {
            if (id in already) continue
            if (stop()) break
            if (!isId(id)) continue
            val t = view.of(id).tombstone ?: continue
            // The earliest segment that holds this very line: nothing of the id written as late as it is erased.
            val since = read.filter { s -> s.segment.tombstones.any { it.id == id && it.atMs == t.atMs && it.purgeAfterMs == t.purgeAfterMs } }.minOfOrNull { it.modifiedMs }
            if (since == null) {
                kept[id] = t
                continue
            }
            fun late(v: ObjectVersion) = !v.marker && Math.floorDiv(v.modifiedMs, 1000L) >= Math.floorDiv(since, 1000L)
            val o = bucket.listed(ErasableKind.ORIGINAL, id)
            val listedThumb = bucket.listed(ErasableKind.THUMB, id)
            if ((o + listedThumb).any(::late)) {
                kept[id] = t
                continue
            }
            // A key that cannot erase: a name already hidden is left alone, the versions under it wait for a key that can.
            if (refused && hiddenAlready(o) && (listedThumb.isEmpty() || hiddenAlready(listedThumb))) {
                hidden++
                continue
            }
            // Checked again just before the erase: the first listing may be minutes old, and an erase by name would take a thumbnail a put back wrote since.
            val th = bucket.now(ErasableKind.THUMB, id)
            if (th.any(::late)) {
                kept[id] = t
                continue
            }
            var hid = false
            var stuck = false
            for (v in th) {
                if (hid || stuck) break
                when (eraseOne(bucket, ErasableKind.THUMB, id, v, refused).also { requests++ }) {
                    Erased.GONE -> Unit
                    Erased.HIDDEN -> { hid = true; refused = true }
                    Erased.REFUSED -> { stuck = true; refused = true }
                }
            }
            if (stuck) {
                hidden++
                continue
            }
            // Listed again: a data version that was not there before is a put back writing now, and the original stays.
            val again = bucket.now(ErasableKind.THUMB, id)
            if (again.any { x -> !x.marker && (x.unversioned || th.none { it.id == x.id }) }) {
                kept[id] = t
                continue
            }
            for (v in o) {
                if (stuck) break
                if (hid && refused && v.marker) continue
                when (eraseOne(bucket, ErasableKind.ORIGINAL, id, v, refused).also { requests++ }) {
                    Erased.GONE -> Unit
                    Erased.HIDDEN -> { hid = true; refused = true; stuck = true }
                    Erased.REFUSED -> { stuck = true; refused = true }
                }
            }
            if (hid || stuck) hidden++ else erased += id
        }
        return PurgeResult(erased, kept, null, hidden, refused, requests)
    }

    /** The name's latest version is a delete marker: it was hidden before. */
    private fun hiddenAlready(versions: List<ObjectVersion>): Boolean = versions.isNotEmpty() && (versions.firstOrNull { it.latest } ?: versions.maxByOrNull { it.modifiedMs })!!.marker

    private fun eraseOne(bucket: PurgeBucket, kind: ErasableKind, id: String, v: ObjectVersion, hideOnly: Boolean): Erased =
        if (hideOnly && v.id != null) bucket.hide(kind, id) else bucket.erase(kind, id, v.id)

    /** An id is 64 characters of `0-9a-f`: nothing else is ever made into a name. */
    fun isId(id: String): Boolean = id.length == 2 * CloudFormat.ID_BYTES && id.all { it in '0'..'9' || it in 'a'..'f' }

    /** The one place a name to erase is made: `o/<id>` or `t/<id>`, and nothing else can come out of it. */
    fun name(kind: ErasableKind, id: String): String {
        require(isId(id)) { "not an object id" }
        return kind.folder + id
    }
}

/**
 * The purge's bucket on the phone (spec/CLOUD_DELETE.md section 6.2): the versions of a name where the provider keeps them (`ListObjectVersions`), one version
 * with no id where it does not, and **the one caller of [S3Client.erase]**.
 */
@SealedBucketInternal
class BucketPurge(private val s3: S3Client) : PurgeBucket {
    /** Null until a listing said whether this provider keeps versions. */
    private var versioned: Boolean? = null
    private val first = HashMap<String, List<ObjectVersion>>()
    private var preloaded = false

    /**
     * With many ids to look at, one listing of everything under `o/` and `t/` (about a request per thousand versions) in place of two per id. What it
     * says may be minutes old by the time an id is reached, which is why each id's thumbnail is asked about again just before it is erased.
     */
    fun preload() {
        for (kind in ErasableKind.entries) {
            val all = s3.versions(kind.folder)
            if (all == null) {
                versioned = false
                for (o in s3.listAll(kind.folder)) first[o.key] = listOf(ObjectVersion(null, o.modifiedMs ?: Long.MAX_VALUE, marker = false, latest = true))
            } else {
                versioned = true
                first.putAll(all)
            }
        }
        preloaded = true
    }

    override fun listed(kind: ErasableKind, id: String): List<ObjectVersion> {
        val name = Purge.name(kind, id)
        return if (preloaded) first[name] ?: present(name, emptyList()) else now(kind, id)
    }

    override fun now(kind: ErasableKind, id: String): List<ObjectVersion> {
        val name = Purge.name(kind, id)
        val all = if (versioned == false) null else s3.versions(name)
        if (all == null) {
            versioned = false
            // One version, with no id: the erase is by name and final. A time that cannot be read is "written now": nothing of the id is erased.
            return s3.list(name).objects.filter { it.key == name }.map { ObjectVersion(null, it.modifiedMs ?: Long.MAX_VALUE, marker = false, latest = true) }
        }
        versioned = true
        return present(name, all[name].orEmpty())
    }

    /** A name that answers a plain read while the version listing has nothing for it is not understood: it counts as written now, and its id is kept. */
    private fun present(name: String, versions: List<ObjectVersion>): List<ObjectVersion> =
        if (versions.isEmpty() && s3.head(name) != null) listOf(ObjectVersion(null, Long.MAX_VALUE, marker = false, latest = true)) else versions

    override fun erase(kind: ErasableKind, id: String, version: String?): Erased = when {
        s3.erase(kind, id, version) -> Erased.GONE
        // The key may not erase a version: the name is hidden instead, and the words never say "erased".
        version != null -> hide(kind, id)
        else -> Erased.REFUSED
    }

    override fun hide(kind: ErasableKind, id: String): Erased = if (s3.erase(kind, id, null)) Erased.HIDDEN else Erased.REFUSED
}
