package com.markfoundry.sealedbucket.backup.cloud.library

/**
 * How long this phone keeps what was opened from the bucket, and what goes first when there is too much (docs/CLOUD_BACKUP.md section 13.9). One
 * place for the originals ([SealedStore]) and the thumbnails ([ThumbStore]). Pure: no file and no clock of its own, so every rule is tested on a fake
 * clock.
 *
 * - An original is kept until it was last opened plus [KEEP_MS] (24 hours); one **taken in the last 7 days** ([isRecent], judged when asked, not when
 *   it was opened) until it was last opened plus [KEEP_RECENT_MS] (7 days). Once it is no longer of the last week, the 24 hours apply again.
 * - The store holds at most [capFor]: the owner's cap ([CAP_CHOICES], [DEFAULT_CAP]), and never so much that the phone has less than [RESERVE_BYTES]
 *   free. What the store holds already counts as room it may keep, so a store never evicts itself because it filled the space it was allowed.
 * - Over the cap: the expired go first, then the earliest to expire, then the least recently used. **An object open right now never goes.**
 * - A write that does not fit even with every other object gone is not kept ([admit]): it is served from memory and fetched again another time, so one
 *   open 4 GiB video never holds more than the cap, nor eats the last gigabyte of free space.
 * - Thumbnails have no time limit: the least recently used go first, and those **taken in the last 7 days go last** ([thumbsToEvict]), so scrolling
 *   through the last week again costs no read.
 */
object CachePolicy {
    const val HOUR_MS = 3_600_000L
    const val DAY_MS = 24 * HOUR_MS

    /** What was opened is kept this long after it was last opened. */
    const val KEEP_MS = DAY_MS

    /** A photo or video taken this recently is "of the last week". */
    const val RECENT_MS = 7 * DAY_MS

    /** What is of the last week is kept this long after it was last opened. */
    const val KEEP_RECENT_MS = 7 * DAY_MS

    /** Decimal units, as Android's storage settings count them: "2 GB" here is what the phone calls 2 GB. */
    const val MB = 1_000_000L
    const val GB = 1_000_000_000L

    /** Free space the store never takes. */
    const val RESERVE_BYTES = GB

    /** The caps the owner may choose, and the one he starts with. */
    val CAP_CHOICES: List<Long> = listOf(1 * GB, 2 * GB, 5 * GB, 10 * GB)
    const val DEFAULT_CAP = 2 * GB

    /** What the store keeps of one object: its date taken (0: not known), when it was last opened, and the bytes it holds on the phone. */
    data class Kept(val id: String, val takenMs: Long, val lastAccessMs: Long, val bytes: Long)

    /**
     * [bytes] when it is one of [CAP_CHOICES]; the same choice when an earlier build saved it in binary units (n << 30 bytes for n GB); else the
     * default (a value an older or damaged file holds).
     */
    fun capOrDefault(bytes: Long?): Long = bytes?.let { b -> CAP_CHOICES.firstOrNull { it == b || (it / GB) shl 30 == b } } ?: DEFAULT_CAP

    /** Taken in the 7 days before [nowMs] (a date in the future counts: it is never older). A date of 0 is not known: never recent. */
    fun isRecent(takenMs: Long, nowMs: Long): Boolean = takenMs > 0 && nowMs - takenMs < RECENT_MS

    /**
     * When [k] may go: last opened plus 24 hours, or plus 7 days while it is of the last week. A last open after [nowMs] (a clock that ran ahead and was
     * set back) counts as now, so a corrected clock never keeps a copy for weeks; the store also writes the corrected time back ([SealedStore]).
     */
    fun expiresAtMs(k: Kept, nowMs: Long): Long = minOf(k.lastAccessMs, nowMs) + if (isRecent(k.takenMs, nowMs)) KEEP_RECENT_MS else KEEP_MS

    fun isExpired(k: Kept, nowMs: Long): Boolean = nowMs >= expiresAtMs(k, nowMs)

    /** What the store may hold now: the owner's [cap], and never more than leaves [RESERVE_BYTES] free ([savedBytes] count as room it has). */
    fun capFor(cap: Long, savedBytes: Long, freeBytes: Long): Long = minOf(cap, (savedBytes + freeBytes - RESERVE_BYTES).coerceAtLeast(0))

    /** The order objects go in when there is too much: the earliest to expire first, then the least recently opened. */
    fun evictionOrder(nowMs: Long): Comparator<Kept> = compareBy<Kept>({ expiresAtMs(it, nowMs) }, { it.lastAccessMs })

    /**
     * The objects a sweep removes, in order: every expired one, then, while what stays is over [cap], the next in [evictionOrder]. None of [open].
     */
    fun toEvict(kept: Collection<Kept>, open: Set<String>, cap: Long, nowMs: Long): List<String> = removals(kept, open, kept.sumOf { it.bytes }, cap, nowMs)

    /** Every expired object but [open], then others in [evictionOrder] while [total] (less what goes) is over [cap]. */
    private fun removals(kept: Collection<Kept>, open: Set<String>, total: Long, cap: Long, nowMs: Long): List<String> {
        val (expired, alive) = kept.filter { it.id !in open }.partition { isExpired(it, nowMs) }
        var left = total - expired.sumOf { it.bytes }
        val out = expired.sortedWith(evictionOrder(nowMs)).mapTo(ArrayList()) { it.id }
        for (k in alive.sortedWith(evictionOrder(nowMs))) {
            if (left <= cap) break
            out += k.id
            left -= k.bytes
        }
        return out
    }

    /** What a write of [incoming] bytes needs: the objects to remove first ([evict], in order), or [admitted] false (nothing is removed then). */
    data class Admit(val admitted: Boolean, val evict: List<String>)

    /**
     * Whether [incoming] more bytes may be kept under [cap] (the cap of [capFor], so the free space is asked at every write, not only at a sweep): the
     * expired go first, then others in [evictionOrder] until it fits. When it does not fit even with everything but [open] gone, it is not kept and
     * nothing is removed for it.
     */
    fun admit(incoming: Long, kept: Collection<Kept>, open: Set<String>, cap: Long, nowMs: Long): Admit {
        val pinned = kept.filter { it.id in open }.sumOf { it.bytes }
        if (incoming < 0 || pinned + incoming > cap) return Admit(false, emptyList())
        return Admit(true, removals(kept, open, kept.sumOf { it.bytes } + incoming, cap, nowMs))
    }

    /** Thumbnails, in the order they go: the least recently used of those not of the last week, then the least recently used of the last week. */
    fun thumbOrder(nowMs: Long): Comparator<Kept> = compareBy<Kept>({ if (isRecent(it.takenMs, nowMs)) 1 else 0 }, { it.lastAccessMs })

    /** The thumbnails a trim removes so that at most [goal] bytes stay, in [thumbOrder]. */
    fun thumbsToEvict(kept: Collection<Kept>, goal: Long, nowMs: Long): List<String> {
        var total = kept.sumOf { it.bytes }
        val out = ArrayList<String>()
        for (k in kept.sortedWith(thumbOrder(nowMs))) {
            if (total <= goal) break
            out += k.id
            total -= k.bytes
        }
        return out
    }
}
