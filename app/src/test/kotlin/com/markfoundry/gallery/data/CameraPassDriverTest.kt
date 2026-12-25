package com.markfoundry.gallery.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraPassDriverTest {
    private val someLeft = CameraDetailsPass.Progress(done = 10, total = 60)
    private val nothingLeft = CameraDetailsPass.Progress(done = 60, total = 60)
    private val order = ArrayList<String>()
    private val errors = ArrayList<Exception>()

    private suspend fun drive(
        progress: CameraDetailsPass.Progress = someLeft,
        run: suspend () -> CameraDetailsPass.Outcome? = { CameraDetailsPass.Outcome.DONE },
    ) = readCameraDetailsWhileOpen(
        progress = { order += "progress"; progress },
        queueWorker = { order += "queue" },
        run = { order += "run"; run() },
        onError = { errors += it },
    )

    @Test
    fun theChargingWorkerIsQueuedBeforeThePassRuns() = runBlocking {
        drive()
        assertEquals(listOf("progress", "queue", "run"), order)
    }

    @Test
    fun leavingTheScreenMidPassStillLeavesTheRestToTheWorker() = runBlocking {
        val running = CompletableDeferred<Unit>()
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            drive(run = { running.complete(Unit); awaitCancellation() })
        }
        running.await()
        job.cancel()
        try {
            job.await()
        } catch (_: CancellationException) {
        }
        assertEquals("queued before the pass, so the cancel cannot lose it", listOf("progress", "queue", "run"), order)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun nothingLeftToReadQueuesAndRunsNothing() = runBlocking {
        drive(progress = nothingLeft)
        assertEquals(listOf("progress"), order)
    }

    @Test
    fun aPassAnotherCallerAlreadyRunsIsNotAnError() = runBlocking {
        drive(run = { null })
        assertTrue(errors.isEmpty())
        assertEquals(listOf("progress", "queue", "run"), order)
    }

    @Test
    fun aFullDiskOrABrokenStoreIsReportedAndNeverCrashesTheScreen() = runBlocking {
        val full = IllegalStateException("database or disk is full")
        drive(run = { throw full })
        assertEquals(listOf<Exception>(full), errors)
        errors.clear()
        order.clear()
        readCameraDetailsWhileOpen(progress = { throw full }, queueWorker = { order += "queue" }, run = { null }, onError = { errors += it })
        assertEquals(listOf<Exception>(full), errors)
    }

    @Test
    fun aCancelIsNeverSwallowedAsAnError() {
        val result = runCatching {
            runBlocking { drive(run = { throw CancellationException("screen closed") }) }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun theWorkerIsDoneOnlyWhenThePassFinished() {
        assertTrue(CameraDetailsPass.Outcome.DONE.finished())
        assertFalse("stopped: try again later", CameraDetailsPass.Outcome.STOPPED.finished())
        assertFalse("another pass holds the lock: the worker comes back", (null as CameraDetailsPass.Outcome?).finished())
    }
}
