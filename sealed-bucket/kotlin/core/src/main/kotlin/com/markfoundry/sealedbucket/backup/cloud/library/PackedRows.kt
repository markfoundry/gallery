package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal

/**
 * The list of the bucket as compact columns (design section 3.1, step 6): **no object per row**. An id is its 32 bytes in one array; the dates, sizes, pixel sizes
 * and the older-copy counts are primitive arrays; the mime types are a handful of shared strings; the flags are one byte a row. A row holds no name (it is read
 * through [LibraryIndex.entry] when asked, from the saved segments): a row remembers which segment its entry was read from, and its folder as a number into the
 * rows' distinct folders, so that a folder marked private while the list is open is private at the very next draw ([isPrivate]). About 84 bytes a row, so
 * 100,000 rows are about 8.5 MB ([memoryBytes]).
 *
 * Sorted by date taken, newest first, rows without a date (0) last, and by id inside a date, so the order does not depend on the order segments were read in.
 * One row is one file: the entries that share a folder, a name, a size and a plaintext hash are folded under the newest ([olderCount]); entries
 * whose bytes differ, or cannot be compared (no hash), are rows of their own, so no photo is hidden behind another that only shares its name.
 */
@SealedBucketInternal
class PackedRows internal constructor(
    override val size: Int,
    override val entryCount: Int,
    override val entryBytes: Long,
    private val ids: ByteArray,
    private val taken: LongArray,
    private val bytes: LongArray,
    private val widths: IntArray,
    private val heights: IntArray,
    private val mimeOf: IntArray,
    private val mimes: Array<String>,
    private val flags: ByteArray,
    private val olders: IntArray,
    private val segs: IntArray,
    private val hashSegs: IntArray,
    private val byId: IntArray,
    /** The segments' names, in the order the bucket listed them: what [segs] point into. */
    internal val segNames: Array<String>,
    /** The older copies, sorted by their row, then newest first. */
    private val olderOwner: IntArray,
    private val olderIds: ByteArray,
    private val olderSegs: IntArray,
    private val olderHashSegs: IntArray,
    /** The older copies in the order of their ids, for [holds]. */
    private val olderById: IntArray,
    /** Each row's folder: a number into [marks]' folders. */
    private val folderOf: IntArray,
    private val marks: FolderMarks,
) : LibraryRows {
    /** Where an entry can be read from: its id, the segment its newest write is in, and the one its plaintext hash came from (-1: none). */
    internal class Where(val id: String, val seg: Int, val hashSeg: Int)

    override fun id(i: Int): String = hex(ids, i * ID)
    override fun takenMs(i: Int): Long = taken[i]
    override fun sizeBytes(i: Int): Long = bytes[i]
    override fun mime(i: Int): String = mimes[mimeOf[i]]
    override fun isVideo(i: Int): Boolean = has(i, VIDEO)
    override fun width(i: Int): Int = widths[i]
    override fun height(i: Int): Int = heights[i]
    /** The backup said so when it ran (v1's `p`), or the row's folder is marked private now. */
    override fun isPrivate(i: Int): Boolean = has(i, PRIVATE) || marks.isMarked(folderOf[i])
    override fun hasThumb(i: Int): Boolean = has(i, THUMB)
    override fun onPhone(i: Int): Boolean = has(i, PHONE)
    override fun lost(i: Int): Boolean = has(i, LOST)
    override fun olderCount(i: Int): Int = olders[i]

    private fun has(i: Int, bit: Int) = flags[i].toInt() and bit != 0

    override fun indexOf(id: String): Int = parseId(id)?.let { find(ids, byId, it) } ?: -1

    /** These rows with exactly the files of [onPhone] (ids) marked as on this phone: a copy that shares every column but the flags. */
    fun withOnPhone(onPhone: Collection<String>): PackedRows {
        val next = flags.copyOf()
        for (i in next.indices) next[i] = (next[i].toInt() and PHONE.inv()).toByte()
        for (id in onPhone) {
            val row = indexOf(id)
            if (row >= 0) next[row] = (next[row].toInt() or PHONE).toByte()
        }
        return PackedRows(size, entryCount, entryBytes, ids, taken, bytes, widths, heights, mimeOf, mimes, next, olders, segs, hashSegs, byId, segNames, olderOwner, olderIds, olderSegs, olderHashSegs, olderById, folderOf, marks)
    }

    /** Where the entry of [id] can be read (a row, or an older copy), or null when this list does not hold it. */
    internal fun where(id: String): Where? {
        val row = indexOf(id)
        if (row >= 0) return Where(id, segs[row], hashSegs[row])
        val raw = parseId(id) ?: return null
        for (k in olderOwner.indices) if (compare(olderIds, k * ID, raw, 0) == 0) return Where(id, olderSegs[k], olderHashSegs[k])
        return null
    }

    /** Whether the list names the id whose 32 bytes are [raw], as a row or as an older copy. */
    internal fun holds(raw: ByteArray): Boolean = find(ids, byId, raw) >= 0 || find(olderIds, olderById, raw) >= 0

    /** Whether every id [other] names (its rows and their older copies) is named here too. */
    internal fun holdsAll(other: PackedRows): Boolean {
        val raw = ByteArray(ID)
        for (packed in arrayOf(other.ids, other.olderIds)) {
            for (at in 0 until packed.size step ID) {
                packed.copyInto(raw, 0, at, at + ID)
                if (!holds(raw)) return false
            }
        }
        return true
    }

    private fun find(packed: ByteArray, order: IntArray, raw: ByteArray): Int {
        var lo = 0
        var hi = order.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = compare(packed, order[mid] * ID, raw, 0)
            if (c == 0) return order[mid]
            if (c < 0) lo = mid + 1 else hi = mid - 1
        }
        return -1
    }

    /** The ids the list has no plaintext hash for, each with its size (such an entry is always a row of its own). */
    internal fun unhashed(): List<Pair<String, Long>> = (0 until size).filter { hashSegs[it] < 0 }.map { id(it) to bytes[it] }

    /** Where the entry of every id of these rows can be read: each row's, then each older copy's. */
    internal fun everyWhere(): List<Where> =
        (0 until size).map { Where(id(it), segs[it], hashSegs[it]) } + olderOwner.indices.map { Where(hex(olderIds, it * ID), olderSegs[it], olderHashSegs[it]) }

    /** The older copies of the file of row [row], newest first. */
    internal fun olderWhere(row: Int): List<Where> {
        var lo = 0
        var hi = olderOwner.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (olderOwner[mid] < row) lo = mid + 1 else hi = mid
        }
        val out = ArrayList<Where>()
        var k = lo
        while (k < olderOwner.size && olderOwner[k] == row) {
            out += Where(hex(olderIds, k * ID), olderSegs[k], olderHashSegs[k])
            k++
        }
        return out
    }

    /** What the columns weigh (arrays and the few shared strings), so a test can hold it to its budget. */
    val memoryBytes: Long
        get() = ids.size + olderIds.size + flags.size + 8L * (taken.size + bytes.size) +
            4L * (widths.size + heights.size + mimeOf.size + olders.size + segs.size + hashSegs.size + byId.size + olderOwner.size + olderSegs.size + olderHashSegs.size + olderById.size + folderOf.size) +
            (mimes.sumOf { 40L + 2 * it.length } + segNames.sumOf { 40L + 2 * it.length }) + marks.memoryBytes

    internal companion object {
        const val ID = CloudFormat.ID_BYTES
        const val PRIVATE = 1
        const val THUMB = 2
        const val VIDEO = 4
        const val LOST = 8
        const val PHONE = 16

        private const val DIGITS = "0123456789abcdef"

        fun hex(bytes: ByteArray, from: Int): String {
            val out = CharArray(2 * ID)
            for (k in 0 until ID) {
                val b = bytes[from + k].toInt() and 0xFF
                out[2 * k] = DIGITS[b ushr 4]
                out[2 * k + 1] = DIGITS[b and 15]
            }
            return String(out)
        }

        /** The 32 bytes of an id of 64 lower-case hex characters (into [into]), or null when [text] is not one. */
        fun parseId(text: String, into: ByteArray = ByteArray(ID)): ByteArray? {
            if (text.length != 2 * ID) return null
            for (k in 0 until ID) {
                val hi = nibble(text[2 * k])
                val lo = nibble(text[2 * k + 1])
                if (hi < 0 || lo < 0) return null
                into[k] = ((hi shl 4) or lo).toByte()
            }
            return into
        }

        private fun nibble(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            else -> -1
        }

        /** The 32 bytes at [a] against the 32 at [b], as unsigned bytes: the order of the ids' hex. */
        fun compare(x: ByteArray, a: Int, y: ByteArray, b: Int): Int {
            for (k in 0 until ID) {
                val d = (x[a + k].toInt() and 0xFF) - (y[b + k].toInt() and 0xFF)
                if (d != 0) return d
            }
            return 0
        }
    }
}

/**
 * Whether a folder of the rows is marked private now (the screens' marks), for [PackedRows.isPrivate]. With [marks] (the set of marked folder keys as it
 * is now, a new set at every change) each folder is looked up once per set and kept until the set changes; without it [marked] is asked at every call
 * (one look-up in the store's set), since an answer could not be told stale. Either way a mark made at any time applies to the next call.
 */
internal class FolderMarks(
    /** The rows' distinct folders, as the entries name them (no file name): what a row's folder number points into. */
    private val folders: Array<String>,
    private val marked: (String) -> Boolean,
    private val marks: (() -> Set<String>)? = null,
) {
    private class Seen(val marks: Set<String>, val answers: BooleanArray)

    @Volatile private var seen: Seen? = null

    fun isMarked(folder: Int): Boolean {
        val source = marks ?: return marked(folders[folder])
        val now = source()
        val s = seen?.takeIf { it.marks === now } ?: Seen(now, BooleanArray(folders.size) { folders[it] in now }).also { seen = it }
        return s.answers[folder]
    }

    val memoryBytes: Long get() = folders.sumOf { 40L + 2 * it.length } + folders.size
}
