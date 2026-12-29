package com.markfoundry.gallery.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Keep a log file" and the two buttons under it: the setting, its words, where it sits, and that the app wires it to the log. */
class LogFileSettingTest {
    private val phone = Env(sdk = 36)
    private val main = File("src/main/kotlin/com/markfoundry/gallery")

    @Test
    fun theLogIsKeptByDefaultAndTheChoiceIsSaved() {
        assertTrue(AppSettings().keepLogFile)
        val off = AppSettings(keepLogFile = false)
        assertFalse(AppSettings.fromJson(off.toJson()).keepLogFile)
        assertTrue(AppSettings.fromJson(AppSettings().toJson()).keepLogFile)
        // A settings file from before the log existed has no key: the log is on.
        assertTrue(AppSettings.fromJson("""{"schemaVersion":5,"themeMode":"DARK"}""").keepLogFile)
        assertFalse(AppSettings.fromJson("""{"keepLogFile":false}""").keepLogFile)
    }

    @Test
    fun theSwitchAndTheButtonsAreOneGroupOnThePrivacyPage() {
        val group = SettingsIndex.layout.getValue(Page.PRIVACY).single { SettingsRegistry.keepLogFile.key in it.keys }
        assertEquals("Log file", group.label)
        assertEquals(listOf("keepLogFile", "logFile"), group.keys)
        assertEquals("Privacy > Log file", SettingsIndex.breadcrumb("keepLogFile"))
        // Advanced: a diagnostic, not an everyday setting. The search finds it in either mode.
        assertFalse(SettingsRegistry.keepLogFile.simple)
        assertFalse(SettingsRegistry.Cards.logFile.simple)
        val found = SettingsRegistry.search("log", AppSettings(), phone).map { it.key }
        assertTrue(found.toString(), "keepLogFile" in found && "logFile" in found)
    }

    @Test
    fun theSwitchSaysWhatIsKeptWhereItStaysAndHowMuch() {
        val line = SettingsRegistry.keepLogFile.summary
        assertEquals("Keep a log file", SettingsRegistry.keepLogFile.title)
        for (part in listOf("counts, ids and reasons", "never file or place names", "no error messages in a release build", "stays on this phone", "2 MB")) assertTrue("$part in: $line", part in line)
        assertFalse(line, "—" in line)
    }

    @Test
    fun resetPutsTheLogBackOn() {
        val off = SettingsRegistry.keepLogFile.other(AppSettings())
        assertFalse(off.keepLogFile)
        assertTrue(SettingsRegistry.keepLogFile.reset(off).keepLogFile)
    }

    @Test
    fun theAppStartsTheLogAndTellsItWhenTheSwitchChanges() {
        val app = File(main, "GalleryApp.kt").readText()
        assertTrue("GalleryApp starts the log", app.contains("LogFile.install(this) { SettingsStore(this).flow.value.keepLogFile }"))
        assertTrue("the saved choice is read on the writer thread, not by the app", app.indexOf("LogFile.install") > app.indexOf("Log.debuggable ="))
        val activity = File(main, "MainActivity.kt").readText()
        assertTrue("MainActivity pushes the switch", activity.contains("LogFile.setEnabled(settings.keepLogFile)"))
    }

    @Test
    fun everyPlaceThatDescribesTheLogSaysTheSameAboutIdsAndErrorMessages() {
        val repo = File("..")
        fun read(path: String) = File(repo, path).also { assertTrue("$path not found (run from the app module)", it.isFile) }.readText()
        val settingsAndScreens = SettingsRegistry.keepLogFile.summary + File(main, "ui/settings/PrivacyPage.kt").readText() + File(main, "settings/PrivacyReport.kt").readText()
        // The ids in a line are opaque numbers of the phone's own photo list: allowed, and every description says so.
        val docs = listOf("PRIVACY.md", "docs/play/PRIVACY-POLICY.md", "site/privacy.html", "docs/play/DATA-SAFETY.md").associateWith(::read)
        for ((name, text) in docs + ("the app's words" to settingsAndScreens)) {
            assertTrue("$name says counts, ids and reasons", text.contains("counts, ids and reasons"))
            assertFalse("$name leaves ids out", text.contains("counts and reasons"))
        }
        // Release builds never write an error's message; a debug build can. The owner's own build is a release one, and the words say which is which.
        assertTrue(settingsAndScreens.contains("no error messages in a release build"))
        assertTrue(read("PRIVACY.md").contains("a release build never writes"))
        assertTrue(read("PRIVACY.md").contains("a debug build can"))
    }
}
