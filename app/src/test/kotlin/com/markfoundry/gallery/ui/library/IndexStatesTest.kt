package com.markfoundry.gallery.ui.library

import com.markfoundry.gallery.data.IndexProgress
import com.markfoundry.gallery.data.IndexStatus
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Env
import com.markfoundry.gallery.settings.Page
import com.markfoundry.gallery.settings.SettingsIndex
import com.markfoundry.gallery.settings.SettingsRegistry
import com.markfoundry.gallery.ui.settings.IndexRowText
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The library index's words on screen (design 5.4 and 5.44). */
class IndexStatesTest {
    private val uk = Locale.UK

    @Test
    fun theFirstReadCountsOnceTheTotalIsKnown() {
        assertEquals("Reading your library...", ReadingText.of(null, uk))
        assertEquals("Reading your library...", ReadingText.of(IndexProgress(0, 0), uk))
        assertEquals("Reading 4,120 of 15,312", ReadingText.of(IndexProgress(4_120, 15_312), uk))
        assertEquals("Reading 15,312 of 15,312", ReadingText.of(IndexProgress(15_400, 15_312), uk))
        assertEquals("Reading 4.120 of 15.312", ReadingText.of(IndexProgress(4_120, 15_312), Locale.GERMANY))
    }

    @Test
    fun theRebuildRowSaysWhatItDoesOrHowFarItIs() {
        assertEquals(IndexRowText.IDLE, IndexRowText.supporting(IndexStatus(), null, uk))
        assertEquals("${IndexRowText.IDLE} · 2.1 MB", IndexRowText.supporting(IndexStatus(), 2_100_000, uk))
        val running = IndexStatus(IndexProgress(300, 1_200), rebuilding = true)
        assertEquals("Reading 300 of 1,200", IndexRowText.supporting(running, 2_100_000, uk))
    }

    @Test
    fun rebuildSitsOnPrivacyAsAnAdvancedRowAndIsFoundBySearch() {
        val card = SettingsRegistry.Cards.rebuildIndex
        val phone = Env(sdk = 36, systemDark = false, canOpenRoutes = true)
        assertEquals(Page.PRIVACY, SettingsIndex.pageOf(card.key))
        assertFalse(card.simple)
        fun shown(advanced: Boolean) = SettingsIndex.shown(Page.PRIVACY, AppSettings(), phone, advanced).flatMap { it.entries }.map { it.key }
        assertTrue(card.key in shown(advanced = true))
        assertFalse(card.key in shown(advanced = false))
        assertEquals(card.key, SettingsRegistry.search("rebuild", AppSettings(), phone).first().key)
    }
}
