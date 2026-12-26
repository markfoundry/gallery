package com.markfoundry.gallery.ui.tour

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TourCopyTest {
    @Test
    fun everyTipHasItsSentence() {
        assertEquals("Press and hold a person, pet or object to lift it out of the photo.", TourCopy.sentence(TourStop.LIFT))
        assertEquals("Pinch or double-tap to zoom, and swipe down to close.", TourCopy.sentence(TourStop.ZOOM))
        assertEquals("Search by what is in a photo, like bike or christmas tree.", TourCopy.sentence(TourStop.SEARCH))
        assertEquals("Lock private photos in the Vault, behind a PIN.", TourCopy.sentence(TourStop.VAULT))
        for (stop in TourStop.entries) assertTrue(stop.name, TourCopy.sentence(stop).isNotBlank())
    }

    @Test
    fun theZoomTipOnlyPromisesTheSwipeWhileTheSettingIsOn() {
        assertEquals(TourCopy.ZOOM, TourCopy.sentence(TourStop.ZOOM, swipeDownToClose = true))
        assertEquals("Pinch or double-tap to zoom.", TourCopy.sentence(TourStop.ZOOM, swipeDownToClose = false))
        assertFalse(TourCopy.sentence(TourStop.ZOOM, swipeDownToClose = false).contains("swipe", ignoreCase = true))
        // The other tips do not depend on the setting.
        for (stop in listOf(TourStop.LIFT, TourStop.SEARCH, TourStop.VAULT)) {
            assertEquals(TourCopy.sentence(stop, true), TourCopy.sentence(stop, false))
        }
    }

    @Test
    fun theButtonsReadNextThenDone() {
        assertEquals("Next", TourCopy.advance(isLast = false))
        assertEquals("Done", TourCopy.advance(isLast = true))
        assertEquals("Skip", TourCopy.SKIP)
    }

    @Test
    fun talkBackHearsWhichTipItIs() {
        assertEquals("Tip 1 of 4. ${TourCopy.LIFT}", TourCopy.spoken(0, 4, TourCopy.LIFT))
        assertEquals("Tip 2 of 2. ${TourCopy.VAULT}", TourCopy.spoken(1, 2, TourCopy.VAULT))
        assertEquals("Tip 3 of 4", TourCopy.position(2, 4))
    }

    @Test
    fun theAboutRowCountsTheTipsTheTourHas() {
        assertEquals("Take the tour", TourCopy.ABOUT_TITLE)
        assertEquals("Four tips, about 20 seconds", TourCopy.aboutSubtitle(4))
        assertEquals("Three tips, about 20 seconds", TourCopy.aboutSubtitle(3))
        assertEquals("Two tips, about 20 seconds", TourCopy.aboutSubtitle(2))
        assertEquals("One tip, about 20 seconds", TourCopy.aboutSubtitle(1))
    }

    @Test
    fun theLiftDemoShowsTheViewersOwnFourActions() {
        assertEquals(listOf("Copy", "Share", "Save", "Edit"), TourCopy.LIFT_ACTIONS)
    }

    @Test
    fun theGesturesNamedAreTheOnesTheReadmeStates() {
        // docs: README "Swipe between photos. Pinch or double-tap to zoom. Swipe down to close." and the Vault's 6-digit PIN.
        val readme = File("../README.md").readText()
        assertTrue(readme.contains("Pinch or double-tap to zoom. Swipe down to close."))
        assertTrue(readme.contains("Open it with a 6-digit PIN"))
        assertTrue(TourCopy.ZOOM.contains("Pinch or double-tap to zoom"))
        assertTrue(TourCopy.ZOOM.contains("swipe down to close"))
    }

    @Test
    fun noExclamationMarksNoBrandNameNoWordsAboutRecognisingPeople() {
        val all = TourStop.entries.flatMap { listOf(TourCopy.sentence(it, true), TourCopy.sentence(it, false)) } + listOf(
            TourCopy.NEXT, TourCopy.SKIP, TourCopy.DONE, TourCopy.CARD_TITLE, TourCopy.CARD_BODY, TourCopy.CARD_CLOSE, TourCopy.ABOUT_TITLE,
            TourCopy.ZOOM_LABEL_DOUBLE_TAP, TourCopy.ZOOM_LABEL_SWIPE,
        ) + TourCopy.LIFT_ACTIONS
        for (s in all) {
            assertFalse(s, s.contains('!'))
            assertFalse(s, s.contains("Nothing"))
            for (word in listOf("recognis", "recogniz", "who is")) assertFalse("$s: $word", s.contains(word, ignoreCase = true))
            assertFalse("$s: faces", Regex("""\bfaces?\b""", RegexOption.IGNORE_CASE).containsMatchIn(s))
        }
    }
}
