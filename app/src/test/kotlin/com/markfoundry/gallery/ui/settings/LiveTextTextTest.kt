package com.markfoundry.gallery.ui.settings

import com.markfoundry.gallery.data.TextCounts
import com.markfoundry.gallery.ml.ocr.TextPhase
import com.markfoundry.gallery.ml.ocr.TextProgress
import com.markfoundry.gallery.ml.ocr.TextWorkState
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTextTextTest {
    private val idle = TextWorkState()
    private val running = TextWorkState(running = true)
    private val waiting = TextWorkState(waiting = true)
    private val half = TextProgress(TextPhase.IDLE, done = 620, total = 1240)
    private val done = TextProgress(TextPhase.IDLE, done = 1240, total = 1240)
    private val counts = TextCounts(scanned = 620, withText = 140)

    private fun action(index: Boolean = true, p: TextProgress = half, w: TextWorkState = idle, paused: Boolean = false) =
        LiveTextText.action(index, p, w, paused)

    private fun line(on: Boolean = true, index: Boolean = true, bytes: Long = 700_000, c: TextCounts = counts, p: TextProgress = half, w: TextWorkState = idle, paused: Boolean = false, charging: Boolean = true, retrying: Boolean = false) =
        LiveTextText.indexLine(on, index, bytes, c, p, w, paused, charging, Locale.US, retrying = retrying)

    @Test
    fun theAboutTextIsHonestAboutWhatItReads() {
        val about = LiveTextText.about(6252)
        assertTrue(LiveTextText.LIMITS.contains("printed Chinese and English only"))
        // The limits the brief names: no handwriting, no Hindi yet.
        assertTrue(LiveTextText.LIMITS.contains("handwriting"))
        assertTrue(LiveTextText.LIMITS.contains("Hindi"))
        // Found on the first real run: PP-OCRv4 drops spaces in small English print.
        assertTrue(LiveTextText.LIMITS.contains("spaces"))
        assertTrue(about.contains("6,252"))
        assertFalse(LiveTextText.about(0).contains("0 photos"))
        assertTrue(LiveTextText.PRIVACY.contains("never sends a photo or a word"))
        assertTrue(LiveTextText.STORED.contains("Trash") && LiveTextText.STORED.contains("Vault"))
    }

    @Test
    fun theButtonIsScanNowPauseOrResumeAndNothingWhenThereIsNothingToDo() {
        assertEquals(TextAction.SCAN_NOW, action())
        assertEquals(TextAction.PAUSE, action(w = running))
        assertEquals(TextAction.PAUSE, action(w = waiting))
        assertEquals(TextAction.RESUME, action(paused = true))
        assertEquals(TextAction.NONE, action(p = done))
        assertEquals(TextAction.NONE, action(index = false))
    }

    @Test
    fun theIndexLineSaysWhatIsHappeningAndWhy() {
        assertEquals("Indexed 620 of 1,240", line())
        assertEquals("Up to date: 1,240 photos, 140 with text, 700 KB", line(p = done, c = TextCounts(1240, 140)))
        assertEquals("Paused. Indexed 620 of 1,240", line(paused = true))
        assertEquals("Waits for the charger. Turn off Only while charging to start now. Indexed 620 of 1,240", line(w = waiting))
        assertEquals("Waits until the battery is not low. Indexed 620 of 1,240", line(w = waiting, charging = false))
        // A Scan now that could not get the gate, or a pass the phone held back, is queued for its retry: not "waits for the charger".
        assertEquals("Will try again in a few minutes. Indexed 620 of 1,240", line(w = waiting, retrying = true))
        assertEquals("Will try again in a few minutes. Indexed 620 of 1,240", line(w = waiting, charging = false, retrying = true))
        assertEquals("a pass that runs says nothing of a retry", "Indexed 620 of 1,240. About 3 minutes left", line(p = half.copy(perSecond = 5f), w = running, retrying = true))
        assertEquals("Indexed 620 of 1,240. About 3 minutes left", line(p = half.copy(perSecond = 5f), w = running))
        assertEquals("Live Text is off. The index is kept (700 KB).", line(on = false))
        assertEquals("Live Text is off.", line(on = false, bytes = 0))
        assertEquals("Search is off. The text index is kept (700 KB).", line(index = false))
        assertEquals("Search is off.", line(index = false, bytes = 0))
        assertEquals("No photos to read yet.", line(p = TextProgress(TextPhase.IDLE, 0, 0)))
    }

    @Test
    fun withoutTheModelFilesThereIsNothingToScanWithAndTheLineSaysWhere() {
        assertEquals(TextAction.NONE, LiveTextText.action(true, half, idle, false, modelReady = false))
        assertEquals(TextAction.NONE, LiveTextText.action(true, half, running, false, modelReady = false))
        assertEquals(TextAction.SCAN_NOW, LiveTextText.action(true, half, idle, false, modelReady = true))
        val waitingForModel = LiveTextText.indexLine(true, true, 0, counts, half, idle, false, true, Locale.US, modelReady = false)
        assertEquals("Waiting for the model files. Download them under Model files above", waitingForModel)
        // The kept index is still mentioned, and Live Text or Search off still win.
        assertTrue(LiveTextText.indexLine(true, true, 700_000, counts, half, idle, false, true, Locale.US, modelReady = false).endsWith("The text index is kept (700 KB)"))
        assertEquals("Live Text is off.", LiveTextText.indexLine(false, true, 0, counts, half, idle, false, true, Locale.US, modelReady = false))
        assertEquals("Search is off.", LiveTextText.indexLine(true, false, 0, counts, half, idle, false, true, Locale.US, modelReady = false))
    }

    @Test
    fun theWordsSayTheModelFilesAreDownloadedNotBundled() {
        assertTrue(LiveTextText.PRIVACY.contains("downloaded once, after you say yes"))
        assertTrue(LiveTextText.PRIVACY.contains("about 16 MB"))
        assertFalse(LiveTextText.PRIVACY.contains("inside the app"))
        assertFalse(LiveTextText.about(100).contains("inside the app"))
        assertEquals("Get Live Text", LiveTextText.OFFER_CHIP)
    }

    @Test
    fun theSpokenProgressChangesEveryTenPercentOnly() {
        assertEquals("Indexed 50 percent", LiveTextText.spokenProgress(half))
        assertEquals("Indexed 50 percent", LiveTextText.spokenProgress(half.copy(done = 679)))
        assertEquals("Indexed 60 percent", LiveTextText.spokenProgress(half.copy(done = 744)))
    }

    @Test
    fun theDeleteDialogSaysWhatHappensNext() {
        assertTrue(LiveTextText.deleteBody(700_000, indexOn = true, locale = Locale.US).contains("again from the beginning"))
        assertTrue(LiveTextText.deleteBody(700_000, indexOn = false, locale = Locale.US).contains("Scan now"))
        assertTrue(LiveTextText.deleteBody(700_000, indexOn = true, locale = Locale.US).contains("700 KB"))
    }
}
