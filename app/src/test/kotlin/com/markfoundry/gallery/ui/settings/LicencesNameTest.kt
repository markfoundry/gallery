package com.markfoundry.gallery.ui.settings

import com.markfoundry.gallery.settings.Page
import com.markfoundry.gallery.settings.SettingsRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LicencesNameTest {
    @Test
    fun theRowTheSearchResultTheTitleAndTheAboutTextCallItOneThing() {
        val name = Page.LICENCES.title
        assertEquals(name, SettingsRegistry.Cards.licences.title)
        assertTrue(AboutText.LICENCE, AboutText.LICENCE.endsWith("listed under $name."))
        // The About row takes the page's title itself, not a copy of it.
        val row = File("src/main/kotlin/com/markfoundry/gallery/ui/settings/AboutPage.kt").readText()
        assertTrue(row.contains("Page.LICENCES.title"))
    }
}
