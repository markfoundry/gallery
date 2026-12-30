package com.markfoundry.sealedbucket.backup

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupRunningTest {
    @Test
    fun nothingRunningIsIdleAtOnce() {
        assertTrue(BackupRunning().awaitIdle(timeoutMs = 10))
    }

    @Test
    fun aRunStillInItsLastChunkIsWaitedFor() {
        val running = BackupRunning()
        val inside = CountDownLatch(1)
        val leave = CountDownLatch(1)
        val worker = Thread {
            running.enter()
            try {
                inside.countDown()
                leave.await(5, TimeUnit.SECONDS)
            } finally {
                running.exit()
            }
        }
        worker.start()
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        assertFalse("the run has not left yet", running.awaitIdle(timeoutMs = 50))
        Thread { Thread.sleep(50); leave.countDown() }.start()
        assertTrue("it returns once the run has left", running.awaitIdle(timeoutMs = 5_000))
        worker.join(5_000)
    }

    @Test
    fun onlyOneRunCanBeInsideAtATime() {
        val running = BackupRunning()
        assertTrue(running.tryEnter())
        assertFalse("a second piece of work finds one going and ends", running.tryEnter())
        running.exit()
        assertTrue("the next can go once it has left", running.tryEnter())
        running.exit()
        assertTrue(running.awaitIdle(timeoutMs = 20))
    }

    @Test
    fun aWorkThatWasRefusedLeavesNothingToWaitFor() {
        val running = BackupRunning()
        running.tryEnter()
        running.tryEnter()
        running.exit()
        assertTrue("the refused one never entered, so one exit is all", running.awaitIdle(timeoutMs = 20))
    }

    @Test
    fun twoRunsAreBothWaitedFor() {
        val running = BackupRunning()
        running.enter()
        running.enter()
        running.exit()
        assertFalse(running.awaitIdle(timeoutMs = 20))
        running.exit()
        assertTrue(running.awaitIdle(timeoutMs = 20))
    }
}
