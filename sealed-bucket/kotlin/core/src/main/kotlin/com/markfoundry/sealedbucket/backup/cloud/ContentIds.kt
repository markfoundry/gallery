package com.markfoundry.sealedbucket.backup.cloud

/**
 * What the bucket's index says each content is stored as (spec/DEDUP.md section 3): the SHA-256 of a file's bytes, the id of an object
 * that holds them, and its size. Packed and sorted by hash, then id (72 bytes an entry: 100,000 files are about 7 MB), and read-only once
 * built, so the uploads of a run share it. An entry the index has no hash for never matches by hash: it is kept apart, by its size
 * ([unhashed]), for a run that reads such an object back to learn what it holds.
 */
@SealedBucketInternal
class ContentIds private constructor(private val shas: ByteArray, private val ids: ByteArray, private val sizes: LongArray, private val bare: Map<Long, List<String>>) {
    val size: Int get() = sizes.size

    /** The ids of the objects of exactly [size] bytes of content that the index has no hash for, the smallest id first; none when there is none. */
    fun unhashed(size: Long): List<String> = bare[size].orEmpty()

    /** The objects whose content hashes to [sha256] (64 lower-case hex), as (id, size), the smallest id first; none when the index has none. */
    fun holders(sha256: String): List<Pair<String, Long>> {
        val want = CloudKeys.fromHex(sha256)?.takeIf { it.size == BYTES } ?: return emptyList()
        var lo = 0
        var hi = size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compare(shas, mid, want, 0) < 0) lo = mid + 1 else hi = mid
        }
        val out = ArrayList<Pair<String, Long>>(1)
        var i = lo
        while (i < size && compare(shas, i, want, 0) == 0) {
            out += CloudKeys.hex(ids.copyOfRange(i * BYTES, (i + 1) * BYTES)) to sizes[i]
            i++
        }
        return out
    }

    /** Collects entries in any order; [build] sorts them. An entry whose hash or id is not 64 lower-case hex is left out. */
    class Builder {
        private var shas = ByteArray(START * BYTES)
        private var ids = ByteArray(START * BYTES)
        private var sizes = LongArray(START)
        private var n = 0
        private val bare = HashMap<Long, MutableList<String>>()

        /** An entry with no hash: found only by its size. An id that is not 64 lower-case hex is left out. */
        fun addUnhashed(id: String, size: Long) {
            if (CloudKeys.fromHex(id)?.size == BYTES) bare.getOrPut(size) { ArrayList(1) }.add(id)
        }

        fun add(sha256: String, id: String, size: Long) {
            val sha = CloudKeys.fromHex(sha256)?.takeIf { it.size == BYTES } ?: return
            val raw = CloudKeys.fromHex(id)?.takeIf { it.size == BYTES } ?: return
            if (n == sizes.size) {
                shas = shas.copyOf(2 * shas.size)
                ids = ids.copyOf(2 * ids.size)
                sizes = sizes.copyOf(2 * sizes.size)
            }
            System.arraycopy(sha, 0, shas, n * BYTES, BYTES)
            System.arraycopy(raw, 0, ids, n * BYTES, BYTES)
            sizes[n++] = size
        }

        fun build(): ContentIds {
            val order = (0 until n).sortedWith { a, b -> compare(shas, a, shas, b * BYTES).takeIf { it != 0 } ?: compare(ids, a, ids, b * BYTES) }
            val s = ByteArray(n * BYTES)
            val d = ByteArray(n * BYTES)
            val z = LongArray(n)
            order.forEachIndexed { to, from ->
                System.arraycopy(shas, from * BYTES, s, to * BYTES, BYTES)
                System.arraycopy(ids, from * BYTES, d, to * BYTES, BYTES)
                z[to] = sizes[from]
            }
            return ContentIds(s, d, z, bare.mapValues { it.value.sorted() })
        }
    }

    private companion object {
        const val BYTES = 32
        const val START = 256

        /** Entry [i] of [packed] against the 32 bytes of [other] at [at], as unsigned bytes (the order of their hex). */
        fun compare(packed: ByteArray, i: Int, other: ByteArray, at: Int): Int {
            for (k in 0 until BYTES) {
                val d = (packed[i * BYTES + k].toInt() and 0xFF) - (other[at + k].toInt() and 0xFF)
                if (d != 0) return d
            }
            return 0
        }
    }
}
