package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.BackupArrangement
import com.markfoundry.gallery.domain.BackupSource
import java.io.File
import java.io.InputStream
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the engine and the parallel uploads tell [BackupRunNotes] (docs/CLOUD_BACKUP.md 13.15), with plain recorders. */
class BackupNotesTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Recorder : BackupRunNotes {
        data class Planned(val files: Int, val bytes: Long, val uploads: Int)
        data class Beat(val done: Int, val total: Int, val bytes: Long, val inFlight: Int)
        data class Ended(val id: Long, val size: Long, val seconds: Long, val outcome: String)
        data class Paused(val kind: PauseKind?, val held: Boolean)

        val planned = CopyOnWriteArrayList<Planned>()
        val beats = CopyOnWriteArrayList<Beat>()
        val ended = CopyOnWriteArrayList<Ended>()
        val paused = CopyOnWriteArrayList<Paused>()

        override fun planned(files: Int, bytes: Long, uploads: Int) {
            planned += Planned(files, bytes, uploads)
        }

        override fun heartbeat(done: Int, total: Int, bytesDone: Long, inFlight: Int) {
            beats += Beat(done, total, bytesDone, inFlight)
        }

        override fun fileEnded(id: Long, sizeBytes: Long, seconds: Long, outcome: String) {
            ended += Ended(id, sizeBytes, seconds, outcome)
        }

        override fun paused(kind: PauseKind?, held: Boolean) {
            paused += Paused(kind, held)
        }
    }

    private val phone = MemoryPhone()
    private val notes = Recorder()

    // ---- a drive: one file at a time

    private fun drive(control: BackupControl, files: List<BackupSource>) =
        BackupEngine(FileBackupTarget(File(tmp.root, "drive").also { it.mkdirs() }), MemoryLedger(), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { 1_800_000_000_000L }
            .run(files, control)

    @Test
    fun aDriveRunSaysItsPlanBeforeItCopiesAndAHeartbeatWithOneFileInFlight() {
        val files = listOf(phone.add(1, size = 100), phone.add(2, size = 250))
        val r = drive(BackupControl(notes = notes), files)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(listOf(Recorder.Planned(files = 2, bytes = 350, uploads = 1)), notes.planned)
        assertTrue(notes.beats.toString(), notes.beats.isNotEmpty())
        assertTrue(notes.beats.all { it.total == 2 && it.inFlight == 1 })
        assertEquals(Recorder.Beat(2, 2, 350, 1), notes.beats.last())
    }

    @Test
    fun aDriveRunThePacerEndsSaysWhyAndSoDoesAVaultHoldAndAStop() {
        drive(BackupControl(between = { false }, pausedFor = { PauseKind.END_UPLOADS }, notes = notes), (1L..3L).map { phone.add(it) })
        assertEquals(listOf(Recorder.Paused(PauseKind.END_UPLOADS, false)), notes.paused)

        // The Vault's hold begins while the pacer is asked: the run ends as the Vault's and says so.
        val held = Recorder()
        var vault = false
        drive(BackupControl(between = { vault = true; false }, hold = { vault }, notes = held), (4L..6L).map { phone.add(it) })
        assertEquals(listOf(Recorder.Paused(null, true)), held.paused)

        val stopped = Recorder()
        drive(BackupControl(between = { false }, notes = stopped), (7L..9L).map { phone.add(it) })
        assertEquals(listOf(Recorder.Paused(null, false)), stopped.paused)
    }

    // ---- a bucket: uploads at once

    /** A file of a bucket that takes everything written to it and is its own check (as the real one is). */
    private class Kept : TargetFile {
        private val bytes = java.io.ByteArrayOutputStream()
        override val output: java.io.OutputStream = bytes
        override val checkedByTarget = true

        override fun finish(): Long = bytes.size().toLong()
        override fun readBack(): InputStream? = null
        override fun commit(name: String, modifiedMs: Long) = Unit
        override fun discard() = Unit
    }

    /** A destination that only answers what the coordinator asks of it. */
    private class Bucket(override val uploadsAtOnce: Int) : KeyedTarget {
        override val id = "bucket"
        override val keepsModifiedTime = false
        var there: (BackupSource) -> Boolean = { false }

        override fun freeBytes(): Long? = null
        override fun list(dir: List<String>) = emptyList<TargetEntry>()
        override fun open(dir: List<String>, entry: TargetEntry): InputStream? = null
        override fun startFile(dir: List<String>, tempName: String): TargetFile = error("files go by their source")
        override fun startFile(source: BackupSource): TargetFile = Kept()
        override fun delete(dir: List<String>, name: String) = false
        override fun alreadyHas(source: BackupSource) = there(source)
        override fun pathFor(source: BackupSource) = "o/${source.mediaId}"
    }

    private val now = AtomicLong(5_000_000L)

    private fun uploads(target: KeyedTarget, control: BackupControl, copy: (BackupSource) -> Attempt) =
        KeyedUploads(target, control, Tally(), { _, _ -> }, { s, _, _, _ -> copy(s) }, {}, {}, chunk = 16, pollMs = 10, clock = { now.get() })

    @Test
    fun everyFileOfABucketRunEndsWithItsIdSizeSecondsAndHowItEnded() {
        val target = Bucket(1)
        target.there = { it.mediaId == 2L }
        val failing = 3L
        val sources = listOf(phone.add(1), phone.add(2), phone.add(3), phone.add(4).copy(sizeBytes = 900_000_000))
        // One at a time, so what the clock says between a file's start and its end is that file's own time.
        uploads(target, BackupControl(notes = notes)) { s ->
            now.addAndGet(s.mediaId * 4_000)
            when (s.mediaId) {
                failing -> Attempt.Failed
                4L -> Attempt.TooBig
                else -> Attempt.Copied(s.sizeBytes)
            }
        }.run(sources)
        assertEquals(
            listOf(
                Recorder.Ended(1, 100, 4, BackupRunNotes.FILE_COPIED),
                // Found at the destination: no copy ran, so it took no time.
                Recorder.Ended(2, 100, 0, BackupRunNotes.FILE_ALREADY),
                Recorder.Ended(3, 100, 12, BackupRunNotes.FILE_FAILED),
                Recorder.Ended(4, 900_000_000, 16, BackupRunNotes.FILE_TOO_BIG),
            ),
            notes.ended,
        )
    }

    @Test
    fun aFileThatHaltedWithTheRunIsToldAsStoppedAndAFaultAsAnError() {
        val stopped = Recorder()
        uploads(Bucket(1), BackupControl(notes = stopped)) { Attempt.Stopped }.run(listOf(phone.add(1)))
        assertEquals(listOf(BackupRunNotes.FILE_STOPPED), stopped.ended.map { it.outcome })
        val held = Recorder()
        uploads(Bucket(1), BackupControl(notes = held)) { Attempt.Held }.run(listOf(phone.add(1)))
        assertEquals(listOf(BackupRunNotes.FILE_STOPPED), held.ended.map { it.outcome })
        val faulty = Recorder()
        try {
            uploads(Bucket(1), BackupControl(notes = faulty)) { throw IllegalStateException("a bug") }.run(listOf(phone.add(1)))
        } catch (_: IllegalStateException) {
        }
        assertEquals(listOf(BackupRunNotes.FILE_ERROR), faulty.ended.map { it.outcome })
    }

    @Test
    fun theHeartbeatKeepsComingWhileAnUploadStallsWithItsFilesAndInFlightCount() {
        val release = CountDownLatch(1)
        val seen = CountDownLatch(1)
        val beats = Recorder()
        val watcher = object : BackupRunNotes by beats {
            override fun heartbeat(done: Int, total: Int, bytesDone: Long, inFlight: Int) {
                beats.heartbeat(done, total, bytesDone, inFlight)
                if (inFlight == 2) seen.countDown()
            }
        }
        val run = Thread { uploads(Bucket(2), BackupControl(notes = watcher)) { release.await(10, TimeUnit.SECONDS); Attempt.Copied(100) }.run(listOf(phone.add(1), phone.add(2), phone.add(3))) }
        run.start()
        // Nothing has ended and nothing was reported, and the run still says how many uploads are going.
        assertTrue(seen.await(10, TimeUnit.SECONDS))
        release.countDown()
        run.join(10_000)
        assertTrue(beats.beats.first().let { it.done == 0 && it.total == 3 && it.inFlight == 2 })
    }

    @Test
    fun aPauseOfThePacerIsToldWithItsReasonAndAVaultHoldWithoutOne() {
        val battery = Recorder()
        uploads(Bucket(1), BackupControl(between = { false }, pausedFor = { PauseKind.LET_UPLOADS_FINISH }, notes = battery)) { Attempt.Copied(100) }.run((1L..3L).map { phone.add(it) })
        assertEquals(listOf(Recorder.Paused(PauseKind.LET_UPLOADS_FINISH, false)), battery.paused)
        // The Vault's hold begins while the pacer is asked.
        val vault = Recorder()
        var held = false
        uploads(Bucket(1), BackupControl(between = { held = true; false }, hold = { held }, notes = vault)) { Attempt.Copied(100) }.run((1L..3L).map { phone.add(it) })
        assertEquals(listOf(Recorder.Paused(null, true)), vault.paused)
        val stop = Recorder()
        uploads(Bucket(1), BackupControl(between = { false }, notes = stop)) { Attempt.Copied(100) }.run((1L..3L).map { phone.add(it) })
        assertEquals(listOf(Recorder.Paused(null, false)), stop.paused)
    }

    @Test
    fun theBucketsPlanCountsTheFilesToCopyTheirBytesAndTheUploadsAtOnce() {
        val files = listOf(phone.add(1, size = 300), phone.add(2, size = 400))
        val r = BackupEngine(Bucket(3), MemoryLedger(), phone, BackupArrangement.BY_DATE).run(files, BackupControl(notes = notes))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(listOf(Recorder.Planned(files = 2, bytes = 700, uploads = 3)), notes.planned)
        assertEquals(setOf(1L, 2L), notes.ended.map { it.id }.toSet())
        assertTrue(notes.ended.all { it.outcome == BackupRunNotes.FILE_COPIED })
    }

    @Test
    fun aRunStoppedBeforeItsPlanWasMadeSaysNothingOfIt() {
        val r = drive(BackupControl(stop = { true }, notes = notes), listOf(phone.add(1)))
        assertEquals(BackupEnd.Stopped, r.end)
        assertEquals(emptyList<Recorder.Planned>(), notes.planned)
    }

    // ---- the wiring, which no plain test can run: the worker needs Android

    private fun source(name: String) = File("src/main/kotlin/com/markfoundry/gallery/backup/$name").readText()

    @Test
    fun theWorkerGivesTheRunItsLogAndClosesWithWhyHowLongAndHowFast() {
        val worker = source("BackupWorker.kt")
        assertTrue(worker.contains("val runLog = BackupRunLog("))
        assertTrue("the engine tells the log what it does, and the log says the pacer's own reason for a pause", worker.contains("notes = runLog.notes { pacing.deferredFor },"))
        assertTrue("the closing line keeps its counts and adds the reason and the numbers", worker.contains("remaining ${'$'}{result.remaining}, why=${'$'}why${'$'}systemStop, ${'$'}{runLog.closing(result.bytes)}"))
        assertTrue("the reason is the pacer's, else WorkManager's, else a Stop", worker.contains("BackupWhy.ending(result.end, runLog.lastPause, stoppedBy, byUser = changed || (result.end == BackupEnd.Stopped && cancelledByUser()))"))
    }

    @Test
    fun aRunTheBudgetDefersBeforeItStartsSaysWhyToo() {
        val pass = source("BackupPass.kt")
        assertTrue(pass.contains("if (deferred) Log.i(tag, \"deferred: nothing was started, ${'$'}{BackupWhy.pauseText(it.deferredFor, held = false, memory = Perf::memoryNumbers)}\")"))
    }
}
