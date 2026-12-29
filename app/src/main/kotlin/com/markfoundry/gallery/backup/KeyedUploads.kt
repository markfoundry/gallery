package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.BackupSource
import com.markfoundry.gallery.perf.Reason
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLongArray

/** What a run has counted so far. Written by the run's own thread only. */
internal class Tally {
    var copied = 0
    var already = 0
    var failed = 0
    var skipped = 0
    var bytes = 0L
    var done = 0
}

/** How one try to copy a file ended. */
internal sealed interface Attempt {
    data class Copied(val bytes: Long) : Attempt
    data object Failed : Attempt
    data object Stopped : Attempt
    data object Held : Attempt
    data object TooBig : Attempt
}

/**
 * The files of a run to a [KeyedTarget], up to [KeyedTarget.uploadsAtOnce] at once, in the order [UploadSlots] gives (docs/CLOUD_BACKUP.md 13.11).
 * Each upload runs on a thread of its own and only reads the phone and talks to the target ([KeyedTarget.alreadyHas], then [copy]). The run's own
 * thread, the one that calls [run], alone writes the ledger ([record], [leaveAlone]), counts into [tally], reports and asks the pacer
 * ([BackupControl.between]) after each file. The first end decides the run's ending and halts the uploads still in flight; [run] returns (or throws
 * what ended the run, for the engine to word) only once every upload has ended, and an upload that finished meanwhile is still recorded. A pause of
 * the pacer for the battery or the charger is no such end: no file starts after it, and the ones in flight finish.
 */
internal class KeyedUploads(
    private val target: KeyedTarget,
    private val control: BackupControl,
    private val tally: Tally,
    /** Progress: the file named, and the bytes the uploads in flight have read so far. */
    private val report: (String, Long) -> Unit,
    /** One file, tried as the engine tries one: with the control the uploads share, a read buffer of the upload's own, and its bytes so far. */
    private val copy: (BackupSource, BackupControl, ByteArray, (Long) -> Unit) -> Attempt,
    private val record: (BackupSource) -> Unit,
    private val leaveAlone: (BackupSource) -> Unit,
    private val chunk: Int,
    /** How often the run's thread looks at the uploads' bytes while it waits for one to end. */
    private val pollMs: Long = POLL_MS,
    /** How the uploads' threads are made: daemon threads named [THREAD_NAME]. */
    private val threads: ThreadFactory = ThreadFactory { r -> Thread(r, THREAD_NAME).apply { isDaemon = true } },
    /** Milliseconds that only go up: how long each file took, for the log ([BackupControl.notes]). */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class Ended(val index: Int, val slot: Int, val there: Boolean = false, val attempt: Attempt? = null, val error: Throwable? = null)

    /** The run is ending: each upload in flight ends at its next chunk, and the target's requests at their next slice ([KeyedTarget.halt]). */
    @Volatile private var halted = false

    /**
     * The pacer said to leave the phone alone for its battery (battery saver, a low battery, unplugged with "Only while charging"): no file starts
     * any more, and the ones in flight finish, as a started file always did one at a time (cut, a long video would start again from its first
     * byte next run). A hot phone or one short of memory is not left with uploads running: those pauses end them.
     */
    private var paused = false

    /** A file this size or more failed for its size: every bigger one is left alone without a try (as one at a time). */
    @Volatile private var tooBigFrom = Long.MAX_VALUE

    private var end: BackupEnd? = null
    private var failure: Throwable? = null

    /** When each file in flight was handed to a thread, by its plan position (the run's own thread only). */
    private val startedAt = HashMap<Int, Long>()

    fun run(sources: List<BackupSource>): BackupEnd {
        val n = target.uploadsAtOnce.coerceIn(1, UploadSlots.MAX)
        val slots = UploadSlots(n, target.uploadMemoryBudget)
        sources.forEachIndexed { i, s -> slots.add(i, s.sizeBytes, target.uploadMemory(s)) }
        val ended = LinkedBlockingQueue<Ended>()
        val free = ArrayDeque((0 until n).toList())
        val buffers = arrayOfNulls<ByteArray>(n)
        val partial = AtomicLongArray(n)
        val shared = BackupControl(stop = { halted || control.stop() }, hold = control.hold)
        val pool = Executors.newFixedThreadPool(n, threads)
        var inFlight = 0
        var current = ""
        var reported = 0L

        fun inFlightBytes(): Long = (0 until n).sumOf { partial.get(it) }

        fun work(index: Int, slot: Int, s: BackupSource): Ended = try {
            when {
                target.alreadyHas(s) -> Ended(index, slot, there = true)
                s.sizeBytes >= tooBigFrom -> Ended(index, slot, attempt = Attempt.TooBig)
                else -> {
                    val buffer = buffers[slot] ?: ByteArray(chunk).also { buffers[slot] = it }
                    Ended(index, slot, attempt = copy(s, shared, buffer) { bytes -> partial.set(slot, bytes) })
                }
            }
        } catch (t: Throwable) {
            Ended(index, slot, error = t)
        }

        // A file is the unit of work: counted, reported, and then the pacer is asked (but not after the last one).
        fun counted(s: BackupSource, block: () -> Unit) {
            block()
            tally.done++
            current = s.name
            report(s.name, inFlightBytes())
            if (end == null && failure == null && !paused && tally.done < sources.size && !control.between()) {
                val why = control.pausedFor()
                val held = control.hold()
                control.notes.paused(why, held)
                when {
                    why in LET_FINISH -> paused = true
                    held -> endWith(BackupEnd.VaultImportOpen)
                    else -> endWith(BackupEnd.Stopped)
                }
            }
        }

        fun handle(e: Ended) {
            inFlight--
            free.addLast(e.slot)
            slots.ended(e.index)
            partial.set(e.slot, 0)
            val s = sources[e.index]
            val seconds = ((clock() - (startedAt.remove(e.index) ?: clock())) / 1000).coerceAtLeast(0)
            fun noted(outcome: String) = control.notes.fileEnded(s.mediaId, s.sizeBytes, seconds, outcome)
            if (e.error != null) {
                noted(BackupRunNotes.FILE_ERROR)
                return fail(e.error)
            }
            if (e.there) {
                // Found by its id at the destination (a lost ledger, or a kill before the ledger write): recorded, not written again.
                noted(BackupRunNotes.FILE_ALREADY)
                return counted(s) {
                    record(s)
                    tally.already++
                }
            }
            when (val a = checkNotNull(e.attempt)) {
                is Attempt.Copied -> counted(s) {
                    noted(BackupRunNotes.FILE_COPIED)
                    record(s)
                    tally.copied++
                    tally.bytes += a.bytes
                }
                Attempt.Failed -> counted(s) {
                    noted(BackupRunNotes.FILE_FAILED)
                    tally.failed++
                }
                Attempt.TooBig -> counted(s) {
                    noted(BackupRunNotes.FILE_TOO_BIG)
                    tooBigFrom = minOf(tooBigFrom, s.sizeBytes)
                    leaveAlone(s)
                }
                Attempt.Stopped -> {
                    noted(BackupRunNotes.FILE_STOPPED)
                    endWith(BackupEnd.Stopped)
                }
                Attempt.Held -> {
                    noted(BackupRunNotes.FILE_STOPPED)
                    endWith(BackupEnd.VaultImportOpen)
                }
            }
        }

        fun dispatch() {
            while (end == null && failure == null) {
                if (control.hold()) return endWith(BackupEnd.VaultImportOpen)
                if (control.stop()) return endWith(BackupEnd.Stopped)
                if (paused) return
                val index = slots.take() ?: return
                val slot = free.removeFirst()
                val s = sources[index]
                startedAt[index] = clock()
                try {
                    pool.execute { ended.put(work(index, slot, s)) }
                } catch (t: Throwable) {
                    // No thread for it (a phone out of memory): it never started, so the run waits for no answer from it.
                    slots.ended(index)
                    free.addFirst(slot)
                    throw t
                }
                inFlight++
            }
        }

        try {
            while (true) {
                dispatch()
                if (inFlight == 0) break
                val e = ended.poll(pollMs, TimeUnit.MILLISECONDS)
                if (e != null) {
                    handle(e)
                } else {
                    // A long file still moves the bar: what the uploads read so far, at the pace of the poll.
                    val bytes = inFlightBytes()
                    if (bytes != reported) {
                        reported = bytes
                        report(current, bytes)
                    }
                }
                // The poll runs on while uploads stall, so a minute of nothing moving is still a line (the heartbeat asks the clock itself).
                control.notes.heartbeat(tally.done, sources.size, tally.bytes + inFlightBytes(), inFlight)
            }
        } catch (t: Throwable) {
            fail(t)
        } finally {
            // Nothing of the run outlives it: what is still in flight is halted, waited for, and counted.
            var interrupted = false
            while (inFlight > 0) {
                val e = try {
                    ended.take()
                } catch (_: InterruptedException) {
                    interrupted = true
                    continue
                }
                try {
                    handle(e)
                } catch (t: Throwable) {
                    fail(t)
                }
            }
            pool.shutdown()
            while (true) {
                try {
                    if (pool.awaitTermination(1, TimeUnit.SECONDS)) break
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            // The end of the run (the last segment of the index) still reaches the destination.
            if (halted) target.halt(false)
            if (interrupted) Thread.currentThread().interrupt()
        }
        failure?.let { throw it }
        return end ?: if (paused && tally.done < sources.size) BackupEnd.Stopped else BackupEnd.Complete
    }

    private fun stopAll() {
        if (halted) return
        halted = true
        target.halt(true)
    }

    private fun endWith(e: BackupEnd) {
        if (end == null && failure == null) end = e
        stopAll()
    }

    /**
     * The first end decides: a later one is mostly what halting the others made of them (a stop, a request cut short). A fault that is not one of
     * the run's endings (a bug, a process that is going) is passed on whatever came first, as one at a time would.
     */
    private fun fail(t: Throwable) {
        if (end == null && failure == null || unexpected(t) && failure?.let(::unexpected) != true) failure = t
        stopAll()
    }

    private fun unexpected(t: Throwable) = t !is IOException && t !is LedgerFull

    private companion object {
        const val POLL_MS = 1_000L

        /** The pauses whose uploads in flight may finish: they ask for the battery, not for a phone that is hot or short of memory. */
        val LET_FINISH = setOf(Reason.BATTERY_SAVER, Reason.LOW_BATTERY, Reason.NOT_CHARGING)
        const val THREAD_NAME = "backup-upload"
    }
}
