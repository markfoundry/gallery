package com.markfoundry.gallery.ui.editor

import com.markfoundry.gallery.SourceScan
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorSessionCleanupTest {
    // Two dispatchers of their own (the real ones share threads): the screen's (Main in the app) and the IO one the delete runs on.
    private val screenThread = Executors.newSingleThreadExecutor { Thread(it, "test-screen") }
    private val ioThread = Executors.newSingleThreadExecutor { Thread(it, "test-io") }
    private val screen: CoroutineDispatcher = screenThread.asCoroutineDispatcher()
    private val io: CoroutineDispatcher = ioThread.asCoroutineDispatcher()

    @After
    fun stopThreads() {
        screenThread.shutdownNow()
        ioThread.shutdownNow()
    }

    // The coroutine machinery appends " @coroutine#N" to the name of the thread it runs on when assertions are on.
    private fun threadName() = Thread.currentThread().name.substringBefore(' ')

    /** Runs [cleanup] from the `finally` of a coroutine of the screen that is cancelled while it waits, as a replace is when its screen goes away. */
    private fun cancelledThenCleanedUp(cleanup: suspend () -> Unit): Unit = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        val job = launch(screen) {
            try {
                waiting.complete(Unit)
                awaitCancellation()
            } finally {
                cleanup()
            }
        }
        waiting.await()
        job.cancelAndJoin()
    }

    @Test
    fun aCancelledReplaceStillDeletesItsRenderFolderAndClearsSaving() {
        val steps = mutableListOf<String>()
        cancelledThenCleanedUp {
            finishReplace(io, deleteRender = { steps += "delete" }, clearSaving = { steps += "clear" })
        }
        assertEquals(listOf("delete", "clear"), steps)
    }

    @Test
    fun theDeleteRunsOnTheIoDispatcherAndTheClearBackOnTheScreensOwn() {
        var deletedOn = ""
        var clearedOn = ""
        cancelledThenCleanedUp {
            finishReplace(io, deleteRender = { deletedOn = threadName() }, clearSaving = { clearedOn = threadName() })
        }
        assertEquals("test-io", deletedOn)
        assertEquals("test-screen", clearedOn)
    }

    @Test
    fun aReplaceThatWasNotCancelledCleansUpTheSameWay() = runBlocking {
        val steps = mutableListOf<String>()
        finishReplace(io, deleteRender = { steps += "delete" }, clearSaving = { steps += "clear" })
        assertEquals(listOf("delete", "clear"), steps)
    }

    @Test
    fun theReplaceCleansUpThroughThatFunctionInItsFinally() {
        val text = SourceScan.code(File(SourceScan.main, "ui/editor/EditorSession.kt"))
        val fn = text.substring(text.indexOf("fun replace("))
        val fin = fn.substring(fn.indexOf("} finally {"), fn.indexOf("fun restore("))
        assertTrue(fin.contains("finishReplace(deleteRender = { rendered?.dir?.deleteRecursively() }, clearSaving = { saving = null })"))
    }
}
