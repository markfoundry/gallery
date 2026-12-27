package com.markfoundry.gallery.actions

import com.markfoundry.gallery.SourceScan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
        assertEquals(DialogAnswer.Delivered.TO_WAITER, dialog.answer(true))
        assertEquals(true, withTimeout(5_000) { dialog.await(wait) })
        assertFalse(dialog.isWaiting)
    }

    @Test
    fun anAnswerWithNobodyWaitingIsSaidToBeLost() {
        assertEquals(DialogAnswer.Delivered.NOBODY, DialogAnswer().answer(true))
    }

    @Test
    fun aWaitNobodyAnswersEndsAfterTheTimeAndALateAnswerSaysItCameTooLate() = runBlocking {
        val dialog = DialogAnswer(timeoutMs = 50)
        val wait = dialog.open()
        assertNull(withTimeout(5_000) { dialog.await(wait) })
        assertFalse(dialog.isWaiting)
        assertEquals(DialogAnswer.Delivered.TOO_LATE, dialog.answer(true))
        // The end is remembered until the next dialog opens, so a second answer is told the same.
        assertEquals(DialogAnswer.Delivered.TOO_LATE, dialog.answer(true))
    }

    @Test
    fun aNewDialogReplacesAnOpenWaitWithNoAndResetsTheLateMark() = runBlocking {
        val dialog = DialogAnswer(timeoutMs = 50)
        val old = dialog.open()
        assertNull(withTimeout(5_000) { dialog.await(old) })
        val first = dialog.open()
        val second = dialog.open()
        assertEquals(false, withTimeout(5_000) { dialog.await(first) })
        assertTrue(dialog.isWaiting)
        assertEquals(DialogAnswer.Delivered.TO_WAITER, dialog.answer(true))
        assertEquals(true, withTimeout(5_000) { dialog.await(second) })
        assertEquals("a fresh dialog's loss is not 'too late'", DialogAnswer.Delivered.NOBODY, dialog.answer(true))
    }

    @Test
    fun aDialogThatCouldNotBeShownIsClosedAndLeavesNoWait() {
        val dialog = DialogAnswer()
        val wait = dialog.open()
        dialog.close(wait)
        assertFalse(dialog.isWaiting)
    }

    @Test
    fun aWriteThatIsCancelledWhileWaitingClosesItsWaitSoTheNextAnswerIsNotSwallowed() = runBlocking {
        val dialog = DialogAnswer()
        val wait = dialog.open()
        val writer = launch(Dispatchers.Default) { dialog.await(wait) }
        withTimeout(5_000) { while (!dialog.isWaiting) delay(5) }
        delay(50)
        // The screen's scope died with the recreation: the write is cancelled while Android is still asking.
        writer.cancel()
        writer.join()
        assertFalse("the dead wait is closed", dialog.isWaiting)
        assertEquals("the answer that follows is reported lost, not delivered to nobody", DialogAnswer.Delivered.NOBODY, dialog.answer(true))
        // And a new write's dialog is not mixed up with it.
        val next = dialog.open()
        assertEquals(DialogAnswer.Delivered.TO_WAITER, dialog.answer(true))
        assertEquals(true, withTimeout(5_000) { dialog.await(next) })
    }

    @Test
    fun theAnswerOfAnotherKindOfDialogIsNotAWritesAnswer() = runBlocking {
        val dialog = DialogAnswer()
        val wait = dialog.open()
        assertEquals(DialogAnswer.Delivered.NOT_A_WRITE, dialog.answer(true, DialogAnswer.Kind.OTHER))
        assertTrue("the write dialog is still waited for", dialog.isWaiting)
        assertEquals(DialogAnswer.Delivered.TO_WAITER, dialog.answer(false, DialogAnswer.Kind.WRITE))
        assertEquals(false, withTimeout(5_000) { dialog.await(wait) })
    }

    @Test
    fun aTrashDialogStillOpenWhenAWriteDialogOpensCannotHandItsLateAnswerToTheWrite() = runBlocking {
        val dialog = DialogAnswer()
        // The Trash dialog was shown first (it has no wait of its own); the write dialog opens while it is still up.
        val write = dialog.open()
        val waiter = async(Dispatchers.Default) { dialog.await(write) }
        withTimeout(5_000) { while (!dialog.isWaiting) delay(5) }
        // The Trash dialog answers late, through its own launcher: dropped, and the write keeps waiting for its own answer.
        assertEquals(DialogAnswer.Delivered.NOT_A_WRITE, dialog.answer(true, DialogAnswer.Kind.OTHER))
        assertTrue(dialog.isWaiting)
        assertFalse("the write has not been answered by it", waiter.isCompleted)
        assertEquals(DialogAnswer.Delivered.TO_WAITER, dialog.answer(false, DialogAnswer.Kind.WRITE))
        assertEquals("the write got its own answer, not the Trash dialog's yes", false, withTimeout(5_000) { waiter.await() })
    }

    @Test
    fun anAnswerCompletesAWaitThatStartedOnAnotherThread() = runBlocking {
        val dialog = DialogAnswer()
        val wait = dialog.open()
        val writer = async(Dispatchers.Default) { dialog.await(wait) }
        withTimeout(5_000) { while (!dialog.isWaiting) delay(5) }
        assertEquals(DialogAnswer.Delivered.TO_WAITER, dialog.answer(true))
        assertEquals(true, withTimeout(5_000) { writer.await() })
    }

    @Test
    fun theDeferredStaysUnusedAfterCompletionAndCompletesOnce() = runBlocking {
        val dialog = DialogAnswer()
        val wait: CompletableDeferred<Boolean> = dialog.open()
        dialog.answer(true)
        assertTrue(wait.isCompleted)
        assertEquals(DialogAnswer.Delivered.NOBODY, dialog.answer(false))
    }

    @Test
    fun anOtherDialogThatNeverAnsweredLeavesNothingBehindForTheNextWriteDialog() = runBlocking {
        val dialog = DialogAnswer()
        // A Trash dialog whose launcher was disposed (the screen left) never answers: nothing of it is kept here, so the write dialog is not affected.
        val wait = dialog.open()
        assertEquals(DialogAnswer.Delivered.TO_WAITER, dialog.answer(true))
        assertEquals(true, withTimeout(5_000) { dialog.await(wait) })
    }

    @Test
    fun anOtherDialogsAnswerWithNoWriteWaitingIsNotAWritesLostAnswerEither() {
        // Not "nobody was waiting" (a lost write): it was never a write's.
        assertEquals(DialogAnswer.Delivered.NOT_A_WRITE, DialogAnswer().answer(true, DialogAnswer.Kind.OTHER))
    }

    @Test
    fun theTwoLaunchersAreWiredToTheirKindsAndEachDialogIsShownThroughItsOwn() {
        // The answer has no id: which launcher it came back through is the only thing that tells a Trash dialog from a write dialog.
        val media = SourceScan.code(SourceScan.files().single { it.first == "actions/MediaActions.kt" }.second)
        assertEquals(1, Regex("""onSystemResult\(it\.resultCode == Activity\.RESULT_OK, DialogAnswer\.Kind\.WRITE\)""").findAll(media).count())
        assertEquals(1, Regex("""onSystemResult\(it\.resultCode == Activity\.RESULT_OK, DialogAnswer\.Kind\.OTHER\)""").findAll(media).count())
        assertEquals("the write dialog is shown through the write launcher", 1, Regex("""launchWrite\(request\.intentSender\)""").findAll(media).count())
        assertEquals("Trash, Restore, Favorites and Delete through the other one", 1, Regex("""\blaunch\(pending\.intentSender\)""").findAll(media).count())
        assertEquals("write launcher feeds launchWrite, other launcher feeds launch", 1, Regex("""launchWrite = \{ writeLauncher\.launch\(""").findAll(media).count())
        assertEquals(1, Regex("""launch = \{ otherLauncher\.launch\(""").findAll(media).count())
    }
}
