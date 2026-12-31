package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.IndexView
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.Tombstone
import com.markfoundry.sealedbucket.backup.cloud.library.PackedRows.Companion.ID
import com.markfoundry.sealedbucket.backup.cloud.library.PackedRows.Companion.LOST
import com.markfoundry.sealedbucket.backup.cloud.library.PackedRows.Companion.PRIVATE
import com.markfoundry.sealedbucket.backup.cloud.library.PackedRows.Companion.THUMB
import com.markfoundry.sealedbucket.backup.cloud.library.PackedRows.Companion.VIDEO

/** What reading the index found, as [com.markfoundry.sealedbucket.backup.cloud.IndexRead] counts it (gaps as a number: a segment that says it is number 2 billion is no list of them). */
@SealedBucketInternal
class IndexStats(
    /** Segments listed in the bucket, strays included. */
    val segments: Int,
    /** Segments that were not there, did not open or have no valid first line. */
    val unreadable: Int,
    /** Numbers from 1 to the highest seen that no segment carries and no segment replaces. */
    val gaps: Int,
    val maxSeq: Int,
    /** Segments that carry a number another segment carries too. */
    val duplicateSeqs: Int,
    val strays: Int,
    /** Damaged lines of the segments that were read (the ones another segment replaces are not). */
    val badLines: Int,
    /** Lines of a later format or of a kind this reader does not know, in the segments that were read: skipped, counted. */
    val newer: Int = 0,
    /** The damaged `del` lines among [badLines]: deletions that could not be read. */
    val damagedTombstones: Int = 0,
)

/**
 * The index of the bucket, merged **by the rules of version 1** among entries ([com.markfoundry.sealedbucket.backup.cloud.CloudIndex.read], spec/FORMAT.md section 5), with
 * the ids a format 2 tombstone decides left out (spec/CLOUD_DELETE.md sections 3.3 and 3.6: a deleted id is no row, no copy and no holder), and built into
 * [PackedRows] without keeping a [CloudEntry] per file. The segments are read one at a time, in the order the bucket listed them (a tie on `at` goes to the entry
 * listed first), each parsed by [IndexView.parseSegment] and folded into columns at once:
 * - an entry of the same id replaces the one kept when it is later (`at`), a full entry always beats a rebuilt one, and the first of equal ones stays;
 * - the plaintext hash is the one of the latest write that has one (so the segment it came from is remembered, for [LibraryIndex.entry]);
 * - entries are one row only when they are **the same file with the same bytes**: the same folder, name and size and the same plaintext hash. Two
 *   photos that share a folder and a name and differ in content are two rows, and an entry with no hash is always a row of its own;
 * - a segment whose number another segment lists in `replaces` is not read for its entries (a list that has any is merged again without them).
 */
internal object IndexMerge {
    class Built(
        val rows: PackedRows,
        val stats: IndexStats,
        /** Entries (any copy) whose id the last backup check found missing in the bucket. */
        val lost: Int,
        /**
         * The ids deleted from the backup (a tombstone later than every entry of the id), each with the tombstone that decides it. None of them is a
         * row, and an object of one is not "unnamed".
         */
        val deleted: Map<String, Tombstone> = emptyMap(),
    )

    /**
     * [names] are the segments (32 hex characters each) in the order the bucket lists them; [plain] opens one: the plaintext of the segment, or null when it is not
     * there or does not open. [strays] are the objects under `x/` that are no segment's (counted, never read). [privateFolder] (and [privateMarks], when given)
     * say whether a folder is marked private: asked when a row is drawn, never baked into the rows ([FolderMarks]). [check] is called before each segment (it
     * throws to stop). [extra] are entries no segment holds, made from the own records of objects the list does not name ([LibraryIndex.checkObjects]):
     * folded last, as the entries of one more segment called [UNLISTED], so the same rules decide (a full entry of the same id always beats them).
     */
    fun build(
        names: List<String>,
        plain: (String) -> ByteArray?,
        strays: Int,
        lostIds: Set<String>,
        privateFolder: (String) -> Boolean,
        privateMarks: (() -> Set<String>)? = null,
        extra: List<CloudEntry> = emptyList(),
        check: () -> Unit = {},
    ): Built {
        val seqOf = IntArray(names.size)
        val malformed = IntArray(names.size)
        val newer = IntArray(names.size)
        val damagedTombstones = IntArray(names.size)
        val replacesOf = arrayOfNulls<List<Int>>(names.size)
        val tombstonesOf = arrayOfNulls<List<Tombstone>>(names.size)
        var unreadable = 0
        var acc = Acc()
        for ((si, name) in names.withIndex()) {
            check()
            val seg = plain(name)?.let(IndexView.Companion::parseSegment)
            if (seg == null) {
                unreadable++
                continue
            }
            seqOf[si] = seg.seq
            malformed[si] = seg.malformed
            newer[si] = seg.newer
            damagedTombstones[si] = seg.damagedTombstones
            replacesOf[si] = seg.replaces
            if (seg.tombstones.isNotEmpty()) tombstonesOf[si] = seg.tombstones
            for (e in seg.entries) acc.fold(e, si)
        }
        val read = names.indices.filter { replacesOf[it] != null }
        val seqs = read.map { seqOf[it] }
        val replaced = HashSet<Int>()
        for (si in read) for (n in replacesOf[si]!!) if (n != seqOf[si]) replaced += n
        val max = seqs.maxOrNull() ?: 0
        val kept = read.filter { seqOf[it] !in replaced }
        // The entries of [kept] folded again, without those of the ids in [without].
        fun again(without: Set<String>): Acc {
            val fresh = Acc()
            for (si in kept) {
                check()
                val seg = plain(names[si])?.let(IndexView.Companion::parseSegment) ?: continue
                for (e in seg.entries) if (e.id !in without) fresh.fold(e, si)
            }
            return fresh
        }
        // The common case folded every segment once. A segment another one replaces must not have contributed: the list is merged again without it.
        if (kept.size != read.size) acc = again(emptySet())
        // The tombstones of the segments that are read (one in a replaced segment is not): the greatest `at` of each id decides against G, the greatest `at`
        // of every entry of the id, rebuilt ones included. Only a tombstone strictly later deletes; a tie goes to the entry.
        val winners = HashMap<String, Tombstone>()
        // The greatest `at`, then the later purge.
        for (si in kept) for (t in tombstonesOf[si].orEmpty()) winners.merge(t.id, t) { a, b -> if (b.atMs > a.atMs || b.atMs == a.atMs && b.purgeAfterMs > a.purgeAfterMs) b else a }
        val deleted = winners.filterTo(HashMap()) { (id, t) -> acc.latest(id).let { g -> g == null || t.atMs > g } }
        if (deleted.isNotEmpty()) acc = again(deleted.keys)
        // An entry made from an object's own record is no index line: it never brings back an id a tombstone decides.
        for (e in extra) if (e.id !in deleted) acc.fold(e, names.size)
        val numbers = HashSet<Int>(seqs).also { it += replaced }
        val stats = IndexStats(
            segments = names.size + strays,
            unreadable = unreadable,
            gaps = max - numbers.count { it in 1..max },
            maxSeq = max,
            duplicateSeqs = seqs.size - seqs.toSet().size,
            strays = strays,
            badLines = kept.sumOf { malformed[it] },
            newer = kept.sumOf { newer[it] },
            damagedTombstones = kept.sumOf { damagedTombstones[it] },
        )
        return acc.finish(if (extra.isEmpty()) names else names + UNLISTED, stats, lostIds, privateFolder, privateMarks, deleted)
    }

    /** The name the entries of [build]'s `extra` are filed under among the rows' segments: no segment's name (those are 32 hex characters), and never read from the saved copies. */
    const val UNLISTED = "o"


    /**
     * The entries merged so far, as columns that grow with the number of ids (about 100 bytes each, and the distinct names, folders and mime types once). Ids are
     * packed 32 bytes each and found through an open-addressing table of slots.
     */
    private class Acc {
        var n = 0
        private var cap = 256
        private var ids = ByteArray(cap * ID)
        private var taken = LongArray(cap)
        private var size = LongArray(cap)
        private var mod = LongArray(cap)
        private var at = LongArray(cap)
        private var w = IntArray(cap)
        private var h = IntArray(cap)
        private var mime = IntArray(cap)
        private var folder = IntArray(cap)
        private var name = IntArray(cap)
        private var flags = ByteArray(cap)
        private var seg = IntArray(cap)
        private var hashSeg = IntArray(cap)
        private var hashAt = LongArray(cap)
        /** The greatest `at` of every entry folded for the id, whichever of them is the one shown. */
        private var latestAt = LongArray(cap)
        /** The plaintext hash kept for each id (32 bytes each), where [hashed] says there is one of 64 lower-case hex characters. */
        private var hashes = ByteArray(cap * ID)
        private var hashed = BooleanArray(cap)
        private var table = IntArray(cap * 2)
        private val strings = ArrayList<String>()
        private val interned = HashMap<String, Int>()
        private val idBuf = ByteArray(ID)

        private fun intern(s: String): Int = interned.getOrPut(s) {
            strings.add(s)
            strings.size - 1
        }

        fun fold(e: CloudEntry, si: Int) {
            val id = requireNotNull(PackedRows.parseId(e.id, idBuf)) { "an entry's id is 64 lower-case hex characters" }
            val found = find(id)
            if (found < 0) {
                val slot = add(id)
                setBest(slot, e, si)
                hashSeg[slot] = if (e.sha256 != null) si else -1
                hashAt[slot] = e.atMs
                latestAt[slot] = e.atMs
                keepHash(slot, e.sha256)
                return
            }
            if (e.atMs > latestAt[found]) latestAt[found] = e.atMs
            val bestRebuilt = flags[found].toInt() and REBUILT != 0
            // A full entry always beats a rebuilt one; between the same kind the later `at` wins and the first listed of equal ones stays.
            val better = if (bestRebuilt != e.rebuilt) bestRebuilt else e.atMs > at[found]
            if (better) setBest(found, e, si)
            if (e.sha256 != null && (hashSeg[found] < 0 || e.atMs > hashAt[found])) {
                hashSeg[found] = si
                hashAt[found] = e.atMs
                keepHash(found, e.sha256)
            }
        }

        /** The greatest `at` of the entries folded for [id], or null when none names it (or it is no id). */
        fun latest(id: String): Long? = PackedRows.parseId(id, idBuf)?.let(::find)?.takeIf { it >= 0 }?.let { latestAt[it] }

        /** A hash that is not 64 lower-case hex characters says nothing about the bytes: the entry is then never taken for a copy of another. */
        private fun keepHash(slot: Int, sha256: String?) {
            val raw = sha256?.let { PackedRows.parseId(it, idBuf) }
            hashed[slot] = raw != null
            if (raw != null) System.arraycopy(raw, 0, hashes, slot * ID, ID)
        }

        private fun setBest(slot: Int, e: CloudEntry, si: Int) {
            taken[slot] = e.takenMs
            size[slot] = e.size
            mod[slot] = e.modifiedMs
            at[slot] = e.atMs
            w[slot] = e.width
            h[slot] = e.height
            mime[slot] = intern(e.mime)
            folder[slot] = intern(e.folder)
            name[slot] = intern(e.name)
            flags[slot] = ((if (e.privateFolder) PRIVATE else 0) or (if (e.thumbnail) THUMB else 0) or (if (e.rebuilt) REBUILT else 0)).toByte()
            seg[slot] = si
        }

        // ------------------------------------------------------------------------------------------------------------ the id table

        private fun hashOf(bytes: ByteArray, from: Int): Int {
            var x = 1
            for (k in 0 until ID) x = 31 * x + bytes[from + k]
            return x xor (x ushr 15)
        }

        private fun find(id: ByteArray): Int {
            val mask = table.size - 1
            var pos = hashOf(id, 0) and mask
            while (true) {
                val v = table[pos]
                if (v == 0) return -1
                if (PackedRows.compare(ids, (v - 1) * ID, id, 0) == 0) return v - 1
                pos = (pos + 1) and mask
            }
        }

        private fun add(id: ByteArray): Int {
            if (n == cap) grow()
            if ((n + 1) * 2 > table.size) {
                table = IntArray(table.size * 2)
                for (s in 0 until n) insert(s)
            }
            val slot = n++
            System.arraycopy(id, 0, ids, slot * ID, ID)
            insert(slot)
            return slot
        }

        private fun insert(slot: Int) {
            val mask = table.size - 1
            var pos = hashOf(ids, slot * ID) and mask
            while (table[pos] != 0) pos = (pos + 1) and mask
            table[pos] = slot + 1
        }

        private fun grow() {
            cap *= 2
            ids = ids.copyOf(cap * ID)
            taken = taken.copyOf(cap)
            size = size.copyOf(cap)
            mod = mod.copyOf(cap)
            at = at.copyOf(cap)
            w = w.copyOf(cap)
            h = h.copyOf(cap)
            mime = mime.copyOf(cap)
            folder = folder.copyOf(cap)
            name = name.copyOf(cap)
            flags = flags.copyOf(cap)
            seg = seg.copyOf(cap)
            hashSeg = hashSeg.copyOf(cap)
            hashAt = hashAt.copyOf(cap)
            latestAt = latestAt.copyOf(cap)
            hashes = hashes.copyOf(cap * ID)
            hashed = hashed.copyOf(cap)
        }

        // ------------------------------------------------------------------------------------------------------------ the rows

        /**
         * What makes two entries one file: the same folder, name and size **and the same plaintext hash**. Only then is one the row and the other its
         * copy; with another hash they are two photos that share a name (two phones, a counter that started again), and each is a row.
         */
        private inner class Same(val slot: Int) {
            override fun hashCode(): Int = 31 * (31 * folder[slot] + name[slot]) + hashOf(hashes, slot * ID)

            override fun equals(other: Any?): Boolean = other is Same && folder[slot] == folder[other.slot] && name[slot] == name[other.slot] &&
                size[slot] == size[other.slot] && PackedRows.compare(hashes, slot * ID, hashes, other.slot * ID) == 0
        }

        /** For each entry the one shown for its file: itself when it has no hash (nothing proves it is a copy of another), else the newest of its [Same]. */
        private fun leaders(): IntArray {
            val best = HashMap<Same, Int>()
            for (s in 0 until n) {
                if (!hashed[s]) continue
                val key = Same(s)
                val cur = best[key]
                if (cur == null || newer(s, cur)) best[key] = s
            }
            return IntArray(n) { s -> if (hashed[s]) best.getValue(Same(s)) else s }
        }

        /** [a] is the copy to show of its file rather than [b]: the newest `mod`, then the later `at`, then the smaller id (so no order of reading decides it). */
        private fun newer(a: Int, b: Int): Boolean {
            if (mod[a] != mod[b]) return mod[a] > mod[b]
            if (at[a] != at[b]) return at[a] > at[b]
            return PackedRows.compare(ids, a * ID, ids, b * ID) < 0
        }

        /** Newest date taken first, no date (0) last, the smaller id first inside a date. */
        private fun before(a: Int, b: Int): Int {
            val noDateA = taken[a] == 0L
            val noDateB = taken[b] == 0L
            if (noDateA != noDateB) return if (noDateA) 1 else -1
            if (taken[a] != taken[b]) return taken[b].compareTo(taken[a])
            return PackedRows.compare(ids, a * ID, ids, b * ID)
        }

        fun finish(names: List<String>, stats: IndexStats, lostIds: Set<String>, privateFolder: (String) -> Boolean, privateMarks: (() -> Set<String>)?, deleted: Map<String, Tombstone>): Built {
            // One copy of each file (the same folder, name, size and bytes) is a row, the others are its older copies.
            val leaderOf = leaders()
            val leaders = (0 until n).filter { leaderOf[it] == it }.sortedWith { a, b -> before(a, b) }
            val rows = leaders.size
            val rowOfSlot = IntArray(n) { -1 }
            leaders.forEachIndexed { row, s -> rowOfSlot[s] = row }
            val olderCount = IntArray(rows)
            val olderSlots = ArrayList<Int>()
            for (s in 0 until n) {
                if (rowOfSlot[s] >= 0) continue
                olderCount[rowOfSlot[leaderOf[s]]]++
                olderSlots += s
            }

            val outIds = ByteArray(rows * ID)
            val outTaken = LongArray(rows)
            val outBytes = LongArray(rows)
            val outW = IntArray(rows)
            val outH = IntArray(rows)
            val outMime = IntArray(rows)
            val outFlags = ByteArray(rows)
            val outSeg = IntArray(rows)
            val outHashSeg = IntArray(rows)
            val mimeTable = ArrayList<String>()
            val mimeIndex = HashMap<Int, Int>()
            // The rows' folders only (the shared strings hold every name too): a dense table, and a number a row.
            val outFolder = IntArray(rows)
            val folderTable = ArrayList<String>()
            val folderIndex = HashMap<Int, Int>()
            for ((row, s) in leaders.withIndex()) {
                System.arraycopy(ids, s * ID, outIds, row * ID, ID)
                outTaken[row] = taken[s]
                outBytes[row] = size[s]
                outW[row] = w[s]
                outH[row] = h[s]
                outMime[row] = mimeIndex.getOrPut(mime[s]) {
                    mimeTable.add(strings[mime[s]])
                    mimeTable.size - 1
                }
                outFolder[row] = folderIndex.getOrPut(folder[s]) {
                    folderTable.add(strings[folder[s]])
                    folderTable.size - 1
                }
                // Only what the backup said (v1's `p`) is a flag: a folder's mark is asked when the row is drawn, so a mark or an unmark made now counts.
                val f = flags[s].toInt()
                outFlags[row] = ((f and THUMB) or (f and PRIVATE) or (if (strings[mime[s]].startsWith("video/")) VIDEO else 0)).toByte()
                outSeg[row] = seg[s]
                outHashSeg[row] = hashSeg[s]
            }
            val byId = (0 until rows).sortedWith { a, b -> PackedRows.compare(outIds, a * ID, outIds, b * ID) }.toIntArray()

            val olderSorted = olderSlots.sortedWith { a, b ->
                val ra = rowOfSlot[leaderOf[a]]
                val rb = rowOfSlot[leaderOf[b]]
                when {
                    ra != rb -> ra.compareTo(rb)
                    mod[a] != mod[b] -> mod[b].compareTo(mod[a])
                    at[a] != at[b] -> at[b].compareTo(at[a])
                    else -> PackedRows.compare(ids, a * ID, ids, b * ID)
                }
            }
            val k = olderSorted.size
            val olderOwner = IntArray(k)
            val olderIds = ByteArray(k * ID)
            val olderSeg = IntArray(k)
            val olderHashSeg = IntArray(k)
            for ((j, s) in olderSorted.withIndex()) {
                olderOwner[j] = rowOfSlot[leaderOf[s]]
                System.arraycopy(ids, s * ID, olderIds, j * ID, ID)
                olderSeg[j] = seg[s]
                olderHashSeg[j] = hashSeg[s]
            }

            // What the last backup check found missing: marked on the row, counted for every copy.
            var lost = 0
            val raw = ByteArray(ID)
            for (id in lostIds) {
                val slot = PackedRows.parseId(id, raw)?.let(::find) ?: continue
                if (slot < 0) continue
                lost++
                val row = rowOfSlot[slot]
                if (row >= 0) outFlags[row] = (outFlags[row].toInt() or LOST).toByte()
            }
            var total = 0L
            for (s in 0 until n) total += size[s]

            val packed = PackedRows(
                rows, n, total, outIds, outTaken, outBytes, outW, outH, outMime, mimeTable.toTypedArray(), outFlags, olderCount, outSeg, outHashSeg, byId,
                names.toTypedArray(), olderOwner, olderIds, olderSeg, olderHashSeg,
                (0 until k).sortedWith { a, b -> PackedRows.compare(olderIds, a * ID, olderIds, b * ID) }.toIntArray(), outFolder, FolderMarks(folderTable.toTypedArray(), privateFolder, privateMarks),
            )
            return Built(packed, stats, lost, deleted)
        }

        private companion object {
            const val REBUILT = 32
        }
    }
}
