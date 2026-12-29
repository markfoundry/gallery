package com.markfoundry.gallery.backup

import com.markfoundry.gallery.perf.Reason
import java.util.Locale

/**
 * What the engine tells about a run besides its progress, for the log (docs/CLOUD_BACKUP.md 13.15). Every method has an empty default: a
 * run with no log ([None]) costs nothing. Called from the run's own thread only.
 */
interface BackupRunNotes {
    /** The plan is made: [files] to copy, [bytes] of them, at most [uploads] at once (1 for a drive). */
    fun planned(files: Int, bytes: Long, uploads: Int) = Unit

    /** How far the run is: asked often (a poll of the uploads, each file end), says something at most once a minute. */
    fun heartbeat(done: Int, total: Int, bytesDone: Long, inFlight: Int) = Unit

    /** The run ends at a file boundary: [reason] is what the pacer said (the phone's state), else [held] is the Vault hold, else it was a Stop. */
    fun paused(reason: Reason?, held: Boolean) = Unit

    /** One file of the run ended: the library [id], its size, how long it took, and how it ended ([FILE_COPIED], [FILE_ALREADY], [FILE_FAILED], ...). */
    fun fileEnded(id: Long, sizeBytes: Long, seconds: Long, outcome: String) = Unit

    companion object {
        const val FILE_COPIED = "copied"
        const val FILE_ALREADY = "already_there"
        const val FILE_FAILED = "failed"
        const val FILE_TOO_BIG = "too_big"
        const val FILE_STOPPED = "stopped"
        const val FILE_ERROR = "error"
    }

    object None : BackupRunNotes
}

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
) : BackupRunNotes {
    private val startedAt = clock()
    private var beatAt = startedAt
    private var beatBytes = 0L
    private var totalBytes = 0L
    private var smallCopied = 0
    private var bigCopied = 0

    /** What the pacer last said when it ended the run (the phone's state); null when it never did, or the end was a Stop or the Vault hold. */
    var lastPause: Reason? = null
        private set

    override fun planned(files: Int, bytes: Long, uploads: Int) {
        totalBytes = bytes
        // Planning (a bucket's index can take minutes to read) is not copying: the first speed counts from here.
        beatAt = clock()
        beatBytes = 0
        log("run: start files=$files mb=${mb(bytes)} uploads=$uploads network=$network charging=${yesNo(charging)} auto=${yesNo(auto)}")
    }

    override fun heartbeat(done: Int, total: Int, bytesDone: Long, inFlight: Int) {
        val now = clock()
        val ms = now - beatAt
        if (ms < BEAT_MS) return
        val rate = (bytesDone - beatBytes).coerceAtLeast(0) / 1_000_000.0 / (ms / 1000.0)
        beatAt = now
        beatBytes = bytesDone
        log("heartbeat: done=$done/$total mb=${mb(bytesDone)}/${mb(totalBytes)} avg=${rate(rate)} inflight=$inFlight small=$smallCopied big=$bigCopied")
    }

    override fun fileEnded(id: Long, sizeBytes: Long, seconds: Long, outcome: String) {
        val small = sizeBytes < UploadSlots.SMALL_BELOW
        val ok = outcome == BackupRunNotes.FILE_COPIED || outcome == BackupRunNotes.FILE_ALREADY
        if (ok) if (small) smallCopied++ else bigCopied++
        if (small && ok && seconds < SLOW_SECONDS) return
        log("file: id=$id size=${if (small) "small" else "big"} mb=${mb(sizeBytes)} seconds=$seconds outcome=$outcome")
    }

    override fun paused(reason: Reason?, held: Boolean) {
        lastPause = reason
        log("pause: ${BackupWhy.pauseText(reason, held, systemStop(), memory)}")
    }

    /** The closing numbers for the run's last line: how long, how many bytes it copied and the average speed over the whole run. */
    fun closing(bytes: Long): String {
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
    }
}
