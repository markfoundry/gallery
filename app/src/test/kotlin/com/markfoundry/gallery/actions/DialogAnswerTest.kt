package com.markfoundry.gallery.actions

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The system dialog's answer is the process's: any screen's actions can complete the wait another one started, and a wait nobody answers ends. */
class DialogAnswerTest {
    @Test
    fun anAnswerFromAnotherScreenCompletesTheWaitTheFirstOneStarted() = runBlocking {
        val dialog = DialogAnswer()
        val wait = dialog.open()
        assertTrue(dialog.isWaiting)
        // The first screen was recreated while Android was asking: the answer reaches the new one, which uses the same object.
        assertTrue(dialog.answer(true))
        assertEquals(true, withTimeout(5_000) { dialog.await(wait) })
        assertFalse(dialog.isWaiting)
    }

    @Test
    fun anAnswerWithNobodyWaitingIsSaidToBeLost() {
        assertFalse(DialogAnswer().answer(true))
    }

    @Test
    fun aWaitNobodyAnswersEndsAfterTheTimeAndALateAnswerIsLost() = runBlocking {
        val dialog = DialogAnswer(timeoutMs = 50)
        val wait = dialog.open()
        assertNull(withTimeout(5_000) { dialog.await(wait) })
        assertFalse(dialog.isWaiting)
        assertFalse(dialog.answer(true))
    }

    @Test
    fun aNewDialogReplacesAnOpenWaitWithNo() = runBlocking {
        val dialog = DialogAnswer()
        val first = dialog.open()
        val second = dialog.open()
        assertEquals(false, withTimeout(5_000) { dialog.await(first) })
        assertTrue(dialog.isWaiting)
        dialog.answer(true)
        assertEquals(true, withTimeout(5_000) { dialog.await(second) })
    }

    @Test
    fun aDialogThatCouldNotBeShownIsClosedAndLeavesNoWait() {
        val dialog = DialogAnswer()
        val wait = dialog.open()
        dialog.close(wait)
        assertFalse(dialog.isWaiting)
    }
}
