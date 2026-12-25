package com.markfoundry.gallery.actions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of "write directly, else ask the system": how many times it asks, and that cancelling is never taken for a failure. */
class WriteAccessTest {
    private var asked = 0
    private var writes = 0

    private suspend fun run(
        tryDirect: Boolean,
        answer: Boolean? = true,
        write: suspend () -> WriteResult,
    ) = WriteAccess.run(tryDirect, ask = { asked++; answer }, dispatcher = Dispatchers.Unconfined) { writes++; write() }

    @Test
    fun aWriteThatSucceedsDirectlyNeverAsks() = runBlocking {
        assertEquals(WriteResult.DONE, run(tryDirect = true) { WriteResult.DONE })
        assertEquals(0, asked)
        assertEquals(1, writes)
    }

    @Test
    fun aWriteTheSystemRefusesAsksOnceAndThenWrites() = runBlocking {
        var first = true
        val out = run(tryDirect = true) {
            if (first) {
                first = false
                throw SecurityException("no access")
            }
            WriteResult.DONE
        }
        assertEquals(WriteResult.DONE, out)
        assertEquals(1, asked)
        assertEquals(2, writes)
    }

    @Test
    fun withoutDirectAccessItAsksFirst() = runBlocking {
        assertEquals(WriteResult.DONE, run(tryDirect = false) { WriteResult.DONE })
        assertEquals(1, asked)
        assertEquals(1, writes)
    }

    @Test
    fun aNoFromTheUserIsCancelledAndAnUnaskableDialogIsAFailure() = runBlocking {
        assertEquals(WriteResult.CANCELLED, run(tryDirect = false, answer = false) { WriteResult.DONE })
        assertEquals(WriteResult.FAILED, run(tryDirect = false, answer = null) { WriteResult.DONE })
        assertEquals(0, writes)
    }

    @Test
    fun anErrorThatIsNotAccessIsAFailureAndNeverAsks() = runBlocking {
        assertEquals(WriteResult.FAILED, run(tryDirect = true) { throw java.io.IOException("disk") })
        assertEquals(0, asked)
    }

    @Test
    fun cancellingTheCallerIsRethrownNotReportedAsAFailedWrite() = runBlocking {
        val inWrite = CompletableDeferred<Unit>()
        var failedAnswer: WriteResult? = null
        val job = launch {
            failedAnswer = run(tryDirect = true) {
                inWrite.complete(Unit)
                awaitCancellation()
            }
        }
        inWrite.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals("no answer was produced", null, failedAnswer)
    }

    @Test
    fun cancellingWhileTheDialogIsUpIsRethrownToo() = runBlocking {
        var failedAnswer: WriteResult? = null
        val job = launch {
            failedAnswer = WriteAccess.run(tryDirect = false, ask = { awaitCancellation() }, dispatcher = Dispatchers.Unconfined) { WriteResult.DONE }
        }
        yield()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(null, failedAnswer)
    }
}
