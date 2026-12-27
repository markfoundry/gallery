package com.markfoundry.gallery.actions

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.ui.freeup.NoRequests
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A Trash, Restore or Delete wait (the bulk actions' turns, a conversion's Trash request, Free up space's move) ends on the answer of ITS dialog:
 * a write dialog answered while it is open must not end it, or the engine reads MediaStore before the user answered and stops its turns.
 */
class OtherAnswersTest {
    // The process's counter is read by other tests: it is put back as found.
    private var before = 0

    @Before
    fun noteTheProcessCounter() {
        before = ProcessDialogs.ANSWERED.get()
    }

    @After
    fun putTheProcessCounterBack() {
        ProcessDialogs.ANSWERED.set(before)
    }

    @Test
    fun aWriteAnsweredWhileATrashWaitIsOpenDoesNotEndIt() {
        val answers = OtherAnswers()
        // What the waits read when they send their request: the screen's own count, and the process's.
        val seenOwn = answers.count
        val seenProcess = ProcessDialogs.ANSWERED.get()
        assertFalse("a write's answer ends no Trash wait", answers.record(DialogAnswer.Kind.WRITE))
        assertEquals("the screen's count did not move", seenOwn, answers.count)
        assertEquals("nor the process's", seenProcess, ProcessDialogs.ANSWERED.get())
    }

    @Test
    fun theTrashAnswerEndsIt() {
        val answers = OtherAnswers()
        val seenOwn = answers.count
        val seenProcess = ProcessDialogs.ANSWERED.get()
        answers.record(DialogAnswer.Kind.WRITE)
        assertTrue("the Trash dialog's own answer ends the wait", answers.record(DialogAnswer.Kind.OTHER))
        assertTrue(answers.count > seenOwn)
        assertEquals(seenProcess + 1, ProcessDialogs.ANSWERED.get())
    }

    @Test
    fun freeUpSpacesTurnStillGetsItsAnswerAndOnlyThatOne() {
        // The move's requests read the process's count (NoRequests and the shell's requests both do: FreeUpGuardsTest pins the second), and a
        // turn waits while it is what it was when the request was sent.
        val answers = OtherAnswers()
        val seen = NoRequests.answered
        answers.record(DialogAnswer.Kind.WRITE)
        assertFalse("a write answered during the turn does not end it", NoRequests.answered > seen)
        answers.record(DialogAnswer.Kind.OTHER)
        assertTrue("the Trash answer does", NoRequests.answered > seen)
    }

    @Test
    fun theScreenCountsAndCallsBackThroughItOnly() {
        val code = SourceScan.code(File(SourceScan.main, "actions/MediaActions.kt"))
        val at = code.indexOf("internal fun onSystemResult(")
        val body = code.substring(at, SourceScan.close(code, code.indexOf('{', at)))
        assertTrue("the answer is recorded by its kind", body.contains("val endsAWait = others.record(kind)"))
        assertTrue("and only an answer that ends a wait calls back (a conversion settles on it)", body.contains("if (endsAWait) onAnswered?.invoke()"))
        assertEquals("the callback is called nowhere else", 1, Regex("""onAnswered\?\.invoke\(\)""").findAll(code).count())
        assertFalse("no count of its own beside the recorder", Regex("""answered\+\+|ANSWERED\.incrementAndGet\(\)""").containsMatchIn(code.substringBefore("internal class OtherAnswers")))
        assertTrue("both kinds still refresh the screen", body.contains("changed()") && !Regex("""if \([^)]*\) changed\(\)""").containsMatchIn(body))
        assertTrue("the count the waits read is the recorder's", code.contains("val answered: Int get() = others.count"))
    }
}
