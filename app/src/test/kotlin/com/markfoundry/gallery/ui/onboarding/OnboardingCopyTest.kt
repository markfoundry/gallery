package com.markfoundry.gallery.ui.onboarding

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.PartialKind
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingCopyTest {
    @Test
    fun theBannerCountsInTheUsersNumbers() {
        assertEquals("Showing 1 selected photo", OnboardingCopy.partialBanner(1, Locale.US))
        assertEquals("Showing 24 selected photos", OnboardingCopy.partialBanner(24, Locale.US))
        assertEquals("Showing 0 selected photos", OnboardingCopy.partialBanner(0, Locale.US))
        assertEquals("Showing 1,204 selected photos", OnboardingCopy.partialBanner(1204, Locale.US))
    }

    /**
     * With only the photo or only the video permission allowed (two switches on Android 13) the grid shows every photo or
     * every video. The banner said "Showing 11 selected photos" with "Select more", and nothing had been selected.
     */
    @Test
    fun oneKindAllowedIsNotCalledSelected() {
        assertEquals(PartialKind.PHOTOS_ONLY, MediaAccess.partialKind(images = true, video = false))
        assertEquals(PartialKind.VIDEOS_ONLY, MediaAccess.partialKind(images = false, video = true))
        // Neither as a whole: what shows is what the user chose in the system's own chooser.
        assertEquals(PartialKind.CHOSEN, MediaAccess.partialKind(images = false, video = false))
        for (kind in listOf(PartialKind.PHOTOS_ONLY, PartialKind.VIDEOS_ONLY)) {
            val text = OnboardingCopy.partialBanner(11, Locale.US, kind)
            assertFalse(text, text.contains("selected"))
            assertFalse("there is no chooser to open", OnboardingCopy.offersSelectMore(kind))
        }
        assertEquals("Showing videos only. Photos are not allowed.", OnboardingCopy.partialBanner(11, Locale.US, PartialKind.VIDEOS_ONLY))
        assertTrue(OnboardingCopy.offersSelectMore(PartialKind.CHOSEN))
    }

    @Test
    fun theButtonSaysWhatItDoes() {
        assertEquals("Allow access to photos", OnboardingCopy.button(WelcomeAction.REQUEST))
        assertEquals("Android asks next. Choose all photos or only some.", OnboardingCopy.helper(WelcomeAction.REQUEST, 35))
        assertEquals("Open settings", OnboardingCopy.button(WelcomeAction.OPEN_SETTINGS))
        assertEquals(
            "Photo access is off. Turn it on under Permissions > Photos and videos.",
            OnboardingCopy.helper(WelcomeAction.OPEN_SETTINGS, 33),
        )
        assertEquals(
            "Photo access is off. Turn it on under Permissions > Files and media.",
            OnboardingCopy.helper(WelcomeAction.OPEN_SETTINGS, 30),
        )
    }

    @Test
    fun theWelcomeCountsTheLooksTheAppHas() {
        // The text said "Four Looks" for a while after the fifth (Dot) arrived.
        val words = mapOf(3 to "Three", 4 to "Four", 5 to "Five", 6 to "Six", 7 to "Seven")
        val shape = OnboardingCopy.FACTS.single { it.title == "Yours to shape" }.body
        assertTrue(shape, shape.startsWith("${words.getValue(com.markfoundry.gallery.settings.LookPresets.all.size)} Looks"))
    }

    @Test
    fun theWelcomeHasThreeFacts() {
        assertEquals(listOf("Nothing of yours is sent unless you ask", "Trash first", "Yours to shape"), OnboardingCopy.FACTS.map { it.title })
        assertEquals("${AppInfo.NAME} goes online to download model files you agree to, and to back up to a bucket you set up yourself, encrypted first. Nothing else.", OnboardingCopy.FACTS.first().body)
        assertEquals("Your photos stay with you", OnboardingCopy.HEADLINE.replace('\n', ' '))
    }

    @Test
    fun theSheetNamesTheAppFromItsResource() {
        val body = OnboardingCopy.sheetBody("Loupe")
        assertTrue(body.endsWith("Allow media management and Loupe can do it in one tap."))
        assertFalse(body.contains("${AppInfo.NAME} can"))
    }

    @Test
    fun noticesAreShortAndPlain() {
        assertEquals("Showing all photos", OnboardingCopy.notice(Notice.SHOWING_ALL))
        assertEquals("Media management is on", OnboardingCopy.notice(Notice.MEDIA_MANAGEMENT_ON))
    }

    @Test
    fun noExclamationMarksAnywhere() {
        val all = OnboardingCopy.FACTS.flatMap { listOf(it.title, it.body) } + WelcomeAction.entries.flatMap {
            listOf(OnboardingCopy.button(it), OnboardingCopy.helper(it, 35))
        } + listOf(
            OnboardingCopy.HEADLINE, OnboardingCopy.SELECT_MORE, OnboardingCopy.ALLOW_ALL, OnboardingCopy.HIDE_BANNER, OnboardingCopy.SHEET_TITLE,
            OnboardingCopy.sheetBody("Photos"), OnboardingCopy.SHEET_TRASH, OnboardingCopy.SHEET_ALLOW, OnboardingCopy.SHEET_NOT_NOW,
        ) + Notice.entries.map(OnboardingCopy::notice)
        for (s in all) assertFalse(s, s.contains('!'))
    }
}
