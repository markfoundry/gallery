package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.settings.Page
import com.markfoundry.gallery.ui.components.dot.pushedTitleInDots
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Under Dot a pushed screen's title is one family: dots when it fits the dot sheet and 16 letters, mono when it does not. */
class PushedTitleTest {
    @Test
    fun everySettingsPageTitleIsDrawnFromDotsSoNoPageSwitchesFamily() {
        val mono = Page.entries.map { it.title }.filterNot(::pushedTitleInDots)
        assertTrue("Titles that fall back to mono next to titles in dots: $mono", mono.isEmpty())
    }

    @Test
    fun theLongestSettingsTitlesAreSixteenLettersAndStillFit() {
        for (title in listOf("Theme and colour", "Delete and share", "Back up settings", "Vault settings", "Delete Vault")) {
            assertTrue(title, pushedTitleInDots(title))
        }
    }

    @Test
    fun aTitleTooLongOrWithALetterThatHasNoDotsIsMono() {
        assertFalse(pushedTitleInDots("Open source licences"))
        assertFalse(pushedTitleInDots("Is this the same person?"))
        assertFalse(pushedTitleInDots("家族"))
        assertFalse(pushedTitleInDots(""))
    }
}
