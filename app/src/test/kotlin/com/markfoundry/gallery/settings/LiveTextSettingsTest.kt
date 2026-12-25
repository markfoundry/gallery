package com.markfoundry.gallery.settings

import com.markfoundry.gallery.data.SqliteTextIndexStore
import com.markfoundry.gallery.ml.ocr.LiveTextRuntime
import com.markfoundry.gallery.settings.PrivacyReport.Folder
import com.markfoundry.gallery.settings.PrivacyReport.StoreGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Live Text's settings, its Privacy rows and its licences (docs/LIVE-TEXT.md). */
class LiveTextSettingsTest {
    private val defaults = AppSettings()
    private val phone = Env(sdk = 36, systemDark = true)

    @Test
    fun theThreeKeysAreAdditiveAndOnByDefault() {
        assertTrue(defaults.liveTextEnabled && defaults.liveTextIndex && defaults.liveTextCharging)
        val old = org.json.JSONObject(defaults.toJson()).apply { remove("liveTextEnabled"); remove("liveTextIndex"); remove("liveTextCharging") }
        val read = AppSettings.fromJson(old.toString())
        assertTrue(read.liveTextEnabled && read.liveTextIndex && read.liveTextCharging)
        assertFalse(AppSettings.fromJson("""{"liveTextIndex":false}""").liveTextIndex)
        assertFalse(AppSettings.fromJson("""{"liveTextEnabled":false}""").liveTextEnabled)
        // Not a boolean: the default, as every other switch.
        assertTrue(AppSettings.fromJson("""{"liveTextCharging":"no"}""").liveTextCharging)
    }

    @Test
    fun searchAndChargingWaitForLiveTextAndTheIndex() {
        val r = SettingsRegistry
        assertEquals(Availability.Enabled, r.liveTextEnabled.availability(defaults, phone))
        assertEquals(Availability.Enabled, r.liveTextIndex.availability(defaults, phone))
        assertEquals(Availability.Enabled, r.liveTextCharging.availability(defaults, phone))
        val off = defaults.copy(liveTextEnabled = false)
        assertEquals(Availability.Disabled(SettingsRegistry.LIVE_TEXT_OFF), r.liveTextIndex.availability(off, phone))
        assertEquals(Availability.Disabled(SettingsRegistry.LIVE_TEXT_OFF), r.liveTextCharging.availability(off, phone))
        val noIndex = defaults.copy(liveTextIndex = false)
        assertEquals(Availability.Disabled(SettingsRegistry.LIVE_TEXT_INDEX_OFF), r.liveTextCharging.availability(noIndex, phone))
    }

    @Test
    fun theSettingsAndTheirCardsAreFoundAndHaveAPage() {
        fun keys(q: String) = SettingsRegistry.search(q, defaults, phone).map { it.key }
        assertEquals("liveTextEnabled", keys("live text").first())
        assertTrue("liveTextEnabled" in keys("ocr"))
        assertTrue("liveTextIndex" in keys("search text"))
        assertTrue("liveTextIndexCard" in keys("scan now"))
        assertTrue("liveTextAbout" in keys("handwriting"))
        assertTrue("liveTextModel" in keys("model files"))
        assertEquals(Page.LIVE_TEXT, SettingsIndex.pageOf("liveTextModel"))
        assertEquals(Page.LIVE_TEXT, Page.of("livetext"))
        assertTrue(Page.LIVE_TEXT in SettingsIndex.layout)
        assertEquals("On, copy text and search it", SettingsIndex.summary(Page.LIVE_TEXT, defaults, phone))
        assertEquals("On, copy text from a photo", SettingsIndex.summary(Page.LIVE_TEXT, defaults.copy(liveTextIndex = false), phone))
        assertEquals("Off", SettingsIndex.summary(Page.LIVE_TEXT, defaults.copy(liveTextEnabled = false), phone))
        assertEquals(Page.LIVE_TEXT, SettingsIndex.pageOf("liveTextIndexCard"))
    }

    @Test
    fun liveTextKeepsItsIndexAndStateInNoBackup() {
        val stored = PrivacyReport.stored.filter { it.group == StoreGroup.LIVE_TEXT }
        // One folder, the one the code writes into (the database with its journal files, and the paused flag), so renaming it fails here.
        assertEquals(listOf(SqliteTextIndexStore.DIR), stored.map { it.path })
        assertTrue(stored.all { it.folder == Folder.NO_BACKUP })
        assertEquals("text-index.db", SqliteTextIndexStore.FILE_NAME)
        assertEquals("state.json", LiveTextRuntime.STATE_FILE)
        // It says the text is plain, not that it is encrypted.
        assertTrue(stored.first().what.contains("plain text"))
    }
}
