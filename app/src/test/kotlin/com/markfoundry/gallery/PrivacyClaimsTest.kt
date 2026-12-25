package com.markfoundry.gallery

import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.net.HostPolicy
import com.markfoundry.gallery.net.ModelGateway
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every claim about the network must be literally true of the code (owner decision 12-25: the app has the internet
 * permission to download model files after consent). This reads what the user is told, in the app, the README, PRIVACY.md,
 * the landing page, NOTICE and the docs, and fails when:
 *  - something still says the app has no internet permission or cannot connect (the old promise);
 *  - the one honest sentence is missing from a user-facing page;
 *  - a user-facing page does not name every host the app may connect to, the fixed user agent and what is checked.
 * The wording was the owner's: "Photos can connect to the internet only to download model files you choose. It never sends
 * your photos, data or any identifier."
 */
class PrivacyClaimsTest {
    private val repo = File("..")
    private val main = File("src/main")

    private val sentence = "Photos can connect to the internet only to download model files you choose. It never sends your photos, data or any identifier."

    /** Pages the user or a reviewer reads. Dated review records (docs/REVIEW-*) say what main was at that commit and are not here. */
    private val documents = listOf(
        "README.md", "PRIVACY.md", "NOTICE", "site/index.html",
        "docs/PLAN.md", "docs/models.md", "docs/SMART-SEARCH.md", "docs/places.md", "docs/DEVELOPING.md", "docs/DOT-COVERAGE.md",
    )

    /** The old promise, in the ways it was written. Case-insensitive. */
    private val oldPromise = listOf(
        Regex("""no internet permission"""),
        Regex("""has no internet"""),
        Regex("""not ask for internet"""),
        Regex("""even ask for internet"""),
        Regex("""without (the )?internet permission"""),
        Regex("""no (INTERNET|internet) (permission )?,? ?ever"""),
        Regex("""never has the internet"""),
        Regex("""no (internet|network) connection"""),
        Regex("""cannot (open a network connection|connect to anything|send anything anywhere)"""),
        Regex("""only works offline"""),
        Regex("""works entirely offline"""),
        Regex("""nothing in it needs a connection"""),
        Regex("""internet[^\n]{0,40}not (requested|asked for)"""),
        Regex("""not (requested|asked for)[^\n]{0,40}internet"""),
        Regex("""(INTERNET|internet) is removed"""),
        Regex("""offline by design"""),
        Regex("""the app never has the internet"""),
        Regex("""it has no way to send"""),
        Regex("""so it cannot download"""),
    )

    /**
     * Lines that say "no internet permission" about a build that really lacks it, which the Privacy page reads from the
     * installed app's manifest at run time. (file ending, text of the line). Each must still exist.
     */
    private val conditional = listOf(
        "settings/PrivacyReport.kt" to "No internet permission",
        "settings/PrivacyReport.kt" to "This build cannot connect to anything",
        "PrivacyReportTest.kt" to "No internet permission",
        "PrivacyReportTest.kt" to "This build cannot connect to anything",
        "SettingsIndexTest.kt" to "No internet permission",
    )

    private fun text(path: String) = File(repo, path).also { assertTrue("${it.absolutePath} not found (run from the app module)", it.isFile) }.readText()

    private fun hits(label: String, body: String): List<String> = body.lines().withIndex()
        .filterNot { (_, line) -> conditional.any { (file, snippet) -> label.endsWith(file) && snippet in line } }
        .flatMap { (i, line) -> oldPromise.filter { it.containsMatchIn(line.lowercase()) }.map { "$label:${i + 1}: ${line.trim().take(140)}" } }

    @Test
    fun noDocumentStillPromisesNoInternet() {
        val bad = documents.flatMap { hits(it, text(it)) }
        assertTrue("Still says the app has no internet:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun noSourceOrManifestOrBuildFileStillPromisesNoInternet() {
        val files = File(main, "kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() +
            listOf(File(main, "AndroidManifest.xml"), File("build.gradle.kts")) + File(main, "res").walkTopDown().filter { it.isFile && it.extension == "xml" }
        val bad = files.flatMap { hits(it.path, it.readText()) }
        assertTrue("Still says the app has no internet:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun theTestsDoNotPinTheOldPromiseEither() {
        val own = "PrivacyClaimsTest.kt"
        val bad = File("src/test").walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != own }.flatMap { hits(it.path, it.readText()) }.toList()
        assertTrue("A test still pins the old promise:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun theUserFacingPagesSayTheHonestSentence() {
        for (page in listOf("README.md", "PRIVACY.md", "site/index.html")) {
            assertTrue("$page must say: $sentence", text(page).replace("&gt;", ">").contains(sentence))
        }
    }

    @Test
    fun theUserFacingPagesNameEveryHostTheAppMayConnectTo() {
        val hosts = HostPolicy.production().describe().map { it.removePrefix("*.") }.toSet()
        assertEquals(setOf("huggingface.co", "hf.co", "github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com"), hosts)
        for (page in listOf("PRIVACY.md", "docs/models.md")) {
            val body = text(page)
            for (h in hosts) assertTrue("$page does not name $h", body.contains(h))
        }
        for (page in listOf("README.md", "site/index.html")) {
            val body = text(page)
            for (h in setOf("huggingface.co", "github.com")) assertTrue("$page does not name $h", body.contains(h))
        }
    }

    @Test
    fun privacyAndTheModelDocNameTheFilesTheirSizesAndTheRulesOfTheDownload() {
        for (page in listOf("PRIVACY.md", "docs/models.md")) {
            val body = text(page)
            for (m in ModelCatalog.all) for (f in m.files) assertTrue("$page does not list ${f.name}", body.contains(f.name))
            assertTrue("$page: user agent", body.contains(ModelGateway.USER_AGENT))
            for (rule in listOf("Allow model downloads", "SHA-256", "Wi-Fi", "https")) assertTrue("$page: $rule", body.contains(rule))
        }
        assertTrue(text("PRIVACY.md").contains("cleartext") || text("PRIVACY.md").contains("plain http"))
    }

    @Test
    fun theLicenceNoticesStillNameTheModelsAndTheirSource() {
        val notice = text("NOTICE")
        assertTrue(notice.contains("downloaded"))
        assertFalse("the CLIP entry no longer says the user adds it by hand", notice.contains("added by the user"))
    }

    @Test
    fun thePlanRecordsTheDecisionWithItsDate() {
        val plan = text("docs/PLAN.md")
        assertTrue(plan.contains("25 Dec 2026"))
        assertTrue(plan.contains("model downloads", ignoreCase = true))
        assertTrue(plan.contains(sentence))
    }

    @Test
    fun theConditionalLinesStillExist() {
        val files = File("src").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        for ((file, snippet) in conditional) {
            assertTrue("$file no longer has: $snippet", files.filter { it.path.endsWith(file) }.any { snippet in it.readText() })
        }
    }

    @Test
    fun theTestScansSeeWhatTheyShould() {
        assertTrue(hits("x", "The app has no internet permission.").isNotEmpty())
        assertTrue(hits("x", "Internet | **Not asked for.** Photos cannot connect to anything").isNotEmpty())
        assertTrue(hits("x", "No network connection of any kind.").isNotEmpty())
        assertTrue(hits("x", "<li class=\"no\">Internet <span>Not requested</span></li>").isNotEmpty())
        assertTrue(hits("x", sentence).isEmpty())
        assertTrue(hits("x", "Photos goes online only to download model files you choose.").isEmpty())
    }
}
