package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.SourceScan
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * docs/CLOUD_BACKUP.md 13.10: the saved copies past their time go when the app comes to the front, so "removed by the next time you open the app"
 * holds for a process that lives for days. Once a minute at most, off the main thread.
 */
class ForegroundSweepTest {
    @Before
    @After
    fun fresh() = ForegroundSweep.reset()

    @Test
    fun theAppComingToTheFrontSweepsOnceAMinuteAtMost() {
        val t = 5_000_000L
        assertTrue("the first time", ForegroundSweep.due(t))
        assertFalse("a dialog closing a moment later", ForegroundSweep.due(t + 1_000))
        assertFalse(ForegroundSweep.due(t + ForegroundSweep.EVERY_MS - 1))
        assertTrue("a minute after the last sweep", ForegroundSweep.due(t + ForegroundSweep.EVERY_MS))
        assertFalse(ForegroundSweep.due(t + ForegroundSweep.EVERY_MS + 10))
        assertEquals(60_000L, ForegroundSweep.EVERY_MS)
    }

    @Test
    fun theSweepRunsOffTheCallersThread() {
        val caller = Thread.currentThread()
        val ran = AtomicReference<Thread>()
        val done = CountDownLatch(1)
        assertTrue(ForegroundSweep.run(1_000L) { ran.set(Thread.currentThread()); done.countDown() })
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertNotSame(caller, ran.get())
        assertFalse("not again within the minute", ForegroundSweep.run(2_000L) { throw AssertionError("swept twice") })
    }

    @Test
    fun theAppRootSweepsWhenItComesToTheFrontWithTheEnginesSweep() {
        val sweep = SourceScan.code(SourceScan.files().first { it.first == "ui/cloudlib/ForegroundSweep.kt" }.second)
        assertTrue(sweep.contains("run(android.os.SystemClock.elapsedRealtime()) { CloudCaches.sweepNow(app) }"))
        val root = SourceScan.code(SourceScan.files().first { it.first == "ui/AppRoot.kt" }.second)
        val resumed = root.substring(root.indexOf("LifecycleResumeEffect(Unit) {")).substringBefore("onPauseOrDispose")
        assertTrue(resumed, resumed.contains("ForegroundSweep.onForeground(context)"))
        // The other ways into the app (a photo opened from another app, the picker another app asks for) are the app coming to the front too.
        for (activity in listOf("ui/open/OpenWithActivity.kt", "ui/open/PickActivity.kt")) {
            val code = SourceScan.code(SourceScan.files().first { it.first == activity }.second)
            assertTrue(activity, code.contains("override fun onResume() {\n        super.onResume()\n        ForegroundSweep.onForeground(this)\n    }"))
        }
    }
}
