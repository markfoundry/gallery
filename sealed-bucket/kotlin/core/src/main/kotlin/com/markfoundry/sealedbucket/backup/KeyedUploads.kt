package com.markfoundry.sealedbucket.backup

import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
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

    /** Files not uploaded because the destination held their bytes already (spec/DEDUP.md), and their size. */
    var duplicates = 0
    var duplicateBytes = 0L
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
 * The files of a run to a [KeyedTarget], up to [KeyedTarget.uploadsAtOnce] at once (fewer while [BackupControl.uploadsAllowed] says so), in the order
 * [UploadSlots] gives (docs/CLOUD_BACKUP.md 13.11).
 * Each upload runs on a thread of its own and only reads the phone and talks to the target ([KeyedTarget.alreadyHas], then [copy]). The run's own
 * thread, the one that calls [run], alone writes the ledger ([record], [leaveAlone]), counts into [tally], reports and asks the pacer
 * ([BackupControl.between]) after each file. The first end decides the run's ending and halts the uploads still in flight; [run] returns (or throws
 * what ended the run, for the engine to word) only once every upload has ended, and an upload that finished meanwhile is still recorded. A pause
 * that is [PauseKind.LET_UPLOADS_FINISH] is no such end: no file starts after it, and the ones in flight finish.
 *
 * With a [hasher] (docs/CLOUD_BACKUP.md 13.14), each upload first hashes its file on its own thread, after [KeyedTarget.alreadyHas] and before
 * anything is sent, and asks [KeyedTarget.holderOf]: a file the destination holds already is recorded as a duplicate of that object
 * ([recordDuplicate]) and nothing is uploaded. A file whose twin (the same hash) is in flight gives its slot back and waits off the slots until the twin
 * ends, then goes again in the plan's order and finds the twin's object, or is uploaded if the twin was not.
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
    /** Null: no file is hashed, and every one is uploaded as before. */
    private val hasher: ContentHasher? = null,
    /** [source] is recorded as held by the object at the ledger path given. */
    private val recordDuplicate: (BackupSource, String) -> Unit = { _, _ -> },
    /** Milliseconds that only go up: how long each file took, for the log ([BackupControl.notes]). */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /**
     * How one file's turn in a slot ended. [holder]: a duplicate of that object. [waitFor]: its twin of that hash is in flight. [claimed]: the hash
     * this file uploads for, which its twins wait on.
     */
    private class Ended(
        val index: Int,
        val slot: Int,
        val there: Boolean = false,
        val attempt: Attempt? = null,
        val error: Throwable? = null,
        val holder: String? = null,
        val waitFor: String? = null,
        val claimed: String? = null,
    )

    /** The hashes uploads in flight claimed, to the plan position of the file that uploads them. Claimed on the uploads' threads, let go on the run's. */
    private val claims = ConcurrentHashMap<String, Int>()

    /** Files that gave their slot back to wait for the twin that claimed their hash (the run's thread only). */
    private val waiting = HashMap<String, MutableList<Int>>()

    /** The run is ending: each upload in flight ends at its next chunk, and the target's requests at their next slice ([KeyedTarget.halt]). */
    @Volatile private var halted = false

    /** The host paused the run with [PauseKind.LET_UPLOADS_FINISH]: no file starts any more, and the ones in flight finish, as a started file always did one at a time. */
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
        val hashBuffers = arrayOfNulls<ByteArray>(n)
        val partial = AtomicLongArray(n)
        val shared = BackupControl(stop = { halted || control.stop() }, hold = control.hold)
        val pool = Executors.newFixedThreadPool(n, threads)
        var inFlight = 0
        var current = ""
        var reported = 0L

        // The host's limit may go down at any time but goes up only where the pacer was asked: at the start, and right after a file's end for which it
        // said to go on. A limit that rose between two file ends would start files that no pause check looked at (a long video holds the one lane while
        // the phone gets hot, or its battery low), and the ones in flight above a pause are not ended by it.
        var approved = control.uploadsAllowed()
        var announced = n
        fun allowedNow(): Int {
            val now = minOf(control.uploadsAllowed(), approved).coerceIn(1, n)
            if (now != announced) {
                announced = now
                control.notes.uploadsLimit(now, n)
            }
            return now
        }

        fun inFlightBytes(): Long = (0 until n).sumOf { partial.get(it) }

        fun work(index: Int, slot: Int, s: BackupSource): Ended {
            var claimed: String? = null
            return try {
                when {
                    target.alreadyHas(s) -> Ended(index, slot, there = true)
                    s.sizeBytes >= tooBigFrom -> Ended(index, slot, attempt = Attempt.TooBig)
                    else -> {
                        val h = hasher?.hash(s, hashBuffers[slot] ?: ByteArray(ContentHasher.BUFFER).also { hashBuffers[slot] = it }) { shared.stop() || shared.hold() }
                        if (h == ContentHasher.Result.Stopped) return Ended(index, slot, attempt = if (control.hold()) Attempt.Held else Attempt.Stopped)
                        if (h is ContentHasher.Result.Known) {
                            val sha = h.sha256
                            target.holderOf(s, sha)?.let { return Ended(index, slot, holder = it) }
                            if (claims.putIfAbsent(sha, index) != null) return Ended(index, slot, waitFor = sha)
                            claimed = sha
                        }
                        val buffer = buffers[slot] ?: ByteArray(chunk).also { buffers[slot] = it }
                        Ended(index, slot, attempt = copy(s, shared, buffer) { bytes -> partial.set(slot, bytes) }, claimed = claimed)
                    }
                }
            } catch (t: Throwable) {
                Ended(index, slot, error = t, claimed = claimed)
            }
        }

        // The file waits again in its place in the plan, and is asked for its hash again (kept: no second read) when it starts.
        fun putBack(index: Int) = sources[index].let { slots.putBack(index, it.sizeBytes, target.uploadMemory(it)) }

        // The phone says to leave it alone (the pacer after a file, or the host's urgent pause): what [why] says of the uploads in flight, or the hold, decides the end.
        fun pausedByPhone(why: PauseKind?) {
            val held = control.hold()
            control.notes.paused(why, held)
            when {
                why == PauseKind.LET_UPLOADS_FINISH -> paused = true
                held -> endWith(BackupEnd.Held)
                else -> endWith(BackupEnd.Stopped)
            }
        }

        // A file is the unit of work: counted, reported, and then the pacer is asked (but not after the last one).
        fun counted(s: BackupSource, block: () -> Unit) {
            block()
            tally.done++
            current = s.name
            report(s.name, inFlightBytes())
            if (end == null && failure == null && !paused && tally.done < sources.size) {
                if (control.between()) {
                    approved = control.uploadsAllowed()
                } else {
                    pausedByPhone(control.pausedFor())
                }
            }
        }

        fun handle(e: Ended) {
            inFlight--
            free.addLast(e.slot)
            slots.ended(e.index)
            partial.set(e.slot, 0)
            val s = sources[e.index]
            // Its twins go again whatever became of it: they find its object, or are uploaded themselves.
            if (e.claimed != null && claims.remove(e.claimed, e.index)) waiting.remove(e.claimed)?.forEach(::putBack)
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
            if (e.holder != null) {
                return counted(s) {
                    recordDuplicate(s, e.holder)
                    tally.duplicates++
                    tally.duplicateBytes += s.sizeBytes
                }
            }
            if (e.waitFor != null) {
                // The twin may have ended before this was handled: then it goes again at once.
                if (claims.containsKey(e.waitFor)) waiting.getOrPut(e.waitFor) { ArrayList() } += e.index else putBack(e.index)
                return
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
                    endWith(BackupEnd.Held)
                }
            }
        }

        fun dispatch() {
            while (end == null && failure == null) {
                if (control.hold()) return endWith(BackupEnd.Held)
                if (control.stop()) return endWith(BackupEnd.Stopped)
                // A file waits: the host may say now, not at the next file's end, that the phone is to be left alone. Asked while a pause that lets the uploads
                // finish is on, too: memory that runs short then still ends them. Already paused, only an end counts (another "let them finish" is no new pause).
                if (slots.hasWaiting()) control.urgentPause()?.let { why -> if (!paused || why == PauseKind.END_UPLOADS) return pausedByPhone(why) }
                if (paused) return
                val index = slots.take(allowedNow(), control.bigUploadsAllowed()) ?: return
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
        const val THREAD_NAME = "backup-upload"
    }
}
