package com.markfoundry.sealedbucket.backup

/**
 * Which waiting file may start uploading now (docs/CLOUD_BACKUP.md 13.11). Pure: [KeyedUploads] adds every file in the plan's order, asks
 * [take] whenever a slot may be free, and says when a file [ended].
 *
 * - At most [slots] files at once, or fewer when [take] is given a limit (the host narrows the uploads while the phone asks for it: a limit
 *   under one is one, and one over [slots] changes nothing). The lane rule below counts the narrowed slots.
 * - A file under [smallBelow] is small. With two slots or more and a small file waiting, big files hold at most `slots - 1`: the last slot
 *   is the small files' lane, so long videos never hold up the photos behind them. Each kind keeps the plan's order, and of the two the
 *   earlier goes first.
 * - What the files in flight hold in memory stays within [memoryBudget]: a file that does not fit waits, except that a file always starts
 *   when nothing runs, and a small one when no other small one runs.
 */
class UploadSlots internal constructor(private val slots: Int, private val memoryBudget: Long, private val smallBelow: Long = SMALL_BELOW) {
    private class Waiting(val index: Int, val small: Boolean, val memory: Long)

    private val small = ArrayDeque<Waiting>()
    private val big = ArrayDeque<Waiting>()
    private val running = HashMap<Int, Waiting>()
    private var held = 0L
    private var smallRunning = 0

    /** Adds the file at plan position [index], of [size] bytes, that holds [memory] while it uploads. In the plan's order. */
    fun add(index: Int, size: Long, memory: Long) {
        val w = Waiting(index, size < smallBelow, memory)
        (if (w.small) small else big).addLast(w)
    }

    /**
     * The file at plan position [index] waits again, in the plan's order among the files of its kind: it gave its slot back to wait for an identical file
     * in flight (docs/CLOUD_BACKUP.md 13.14), which has ended.
     */
    fun putBack(index: Int, size: Long, memory: Long) {
        val w = Waiting(index, size < smallBelow, memory)
        val lane = if (w.small) small else big
        val at = lane.indexOfFirst { it.index > index }
        if (at < 0) lane.addLast(w) else lane.add(at, w)
    }

    /** True while a file waits to start (not counting the ones in flight). */
    internal fun hasWaiting(): Boolean = small.isNotEmpty() || big.isNotEmpty()

    /**
     * The plan position of the file to start now (counted as running from now), or null when none may start. [limit]: at most this many at once,
     * now. [bigLimit]: of those, at most this many big files; the small files' lanes are not counted by it. **Under one: big files go alone**,
     * one at a time and only when nothing else is in flight and no small file waits, so every small file goes first and a big one then has the
     * line to itself.
     */
    fun take(limit: Int = slots, bigLimit: Int = Int.MAX_VALUE): Int? {
        val open = limit.coerceIn(1, slots)
        if (running.size >= open) return null
        val s = small.firstOrNull()
        val b = big.firstOrNull()
        val order = if (s != null && b != null && b.index < s.index) listOf(b, s) else listOfNotNull(s, b)
        val w = order.firstOrNull { fits(it, open, bigLimit) } ?: return null
        (if (w.small) small else big).removeFirst()
        running[w.index] = w
        held += w.memory
        if (w.small) smallRunning++
        return w.index
    }

    private fun fits(w: Waiting, open: Int, bigLimit: Int): Boolean {
        if (!w.small && bigLimit < 1) return running.isEmpty() && small.isEmpty()
        if (running.isEmpty()) return true
        val withinBudget = held + w.memory <= memoryBudget
        if (w.small) return withinBudget || smallRunning == 0
        val bigSlots = minOf(bigLimit, if (open >= 2 && small.isNotEmpty()) open - 1 else open)
        return running.size - smallRunning < bigSlots && withinBudget
    }

    /** The file at plan position [index] is done with its slot (copied, failed or stopped). */
    fun ended(index: Int) {
        val w = running.remove(index) ?: return
        held -= w.memory
        if (w.small) smallRunning--
    }

    companion object {
        /** Never more uploads at once than this, whatever is asked. */
        const val MAX = 4

        /** Every photo a phone camera writes as JPEG or HEIC, and clips of a few seconds: at most four parts, under half a minute at 10 Mbit/s up. */
        const val SMALL_BELOW = 32L * 1024 * 1024
    }
}
