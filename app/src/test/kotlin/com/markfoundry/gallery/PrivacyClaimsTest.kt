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
 * The wording was the owner's (25 Dec 2026, widened by him on 27 Dec 2026 for the cloud backup): "Photos can connect to the internet to
 * download model files you choose and, only if you set it up and allow it, to back up to a bucket of your own, encrypted on this phone first.
 * It never sends an identifier, and nothing else leaves the phone."
 */
class PrivacyClaimsTest {
    private val repo = File("..")
    private val main = File("src/main")

    /** The Kotlin of the app's main source set and of the cloud package's, which makes the same promises. */
    private fun kotlinSources(): List<File> = SourceScan.sourceSets("main").flatMap { set ->
        File(set, "kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }.also { all -> assertTrue("the cloud package's sources are read too", all.any { it.name == "ShareAddress.kt" }) }

    private val sentence = "${AppInfo.NAME} can connect to the internet to download model files you choose and, only if you set it up and allow it, to back up to cloud storage of your own, encrypted on this phone first. It never sends an identifier, and nothing else leaves the phone."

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

    /**
     * Wording that was true before model downloads existed, or was never exactly true, and must not come back (review 25 Dec).
     * Each is a regular expression over one line, with what it got wrong.
     */
    private val stale = listOf(
        Regex("""None of (these|them) touch(es)? the network""") to "the foreground service and its permissions also serve model downloads",
        Regex("""used only by People""") to "WorkManager's foreground service also runs model downloads",
        Regex("""[Oo]nly for a scan you start""") to "the notification also belongs to a model download",
        Regex("""[Tt]o finish a scan you start""") to "the foreground service also finishes a model download",
        Regex("""for a scan you start\b(?! or)""") to "the work list also holds model downloads",
        Regex("""one plain (GET|`GET`|request) for each file""", RegexOption.IGNORE_CASE) to "a redirect and a resume are more requests than one",
        Regex("""[Cc]ancel[^\n]{0,40}deletes what was fetched so far""") to "only the unfinished file goes; finished files stay",
        Regex(""""Nothing is sent"|WelcomeFact\("Nothing is sent"""") to "the title is Nothing of yours is sent: the app sends requests",
        Regex("""(?i)your photos stay on (this|your) phone|photos stay on your phone|private photo gallery[^\n]{0,80}stays on your phone""") to "a cloud backup can copy them, encrypted, to the user's own bucket: they stay with the user, not on the phone",
        Regex("""keeps your photos on your phone(?!,| unless)""") to "say what a cloud backup does beside it (it sends copies only to a bucket of the user's own)",
        Regex("""(?i)cloud backup[^\n]{0,200}\bover Wi-Fi\b|sent over Wi-Fi to (a storage bucket|cloud storage)""") to "a cloud backup waits for an unmetered network, which is not always Wi-Fi",
        Regex("""(?i)unmetered[^\n]{0,60}never (use )?mobile data|never (use|uses) mobile data""") to "an unmetered network can be a mobile plan the phone counts as unmetered, and the connections are not bound to the network the work waited for",
        Regex("""No connection except a model download you chose\.|Nothing connects until you allow a download\b(?! or a cloud backup)|^\| Internet \| Only to download|<td>Internet</td><td>Only to download""") to "the app also connects, only if the user sets one up and allows it, for a cloud backup",
        Regex("""\.part\b(?!\.json)[^\n]{0,60}(unfinished|not finished|download)|(unfinished|not finished|download)[^\n]{0,60}`?\.part`?\b""") to "a download's unfinished file is .dl, .part is the folder copy",
        // Review of 27 Dec (the cloud backup): each was a sentence of a page that the backup made false.
        Regex("""(?i)nothing else in the app uses the network""") to "the cloud backup uses the network too: say \"apart from these downloads and the cloud backup\"",
        Regex("""(?i)only (outside )?parties[^\n]{0,120}file hosts(?![^\n]*provider)""") to "the storage provider the user chose receives the encrypted backup",
        Regex("""(?i)(everything the app makes|what it makes) [^\n]{0,80}\bstays\b""") to "a cloud backup uploads an encrypted index and thumbnails: say what is kept, and the exception",
        Regex("""(?i)\bnames, tags, searches and settings are never sent|faces, names, tags and searches are never sent""") to "file names go in the encrypted index and the backup's folder name is a setting sent in clear: say \"the names you give people\"",
        Regex("""(?i)no photo data in any request""") to "a cloud backup request carries photos, encrypted",
        Regex("""(?i)nothing connects except a model download you chose(?! and)""") to "the cloud backup connects too",
        Regex("""(?i)already says the app is not a cloud backup""") to "the listing names the optional cloud backup",
        Regex("""(?i)no third party (receives|gets) (any of )?your data(?! from \S+ except)""") to "the storage provider the user chose receives the encrypted backup",
        Regex("""(?i)runs in the foreground only as part of a job the user started|automatic runs of 1 to 5 show no notification|it never copies on its own""") to "a conversion and a backup also start without a tap (a wait for the charger, the drive's automatic start, the reruns)",
        Regex("""(?i)model download you start\b""") to "with Allow model downloads on, a download starts without a tap",
        // Review of 28 Dec (the cloud library and restore): each was a sentence that reading the backup back made false.
        Regex("""(?i)for a cloud backup you set up and allow, on an unmetered network""") to "browsing the bucket, opening a file from it and a restore use mobile data after a tap: say so",
        Regex("""(?i)only ever handed files on the phone(?![^\n]*cloudvid)""") to "the cloud library's player reads a video from the bucket through its own cloudvid address: say so",
        Regex("""(?i)everything else works offline""") to "the cloud library and a restore read the backup back over the internet",
        Regex("""(?i)mobile data only if you allow it for model files(?! or)""") to "a restore from a cloud backup can use mobile data too",
        Regex("""(?i)restore[^\n]{0,40}while it is queued""") to "the restore's queue file stays after the restore, until its card is cleared",
        Regex("""(?i)nothing is deleted in the cloud or on this phone""") to "Stop using deletes the hidden files of a restore that has not finished",
        Regex("""^(?![^\n]*rebuil)[^\n]*fingerprint the backup recorded""") to "an entry the index rebuilt has no fingerprint and is checked by the tags of its parts and its length: say so",
        Regex("""Send to this cloud""") to "the bucket's switch also lets the cloud library and a restore read from it",
        // Review of 29 Dec (share links): each was a sentence that a share link, or a share service of the user's own, made false.
        Regex("""(?i)writes nothing (there|to the (bucket|cloud))(?! but)""") to "a share link you make writes one encrypted file to the bucket: say so",
        // Review of 31 Dec (Delete from cloud): the Cloud library no longer "only reads" with one exception.
        Regex("""(?i)writes nothing (there|to the (bucket|cloud)) but one encrypted file for each share link""") to "Delete from cloud writes and erases there too: say the Cloud library writes only when you ask, and what",
        Regex("""(?i)except a model download you chose and a cloud backup you set up\b""") to "a share service set up for share links connects too",
        Regex("""(?i)apart from these downloads and the cloud backup, nothing""") to "share links use the network too: say \"the cloud backup and its share links\"",
        Regex("""(?i)a model download you allowed and, only if you set one up and allow it, a cloud backup to (a bucket|storage) of your own\.""") to "a share service of the user's own is a third connection",
        Regex("""(?i)talks to outside parties in two cases only""") to "a share service of the user's own is a third",
    )

    /** Lines that name the first hosts of a download must also say the download servers they hand the file to. */
    private val hostsShape = Regex("""huggingface\.co (or|and) github\.com""")

    /** [page]: a page the user reads (the rules about Wi-Fi and the `.part` name are about pages; code comments explain themselves). */
    private fun staleHits(label: String, body: String, page: Boolean = true): List<String> = body.lines().withIndex().flatMap { (i, line) ->
        val found = ArrayList<String>()
        for ((rx, why) in stale) if (rx.containsMatchIn(line) && (page || !why.startsWith("a download's unfinished"))) found += "$label:${i + 1}: $why: ${line.trim().take(120)}"
        if (Regex("""(?i)only requests are""").containsMatchIn(line) && !Regex("""(?i)download servers?""").containsMatchIn(line)) {
            found += "$label:${i + 1}: the only-requests sentence must name the servers the downloads are handed to: ${line.trim().take(120)}"
        }
        if (hostsShape.containsMatchIn(line) && !Regex("""(?i)download servers?|hf\.co|cdn""").containsMatchIn(line)) {
            found += "$label:${i + 1}: hosts named without the download servers they hand on to: ${line.trim().take(120)}"
        }
        if (page && Regex("""(?i)waits? for Wi-Fi""").containsMatchIn(line) && !Regex("""(?i)mobile data|unmetered""").containsMatchIn(line)) {
            found += "$label:${i + 1}: waiting for Wi-Fi must say mobile data is the other way: ${line.trim().take(120)}"
        }
        found
    }

    private fun text(path: String) = File(repo, path).also { assertTrue("${it.absolutePath} not found (run from the app module)", it.isFile) }.readText()

    private fun hits(label: String, body: String): List<String> = body.lines().withIndex()
        .filterNot { (_, line) -> conditional.any { (file, snippet) -> label.endsWith(file) && snippet in line } }
        .flatMap { (i, line) -> oldPromise.filter { it.containsMatchIn(line.lowercase()) }.map { "$label:${i + 1}: ${line.trim().take(140)}" } }

    /**
     * "It never sends an identifier" is the owner's sentence and stays. A backup request does carry the key ID of the user's bucket key
     * (the `Authorization` header of every S3 request), to the provider the user chose: **every paragraph that makes the promise says so in the same
     * paragraph** (a page that says it somewhere else is not enough: the promise is read alone), in the app's own Privacy card as much as on the pages.
     */
    @Test
    fun everyParagraphThatPromisesNoIdentifierSaysThatABackupRequestCarriesTheKeyId() {
        val promise = "never sends an identifier"
        val clause = "A backup request carries the key ID of your cloud's key, in its signature, because your provider needs it to check the request; the application key itself is never sent."
        val files = documents + listOf("site/privacy.html", "docs/play/PRIVACY-POLICY.md")
        val promising = files.flatMap { path -> text(path).lines().withIndex().filter { (_, line) -> promise in line }.map { (i, line) -> Triple(path, i + 1, line) } }
        assertTrue("the promise is made in the README and on the pages: ${promising.map { it.first }.distinct()}", promising.map { it.first }.distinct().containsAll(listOf("README.md", "PRIVACY.md", "site/index.html")))
        val without = promising.filter { (_, _, line) -> !line.contains(clause) }.map { (path, n, _) -> "$path:$n" }
        assertTrue("These paragraphs promise 'it never sends an identifier' and do not say next to it that a backup request carries the key ID:\n" + without.joinToString("\n"), without.isEmpty())
        // The app's own sentence (the Privacy card and the consent sheet) says it in the same string.
        assertTrue(com.markfoundry.gallery.settings.PrivacyReport.HONEST_SENTENCE.contains(promise) && com.markfoundry.gallery.settings.PrivacyReport.HONEST_SENTENCE.contains(clause))
        // ... and the folder name, which the same request carries in its address, in the same statement: the provider sees it, and the app does not encrypt it.
        val honest = com.markfoundry.gallery.settings.PrivacyReport.HONEST_SENTENCE
        val folder = "folder name you give the backup is part of the address of each request"
        assertEquals("said once in the app's statement", 1, Regex.escape(folder).toRegex().findAll(honest).count())
        assertTrue("the statement says who sees it and what the app does not do", Regex("(?s)" + Regex.escape(folder) + ".{0,160}provider sees it").containsMatchIn(honest) && honest.contains("does not encrypt it"))
        assertTrue("next to the key ID clause, after it", honest.indexOf(clause) in 0 until honest.indexOf(folder))
        val pages = listOf("README.md", "PRIVACY.md", "site/index.html", "site/privacy.html", "docs/play/PRIVACY-POLICY.md")
        val missing = pages.filter { !Regex("""key ID""").containsMatchIn(text(it)) }
        assertTrue("These pages talk about the cloud backup and do not say it sends the key ID: $missing", missing.isEmpty())
        // The threat model (section 9) is the package's spec; text() fails when the file is not there.
        assertTrue(text("sealed-bucket/spec/FORMAT.md").contains("The `Authorization`\n  header carries the key id"))
    }

    /**
     * The folder name goes in every request's address, and the provider sees it (the network on the way does not): the pages that say what a cloud backup sends say so,
     * and the FAQ answer that says "only encrypted copies" names the folder name in the same line.
     */
    @Test
    fun everyPageThatDescribesTheCloudBackupSaysTheProviderSeesTheFolderName() {
        val sentence = "folder name you give the backup is part of the address of each request"
        val pages = listOf("README.md", "PRIVACY.md", "site/index.html", "site/privacy.html", "docs/play/PRIVACY-POLICY.md")
        // Where each page says it: wherever a page names the key ID of a backup request it says the folder name in the same place. The README says it in its opening
        // paragraph, its privacy paragraph and the FAQ answer; the site in its description, its opening, its privacy paragraph and the FAQ answer; the others once.
        val times = mapOf("README.md" to 3, "PRIVACY.md" to 1, "site/index.html" to 4, "site/privacy.html" to 1, "docs/play/PRIVACY-POLICY.md" to 1)
        val wrong = pages.filter { Regex(Regex.escape(sentence)).findAll(text(it)).count() != times.getValue(it) }
        // ... and each line that names the key ID names the folder name too (the old pages listed the key ID in three lines that did not).
        for (path in pages) text(path).lines().filter { "A backup request carries the key ID" in it }.forEach {
            assertTrue("$path: a line that names the key ID names the folder name: ${it.take(80)}", sentence in it)
        }
        assertTrue("These pages do not say the provider sees the folder name as often as they describe what a backup sends: $wrong", wrong.isEmpty())
        for (path in pages) assertTrue("$path says who sees it", Regex("(?s)" + Regex.escape(sentence) + ".{0,160}provider sees it").containsMatchIn(text(path)))
        for (path in listOf("README.md", "site/index.html")) {
            val answers = text(path).lines().filter { "only encrypted copies" in it }
            assertTrue("$path has the FAQ answer", answers.isNotEmpty())
            answers.forEach { assertTrue("$path: the answer that says only encrypted copies also names the folder name: ${it.take(100)}", "only encrypted copies (and the folder name you type, which your provider can see)" in it) }
        }
    }

    @Test
    fun thePagesDoNotSayTheOnlyRequestsAreForModelFilesOrPromiseAnEntirelyOnPhoneGallery() {
        val bad = documents.flatMap { path ->
            text(path).lines().withIndex().filter { (_, line) ->
                Regex("""(?i)\bthe only requests are\b""").containsMatchIn(line) || line.contains("entirely on your phone") || line.contains("Photos can to ")
            }.map { (i, line) -> "$path:${i + 1}: ${line.trim().take(120)}" }
        }
        assertTrue("A line that is no longer true now a cloud backup exists, or a typo:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun noDocumentStillPromisesNoInternet() {
        val bad = documents.flatMap { hits(it, text(it)) }
        assertTrue("Still says the app has no internet:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun noSourceOrManifestOrBuildFileStillPromisesNoInternet() {
        val files = kotlinSources() + listOf(File(main, "AndroidManifest.xml"), File("build.gradle.kts")) + SourceScan.packageModules.map { File(it, "build.gradle.kts") } +
            File(main, "res").walkTopDown().filter { it.isFile && it.extension == "xml" }
        val bad = files.flatMap { hits(it.path, it.readText()) }
        assertTrue("Still says the app has no internet:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun theTestsDoNotPinTheOldPromiseEither() {
        val own = "PrivacyClaimsTest.kt"
        // The package's test fixtures too: they ship in debug builds.
        val roots = SourceScan.sourceSets("test") + SourceScan.present(SourceScan.withFixtures.map { File(it, "src/testFixtures") })
        val tests = roots.flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != own }.toList() }
        assertTrue("the cloud package's tests are read too", tests.any { it.name == "SigV4Test.kt" })
        val bad = tests.flatMap { hits(it.path, it.readText()) }
        assertTrue("A test still pins the old promise:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun noPageOrSourceStillSaysWhatReviewFoundTooStrongOrFalse() {
        val sources = kotlinSources() + listOf(File(main, "AndroidManifest.xml")) + File(main, "res").walkTopDown().filter { it.isFile && it.extension == "xml" }
        val bad = documents.flatMap { staleHits(it, text(it).replace("&gt;", ">")) } + sources.flatMap { staleHits(it.path, it.readText(), page = false) }
        assertTrue("Wording that review 25 Dec found false or too strong:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun theLegalPagesAndTheStoreFilesDoNotSayWhatACloudBackupMakesFalse() {
        val files = listOf("site/privacy.html", "docs/play/PRIVACY-POLICY.md", "docs/play/LISTING.md", "docs/play/PERMISSIONS.md", "docs/play/DATA-SAFETY.md")
        val bad = files.flatMap { staleHits(it, text(it).replace("&gt;", ">").replace("&lt;", "<")) }
        assertTrue("Wording that a cloud backup makes false:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun theStaleWordingScanSeesWhatItShould() {
        val lines = listOf(
            "None of these touches the network; all are listed.",
            "WorkManager's foreground service, used only by People \"Scan now\".",
            "| Notifications | Only for a scan you start | When you tap Scan now |",
            "To finish a scan you start, with a notification",
            "What is sent. One plain `GET` for each file, over https.",
            "Cancel in the app deletes what was fetched so far; Pause keeps it.",
            "WelcomeFact(\"Nothing is sent\", \"x\")",
            "The only requests are for model files you chose, to huggingface.co or github.com.",
            "${AppInfo.NAME} can download from huggingface.co or github.com.",
            "It waits for Wi-Fi and a battery that is not low.",
            "A download that is not finished is kept here as .part and .part.json files",
            "<h1 id=\"h-hero\">Your photos stay on this phone.</h1> Your photos stay on this phone",
            "- <app name> keeps your photos on your phone. It has no account, no ads and no analytics.",
            "| A private photo gallery. No account, no ads, no analytics. Stays on your phone. | 79 |",
            "and for a cloud backup you set up and allow, over Wi-Fi and encrypted on this phone first",
            "- No connection except a model download you chose. No account, no server of ours.",
            "| Internet | Only to download the model files described below | Nothing connects until you allow a download |",
            // The lines review 27 Dec found false once the cloud backup existed, as they were written.
            "Nothing else in the app uses the network: no analytics, no crash reports, no update checks.",
            "The only outside parties your phone talks to are the file hosts above, and only when you download a model.",
            "The only parties your phone talks to are the file hosts above, and only when you download a model.",
            "- Everything the app makes (indexes, settings, face groups, the Vault) stays in the app's private storage on your phone.",
            "- **What it makes stays on your phone,** in the app's own storage.",
            "Your face data, names, tags, searches and settings are never sent anywhere.",
            "- Your faces, names, tags and searches are never sent anywhere.",
            "- No cookies, no identifier and no photo data in any request.",
            "- Nothing connects except a model download you chose (see above).",
            "Say so in the in-app text and the listing, which already says the app is not a cloud backup.",
            "No third party receives your data from the app.",
            "All six run through one WorkManager service. Each runs in the foreground only as part of a job the user started with a tap on a button.",
            "> The user taps Back up now. The app copies new photos to it with a progress notification. It never copies on its own.",
            "| Notifications | Only for a scan, a conversion, a backup, a Free up space check, a copy from a drive or a model download you start |",
            // Fine before the cloud backup and Allow model downloads, now an overclaim of who starts the work.
            "Only for a scan or a model download you start",
            "To finish a scan or a model download you start, with a notification",
            // Made false by reading the backup back (28 Dec).
            "| Internet | For model downloads you allow, which wait for Wi-Fi unless you allow mobile data, and for a cloud backup you set up and allow, on an unmetered network and encrypted on this phone first |",
            "The video and audio players are only ever handed files on the phone (`file` and `content` addresses).",
            "It asks first, names the files and where they come from. Everything else works offline.",
            "Lets WorkManager wait for an unmetered network (usually Wi-Fi; mobile data only if you allow it for model files, and a mobile plan also qualifies)",
            "| `cloud-restore.json` | no_backup | A restore while it is queued: which backed-up files |",
            "Nothing is deleted in the cloud or on this phone.",
            "each one is written into a hidden file, checked against the fingerprint the backup recorded, and only then shown",
            "const val CONSENT_ROW_TITLE = \"Send to this cloud\"",
            // Made false by share links (29 Dec).
            "It only reads from your cloud and writes nothing there, uses mobile data only when you allow it",
            // Made false by Delete from cloud (31 Dec).
            "It only reads from your cloud and writes nothing there but one encrypted file for each share link you make",
            "- No connection except a model download you chose and a cloud backup you set up. No account, no server of ours.",
            "- Nothing connects except a model download you chose and a cloud backup you set up and allowed (see above).",
            "Apart from these downloads and the cloud backup, nothing in the app uses the network: no analytics, no crash reports.",
            "The only connections Photos makes are a model download you allowed and, only if you set one up and allow it, a cloud backup to storage of your own.",
            "Your phone talks to outside parties in two cases only: the file hosts above, and the storage provider you chose.",
        )
        for (line in lines) assertTrue(line, staleHits("x", line).isNotEmpty())
        val fine = listOf(
            "Plain GET requests, at least one for each file.",
            "The only requests are for model files you chose, to huggingface.co or github.com and the download servers they hand the files to.",
            "It waits for Wi-Fi unless you allow mobile data.",
            "Cancel deletes the unfinished file; finished files stay.",
            "A download that is not finished is kept here as .dl and .dl.json files; files being copied from a folder use .part",
            "Your photos stay with you.",
            "- <app name> keeps your photos on your phone, and sends copies only to cloud storage of your own if you set up a cloud backup.",
            "and for a cloud backup you set up and allow, encrypted on this phone first: a backup waits for an unmetered network, and reading it back (the cloud library, a restore) uses mobile data only after you allow it",
            "checked against the fingerprint the backup recorded (an entry the index had to rebuild has none: its file is checked by the tag of each encrypted part and by its length only)",
            "are only ever handed files on the phone (`file` and `content` addresses). The one other player is the cloud library's: it plays a video through Photos' own `cloudvid` address",
            "mobile data only if you allow it for model files or for one restore from a cloud backup",
            "A restore that has not finished stops there: what it put back stays, and the hidden files it had not finished writing are deleted. Nothing else is deleted on this phone, and nothing in the cloud.",
            "- No connection except a model download you chose, a cloud backup you set up and a share service you set up for share links. No account, no server of ours.",
            "Apart from these downloads, the cloud backup and its share links, nothing in the app uses the network: no analytics, no crash reports.",
            "It reads from your cloud and writes there only when you ask (one encrypted file for each share link you make, and what Delete from cloud needs",
            "The only outside parties your phone talks to are the model file hosts, when you download a model, and the storage provider you chose.",
            "- What the app makes (indexes, settings, face groups, the Vault) is kept in the app's private storage on your phone.",
            "Your face data, the names you give people, your tags, ratings and searches are never sent anywhere.",
            "- Nothing connects except a model download you chose and what you set up and allowed: a cloud backup, and a share service for share links (see above).",
            "No third party gets your data from Photos except the storage provider you chose for a cloud backup, and that only encrypted.",
            "| Notifications | To show the progress of a scan, a conversion or a compress, a backup, a Free up space check, a copy from a drive or a model download |",
        )
        for (line in fine) assertEquals(line, emptyList<String>(), staleHits("x", line))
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
        val files = SourceScan.modules().flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
        for ((file, snippet) in conditional) {
            assertTrue("$file no longer has: $snippet", files.filter { it.path.endsWith(file) }.any { snippet in it.readText() })
        }
    }

    @Test
    fun theTestScansSeeWhatTheyShould() {
        assertTrue(hits("x", "The app has no internet permission.").isNotEmpty())
        assertTrue(hits("x", "Internet | **Not asked for.** ${AppInfo.NAME} cannot connect to anything").isNotEmpty())
        assertTrue(hits("x", "No network connection of any kind.").isNotEmpty())
        assertTrue(hits("x", "<li class=\"no\">Internet <span>Not requested</span></li>").isNotEmpty())
        assertTrue(hits("x", sentence).isEmpty())
        assertTrue(hits("x", "${AppInfo.NAME} goes online only to download model files you choose.").isEmpty())
    }

    @Test
    fun everyPageThatListsWhatNotificationsAndBackgroundWorkAreForNamesTheFreeUpSpaceCheck() {
        // The Free up space check is a foreground service with notifications (4126, 4127), started by the user's tap on Check.
        val pages = listOf("PRIVACY.md", "README.md", "docs/play/PRIVACY-POLICY.md", "site/privacy.html", "site/index.html", "docs/play/PERMISSIONS.md")
        for (page in pages) {
            val body = text(page).replace("&gt;", ">")
            assertTrue("$page lists the notifications and does not name the Free up space check", Regex("""(?i)notifications?[^\n]{0,400}Free up space check""").containsMatchIn(body))
        }
        for (page in listOf("PRIVACY.md", "README.md", "docs/play/PRIVACY-POLICY.md", "site/privacy.html")) {
            assertTrue("$page lists the background work and does not name the Free up space check", Regex("""(?i)in the background[^\n]{0,400}Free up space check""").containsMatchIn(text(page)))
        }
    }

    // ---- Notifications and background work: what the pages say is one thing, and the check does not ask ----

    /** The cells of the row that starts with [start]: a markdown table row, or an html `<tr>`. */
    private fun cells(page: String, start: String): List<String> {
        val body = text(page)
        // The site's table is on one line: its row is found by its own tags.
        Regex("""<tr><td>${Regex.escape(start)}</td>.*?</tr>""").find(body)?.let { row ->
            return Regex("""<td>(.*?)</td>""").findAll(row.value).map { it.groupValues[1] }.toList()
        }
        val row = body.lines().firstOrNull { it.trimStart().startsWith("| $start") } ?: error("$page has no row that starts with $start")
        return row.trim().trim('|').split("|").map { it.trim() }
    }

    private fun report(kind: String): String {
        val src = File(main, "kotlin/com/markfoundry/gallery/settings/PrivacyReport.kt").readText()
        return Regex("""Kind\.$kind, "[^"]+", "([^"]+)"""").find(src)?.groupValues?.get(1) ?: error("PrivacyReport has no $kind row")
    }

    /** What each page says the notifications are for, and what the background work is for. */
    private val notificationRows: Map<String, String>
        get() = mapOf(
            "PRIVACY.md" to cells("PRIVACY.md", "`POST_NOTIFICATIONS`")[2],
            "README.md" to cells("README.md", "Notifications")[1],
            "docs/play/PRIVACY-POLICY.md" to cells("docs/play/PRIVACY-POLICY.md", "Notifications")[1],
            "site/privacy.html" to cells("site/privacy.html", "Notifications")[1],
            "site/index.html" to Regex("""<li>Notifications <span>(.*?)</span></li>""").find(text("site/index.html"))!!.groupValues[1],
            "docs/play/PERMISSIONS.md" to cells("docs/play/PERMISSIONS.md", "`POST_NOTIFICATIONS`")[1],
            "PrivacyReport.kt" to report("NOTIFICATIONS"),
        )

    private val backgroundRows: Map<String, String>
        get() = mapOf(
            "PRIVACY.md" to cells("PRIVACY.md", "`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `FOREGROUND_SERVICE_MEDIA_PROCESSING`, `RUN_USER_INITIATED_JOBS`, `WAKE_LOCK`")[2],
            "README.md" to cells("README.md", "Work in the background")[1],
            "docs/play/PRIVACY-POLICY.md" to cells("docs/play/PRIVACY-POLICY.md", "Run in the background")[1],
            "site/privacy.html" to cells("site/privacy.html", "Run in the background")[1],
            "PrivacyReport.kt" to report("BACKGROUND"),
        )

    @Test
    fun everyPlaceThatSaysWhatNotificationsAndBackgroundWorkAreForSaysTheSameThings() {
        // The things that start a foreground service with a notification (a scan, a conversion, a backup, a restore from a cloud backup, a Free up
        // space check, a copy from a drive, a download): each place names every one, so no page promises less than the app does.
        val things = listOf("scan", "conversion", "compress", "backup", "restore from a cloud backup", "Free up space check", "copy from a drive", "download")
        for ((page, row) in notificationRows) for (t in things) assertTrue("$page: the notifications row leaves out $t: $row", row.contains(t, ignoreCase = true))
        for ((page, row) in backgroundRows) {
            for (t in things) assertTrue("$page: the background row leaves out $t: $row", row.contains(t, ignoreCase = true))
            assertTrue("$page: the background row does not say it has a notification: $row", row.contains("notification", ignoreCase = true))
        }
    }

    /** True when the "when it is asked" text does not say plainly that the Free up space check never asks, or says a check does. */
    private fun saysTheCheckAsksOrNotNot(asked: String): Boolean {
        val sentences = asked.split(Regex("""(?<=\.)\s+"""))
        val notAsking = Regex("""(?i)\b(not|never) ask""")
        val mentionsCheck = { sentence: String -> Regex("""(?i)\bchecks?\b""").containsMatchIn(sentence) }
        val checkAsks = sentences.any { mentionsCheck(it) && !notAsking.containsMatchIn(it) }
        val saidItDoesNot = sentences.any { Regex("""(?i)free up space check""").containsMatchIn(it) && notAsking.containsMatchIn(it) }
        return checkAsks || !saidItDoesNot
    }

    @Test
    fun noPageSaysTheFreeUpSpaceCheckAsksForNotifications() {
        // The check goes straight from the tap to the controller and the worker only looks at the permission: it never asks.
        assertTrue(saysTheCheckAsksOrNotNot("When you tap Scan now, Back up now or Check (Android 13 and newer)."))
        assertTrue(saysTheCheckAsksOrNotNot("When you tap Scan now, Back up now or Convert. A Free up space check asks too."))
        assertTrue("silence about it is not enough", saysTheCheckAsksOrNotNot("When you start one of those"))
        val asked = mapOf(
            "PRIVACY.md" to cells("PRIVACY.md", "`POST_NOTIFICATIONS`")[3],
            "README.md" to cells("README.md", "Notifications")[2],
            "docs/play/PRIVACY-POLICY.md" to cells("docs/play/PRIVACY-POLICY.md", "Notifications")[2],
            "site/privacy.html" to cells("site/privacy.html", "Notifications")[2],
            "docs/play/PERMISSIONS.md" to cells("docs/play/PERMISSIONS.md", "`POST_NOTIFICATIONS`")[4],
        )
        for ((page, cell) in asked) assertFalse("$page: $cell", saysTheCheckAsksOrNotNot(cell))
        // The code: nothing of the check asks for it. The one ask on the Free up space screen is its Back up now button, through the backup's own ask.
        val freeUp = listOf(File(main, "kotlin/com/markfoundry/gallery/ui/freeup"), File(main, "kotlin/com/markfoundry/gallery/freeup"))
        val asks = freeUp.flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.filter { "ask.launch(Manifest.permission.POST_NOTIFICATIONS)" in it.readText() }.map { it.name } }
        assertEquals("no Free up space code asks for notifications itself", emptyList<String>(), asks)
        val screen = File(main, "kotlin/com/markfoundry/gallery/ui/freeup/FreeUpScreen.kt").readText()
        assertEquals("the backup's ask is used once", 1, Regex("""nav\.startBackup\(\)""").findAll(screen).count())
        assertTrue("by Back up now only", screen.contains("FreeUpAction.BACK_UP_NOW -> nav.startBackup()"))
    }

    // ---- Who asks for the notification permission, in the code, and what the pages say about it (review 28 Dec) ----

    /**
     * The files whose code asks for POST_NOTIFICATIONS: those that launch the request, and those that call the composables of theirs that do
     * (`rememberScanNow` is People's and also Smart search's and Live Text's; `rememberStartBackup` is the backup page's and also Free up space's).
     */
    private fun askingFiles(): Set<String> {
        val sources = mainSources()
        val roots = sources.filter { (_, text) -> "ask.launch(Manifest.permission.POST_NOTIFICATIONS)" in text }
        // A composable of a root file whose own body launches the request (up to the end of the top-level function).
        val helpers = roots.flatMap { (_, text) ->
            Regex("""fun (remember\w+)\(""").findAll(text).filter { m ->
                val end = text.indexOf("\n}\n", m.range.last).let { if (it < 0) text.length else it }
                "ask.launch(Manifest.permission.POST_NOTIFICATIONS)" in text.substring(m.range.first, end)
            }.map { it.groupValues[1] }.toList()
        }.toSet()
        val callers = sources.filter { (_, text) -> helpers.any { h -> Regex("""(?<!fun )\b$h\s*[({]""").containsMatchIn(text) } }
        return (roots + callers).map { it.first }.toSet()
    }

    @Test
    fun theFilesThatAskForNotificationsAreTheOnesThePlayPageNames() {
        val asking = askingFiles()
        assertEquals(
            setOf("ui/people/PeopleGrid.kt", "ui/settings/SmartSearchPage.kt", "ui/settings/LiveTextPage.kt", "ui/cleanup/HeicConvertScreen.kt", "ui/backup/BackupEntry.kt", "ui/freeup/FreeUpScreen.kt"),
            asking,
        )
        val where = cells("docs/play/PERMISSIONS.md", "`POST_NOTIFICATIONS`")[2]
        val named = Regex("""`(ui/[\w/]+\.kt)`""").findAll(where).map { it.groupValues[1] }.toSet()
        assertEquals("the Play page's 'where it is asked' names each file that asks, and no other", asking, named)
        // What does not ask: the selection's Convert to HEIC and Compress, the workers, Copy to phone and the model downloads.
        for ((path, text) in mainSources()) {
            if (path.startsWith("ui/viewer/convert/") || path.startsWith("convert/") || path.startsWith("ui/drives/") || path.startsWith("ml/") || path.startsWith("backup/")) {
                assertFalse("$path asks for notifications", path in asking || "ask.launch(Manifest.permission.POST_NOTIFICATIONS)" in text)
            }
        }
    }

    /** A flow that never asks, named in a sentence that does not say so, is a claim that it asks. */
    private val notAsking = Regex("""(?i)\b(not|never) ask""")
    private val flowsThatDoNotAsk = Regex("""(?i)\bconvert to heic\b|\bcompress\b|back up again|\bautomatic|\bretr(y|ies)\b|free up space check|\bcop(y|ies) from a drive\b|copy to phone|\bdownloads?\b|\ba (scan|conversion|backup)\b|\bstart (a|one)\b""")

    /** What is wrong with a "when it is asked" cell: a flow that does not ask named as asking, an asking one left out, a non-asking one left out. */
    private fun askedCellProblems(cell: String): List<String> {
        val sentences = cell.replace("&gt;", ">").split(Regex("""(?<=\.)\s+"""))
        val problems = ArrayList<String>()
        for (s in sentences) if (!notAsking.containsMatchIn(s)) flowsThatDoNotAsk.find(s)?.let { problems += "says '${it.value}' asks: $s" }
        val asking = sentences.filter { !notAsking.containsMatchIn(it) }.joinToString(" ")
        for (flow in listOf("Scan now", "Resume", "Smart search", "Live Text", "Convert in Cleanup", "Back up now")) if (flow !in asking) problems += "leaves out that $flow asks"
        val never = sentences.filter { notAsking.containsMatchIn(it) }.joinToString(" ")
        for (flow in listOf("Convert to HEIC", "Compress", "automatic backup", "Back up again", "Free up space check", "copy from a drive", "model download")) if (flow !in never) problems += "does not say that $flow never asks"
        return problems
    }

    @Test
    fun everyPageSaysTheSameTrueThingAboutWhenNotificationsAreAsked() {
        // What the pages said before review 28 Dec: each names a flow that never asks, or leaves out one that does.
        assertTrue(askedCellProblems("When you tap Scan now, Back up now or Convert. A Free up space check, a copy from a drive and a model download do not ask for it").isNotEmpty())
        assertTrue(askedCellProblems("When you start a scan, a conversion or a backup. A Free up space check, a copy from a drive and a download do not ask for it").isNotEmpty())
        val asked = mapOf(
            "PRIVACY.md" to cells("PRIVACY.md", "`POST_NOTIFICATIONS`")[3],
            "README.md" to cells("README.md", "Notifications")[2],
            "docs/play/PRIVACY-POLICY.md" to cells("docs/play/PRIVACY-POLICY.md", "Notifications")[2],
            "site/privacy.html" to cells("site/privacy.html", "Notifications")[2],
            "docs/play/PERMISSIONS.md" to cells("docs/play/PERMISSIONS.md", "`POST_NOTIFICATIONS`")[4],
        )
        for ((page, cell) in asked) assertEquals("$page: $cell", emptyList<String>(), askedCellProblems(cell))
    }

    // ---- The foreground uses: the Play declaration names every one the code has (review 28 Dec) ----

    private val kotlinRoot = File(main, "kotlin/com/markfoundry/gallery")

    private fun mainSources(): List<Pair<String, String>> =
        kotlinRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.map { it.relativeTo(kotlinRoot).invariantSeparatorsPath to it.readText() }.toList()

    /** The workers that ask for the foreground, and whether only a Scan now run does. */
    private fun foregroundWorkers(): Map<String, Boolean> = mainSources()
        .filter { (_, text) -> Regex("""\bsetForeground\(""").containsMatchIn(text) && text.contains("CoroutineWorker(") }
        .associate { (path, text) -> path to (text.contains("manual && goForeground()") || text.contains("WorkerPass.run(")) }

    /** The rows of the table in PERMISSIONS.md section 5: the file its Code cell names, and its "In the foreground" cell. */
    private fun declaredForeground(): Map<String, String> {
        val page = text("docs/play/PERMISSIONS.md")
        val section = page.substring(page.indexOf("### How the app uses it"), page.indexOf("### Flags for playtech"))
        return section.lines().filter { Regex("""^\| \d+ \|""").containsMatchIn(it) }.associate { row ->
            val c = row.trim().trim('|').split("|").map { it.trim() }
            (Regex("""`([\w/]+\.kt)`""").find(c[3])?.groupValues?.get(1) ?: error("no file in: $row")) to c[4]
        }
    }

    @Test
    fun thePlayPageNamesEveryForegroundUseOfTheCode() {
        val code = foregroundWorkers()
        assertEquals("ten, all through WorkManager's one service", 10, code.size)
        val page = declaredForeground()
        assertEquals("every worker that asks for the foreground has a row, and every row is such a worker", code.keys, page.keys)
        for ((path, manualOnly) in code) {
            val cell = page.getValue(path)
            if (manualOnly) assertTrue("$path goes in the foreground only for Scan now: $cell", cell.startsWith("Only"))
            else assertTrue("$path asks for the foreground on every run: $cell", cell.startsWith("Every run"))
        }
        // Every ForegroundInfo the app makes names its type through ForegroundTypes: dataSync for a transfer, mediaProcessing (Android 15+) for work on the phone itself (ForegroundTypesTest has the list).
        val made = mainSources().flatMap { (path, text) -> text.lines().filter { "ForegroundInfo(" in it && ": ForegroundInfo" !in it && "import " !in it }.map { path to it } }
        assertTrue("the workers make their ForegroundInfo: $made", made.size >= 7)
        for ((path, line) in made) assertTrue("$path: a type of ForegroundTypes: ${line.trim()}", line.contains("ForegroundTypes.TRANSFER") || line.contains("ForegroundTypes.media()"))
        assertTrue(File(main, "AndroidManifest.xml").readText().contains("android:foregroundServiceType=\"dataSync|mediaProcessing\""))
        assertTrue("the page says how many", text("docs/play/PERMISSIONS.md").contains("There are ten foreground uses."))
    }

    // ---- The privacy policy: the site's copy is the policy's text, and what a cloud backup sends is said the same way (review 28 Dec) ----

    /** The words of [text], in order: what a reader reads, whatever the markup. */
    private fun words(text: String): List<String> = Regex("""[\p{L}\p{N}]+""").findAll(text).map { it.value }.toList()

    /**
     * The saved copies (docs/CLOUD_BACKUP.md 13.9) on every page that names them: nothing runs in the background, so one goes the first time the app
     * runs after its time (never "kept for 24 hours"); its size is the owner's choice (2 GB unless changed); Clear saved copies removes them.
     */
    @Test
    fun theSavedCopiesAreSaidAsTheyAreKeptOnEveryPage() {
        for (path in listOf("PRIVACY.md", "README.md", "docs/play/PRIVACY-POLICY.md", "site/privacy.html")) {
            val body = unescape(text(path))
            assertTrue(path, body.contains("by the next time you open the app"))
            assertTrue(path, body.contains("2 GB unless you change it"))
            assertTrue(path, body.contains("Clear saved copies"))
            assertFalse(path, body.contains("for 24 hours after you last opened it") || body.contains("at most 2 GB"))
        }
        val privacy = text("PRIVACY.md").lines()
        for (key in listOf("cloud-library", "cloud-thumbs", "cloud-media")) {
            assertTrue(key, privacy.single { it.startsWith("| `$key` |") }.contains("Gone with Clear saved copies and Stop using"))
        }
        assertTrue("the copies' row says when one goes", privacy.single { it.startsWith("| `cloud-media` |") }.contains("each goes by the next time you open the app"))
        val browsing = privacy.single { it.startsWith("**Browsing and restoring from the cloud backup.**") }
        assertTrue("the browsing paragraph says when a copy goes", browsing.contains("it goes by the next time you open the app"))
        assertTrue("the player's line names the phone's saved copy", text("docs/play/DATA-SAFETY.md").contains("or from the phone's saved, still encrypted, copy of those parts"))
    }

    private fun unescape(html: String) = html.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

    @Test
    fun theSitesPrivacyPageSaysWordForWordWhatThePolicySays() {
        val md = text("docs/play/PRIVACY-POLICY.md").substringAfter("\n---\n")
        val page = text("site/privacy.html")
        val body = page.substring(page.indexOf("<main"), page.indexOf("</main>")).replace(Regex("""<[^>]+>"""), " ")
        val a = words(md.replace(Regex("""(?m)^\|[-| ]+\|$"""), ""))
        val b = words(unescape(body))
        val at = a.indices.firstOrNull { it >= b.size || a[it] != b[it] } ?: if (b.size > a.size) a.size else -1
        assertEquals(
            "site/privacy.html differs from docs/play/PRIVACY-POLICY.md at word $at: policy '${a.drop(maxOf(0, at - 8)).take(16).joinToString(" ")}', site '${b.drop(maxOf(0, at - 8)).take(16).joinToString(" ")}'",
            -1, at,
        )
    }

    @Test
    fun thePagesThatDescribeTheCloudBackupSayWhatItSendsAndHowToStopIt() {
        val stop = com.markfoundry.gallery.ui.backup.CloudText.FORGET_TITLE
        for (path in listOf("docs/play/PRIVACY-POLICY.md", "site/privacy.html", "PRIVACY.md")) {
            val body = unescape(text(path))
            for (fact in listOf("thumbnail", "an index of them", "a fingerprint", "whether its folder is one you blur", "only when you ask for it", "Nothing is erased before the 30 days are over".takeIf { path != "PRIVACY.md" } ?: "nothing is erased before that", "key ID", "unmetered network")) {
                assertTrue("$path: $fact", body.contains(fact))
            }
            val row = cells(path, "A cloud backup")[1]
            assertTrue("$path: the deletion table says how to stop, in the app's words ($stop): $row", row.contains(stop))
            assertTrue("$path: and that the bucket keeps the copies: $row", row.contains("deletes nothing in the cloud"))
            // Stopping drops the delete requests not sent yet and ends every later erase there: the row must not promise an erase after it.
            assertTrue("$path: after stopping the app erases nothing there: $row", row.contains("after it the app erases nothing there"))
            assertTrue("$path: what was deleted and not erased yet stays: $row", row.contains("a delete that was not sent yet is dropped, and items you deleted that are not erased yet stay stored unless another phone or computer that uses this cloud erases them."))
            assertTrue("$path: the way to have items erased: $row", row.contains("keep using the cloud until they are erased (30 days or more, with a key that can delete files)"))
            assertTrue("$path: $row", row.contains("After you stop, remove what is left with your provider's own tools"))
            for (false_ in listOf("before you stop", "they are erased after 30 days")) assertTrue("$path still says: $false_", !row.contains(false_))
        }
        for (path in listOf("docs/play/PRIVACY-POLICY.md", "site/privacy.html")) {
            val body = unescape(text(path))
            assertTrue(path, body.contains("Network use: cloud backup"))
            assertTrue("$path: the network section says the backup uses it", body.contains("Apart from these downloads, the cloud backup and its share links, nothing in the app uses the network"))
        }
        assertTrue("the Data safety page's photos row names the cloud backup", cells("docs/play/DATA-SAFETY.md", "Photos and videos")[2].contains("cloud backup"))
    }

    /**
     * Share links (sealed-bucket/spec/WEB_SHARING.md section 7): every place that makes the promise says, next to it as it says the key ID, what a link adds (one more
     * encrypted file in the bucket, the link only where the user sends it, and what a share service of the user's own is sent); and every privacy
     * statement says the one paragraph on what a link gives and to whom, what the service learns and that a tier 1 link cannot be cancelled early.
     */
    @Test
    fun everyPromiseSaysWhatAShareLinkAddsAndEveryStatementSaysTheParagraphOnShareLinks() {
        val report = com.markfoundry.gallery.settings.PrivacyReport
        val clause = report.SHARE_CLAUSE
        assertTrue(report.HONEST_SENTENCE.endsWith(report.FOLDER_CLAUSE + clause))
        val pageClause = clause.replace(AppInfo.NAME, "Photos")
        for (page in listOf("README.md", "PRIVACY.md", "site/index.html")) {
            val lines = text(page).lines().filter { "never sends an identifier" in it }
            assertTrue(page, lines.isNotEmpty())
            for (line in lines) assertTrue("$page: a line that makes the promise says what a share link adds: ${line.take(80)}", pageClause in line)
        }
        val paragraph = report.SHARE_PARAGRAPH
        for (fact in listOf("the original files it holds", "the place it was taken", "the ids of its items", "internet addresses of the people who open it", "cannot be cancelled early")) {
            assertTrue(fact, fact in paragraph)
        }
        for (page in listOf("PRIVACY.md", "README.md", "docs/play/PRIVACY-POLICY.md", "site/privacy.html", "docs/play/DATA-SAFETY.md")) {
            assertTrue("$page says the paragraph on share links", unescape(text(page)).contains(paragraph))
        }
        // The files, how a link is ended, and what Share and a share link do with a photo's place, on the pages that list them.
        val privacy = text("PRIVACY.md").lines()
        for (file in listOf("cloud-shares.json", "share-site.bin")) assertTrue(file, privacy.single { it.startsWith("| `$file` |") }.contains("Gone with Stop using this cloud"))
        for (path in listOf("PRIVACY.md", "docs/play/PRIVACY-POLICY.md", "site/privacy.html")) {
            val row = cells(path, "A share link")[1]
            assertTrue("$path: $row", "Cancel link" in row && "cannot be cancelled early" in row && "Remove from list takes a link off this phone only" in row)
        }
        for (path in listOf("docs/play/PRIVACY-POLICY.md", "site/privacy.html")) {
            val body = unescape(text(path))
            assertTrue(path, body.contains("Network use: share links"))
            assertTrue("$path: the location section says a share link gives the original", body.contains("a share link does not, since it gives the original file"))
            // Three reasons, the third the share links; a cancel is from now on, not at once for everyone.
            assertTrue(path, body.contains("for three reasons, all only when you choose") && body.contains("The third is the share links you make from that backup"))
            assertTrue(path, body.contains("from working for anyone who opens it from now on") && body.contains("a page that is already open may keep working for a few minutes"))
            assertFalse(path, Regex("""Cancel link ends a link[^.]*at once""").containsMatchIn(body))
        }
        // The clause names the link's own id, and keeps what is never sent apart from the owner token.
        assertTrue(clause, "the link's id, the ids of its items and when it ends, never a file name, a decryption key or a photo; each request carries your owner token" in clause)
        for (path in listOf("PRIVACY.md", "docs/play/PRIVACY-POLICY.md", "site/privacy.html")) {
            val body = unescape(text(path))
            // After Stop using, Cancel link is gone for those links and Cancel all links still ends them.
            assertTrue(path, body.contains("this phone can no longer cancel the links made with your share service one by one; Cancel all links still ends them"))
            // S is in the link and in the phone's sealed list; one file for each link.
            assertTrue(path, body.contains("only in the link and in the phone's sealed list of links") && body.contains("one encrypted file for each share link you make"))
            // The Cloud library writes for a share link and for Delete from cloud, and says both where it says what it reads.
            assertTrue(path, body.contains("only when you ask: one encrypted file for each share link you make"))
            assertTrue(path, body.contains("when you confirm Delete from cloud, a small marker file and lines in the cloud's list of deleted items, and it erases the stored versions of the items you chose once they are due"))
            assertFalse(path, body.contains("It only reads"))
            assertFalse(path, body.contains("two reasons"))
        }
    }

    /**
     * Every sentence of the app that says which connections it makes says the one sentence of About's Network row (review 28 Dec): the
     * "Allow all model downloads?" dialog said the app connects only to download model files, while a cloud backup can connect too.
     */
    @Test
    fun theModelDownloadDialogNamesEveryConnectionInAboutsWords() {
        val connections = "The only connections ${AppInfo.NAME} makes are a model download you allowed and, only if you set them up and allow them, a cloud backup to storage of your own and a share service of your own."
        for (shown in listOf(true, false)) assertTrue("About's Network row", com.markfoundry.gallery.ui.settings.AboutText.network(shown).contains(connections))
        assertTrue("the sentence of the download sheets", com.markfoundry.gallery.settings.PrivacyReport.DOWNLOAD_SENTENCE.contains(connections))
        assertTrue("the Allow all model downloads dialog", com.markfoundry.gallery.ui.models.ModelsText.allowBody().contains(connections))
        val onlyDownloads = Regex("""(?i)\b(connects?|goes online|can connect to the internet) only to download model files""")
        val bad = (mainSources() + ("docs/ONBOARDING.md" to text("docs/ONBOARDING.md"))).flatMap { (path, body) ->
            body.lines().withIndex().filter { (_, line) -> onlyDownloads.containsMatchIn(line) }.map { (i, line) -> "$path:${i + 1}: ${line.trim().take(120)}" }
        }
        assertTrue("Says the app connects only for model downloads, but a cloud backup connects too:\n" + bad.joinToString("\n"), bad.isEmpty())
        assertTrue(onlyDownloads.containsMatchIn("${AppInfo.NAME} can connect to the internet only to download model files you choose."))
        assertTrue(onlyDownloads.containsMatchIn("it says the honest sentence: connects only to download model files"))
        assertFalse(onlyDownloads.containsMatchIn("Smart search never sends a photo or a search. ${AppInfo.NAME} goes online for it only to download the model files."))
    }
}
