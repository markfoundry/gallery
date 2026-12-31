package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.rust.RustReaders

/**
 * A format 2 `del` line of the index (spec/CLOUD_DELETE.md section 3.1): [id] was deleted from the backup at [atMs], and its objects may be erased once a
 * purger's clock reaches [purgeAfterMs]. It carries no name, folder, size or hash.
 */
@SealedBucketInternal
data class Tombstone(val id: String, val atMs: Long, val purgeAfterMs: Long) {
    /** The line as a writer writes it: these five fields and no other (section 3.7). */
    fun toJson(): String = """{"v":2,"k":"del","id":"$id","at":$atMs,"pa":$purgeAfterMs}"""

    companion object {
        /** A `del` line read by the format's own rules, or null when [line] is not one. */
        fun fromJson(line: String): Tombstone? =
            IndexView.parseSegment(("{\"seg\":1,\"seq\":1,\"replaces\":[]}\n" + line).toByteArray(Charsets.UTF_8))?.takeIf { it.malformed == 0 && it.entries.isEmpty() }?.tombstones?.singleOrNull()
    }
}

/** An id a tombstone decides: the winning [tombstone], and the [entry] shown when any entry names the id (null when none does). */
@SealedBucketInternal
class Deleted(val tombstone: Tombstone, val entry: CloudEntry?) {
    /** Hidden with its objects kept: the purge time has not come at [nowMs]. A purge time equal to the clock is due, not held. */
    fun heldAt(nowMs: Long): Boolean = tombstone.purgeAfterMs > nowMs
}

/**
 * Every line of one id (section 3.3): the [entry] shown when any entry names it, the winning [tombstone] when any names it, [latestEntryAt] (`G`: the greatest
 * `at` of all its entries, rebuilt ones included) and every tombstone read. What a writer decides from (section 3.7).
 */
@SealedBucketInternal
class IdView(val entry: CloudEntry?, val tombstone: Tombstone?, val latestEntryAt: Long?, val tombstones: List<Tombstone>) {
    /** A tombstone decides the id: it is strictly later than every entry (a tie goes to the entry). */
    val deleted: Boolean get() = tombstone != null && (latestEntryAt == null || tombstone.atMs > latestEntryAt)

    companion object {
        val NONE = IdView(null, null, null, emptyList())
    }
}

/** A segment read by the format 2 rules (section 3.2). [malformed] counts the damaged lines, [damagedTombstones] those of them that were `del` lines. */
@SealedBucketInternal
class Segment2(
    val seq: Int,
    val replaces: List<Int>,
    val entries: List<CloudEntry>,
    val tombstones: List<Tombstone>,
    val malformed: Int,
    val damagedTombstones: Int,
    /** Lines of a later format or of a kind this reader does not know: skipped, not damage, but counted. */
    val newer: Int,
    /** A line whose `v` is an integer of 2 or more was read: a repair of the marker writes 2 (section 4). */
    val raisesMarker: Boolean,
)

/**
 * The view of an index (spec/CLOUD_DELETE.md sections 3.3 to 3.5): for each id, whether it is **live** (its entry is shown) or **deleted** (a tombstone
 * later than every one of its entries decides it: hidden everywhere, held or due by the reader's clock), and what could not be read. A tie between an entry
 * and a tombstone goes to the entry; a damaged tombstone deletes nothing.
 */
@SealedBucketInternal
class IndexView(
    /** The entry shown for each live id, in the order the ids were first listed. */
    val live: List<CloudEntry>,
    /** The ids a tombstone decides, in the order they were first listed. */
    val deleted: List<Deleted>,
    /** Segments that did not open, are not UTF-8 or have no valid first line. */
    val unreadable: Int,
    /** How many numbers up to the highest one no segment carries or replaces. */
    val gaps: Int,
    /** Damaged lines of the segments read, damaged tombstones included. */
    val badLines: Int,
    /** The damaged tombstones among them: deletions that could not be read. */
    val damagedTombstones: Int,
    val newer: Int,
    val raisesMarker: Boolean,
    private val ids: Map<String, IdView> = emptyMap(),
) {
    /** Every line of [id] as this view read them; an id no line names is [IdView.NONE]. */
    fun of(id: String): IdView = ids[id] ?: IdView.NONE

    /** Any damage or any newer line: a tombstone or an entry may be in the part that cannot be read, so nothing is erased and nothing freed (section 3.5). */
    val paused: Boolean get() = unreadable > 0 || gaps > 0 || badLines > 0 || newer > 0

    fun held(nowMs: Long): List<Deleted> = deleted.filter { it.heldAt(nowMs) }

    fun due(nowMs: Long): List<Deleted> = deleted.filterNot { it.heldAt(nowMs) }

    /**
     * The ids a purge may name as far as the index can tell (section 6.1, conditions 2 and 3): due for a whole day at [nowMs], and nothing paused.
     * `now - pa` is taken only after `now >= pa`, so it cannot pass a `Long`.
     */
    fun purgeable(nowMs: Long): List<String> =
        if (paused) emptyList() else deleted.map { it.tombstone }.filter { nowMs >= it.purgeAfterMs && nowMs - it.purgeAfterMs >= DAY_MS }.map { it.id }

    /** The live ids whose content hash is [sha256]: a deleted id is never a holder (section 3.6). */
    fun holders(sha256: String): List<String> = live.filter { it.sha256 == sha256 }.map { it.id }

    companion object {
        /** How long an id is due before a purge may name it. */
        const val DAY_MS = 86_400_000L

        /** A segment's plaintext by the format 2 rules, or null when it is unreadable (as [CloudEntry.parseSegment] says). */
        fun parseSegment(plain: ByteArray): Segment2? = RustReaders.parseSegment2(plain)?.let { s ->
            Segment2(
                seq = s.seq,
                replaces = s.replaces,
                entries = s.entries.map(CloudEntry.Companion::of),
                tombstones = s.tombstones.map { Tombstone(it.id, it.atMs, it.purgeAfterMs) },
                malformed = s.damaged,
                damagedTombstones = s.damagedTombstones,
                newer = s.newer,
                raisesMarker = s.raisesMarker,
            )
        }

        /** The view of [segments] in the order the bucket lists them; null for one that did not open or is unreadable. */
        fun of(segments: List<Segment2?>): IndexView {
            val opened = segments.filterNotNull()
            // A segment that lists its own number does not replace itself; one that is replaced still replaces what it lists.
            val replaced = opened.flatMapTo(HashSet()) { s -> s.replaces.filter { it != s.seq } }
            val max = opened.maxOfOrNull { it.seq } ?: 0
            val known = (opened.map { it.seq } + replaced).filterTo(HashSet()) { it <= max }
            val read = opened.filter { it.seq !in replaced }
            val entries = LinkedHashMap<String, MutableList<CloudEntry>>()
            val tombstones = HashMap<String, MutableList<Tombstone>>()
            val order = LinkedHashSet<String>()
            for (s in read) {
                for (e in s.entries) entries.getOrPut(e.id.also(order::add)) { ArrayList() } += e
                for (t in s.tombstones) tombstones.getOrPut(t.id.also(order::add)) { ArrayList() } += t
            }
            val live = ArrayList<CloudEntry>()
            val deleted = ArrayList<Deleted>()
            val ids = HashMap<String, IdView>()
            for (id in order) {
                val same = entries[id].orEmpty()
                val shown = CloudEntry.merge(same).firstOrNull()
                val winner = winner(tombstones[id].orEmpty())
                // G, the greatest `at` of every entry of the id, rebuilt ones included: the tombstone decides only when it is strictly later.
                val latest = same.maxOfOrNull { it.atMs }
                val x = IdView(shown, winner, latest, tombstones[id].orEmpty())
                ids[id] = x
                if (x.deleted) deleted += Deleted(winner!!, shown) else shown?.let(live::add)
            }
            return IndexView(
                live = live,
                deleted = deleted,
                unreadable = segments.size - opened.size,
                gaps = max - known.size,
                badLines = read.sumOf { it.malformed },
                damagedTombstones = read.sumOf { it.damagedTombstones },
                newer = read.sumOf { it.newer },
                raisesMarker = read.any { it.raisesMarker },
                ids = ids,
            )
        }

        /** The greatest `at`, then the later purge. Two equal in both are the same for every purpose. */
        private fun winner(tombstones: List<Tombstone>): Tombstone? = tombstones.maxWithOrNull(compareBy<Tombstone> { it.atMs }.thenBy { it.purgeAfterMs })
    }
}
