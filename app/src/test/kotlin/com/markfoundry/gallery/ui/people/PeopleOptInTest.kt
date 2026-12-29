package com.markfoundry.gallery.ui.people

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.ml.ScanNotices
import com.markfoundry.gallery.ml.ScanProgress
import com.markfoundry.gallery.ml.ScanPhase
import com.markfoundry.gallery.settings.AppSettings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * People ships in release 1 as an opt-in feature (owner decision 12-25; the conditions are in docs/play/LEGAL.md, section 3.5).
 * The ones that live in code, each pinned here:
 *  1. off by default, and the consent screen's filled button is the only way on;
 *  2. the consent screen says it stays on the phone and that turning People off removes all face data;
 *  3. the master switch cannot turn People off without the delete question, and "Delete all face data" exists;
 *  4. the words are "face grouping" and "People": no screen says the app recognises, identifies or matches a person;
 *  5. nothing about a face, a vector or a person reaches logcat or a notification.
 */
class PeopleOptInTest {
    private val ui = File("src/main/kotlin/com/markfoundry/gallery/ui/people")

    private fun text(name: String) = File(ui, name).readText()

    @Test
    fun peopleIsOffUntilTheUserTurnsItOn() {
        assertFalse(AppSettings().peopleEnabled)
        assertFalse("a stored file without the key also means off", AppSettings.fromJson("{}").peopleEnabled)
    }

    @Test
    fun theConsentScreensFilledButtonIsTheOnlyWayOn() {
        val consent = text("ConsentScreen.kt")
        val onClicks = Regex("""onTurnOn""").findAll(consent).count()
        assertTrue("onTurnOn is a parameter and one button's click, nothing else: $onClicks", onClicks == 2)
        assertTrue(consent.contains("Button(onClick = onTurnOn"))
        assertTrue(consent.contains("\"Not now\""))
    }

    @Test
    fun theConsentTextSaysItStaysOnThePhoneAndHowToDeleteIt() {
        val consent = text("ConsentScreen.kt")
        assertTrue(consent.contains("Stays on this phone"))
        assertTrue(consent.contains("Turning People off removes all face data."))
        assertTrue(PeopleText.CONSENT_STAYS_BODY, PeopleText.CONSENT_STAYS_BODY.contains("stored only here") && PeopleText.CONSENT_STAYS_BODY.contains("never backed up or shared"))
        assertTrue(consent.contains("It will not guess age, gender or mood"))
    }

    @Test
    fun turningPeopleOffAsksToDeleteAndDeleteAllExists() {
        val settings = text("PeopleSettings.kt")
        assertTrue("the master switch off goes to the delete question", settings.contains("if (want) onTurnOn() else onAskDelete()"))
        assertTrue(settings.contains("\"Delete all face data\""))
        assertTrue(settings.contains("Removes every group and name. Photos are not touched."))
    }

    /** Phrases that claim the app knows who someone is, in any user-facing string of the app. */
    private val identifying = Regex(
        "(?i)face recogni|facial recogni|recogni[sz](e|es|ed|ing|er) (a |the |your )?(face|people|person|who)|identif(y|ies|ied|ying) (a |the |your )?(face|people|person)|" +
            "match(es|ed|ing)? (a |the |your )?(face|people|person)|who (this|they|he|she) (is|are)|verif(y|ies|ied|ying) (a |the |your )?(face|person|people)|" +
            // Finding or looking up a photo "by who is in it" says the app knows who someone is; grouping by names the user gives does not.
            "(find|search|look|locate|spot)[a-z]*( for| up)? (photos?|pictures?|people|persons?|someone) (by|of) (who|whom|the people|which people|the person)|" +
            // What recognition does, said about faces: "the numbers that tell faces apart", "distinguishes people".
            "tell(s|ing)? ([a-z]+ ){0,3}apart|distinguish(es|ed|ing)? (between )?(a |the |your |each |one )?(face|people|person)|know(s|ing)? (who|whose)",
    )
    private val literal = Regex(""""(?:[^"\\\n]|\\.)*"""")

    @Test
    fun noScreenSaysTheAppRecognisesOrIdentifiesAPerson() {
        val hits = SourceScan.allFiles().flatMap { (rel, f) ->
            f.readLines().withIndex().filter { (_, l) -> l.trimStart().let { !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") } }
                .flatMap { (i, l) -> literal.findAll(l).filter { identifying.containsMatchIn(it.value) }.map { "$rel:${i + 1}: ${it.value.take(90)}" }.toList() }
        }
        assertEquals("Say \"face grouping\" and \"People\":", emptyList<String>(), hits)
    }

    /** "recogni" in a user-visible string: only about Smart search (a disclaimer, search keywords) or reading text (Live Text), never a face. */
    private val recogniAllowed = mapOf(
        "ui/search/SearchResults.kt" to "the disclaimer: Search does not recognise what is in a photo",
        "settings/SettingsRegistry.kt" to "search keywords that lead to the Smart search setting",
        "ml/ModelCatalog.kt" to "Live Text's OCR model reads text; it is a text recogniser, not a face one",
        "ml/Models.kt" to "the bundled file's own name as the OpenCV Zoo gives it; never shown as text",
        "ml/ocr/Ctc.kt" to "Live Text's CTC recogniser reads text; an internal error line, nothing about faces",
        "ml/ocr/OcrEngine.kt" to "Live Text's text recogniser: internal error lines, nothing about faces",
        "ml/ocr/OcrService.kt" to "Live Text's text recogniser: internal error lines, nothing about faces",
        "settings/OpenSourceLicences.kt" to "the PP-OCR text detector and recogniser (Live Text) as its authors name it",
        "ui/search/LiveTextInSearch.kt" to "the disclaimer: Search does not recognise what is in a photo (Smart search scope)",
    )

    @Test
    fun theWordRecogniOnlyAppearsWhereItIsNotAboutFaces() {
        val found = SourceScan.allFiles().filter { (_, f) -> f.readLines().any { l -> l.trimStart().let { !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") } && literal.findAll(l).any { it.value.contains("recogni", ignoreCase = true) } } }.map { it.first }
        assertEquals("user-visible text with \"recogni\" outside the reviewed files (face grouping is not recognition):", emptyList<String>(), found - recogniAllowed.keys)
        assertEquals("a reviewed file that no longer says it:", emptyList<String>(), (recogniAllowed.keys - found.toSet()).toList())
    }

    @Test
    fun theWordingScannerSeesWhatItShould() {
        for (bad in listOf(
            "Face recognizer", "face recognition", "identify people", "Matches faces", "It recognises who is in a photo", "verify a person",
            "Find photos by who is in them", "Search for pictures of who is in them",
            "The numbers that tell faces apart", "It tells people apart", "telling one face apart", "distinguishes people", "knows who it is",
        )) {
            assertTrue(bad, identifying.containsMatchIn(bad))
        }
        for (fine in listOf(
            "Group photos by who is in them", "Group photos by the people you name", "Find photos by what is in them", "Face grouping model", "Face detector",
            "It does not recognise what is in a photo.",
            "The numbers made from each face, and the names, are encrypted", "Tell me later", "Keep the two apart", "Is this the same person?",
        )) {
            assertFalse(fine, identifying.containsMatchIn(fine))
        }
    }

    @Test
    fun theSearchStartCardGroupsByNamesTheUserGives() {
        // core-25: the card said "Find photos by who is in them", a claim that the app knows who someone is.
        assertEquals("Group photos by the people you name", com.markfoundry.gallery.ui.search.PeopleCardText.SENTENCE)
        assertFalse(identifying.containsMatchIn(com.markfoundry.gallery.ui.search.PeopleCardText.SENTENCE))
    }

    @Test
    fun theScanNotificationNamesNoFaceOrPerson() {
        val words = Regex("(?i)face|person|people|name")
        for (p in listOf(ScanProgress(ScanPhase.RUNNING, manual = true), ScanProgress(ScanPhase.RUNNING, done = 40, total = 200, manual = true))) {
            val n = ScanNotices.of(p)
            assertFalse(n.title, words.containsMatchIn(n.title))
            assertFalse(n.text, words.containsMatchIn(n.text))
        }
        assertFalse(words.containsMatchIn(ScanNotices.PAUSE))
    }

    /** The files that touch face data: the engine, its runtime and workers, and the People screens. */
    private fun faceFiles() = SourceScan.files().filter { (rel, _) ->
        rel.startsWith("ui/people/") || Regex("""ml/(People|Scan|Face|Cluster|Quality|Alignment|Embedding|Sqlite|Reconcile)[A-Za-z]*\.kt""").matches(rel)
    }

    @Test
    fun noLogLineOfThePeopleCodeNamesAFaceAVectorOrAPerson() {
        val leak = Regex("""\$\{?[\w.]*(person|Person|embedding|vector|landmark|label|name|\bbox)[\w.]*""")
        val hits = faceFiles().flatMap { (rel, f) ->
            val code = SourceScan.code(f)
            listOf("Log.w", "Log.i", "Log.e", "Log.d", "Log.v", "log").flatMap { name ->
                SourceScan.calls(code, name).flatMap { (line, args) ->
                    val message = if (name.startsWith("Log.")) args.getOrNull(1) else args.firstOrNull()
                    if (message != null && leak.containsMatchIn(message)) listOf("$rel:$line: ${message.take(100)}") else emptyList()
                }
            }
        }
        assertEquals("A log line may count faces and photos, never name or describe one:", emptyList<String>(), hits)
        assertTrue("the scan covered the People code", faceFiles().size >= 8)
    }
}
