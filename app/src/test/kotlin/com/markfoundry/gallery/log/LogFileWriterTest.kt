package com.markfoundry.gallery.log

import java.io.File
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogFileWriterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val writers = ArrayList<LogFileWriter>()

    @After
    fun stopWriters() = writers.forEach { it.stop(2_000) }

    private fun dir() = File(tmp.root, "logs")

    private fun writer(
        directory: () -> File? = { dir() },
        enabled: () -> Boolean = { true },
        onFailure: () -> Unit = {},
        maxBytes: Long = LogFileWriter.MAX_FILE_BYTES,
        capacity: Int = LogFileWriter.QUEUE_CAPACITY,
    ) = LogFileWriter(directory, enabled, onFailure, pid = 4242, zone = ZoneOffset.UTC, maxBytes = maxBytes, capacity = capacity, flushEveryMs = 50)
        .also { writers += it }

    private fun current() = File(dir(), LogFileWriter.CURRENT)
    private fun previous() = File(dir(), LogFileWriter.PREVIOUS)

    /** What was written, oldest line first: the previous file and then the current one. */
    private fun lines(): List<String> = listOf(previous(), current()).filter { it.isFile }.flatMap { it.readLines() }

    private fun flushed(w: LogFileWriter) = assertTrue("flush", w.flush(5_000))

    @Test
    fun aLineIsLogcatsTimeLevelTagPidAndMessage() {
        val w = writer()
        // 2026-12-29 15:04:05.678 UTC
        val at = java.time.ZonedDateTime.of(2026, 12, 29, 15, 4, 5, 678_000_000, ZoneOffset.UTC).toInstant().toEpochMilli()
        w.append('I', "PhotoBackup", "doWork: ended Stopped, copied 10", at)
        flushed(w)
        assertEquals(listOf("12-29 15:04:05.678 I/PhotoBackup(4242): doWork: ended Stopped, copied 10"), lines())
    }

    @Test
    fun aMessageIsOneLineAndARunawayOneIsCut() {
        val w = writer()
        w.append('E', "T", "first\r\nsecond\nthird")
        w.append('I', "T", "x".repeat(LogFileWriter.MAX_LINE_CHARS * 3))
        w.append('I', "T", "after")
        flushed(w)
        val all = lines()
        assertEquals(3, all.size)
        assertTrue(all[0], all[0].endsWith("E/T(4242): first | second | third"))
        assertTrue(all[1].length < LogFileWriter.MAX_LINE_CHARS + 60)
        assertTrue(all[1], all[1].endsWith("..."))
        assertTrue(all[2].endsWith("I/T(4242): after"))
    }

    @Test
    fun theFileRollsAtTheLimitKeepingTheNewestLinesInOrder() {
        val w = writer(maxBytes = 400)
        val lines = (1..60).map { "line %03d".format(it) }
        lines.forEach { w.append('I', "T", it) }
        flushed(w)
        assertTrue("the previous file", previous().isFile)
        assertTrue("current ${current().length()}", current().length() in 1..400)
        assertTrue("previous ${previous().length()}", previous().length() in 1..400)
        // Only these two files are ever kept.
        assertEquals(setOf(LogFileWriter.CURRENT, LogFileWriter.PREVIOUS), dir().list()!!.toSet())
        val kept = lines().map { it.substringAfter("): ") }
        // The newest lines, whole, in the order they were written, with the oldest gone.
        assertEquals(lines.takeLast(kept.size), kept)
        assertTrue("kept ${kept.size} of 60", kept.size in 12..40)
        // Every line is whole: it starts with the time and the level.
        assertTrue(lines().all { Regex("""\d\d-\d\d \d\d:\d\d:\d\d\.\d{3} I/T\(4242\): line \d{3}""").matches(it) })
    }

    @Test
    fun anAppendNeverWaitsForAFullQueueAndTheDropsAreCountedAndSaidOnce() {
        val inFolder = CountDownLatch(1)
        val release = CountDownLatch(1)
        val w = writer(capacity = 3, directory = {
            // The writer thread is held here while the first line is in its hands: the queue behind it fills up.
            inFolder.countDown()
            release.await(10, TimeUnit.SECONDS)
            dir()
        })
        w.append('I', "T", "first")
        assertTrue(inFolder.await(5, TimeUnit.SECONDS))
        val appended = CompletableFuture.supplyAsync { (1..10).forEach { w.append('I', "T", "queued $it") } }
        appended.get(5, TimeUnit.SECONDS) // would hang if an append waited for room
        release.countDown()
        flushed(w)
        val all = lines()
        // The writer's own line and the three that fitted; the other seven were dropped and counted.
        assertEquals(listOf("first", "queued 1", "queued 2", "queued 3", "7 lines dropped"), all.map { it.substringAfter("): ") })
        assertTrue(all.last().contains(" W/LogFile("))
        // Said once: nothing more is added by later quiet.
        Thread.sleep(150)
        flushed(w)
        assertEquals(5, lines().size)
    }

    @Test
    fun aFolderThatCannotBeMadeTurnsTheFileOffOnceAndNeverThrows() {
        // A plain file where the folder should be: nothing can be written under it.
        dir().writeText("in the way")
        val failures = AtomicInteger()
        val w = writer(onFailure = { failures.incrementAndGet() })
        w.append('I', "T", "one")
        val deadline = System.currentTimeMillis() + 5_000
        while (!w.isOff && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue(w.isOff)
        repeat(50) { w.append('E', "T", "later $it") }
        assertFalse(w.flush(200))
        assertFalse(w.clear(200))
        assertFalse(w.exportTo(File(tmp.root, "out.txt"), 200))
        assertEquals(1, failures.get())
        assertEquals("in the way", dir().readText())
    }

    @Test
    fun noFolderAtAllIsAFailureToo() {
        val failures = AtomicInteger()
        val w = writer(directory = { null }, onFailure = { failures.incrementAndGet() })
        w.append('I', "T", "one")
        val deadline = System.currentTimeMillis() + 5_000
        while (!w.isOff && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue(w.isOff)
        assertEquals(1, failures.get())
    }

    @Test
    fun aFailureNoticeThatThrowsDoesNotReachTheCaller() {
        val w = writer(directory = { null }, onFailure = { error("the notice failed") })
        w.append('I', "T", "one")
        val deadline = System.currentTimeMillis() + 5_000
        while (!w.isOff && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue(w.isOff)
        w.append('I', "T", "two")
    }

    @Test
    fun withTheSwitchOffNothingIsWrittenAndNothingIsRemoved() {
        dir().mkdirs()
        current().writeText("old current\n")
        previous().writeText("old previous\n")
        val on = AtomicBoolean(false)
        val w = writer(enabled = { on.get() })
        repeat(20) { w.append('I', "T", "while off $it") }
        flushed(w)
        assertEquals("old current\n", current().readText())
        assertEquals("old previous\n", previous().readText())
        assertEquals(setOf(LogFileWriter.CURRENT, LogFileWriter.PREVIOUS), dir().list()!!.toSet())
        // Switched on again: the next lines are added to the same file.
        on.set(true)
        w.append('I', "T", "back on")
        flushed(w)
        assertEquals(listOf("old current"), current().readLines().take(1))
        assertTrue(current().readLines().last().endsWith("I/T(4242): back on"))
        assertFalse(current().readText().contains("while off"))
    }

    @Test
    fun withTheSwitchOffNoFolderIsMadeEither() {
        val w = writer(enabled = { false })
        w.append('I', "T", "x")
        flushed(w)
        assertFalse(dir().exists())
    }

    @Test
    fun linesFromManyThreadsAreNeverTornAndEachThreadsStayInOrder() {
        val w = writer(capacity = 16_384, maxBytes = 64L shl 20)
        val threads = 8
        val each = 1_000
        val go = CountDownLatch(1)
        val workers = (0 until threads).map { t ->
            Thread {
                go.await()
                for (n in 0 until each) w.append('I', "T$t", "n=$n payload=" + "p".repeat(n % 40))
            }.also { it.start() }
        }
        go.countDown()
        workers.forEach { it.join() }
        flushed(w)
        val all = lines()
        assertEquals(threads * each, all.size)
        val whole = Regex("""\d\d-\d\d \d\d:\d\d:\d\d\.\d{3} I/T(\d)\(4242\): n=(\d+) payload=(p*)""")
        val seen = Array(threads) { ArrayList<Int>() }
        for (line in all) {
            val m = whole.matchEntire(line)
            assertTrue("torn line: $line", m != null)
            val (t, n, p) = m!!.destructured
            assertEquals(line, n.toInt() % 40, p.length)
            seen[t.toInt()] += n.toInt()
        }
        for (t in 0 until threads) assertEquals("thread $t", (0 until each).toList(), seen[t])
    }

    @Test
    fun clearDeletesBothFilesAndLaterLinesStartANewOne() {
        val w = writer(maxBytes = 300)
        repeat(30) { w.append('I', "T", "line $it") }
        flushed(w)
        assertTrue(previous().isFile && current().isFile)
        assertTrue(w.clear(5_000))
        assertFalse(previous().exists())
        assertFalse(current().exists())
        w.append('I', "T", "after the clear")
        flushed(w)
        assertEquals(listOf("after the clear"), lines().map { it.substringAfter("): ") })
    }

    @Test
    fun exportCopiesThePreviousFileThenTheCurrentOne() {
        val w = writer(maxBytes = 300)
        val written = (1..30).map { "line %02d".format(it) }
        written.forEach { w.append('I', "T", it) }
        val out = File(tmp.root, "share/out.txt")
        assertTrue(w.exportTo(out, 5_000))
        val copied = out.readLines().map { it.substringAfter("): ") }
        assertEquals(written.takeLast(copied.size), copied)
        assertTrue(copied.size > 5)
        // Nothing was removed from the log by exporting it.
        assertTrue(current().isFile)
    }

    @Test
    fun anExportThatCannotBeWrittenDoesNotTurnTheLogOff() {
        val w = writer()
        w.append('I', "T", "one")
        val blocked = File(tmp.root, "plain")
        blocked.writeText("a file")
        assertFalse(w.exportTo(File(blocked, "inside/out.txt"), 5_000))
        assertFalse(w.isOff)
        w.append('I', "T", "two")
        flushed(w)
        assertEquals(2, lines().size)
    }

    @Test
    fun linesQueuedWhenTheWriterIsStoppedAreWrittenFirst() {
        val w = writer()
        repeat(5) { w.append('I', "T", "line $it") }
        w.stop(5_000)
        assertEquals(5, lines().size)
    }

    @Test
    fun aFlushAskedFromTheWriterThreadDoesNotWaitForItself() {
        val answer = CompletableFuture<Boolean>()
        lateinit var self: LogFileWriter
        self = writer(directory = {
            // A crash on the writer's own thread: the crash hook's flush must not wait for the thread it is on.
            answer.complete(self.flush(30_000))
            dir()
        })
        self.append('I', "T", "x")
        assertEquals(false, answer.get(5, TimeUnit.SECONDS))
    }
}
