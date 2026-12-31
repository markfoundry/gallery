package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.freeup.FreeUpRefusal
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the pages are drawn where no screenshot test looks: what is big, what is a title, and what is behind "How it works". */
class FreeUpPartsTest {
    private val us = Locale.US

    @Test
    fun onlyTheNumberOfAHeadlineIsBigAndNoWordIsLost() {
        assertEquals(HeadlineParts("41.0 GB", null), HeadlineParts.of("41.0 GB"))
        assertEquals(HeadlineParts("820 B", null), HeadlineParts.of("820 B"))
        assertEquals(HeadlineParts("9,790", "copies match."), HeadlineParts.of(FreeUpText.matchHeadline(9_790, us)))
        assertEquals(HeadlineParts("1", "copy matches."), HeadlineParts.of(FreeUpText.matchHeadline(1, us)))
        assertEquals(HeadlineParts("50", "items are still in Trash."), HeadlineParts.of(FreeUpText.stillInTrashHeadline(50, us)))
        // A sentence with no number at its start is never drawn in the display type.
        for (words in listOf(FreeUpText.movedHeadline(212, us), FreeUpText.MOVE_STOPPED, FreeUpText.MAY_BE_IN_TRASH, FreeUpText.WAITING_FOR_ANDROID, FreeUpText.NOTHING_NEW_MOVED, FreeUpText.nothingMoved())) {
            assertEquals(HeadlineParts(null, words), HeadlineParts.of(words))
        }
        // A bucket's verified line: the count is the number, the rest (the size too) is its sentence.
        val verified = HeadlineParts.of(BucketText.verified(1_198, 17_600_000_000L, us))
        assertEquals("1,198", verified.figure)
        assertTrue(verified.words!!.startsWith("items (17.6 GB) are verified"))
        // Whatever the split, the parts joined are the headline.
        for (big in listOf("41.0 GB", FreeUpText.matchHeadline(9_790, us), FreeUpText.movedHeadline(3, us), BucketText.verified(2, 5, us))) {
            val p = HeadlineParts.of(big)
            assertEquals(big, listOfNotNull(p.figure, p.words).joinToString(" "))
        }
    }

    @Test
    fun everyRefusalHasAShortTitleThatIsNotASentence() {
        for (r in FreeUpRefusal.entries + null) {
            val title = FreeUpText.refusalTitle(r)
            assertTrue("$r: $title", title.length in 5..28)
            assertFalse("$r: a title has no full stop", title.endsWith("."))
            assertFalse("$r: sentence case", title.drop(1).any { it.isUpperCase() } && !title.contains("Wi-Fi") && !title.contains("Free up") && !title.contains("Vault"))
            assertFalse("$r", title.contains("bucket", ignoreCase = true))
        }
        assertEquals("Back up first", FreeUpText.refusalTitle(FreeUpRefusal.NO_DESTINATION))
        assertEquals("Could not read your backup", FreeUpText.refusalTitle(null))
    }

    @Test
    fun theLinesAlwaysInViewAreShortAndTheLongOnesAreBehindTheRow() {
        // The house rule: what is always in view is under 90 characters.
        for (line in listOf(FreeUpText.PROMISE, FreeUpText.READY_PROMISE, FreeUpText.MOVING_STAY, FreeUpText.CHECKING_NOTE, FreeUpText.refusal(FreeUpRefusal.NO_DESTINATION, ""))) {
            assertTrue(line, line.length < 90)
        }
        assertTrue(FreeUpText.PROMISE.contains("30 days"))
        // Staying on the screen is what stops a move, so it is in view while photos move and not behind the row.
        assertTrue(FreeUpText.MOVING_STAY.contains("turning the screen off stops the move"))
        // The Cleanup card's line fits its two lines.
        assertTrue(FreeUpText.cardStatus(null, 0, 41_000_000_000L, 0, us)!!.length <= 45)
        assertTrue(FreeUpText.cardStatus(null, 0, 0, 41_000_000_000L, us)!!.length <= 45)
    }

    @Test
    fun noButtonUsesTheOldWords() {
        val labels = FreeUpAction.entries.map { FreeUpText.actionLabel(it, 3, us) }
        for (old in listOf("Go on", "Change what is checked", "Back to the checked copies", "See them", "Show them", "Open Back up", "Open the Vault")) {
            assertFalse(old, old in labels)
        }
        assertEquals("Open Backup", FreeUpText.actionLabel(FreeUpAction.BACK_UP_PHOTOS))
        assertEquals("Back up now", FreeUpText.actionLabel(FreeUpAction.BACK_UP_NOW))
    }
}
