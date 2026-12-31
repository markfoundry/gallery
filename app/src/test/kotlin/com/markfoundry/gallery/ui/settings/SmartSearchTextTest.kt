package com.markfoundry.gallery.ui.settings

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.ml.smart.ModelPhase
import com.markfoundry.gallery.ml.smart.SmartIndexState
import com.markfoundry.gallery.ml.smart.SmartModelState
import com.markfoundry.gallery.ml.smart.SmartPhase
import com.markfoundry.gallery.ml.smart.SmartProgress
import com.markfoundry.gallery.ml.smart.SmartWorkState
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartSearchTextTest {
    private val idle = SmartWorkState()
    private val running = SmartWorkState(running = true)
    private val waiting = SmartWorkState(waiting = true)
    private val half = SmartProgress(SmartPhase.IDLE, done = 620, total = 1240)
    private val done = SmartProgress(SmartPhase.IDLE, done = 1240, total = 1240)
    private val index = SmartIndexState(bytes = 700_000, vectors = 620)

    private fun action(enabled: Boolean = true, ready: Boolean = true, i: SmartIndexState = index, p: SmartProgress = half, w: SmartWorkState = idle, paused: Boolean = false) =
        SmartSearchText.action(enabled, ready, i, p, w, paused)

    private fun line(enabled: Boolean = true, ready: Boolean = true, i: SmartIndexState = index, p: SmartProgress = half, w: SmartWorkState = idle, paused: Boolean = false, charging: Boolean = true) =
        SmartSearchText.indexLine(enabled, ready, i, p, w, paused, charging, Locale.US)

    @Test
    fun theButtonIsScanNowPauseOrResumeAndNothingWhenThereIsNothingToDo() {
        assertEquals(SmartAction.SCAN_NOW, action())
        assertEquals(SmartAction.PAUSE, action(w = running))
        assertEquals(SmartAction.PAUSE, action(w = waiting))
        assertEquals(SmartAction.RESUME, action(paused = true))
        assertEquals(SmartAction.NONE, action(p = done))
        assertEquals(SmartAction.NONE, action(enabled = false))
        assertEquals(SmartAction.NONE, action(ready = false))
        // An index from a newer app is never written to, so no scan is offered.
        assertEquals(SmartAction.NONE, action(i = SmartIndexState(newer = true)))
    }

    @Test
    fun theIndexLineSaysWhatIsHappeningAndWhy() {
        assertEquals("Indexed 620 of 1,240", line())
        assertEquals("Up to date: 1,240 photos and videos, 700 KB", line(p = done))
        assertEquals("Paused. Indexed 620 of 1,240", line(paused = true))
        // Only while charging is on by default, so a waiting scan says it is the charger, and how to start now.
        assertEquals("Waits for the charger. Turn off Only while charging to start now. Indexed 620 of 1,240", line(w = waiting))
        assertEquals("Waits until the battery is not low. Indexed 620 of 1,240", line(w = waiting, charging = false))
        assertEquals("Indexed 620 of 1,240. About 3 minutes left", line(p = half.copy(perSecond = 5f), w = running))
        assertEquals("Waiting for the model files.", line(ready = false))
        assertEquals("Smart search is off. The index is kept (700 KB).", line(enabled = false))
        assertEquals("Turn on Smart search to start.", line(enabled = false, i = SmartIndexState()))
        assertTrue(line(i = SmartIndexState(newer = true)).startsWith("Made by a newer version of ${AppInfo.NAME}"))
    }

    @Test
    fun theModelStateIsOneOfTheFourTheOwnerSees() {
        assertEquals("Not on this phone", SmartSearchText.modelState(SmartModelState(ModelPhase.NOT_INSTALLED)))
        assertEquals("3 of 5", SmartSearchText.modelState(SmartModelState(ModelPhase.NOT_INSTALLED, missing = listOf("vocab.json", "merges.txt"))))
        assertEquals("50%", SmartSearchText.modelState(SmartModelState(ModelPhase.INSTALLING, copied = 50, total = 100)))
        // Not "Downloaded": files added from a folder are ready too.
        assertEquals("On this phone", SmartSearchText.modelState(SmartModelState(ModelPhase.READY)))
        assertEquals("Wrong file", SmartSearchText.modelState(SmartModelState(ModelPhase.WRONG_FILE)))
        val wrong = SmartSearchText.modelsLine(SmartModelState(ModelPhase.WRONG_FILE, problem = "vocab.json is not the expected file"), 0, Locale.US)
        assertEquals("vocab.json is not the expected file. It was not kept. Pick the files again.", wrong)
    }

    @Test
    fun theAboutParagraphGivesARangeThatIsNotFasterThanWhatWasMeasuredAndSaysAutomaticScansCanBeSlower() {
        val photos = 6252
        val about = SmartSearchText.about(photos)
        val m = Regex("""A first scan of your 6,252 photos and videos takes about (\d+) to (\d+) minutes""").find(about)
        assertNotNull(about, m)
        val (fast, slow) = m!!.destructured.let { it.component1().toInt() to it.component2().toInt() }
        assertTrue("fast $fast, slow $slow", fast < slow)
        // Measured on the emulator (docs/EFFICIENCY.md): a pass at the automatic budget indexes 10.9 photos a second and
        // "Scan now" has twice the budget, so nothing above 25 a second can be promised, and the slow end is no faster than
        // the measured automatic pass.
        assertTrue("fast end $fast min is faster than 25 photos a second", fast * 60.0 * 25 >= photos)
        assertTrue("slow end $slow min is faster than the measured 10.9 photos a second", slow * 60.0 * 10.9 >= photos)
        assertTrue(about, about.contains("takes about") && about.contains("with Scan now"))
        assertTrue(about, about.contains("the time on the clock can be longer"))
        assertTrue(about.contains("about 150 MB"))
        assertTrue(SmartSearchText.about(0).contains("a few minutes for every thousand photos"))
    }

    @Test
    fun theWordsNeverSayThereIsNoInternetAndNameTheDownload() {
        assertEquals(
            "Smart search never sends a photo or a search. ${AppInfo.NAME} goes online for it only to download the model files, and only after you say yes.",
            SmartSearchText.PRIVACY,
        )
        val about = SmartSearchText.about(1000)
        assertTrue(about, about.contains("${AppInfo.NAME} downloads the model files (about 150 MB) after you say yes, or you can add them from a folder"))
        assertFalse(about.contains("add the model files yourself"))
        for (text in listOf(SmartSearchText.PRIVACY, about, SmartSearchText.ENGLISH)) assertFalse(text, text.contains("no internet", ignoreCase = true))
    }

    @Test
    fun theModelFilesRowOffersTheDownloadFirstAndKeepsTheFolderPath() {
        val none = SmartModelState(ModelPhase.NOT_INSTALLED)
        assertEquals("Download (about 150 MB)", SmartSearchText.DOWNLOAD)
        assertEquals("Not on this phone", SmartSearchText.modelState(none))
        val line = SmartSearchText.modelsLine(none, 0, Locale.US)
        // The row's line is short and has no file name in it (five raw names broke mid-word beside the state).
        assertEquals("About 150 MB. Download them, or add them from a folder", line)
        // The folder path still says which files it needs: all five, by name, behind "Files a folder needs".
        assertEquals("Files a folder needs", SmartSearchText.FOLDER_LINK)
        assertEquals("To add the model files yourself, pick a folder that has all 5 of these files.", SmartSearchText.FOLDER_INTRO)
        assertEquals(
            "all 5 of these: vision_model_quantized.onnx, text_model_quantized.onnx, vocab.json, merges.txt, preprocessor_config.json",
            SmartSearchText.FOLDER_FILES,
        )
        val page = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/settings/SmartSearchPage.kt").readText()
        assertTrue("the sheet lists every file by name", page.contains("for (file in SmartModelFiles.ALL) Text(file.name"))
        // A file that is still missing after a folder was picked is named in the line, as before.
        val missing = SmartSearchText.modelsLine(SmartModelState(ModelPhase.NOT_INSTALLED, missing = listOf("vocab.json")), 0, Locale.US)
        assertEquals("Still needed: vocab.json", missing)
    }

    @Test
    fun spokenProgressMovesInTenPercentSteps() {
        assertEquals("Indexed 50 percent", SmartSearchText.spokenProgress(half))
        assertEquals("Indexed 50 percent", SmartSearchText.spokenProgress(half.copy(done = 700)))
        assertEquals("Indexed 100 percent", SmartSearchText.spokenProgress(done))
    }
}
