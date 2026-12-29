package com.markfoundry.gallery.log

import java.io.File
import java.io.FileNotFoundException
import java.time.ZoneOffset
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogTest {
    @get:Rule val tmp = TemporaryFolder()

    private var writer: LogFileWriter? = null

    @After
    fun detach() {
        LogFile.attach(null)
        writer?.stop(2_000)
        Log.debuggable = false
    }

    /** The log file as the app has it, in a folder of the test; [text] is what was written, oldest line first. */
    private fun fileOn(): LogFileWriter {
        val w = LogFileWriter({ File(tmp.root, "logs") }, { true }, {}, pid = 7, zone = ZoneOffset.UTC, flushEveryMs = 50)
        writer = w
        LogFile.attach(w)
        return w
    }

    private fun text(w: LogFileWriter): String {
        assertTrue(w.flush(5_000))
        return listOf(LogFileWriter.PREVIOUS, LogFileWriter.CURRENT).map { File(tmp.root, "logs/$it") }.filter { it.isFile }.joinToString("") { it.readText() }
    }

    private val path = "/storage/emulated/0/DCIM/Camera/IMG_20260101_120000.jpg"

    @Test
    fun aThrowableIsDescribedWithoutItsMessage() {
        val text = Log.describe(FileNotFoundException("$path: open failed: ENOENT"))
        assertTrue(text, text.startsWith("java.io.FileNotFoundException at "))
        assertFalse(text, text.contains("IMG_2026"))
        assertFalse(text, text.contains("/storage"))
        assertFalse(text, text.contains("ENOENT"))
    }

    @Test
    fun theCausesAreNamedByClassOnly() {
        val error = IllegalStateException("outer $path", SecurityException("Permission Denial: content://media/external/images/media/42 $path"))
        val text = Log.describe(error)
        assertTrue(text, text.contains(", caused by java.lang.SecurityException"))
        assertFalse(text, text.contains("content://"))
        assertFalse(text, text.contains("Permission Denial"))
    }

    @Test
    fun aThrowableWithNoFramesAndNoCauseIsJustItsClass() {
        val error = RuntimeException("x").apply { stackTrace = emptyArray() }
        assertEquals("java.lang.RuntimeException", Log.describe(error))
    }

    @Test
    fun aCauseLoopEndsInsteadOfRunningForever() {
        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        val text = Log.describe(a)
        assertTrue(text, text.length < 600)
    }

    @Test
    fun debugAndVerboseAreSilentUntilTheAppSaysItIsDebuggable() {
        Log.debuggable = false
        assertEquals(0, Log.d("T", "m"))
        assertEquals(0, Log.v("T", "m"))
    }

    @Test
    fun everyLineLogcatGetsAlsoGoesToTheFileWithTheSameText() {
        val w = fileOn()
        Log.debuggable = true
        Log.v("Tag", "verbose line")
        Log.d("Tag", "debug line")
        Log.i("Tag", "info line")
        Log.w("Tag", "warning line")
        Log.e("Tag", "error line")
        val lines = text(w).lines().filter { it.isNotEmpty() }
        assertEquals(listOf("V/Tag(7): verbose line", "D/Tag(7): debug line", "I/Tag(7): info line", "W/Tag(7): warning line", "E/Tag(7): error line"), lines.map { it.substringAfter(" ").substringAfter(" ") })
    }

    @Test
    fun theCloudCodesLogWritesEachLineAsLogDoes() {
        val w = fileOn()
        Log.debuggable = true
        AppLog.d("Tag", "debug line")
        AppLog.i("Tag", "info line")
        AppLog.w("Tag", "warning line")
        val lines = text(w).lines().filter { it.isNotEmpty() }
        assertEquals(listOf("D/Tag(7): debug line", "I/Tag(7): info line", "W/Tag(7): warning line"), lines.map { it.substringAfter(" ").substringAfter(" ") })
    }

    @Test
    fun debugAndVerboseAreNotInTheFileOfAReleaseBuild() {
        val w = fileOn()
        Log.debuggable = false
        Log.v("Tag", "verbose line")
        Log.d("Tag", "debug line")
        Log.i("Tag", "info line")
        val written = text(w)
        assertFalse(written, written.contains("verbose line") || written.contains("debug line"))
        assertTrue(written, written.contains("info line"))
    }

    @Test
    fun aReleaseBuildWritesAThrowableAsItsClassAndPlaceNeverItsMessage() {
        val w = fileOn()
        Log.debuggable = false
        val secret = "/storage/emulated/0/DCIM/Camera/IMG_20260101_120000.jpg: open failed"
        Log.w("Tag", "read failed", FileNotFoundException(secret))
        Log.e("Tag", "copy failed", IllegalStateException("outer $secret", SecurityException("content://media/external/images/media/42")))
        val written = text(w)
        assertTrue(written, written.contains("W/Tag(7): read failed [java.io.FileNotFoundException at "))
        assertTrue(written, written.contains(", caused by java.lang.SecurityException]"))
        for (private in listOf("IMG_2026", "/storage", "content://", "open failed")) assertFalse("$private in $written", written.contains(private))
        assertFalse(written, written.contains("\tat "))
    }

    @Test
    fun aDebuggableBuildWritesTheWholeTraceAsOneLine() {
        val w = fileOn()
        Log.debuggable = true
        Log.e("Tag", "copy failed", IllegalStateException("outer", SecurityException("inner")))
        val lines = text(w).lines().filter { it.isNotEmpty() }
        assertEquals(1, lines.size)
        assertTrue(lines[0], lines[0].contains("E/Tag(7): copy failed | java.lang.IllegalStateException: outer"))
        assertTrue(lines[0], lines[0].contains("Caused by: java.lang.SecurityException: inner"))
    }

    @Test
    fun theUncaughtExceptionHookWritesFlushesAndThenHandsTheExceptionOn() {
        val order = ArrayList<String>()
        val error = IllegalStateException("boom")
        val hook = CrashHook({ _, e -> order += "previous ${e.message}" }, { order += "note" }, { order += "flush" })
        hook.uncaughtException(Thread.currentThread(), error)
        assertEquals(listOf("note", "flush", "previous boom"), order)
    }

    @Test
    fun theHookStillHandsTheExceptionOnWhenTheLogItselfFails() {
        val order = ArrayList<String>()
        val hook = CrashHook({ _, _ -> order += "previous" }, { error("the log is broken") }, { order += "flush" })
        hook.uncaughtException(Thread.currentThread(), RuntimeException("boom"))
        assertEquals(listOf("previous"), order)
        // And with no handler before it (a plain JVM) it ends quietly.
        CrashHook(null, {}, {}).uncaughtException(Thread.currentThread(), RuntimeException("boom"))
    }

    @Test
    fun theHookWritesTheCrashLineIntoTheLogThroughLogE() {
        val w = fileOn()
        val hook = CrashHook(null, { Log.e("Crash", "uncaught: the app is about to stop", it) }, { w.flush(1_000) })
        hook.uncaughtException(Thread.currentThread(), IllegalStateException("private text"))
        val written = text(w)
        assertTrue(written, written.contains("E/Crash(7): uncaught: the app is about to stop [java.lang.IllegalStateException at "))
        assertFalse(written, written.contains("private text"))
    }

    @Test
    fun theInstalledHookHandsEveryCrashOnToTheHandlerThatWasThereExactlyOnce() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        val handedOn = ArrayList<Throwable>()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> handedOn += e }
        try {
            fileOn()
            LogFile.hookCrashes()
            val error = IllegalStateException("boom")
            Thread.getDefaultUncaughtExceptionHandler().uncaughtException(Thread.currentThread(), error)
            assertEquals(listOf<Throwable>(error), handedOn)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    @Test
    fun aCrashWaitsForTheLogOnlyBrieflyEvenWhenTheWriterIsStuck() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        val release = java.util.concurrent.CountDownLatch(1)
        val w = LogFileWriter({ release.await(30, java.util.concurrent.TimeUnit.SECONDS); File(tmp.root, "logs") }, { true }, {}, pid = 7, zone = ZoneOffset.UTC)
        writer = w
        LogFile.attach(w)
        var ended = false
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> ended = true }
        try {
            LogFile.hookCrashes()
            Log.i("T", "held by a folder that is slow to open")
            Thread.sleep(100)
            val started = System.nanoTime()
            Thread.getDefaultUncaughtExceptionHandler().uncaughtException(Thread.currentThread(), IllegalStateException("boom"))
            val ms = (System.nanoTime() - started) / 1_000_000
            assertTrue("the crash waited $ms ms", ms < LogFile.CRASH_FLUSH_MS * 3)
            assertTrue("and still ended the app's way", ended)
        } finally {
            release.countDown()
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }
}
