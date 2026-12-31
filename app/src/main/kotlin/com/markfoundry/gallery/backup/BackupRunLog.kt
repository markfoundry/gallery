package com.markfoundry.gallery.backup

import com.markfoundry.gallery.perf.Reason
import com.markfoundry.sealedbucket.backup.BackupRunNotes
import com.markfoundry.sealedbucket.backup.PauseKind
import com.markfoundry.sealedbucket.backup.UploadSlots
import java.util.Locale

/**
 * The lines one backup run writes, apart from Android so each is a unit test ([BackupRunLogTest]): the start (what is planned, the network,
 * the charger), a heartbeat a minute while it goes, the files worth a line, why it paused, and the closing numbers. Counts, ids, seconds,
 * sizes and reasons only: never a name, a path, a key or the bucket. [log] is one line to the log; [clock] is milliseconds that only go up.
 *
 * A line for every file would wrap the log's two megabytes in a night (tens of thousands of photos), so a file gets its own line only when
 * it is big (a video: [UploadSlots.SMALL_BELOW] or more), did not copy, or took [SLOW_SECONDS] or more; the others are counted in the heartbeat.
 */
internal class BackupRunLog(
    private val log: (String) -> Unit,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** The memory numbers of the last reading ([com.markfoundry.gallery.perf.MemoryPolicy.describe]), for a pause for memory. */
    private val memory: () -> String? = { null },
    private val network: String = "unknown",
    private val charging: Boolean? = null,
    private val auto: Boolean = false,
    /** WorkManager's stop reason while it has stopped the work, else null: a pause it caused is told as such, like the closing line. */
    private val systemStop: () -> Int? = { null },
) {
    private val startedAt = clock()
    private var beatAt = startedAt
    private var beatBytes = 0L
    private var totalBytes = 0L
    private var smallCopied = 0
    private var bigCopied = 0

    /** The uploads at once the log last said, when, and what the engine last told ([uploadsLimit]): a change is a line at most once a [LIMIT_MS]. */
    private var limitSaid = 0
    private var limitSaidAt = Long.MIN_VALUE
    private var limitNow = 0
    private var limitUsual = 0

    /** What the pacer last said when it ended the run (the phone's state); null when it never did, or the end was a Stop or the Vault hold. */
    var lastPause: Reason? = null
        private set

    fun planned(files: Int, bytes: Long, uploads: Int) {
        totalBytes = bytes
        limitSaid = uploads
        limitNow = uploads
        limitUsual = uploads
        // Planning (a bucket's index can take minutes to read) is not copying: the first speed counts from here.
        beatAt = clock()
        beatBytes = 0
        log("run: start files=$files mb=${mb(bytes)} uploads=$uploads network=$network charging=${yesNo(charging)} auto=${yesNo(auto)}")
    }

    /**
     * The host's limit on the uploads at once changed ([allowed] of [usual]). The line comes at once if none was written in the last [LIMIT_MS], else
     * with the next [heartbeat] after that: a reading that flaps writes a line a minute at most, and the last state is still said.
     */
    fun uploadsLimit(allowed: Int, usual: Int) {
        limitNow = allowed
        limitUsual = usual
        sayLimit()
    }

    private fun sayLimit(atTheEnd: Boolean = false) {
        if (limitNow == limitSaid) return
        val now = clock()
        if (!atTheEnd && limitSaidAt != Long.MIN_VALUE && now - limitSaidAt < LIMIT_MS) return
        limitSaid = limitNow
        limitSaidAt = now
        log("uploads: limit=$limitNow of $limitUsual${memory()?.let { " $it" }.orEmpty()}")
    }

    fun heartbeat(done: Int, total: Int, bytesDone: Long, inFlight: Int) {
        sayLimit()
        val now = clock()
        val ms = now - beatAt
        if (ms < BEAT_MS) return
        val rate = (bytesDone - beatBytes).coerceAtLeast(0) / 1_000_000.0 / (ms / 1000.0)
        beatAt = now
        beatBytes = bytesDone
        log("heartbeat: done=$done/$total mb=${mb(bytesDone)}/${mb(totalBytes)} avg=${rate(rate)} inflight=$inFlight small=$smallCopied big=$bigCopied")
    }

    private class Stopped(val id: Long, val sizeBytes: Long, val seconds: Long, val atMs: Long)

    private val stopped = java.util.concurrent.CopyOnWriteArrayList<Stopped>()

    /** When a file that was not stopped last ended (copied, failed, there already): until then the line was shared with it. */
    private val lastOtherEndMs = java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE)

    /**
     * The files the run was stopped in: what [BigFiles] counts after a slice. Each with the seconds it was in flight and, of those, the
     * seconds up to the stop in which **no other upload was in flight**: counted from the end of the last file that ended before it, and
     * none at all when another file was stopped with it (that one was in flight to the end). Filled from the upload threads.
     */
    val cut: List<BigFiles.Cut>
        get() = stopped.map { c ->
            val beside = stopped.filter { it !== c }.maxOfOrNull { it.atMs } ?: Long.MIN_VALUE
            val shared = maxOf(lastOtherEndMs.get(), beside)
            val alone = if (shared == Long.MIN_VALUE) c.seconds else ((c.atMs - shared) / 1000).coerceIn(0, c.seconds)
            BigFiles.Cut(c.id, c.sizeBytes, c.seconds, alone)
        }

    /** The ids the run copied. */
    val copiedIds: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun fileEnded(id: Long, sizeBytes: Long, seconds: Long, outcome: String) {
        val now = clock()
        if (outcome == BackupRunNotes.FILE_STOPPED) stopped += Stopped(id, sizeBytes, seconds, now) else lastOtherEndMs.accumulateAndGet(now, ::maxOf)
        if (outcome == BackupRunNotes.FILE_COPIED) copiedIds += id
        val small = sizeBytes < UploadSlots.SMALL_BELOW
        val ok = outcome == BackupRunNotes.FILE_COPIED || outcome == BackupRunNotes.FILE_ALREADY
        if (ok) if (small) smallCopied++ else bigCopied++
        if (small && ok && seconds < SLOW_SECONDS) return
        log("file: id=$id size=${if (small) "small" else "big"} mb=${mb(sizeBytes)} seconds=$seconds outcome=$outcome")
    }

    /** The run ended at a file boundary: [reason] is the pacer's (the phone's state), else [held] is the Vault hold, else it was a Stop. */
    fun paused(reason: Reason?, held: Boolean) {
        lastPause = reason
        log("pause: ${BackupWhy.pauseText(reason, held, systemStop(), memory)}")
    }

    /**
     * What the engine is told to write to ([BackupControl.notes]) for a run whose pacer says why it paused in [reason]. The engine knows only the
     * kind of a pause ([PacerPause]); the line says the pacer's own reason, read when the engine reports that the pacer paused the run.
     */
    fun notes(reason: () -> Reason?): BackupRunNotes = object : BackupRunNotes {
        override fun planned(files: Int, bytes: Long, uploads: Int) = this@BackupRunLog.planned(files, bytes, uploads)
        override fun heartbeat(done: Int, total: Int, bytesDone: Long, inFlight: Int) = this@BackupRunLog.heartbeat(done, total, bytesDone, inFlight)
        override fun fileEnded(id: Long, sizeBytes: Long, seconds: Long, outcome: String) = this@BackupRunLog.fileEnded(id, sizeBytes, seconds, outcome)
        override fun uploadsLimit(allowed: Int, usual: Int) = this@BackupRunLog.uploadsLimit(allowed, usual)
        override fun paused(kind: PauseKind?, held: Boolean) = this@BackupRunLog.paused(kind?.let { reason() }, held)
    }

    /** The closing numbers for the run's last line: how long, how many bytes it copied and the average speed over the whole run. */
    fun closing(bytes: Long): String {
        // A limit change the minute held back is said before the last line, so the log ends on the state the run really had.
        sayLimit(atTheEnd = true)
        val seconds = ((clock() - startedAt) / 1000).coerceAtLeast(0)
        val rate = if (seconds > 0) bytes / 1_000_000.0 / seconds else 0.0
        return "elapsed=${seconds}s mb=${mb(bytes)} avg=${rate(rate)}"
    }

    private fun mb(bytes: Long): Long = bytes / 1_000_000

    private fun rate(mbPerSecond: Double): String = String.format(Locale.ROOT, "%.1fMB/s", mbPerSecond)

    private fun yesNo(on: Boolean?): String = when (on) {
        true -> "yes"
        false -> "no"
        null -> "unknown"
    }

    internal companion object {
        const val BEAT_MS = 60_000L
        const val SLOW_SECONDS = 30L

        /** The uploads limit is a line at most this often. */
        const val LIMIT_MS = 60_000L
    }
}
