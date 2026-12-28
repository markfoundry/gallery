package com.markfoundry.gallery.ui.cloudlib

import android.app.Activity
import android.os.Bundle
import com.markfoundry.gallery.SourceScan
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * docs/CLOUD_BACKUP.md 13.10: the saved copies past their time go when the app comes to the front, by any of its screens, so "removed by the next
 * time you open the app" holds for a process that lives for days. No throttle (the engine's sweep is one at a time already), off the main thread.
 */
class ForegroundSweepTest {
    @Test
    fun everyActivityStartingSweepsAndNothingElseInItsLifecycleDoes() {
        val starts = AtomicInteger()
        val watch = OnActivityStart { starts.incrementAndGet() }
        val activity = Activity()
        watch.onActivityCreated(activity, Bundle())
        watch.onActivityResumed(activity)
        watch.onActivityPaused(activity)
        watch.onActivityStopped(activity)
        watch.onActivitySaveInstanceState(activity, Bundle())
        watch.onActivityDestroyed(activity)
        assertEquals(0, starts.get())
        watch.onActivityStarted(activity)
        watch.onActivityStarted(activity)
        assertEquals("each start, however soon after the last", 2, starts.get())
    }

    @Test
    fun theSweepIsAskedOffTheCallersThreadEachTime() {
        val caller = Thread.currentThread()
        val ran = AtomicReference<Thread>()
        val done = CountDownLatch(2)
        ForegroundSweep.run { ran.set(Thread.currentThread()); done.countDown() }
        ForegroundSweep.run { done.countDown() }
        assertTrue("both asked, none throttled", done.await(5, TimeUnit.SECONDS))
        assertNotSame(caller, ran.get())
    }

    @Test
    fun theAppWatchesEveryActivityWithTheEnginesSweep() {
        fun code(rel: String) = SourceScan.code(SourceScan.files().first { it.first == rel }.second)
        val sweep = code("ui/cloudlib/ForegroundSweep.kt")
        assertTrue(sweep.contains("app.registerActivityLifecycleCallbacks(OnActivityStart { onForeground(app) })"))
        assertTrue(sweep.contains("run { CloudCaches.sweepNow(app) }"))
        assertTrue(Regex("""CloudCaches\.sweepAtStart\(this\)\s*\n(\s*//[^\n]*\n)*\s*ForegroundSweep\.watch\(this\)""").containsMatchIn(SourceScan.code(SourceScan.files().first { it.first == "GalleryApp.kt" }.second)))
    }
}
