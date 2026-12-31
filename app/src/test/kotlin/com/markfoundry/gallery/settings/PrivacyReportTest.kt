package com.markfoundry.gallery.settings

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelConsent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyReportTest {
    /** The library, location and media-management permissions. */
    private val library = listOf(
        "android.permission.READ_MEDIA_IMAGES",
        "android.permission.READ_MEDIA_VIDEO",
        "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
        "android.permission.READ_EXTERNAL_STORAGE",
        "android.permission.ACCESS_MEDIA_LOCATION",
        "android.permission.MANAGE_MEDIA",
        "com.markfoundry.gallery.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
    )

    /** Exactly what the merged debug manifest requests today (aapt2 dump permissions). */
    private val merged = library + listOf(
        "android.permission.USE_BIOMETRIC",
        "android.permission.FOREGROUND_SERVICE",
        "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
        "android.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING",
        "android.permission.RUN_USER_INITIATED_JOBS",
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.WAKE_LOCK",
        "android.permission.READ_MEDIA_AUDIO",
        // Model downloads (owner decision 12-25).
        "android.permission.INTERNET",
        "android.permission.ACCESS_NETWORK_STATE",
    )

    /** The permissions the app's own manifest declares (not the ones it removes from libraries). */
    private fun declared(): List<String> = Regex("""<uses-permission[^>]*android:name="([^"]+)"[^>]*>""")
        .findAll(File("src/main/AndroidManifest.xml").readText())
        .filter { !it.value.contains("tools:node=\"remove\"") }
        .map { it.groupValues[1] }
        .toList()

    @Test
    fun theScreensListCoversTheManifestWithPlainNames() {
        // Design 5.44: the list cannot drift from the manifest. Every declared permission gets a named row of its own
        // kind (not the raw-name fallback), and nothing else appears.
        val declared = declared()
        assertTrue(declared.isNotEmpty())
        val rows = PrivacyReport.rows(declared)
        assertEquals(declared.toSet(), rows.flatMap { it.permissions }.toSet())
        assertTrue(rows.toString(), rows.none { it.other })
        assertEquals(PrivacyReport.Kind.INTERNET, rows.first().kind)
        assertFalse(PrivacyReport.offline(declared))
    }

    @Test
    fun thePageNamesEveryPermissionOfTheMergedReleaseManifest() {
        // What ships: the release manifest after every library is merged in (the build makes it before unit tests run,
        // for its own permission check). Each permission is a named row; only androidx's internal one is under Other.
        val manifest = File("build/intermediates/merged_manifest/release").walkTopDown().firstOrNull { it.name == "AndroidManifest.xml" }
        assertTrue("the release merged manifest is built before unit tests (checkReleaseMergedManifest)", manifest != null)
        val requested = Regex("""<uses-permission(?:-sdk-23)?[^>]*android:name="([^"]+)"""").findAll(manifest!!.readText()).map { it.groupValues[1] }.toList()
        val rows = PrivacyReport.rows(requested)
        assertEquals(requested.toSet(), rows.flatMap { it.permissions }.toSet())
        assertTrue(rows.toString(), rows.none { it.kind == PrivacyReport.Kind.OTHER })
        assertTrue(rows.filter { it.other }.all { it.title == "Internal messages" })
        assertFalse(PrivacyReport.offline(requested))
        // Nothing is on the merged manifest that the screens do not explain: the network permissions are the two of model downloads.
        assertEquals(setOf(PrivacyReport.INTERNET, "android.permission.ACCESS_NETWORK_STATE"), rows.first().permissions.toSet())
    }

    @Test
    fun photoPermissionsShareOneRowAndLibraryOnesGoUnderOther() {
        val rows = PrivacyReport.rows(merged)
        assertEquals(
            listOf("Internet", "Photos and videos", "Music and audio", "Photo locations", "Media management", "Fingerprint or face", "Notifications", "Work in the background", "Internal messages"),
            rows.map { it.title },
        )
        assertEquals(4, rows[1].permissions.size)
        assertEquals("To show your library", rows[1].why)
        assertEquals("Only for Utilities > Audio, asked for when you open it", rows[2].why)
        assertEquals("To show where a photo was taken and to group trips; places stay in a local index on this phone", rows[3].why)
        assertEquals("To move and delete without a prompt each time", rows[4].why)
        assertTrue(rows.last().other)
        assertEquals(merged.toSet(), rows.flatMap { it.permissions }.toSet())
    }

    @Test
    fun anUnknownPermissionIsShownByNameUnderOther() {
        val unknown = PrivacyReport.rows(merged + "android.permission.READ_CONTACTS").single { it.kind == PrivacyReport.Kind.OTHER }
        assertEquals("READ_CONTACTS", unknown.title)
        assertTrue(unknown.other)
    }

    @Test
    fun internetIsTheFirstRowAndSaysItIsOnlyForModelDownloads() {
        val rows = PrivacyReport.rows(merged)
        val internet = rows.first()
        assertEquals(PrivacyReport.Kind.INTERNET, internet.kind)
        assertEquals("Internet", internet.title)
        assertEquals(setOf(PrivacyReport.INTERNET, "android.permission.ACCESS_NETWORK_STATE"), internet.permissions.toSet())
        assertEquals("For model downloads you allow, which wait for Wi-Fi unless you allow mobile data, and for a cloud backup you set up and allow, encrypted on this phone first: a backup waits for an unmetered network, and reading it back (the cloud library, a restore) uses mobile data only after you allow it, and for the share links you make, through that bucket and, only if you set one up and allow it, a share service of your own", internet.why)
        // The page shows one sentence for it; the whole reason above is behind the row's Details, so nothing is left out.
        assertEquals("For model downloads, your cloud backup and its share links, only when you allow them", internet.brief)
        assertEquals(internet.brief, internet.line)
        assertFalse(internet.other)
        assertEquals(1, rows.count { it.kind == PrivacyReport.Kind.INTERNET })
        assertFalse(PrivacyReport.offline(merged))
        assertTrue(PrivacyReport.offline(merged - PrivacyReport.INTERNET))
    }

    @Test
    fun theStatementIsReadFromTheRealPermissionList() {
        val on = PrivacyReport.statement(merged)
        assertEquals("Internet for model downloads and your own cloud backup", on.title)
        assertEquals("${AppInfo.NAME} can connect to the internet to download model files you choose and, only if you set it up and allow it, to back up to a bucket of your own, encrypted on this phone first. It never sends an identifier, and nothing else leaves the phone. A backup request carries the key ID of your bucket's key, in its signature, because your provider needs it to check the request; the application key itself is never sent. The folder name you give the backup is part of the address of each request: your provider sees it and the network on the way does not (the connection is encrypted), but ${AppInfo.NAME} does not encrypt it, so keep anything private out of it. Each share link you make puts one more file in that bucket, encrypted on this phone, and goes only where you copy or send it. Only if you also set up a share service of your own and allow it, ${AppInfo.NAME} sends that service the link's id, the ids of its items and when it ends, never a file name, a decryption key or a photo; each request carries your owner token, so the service knows it is you.", on.body)
        assertTrue(on.connects)
        // The paragraph on share links goes under it (sealed-bucket/spec/WEB_SHARING.md section 7): what a link gives and to whom, what the service learns, tier 1 not cancellable.
        assertEquals(PrivacyReport.SHARE_PARAGRAPH, on.shareLinks)
        for (fact in listOf("the original files it holds", "the place it was taken", "send the link on", "the ids of its items", "internet addresses of the people who open it", "cannot be cancelled early", "your backup key's ID instead (never the application key)", "a read-only key of your bucket", "decrypt none of them", "if a photo or a video holds one")) {
            assertTrue(fact, fact in PrivacyReport.SHARE_PARAGRAPH)
        }
        val off = PrivacyReport.statement(merged - PrivacyReport.INTERNET)
        assertEquals("No internet permission", off.title)
        assertEquals("This build cannot connect to anything. Model files can only be added from a folder.", off.body)
        assertFalse(off.connects)
        assertEquals(null, off.shareLinks)
    }

    @Test
    fun aRowShowsOneShortSentenceAndKeepsItsWholeReason() {
        val rows = PrivacyReport.rows(merged)
        // Every line a row shows is one sentence under 100 characters; a row with a brief still holds the whole reason for its Details sheet.
        for (row in rows) assertTrue("${row.title}: ${row.line}", row.line.length < 100)
        val brief = rows.filter { it.brief != null }
        assertEquals(listOf("Internet", "Notifications", "Work in the background"), brief.map { it.title })
        for (row in brief) assertTrue(row.title, row.why.length > row.line.length && row.why != row.line)
        // A short reason is its own line: no Details for it.
        assertEquals("To show your library", rows[1].line)
        assertNull(rows[1].brief)
        // The brief names nothing the whole reason does not.
        val things = listOf("scan", "backup", "download")
        for (t in things) assertTrue(t, t in PrivacyReport.NOTIFICATIONS_BRIEF && t in rows.single { it.title == "Notifications" }.why)
    }

    @Test
    fun theCardSaysOneLineAndTheWholeStatementStaysBehindIt() {
        val on = PrivacyReport.statement(merged)
        assertEquals("Connects only for what you allow: model downloads, your own cloud backup and share links.", on.promise)
        assertTrue(on.promise.length < 90)
        // The line promises nothing the statement does not say: each thing it names is in the whole text.
        for (named in listOf("download model files", "back up to a bucket of your own", "share link")) assertTrue(named, named in on.body)
        assertTrue("the whole statement is still what Details opens", on.body == PrivacyReport.HONEST_SENTENCE && on.shareLinks == PrivacyReport.SHARE_PARAGRAPH)
        // A build that cannot go online has nothing behind a sheet: its two sentences are the line.
        val off = PrivacyReport.statement(merged - PrivacyReport.INTERNET)
        assertEquals(off.body, off.promise)
    }

    @Test
    fun theHomeSummaryFollowsTheConsent() {
        val none = com.markfoundry.gallery.ml.ModelConsent()
        assertEquals("Model downloads off", PrivacyReport.summary(merged, none))
        val clip = ModelCatalog.CLIP.consentKey
        val ocr = ModelCatalog.OCR.consentKey
        assertEquals("Model downloads allowed for 1 model", PrivacyReport.summary(merged, none.accept(clip)))
        assertEquals("Model downloads allowed for 2 models", PrivacyReport.summary(merged, none.accept(clip).accept(ocr)))
        // A grant for files that are no longer in the catalogue counts for nothing (and downloads nothing).
        assertEquals("Model downloads off", PrivacyReport.summary(merged, none.accept("clip-vit-b32@0000000000000000")))
        assertEquals("Model downloads on", PrivacyReport.summary(merged, none.withAllowAll(true)))
        assertEquals("No internet permission", PrivacyReport.summary(merged - PrivacyReport.INTERNET, none.withAllowAll(true)))
    }

    @Test
    fun theInternetRowShowsTheRealConsentNotAlwaysAllowed() {
        // Review 25 Dec, P3: the row read "Allowed" whenever the permission was granted, which it always is.
        val internet = PrivacyReport.rows(merged).single { it.kind == PrivacyReport.Kind.INTERNET }
        val granted = setOf(PrivacyReport.INTERNET, "android.permission.ACCESS_NETWORK_STATE")
        fun state(consent: ModelConsent, perms: Set<String> = granted) = PrivacyReport.state(internet, PrivacyReport.Facts("FULL", perms, canManageMedia = true, downloads = consent))
        assertEquals("Downloads off", state(ModelConsent()))
        assertEquals("1 model allowed", state(ModelConsent().accept(ModelCatalog.CUTOUT.consentKey)))
        assertEquals("2 models allowed", state(ModelConsent().accept(ModelCatalog.CUTOUT.consentKey).accept(ModelCatalog.OCR.consentKey)))
        assertEquals("Downloads on", state(ModelConsent().withAllowAll(true)))
        assertEquals("Off", state(ModelConsent().withAllowAll(true), perms = emptySet()))
        assertTrue(internet.why, internet.why.startsWith("For model downloads you allow"))
        assertTrue(internet.why, "mobile data" in internet.why)
    }

    @Test
    fun theOriginalsRowSaysWhatStaysWhenAWriteCannotBeSettled() {
        val what = PrivacyReport.stored.single { it.path == "originals" }.what
        assertTrue(what.contains("an hour after the edit was written"))
        assertTrue("an original that could not be settled stays until it can: the text says so", what.contains("could not be settled") && what.contains("stays until it can"))
        assertTrue("and for how long at most, once a copy is saved", what.contains("30 days") && what.contains("after a copy of it is saved"))
        assertTrue("the copy of the new version kept while a change is written is named", what.contains("a copy of the new version is kept beside the original too"))
        assertFalse("no copy of what a photo held after an unfinished change is saved", what.contains("what the photo held"))
        assertTrue("a copy saved after an unfinished change is said to carry its location", what.contains("a copy of the photo as it was can be saved next to it, with its location"))
    }

    @Test
    fun theStoredListNamesTheDownloadedModelsAndTheConsentFile() {
        val paths = PrivacyReport.stored.associate { (it.folder to it.path) to it }
        assertTrue(paths.containsKey(PrivacyReport.Folder.NO_BACKUP to "models"))
        assertTrue(paths.containsKey(PrivacyReport.Folder.NO_BACKUP to "model-consent.json"))
        assertEquals(PrivacyReport.StoreGroup.MODELS, paths.getValue(PrivacyReport.Folder.NO_BACKUP to "models").group)
        assertEquals(listOf(".tmp", ".bak"), PrivacyReport.companions("model-consent.json"))
        assertTrue(PrivacyReport.stored.single { it.path == "smartsearch/models" }.what.contains("download"))
    }

    @Test
    fun theRestoreQueueIsListedAndHoldsNoName() {
        val row = PrivacyReport.stored.single { it.path == "cloud-restore.json" }
        assertEquals(PrivacyReport.Folder.NO_BACKUP, row.folder)
        assertTrue(row.what.contains("never a name"))
        assertTrue("it says when it goes", row.what.contains("Clear") && row.what.contains("Stop using"))
        assertEquals(listOf(".tmp", ".bak"), PrivacyReport.companions("cloud-restore.json"))
    }

    @Test
    fun theCloudLibrarysCachesAreListedWhereTheyAreAndSayWhenTheyGo() {
        val paths = PrivacyReport.stored.associateBy { it.path }
        assertEquals(PrivacyReport.Folder.NO_BACKUP, paths.getValue("cloud-library").folder)
        assertEquals(PrivacyReport.Folder.CACHE, paths.getValue("cloud-thumbs").folder)
        assertEquals(PrivacyReport.Folder.CACHE, paths.getValue("cloud-open").folder)
        assertTrue("sealed as they came", paths.getValue("cloud-thumbs").what.contains("still encrypted") && paths.getValue("cloud-library").what.contains("still encrypted"))
        assertTrue("the open one is plain: it says so", paths.getValue("cloud-open").what.contains("decrypted"))
        for (p in listOf("cloud-library", "cloud-thumbs", "cloud-media", "cloud-open")) assertTrue(p, paths.getValue(p).what.contains("Stop using"))
        // The saved copies (docs/CLOUD_BACKUP.md 13.9): in the cache, sealed, and the policy in the words the owner reads.
        val media = paths.getValue("cloud-media")
        assertEquals(PrivacyReport.Folder.CACHE, media.folder)
        assertEquals(PrivacyReport.StoreGroup.TEMPORARY, media.group)
        for (w in listOf("still encrypted", "never decrypted", "24 hours", "7 days", "last week", "2 GB", "1 GB free")) assertTrue(w, media.what.contains(w))
        // Reviews of 28 and 29 Dec: nothing runs in the background, so a copy goes when the app next starts or comes to the front; the owner chooses the size, and
        // Clear saved copies removes them (as it removes the list and the thumbnails).
        for (w in listOf("goes by the next time you open the app once 24 hours have passed since you last opened it", "the size you choose (2 GB unless you change it)")) assertTrue(w, media.what.contains(w))
        assertFalse("not a promise to remove it at 24 hours", media.what.contains("kept for 24 hours") || media.what.contains("at most 2 GB"))
        for (p in listOf("cloud-library", "cloud-thumbs", "cloud-media")) assertTrue(p, paths.getValue(p).what.contains("Gone with Clear saved copies and Stop using"))
        assertTrue("the cap is the thumbnails' now", paths.getValue("cloud-thumbs").what.contains("256 MB"))
        assertFalse("a video's parts are held in memory, not here", paths.getValue("cloud-open").what.contains("video"))
        assertTrue("the cap is a choice of cloud.json", paths.getValue("cloud.json").what.contains("saved copies"))
    }

    @Test
    fun theLogFileIsListedWhereItIsWrittenAndSaysWhatItHoldsAndWhoCanReadIt() {
        val log = PrivacyReport.stored.filter { it.group == PrivacyReport.StoreGroup.LOG }
        // The app's folder on shared storage first, `files/logs` when that is not there: the folder name is the writer's own.
        assertEquals(
            listOf(PrivacyReport.Folder.EXTERNAL_FILES to com.markfoundry.gallery.log.LogFile.DIRECTORY, PrivacyReport.Folder.FILES to com.markfoundry.gallery.log.LogFile.DIRECTORY),
            log.map { it.folder to it.path },
        )
        val what = log.first().what
        for (w in listOf("counts, ids and reasons", "never a file, folder or place name", "never writes an error's message, a debug build can", "the last 2 MB", "over USB or adb", "other apps cannot")) assertTrue(w, what.contains(w))
        // A share of the log is a copy in the cache's share folder, and that entry says so.
        val share = PrivacyReport.stored.single { it.path == "share" }.what
        assertTrue(share.contains("the log file"))
        assertTrue("and that Clear log removes it, which the next share does only after a day", share.contains("Clear log removes the log's"))
    }

    @Test
    fun statesAreRead() {
        val rows = PrivacyReport.rows(merged).associateBy { it.kind }
        val full = PrivacyReport.Facts("FULL", setOf("android.permission.ACCESS_MEDIA_LOCATION"), canManageMedia = false)
        assertEquals("Allowed", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.PHOTOS), full))
        assertEquals("Allowed", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.LOCATION), full))
        assertEquals("Off", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.MEDIA_MANAGEMENT), full))
        assertNull(PrivacyReport.state(rows.getValue(PrivacyReport.Kind.LIBRARY), full))
        val partial = PrivacyReport.Facts("PARTIAL", emptySet(), canManageMedia = true)
        assertEquals("Selected photos", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.PHOTOS), partial))
        assertEquals("Off", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.LOCATION), partial))
        assertEquals("On", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.MEDIA_MANAGEMENT), partial))
        assertEquals("Needs Android 12", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.MEDIA_MANAGEMENT), partial.copy(canManageMedia = null)))
    }

    @Test
    fun audioIsAllowedByItsOwnPermissionOrByStorageBeforeAndroid13() {
        // formats: READ_MEDIA_AUDIO exists from Android 13; before it READ_EXTERNAL_STORAGE is what lets the app list audio.
        val audio = PrivacyReport.rows(merged).single { it.kind == PrivacyReport.Kind.AUDIO }
        assertEquals(listOf("android.permission.READ_MEDIA_AUDIO"), audio.permissions)
        assertFalse(audio.other)
        assertEquals("Off", PrivacyReport.state(audio, PrivacyReport.Facts("FULL", setOf("android.permission.READ_MEDIA_IMAGES"), canManageMedia = true)))
        assertEquals("Allowed", PrivacyReport.state(audio, PrivacyReport.Facts("NONE", setOf("android.permission.READ_MEDIA_AUDIO"), canManageMedia = true)))
        assertEquals("Allowed", PrivacyReport.state(audio, PrivacyReport.Facts("FULL", setOf("android.permission.READ_EXTERNAL_STORAGE"), canManageMedia = null)))
    }

    @Test
    fun scanNowAndTheVaultAreRealRows() {
        val rows = PrivacyReport.rows(merged)
        assertEquals("To open the Vault", rows.single { it.kind == PrivacyReport.Kind.BIOMETRIC }.why)
        // Review 25 Dec, P3: the foreground service and its notification also serve backups, copies from a drive and model downloads.
        assertEquals("To show the progress of a scan, a conversion or a compress, a backup, a restore from a cloud backup, a Free up space check, a copy from a drive or a model download", rows.single { it.kind == PrivacyReport.Kind.NOTIFICATIONS }.why)
        assertEquals("To keep a scan, a conversion or a compress, a backup, a restore from a cloud backup, a Free up space check, a copy from a drive or a model download going after you leave the app, with a notification while it runs in the foreground", rows.single { it.kind == PrivacyReport.Kind.BACKGROUND }.why)
        // The foreground service, its type and the wake lock WorkManager holds are one row with one reason.
        val background = rows.single { it.kind == PrivacyReport.Kind.BACKGROUND }
        assertEquals(
            setOf("android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_DATA_SYNC", "android.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING", "android.permission.RUN_USER_INITIATED_JOBS", "android.permission.WAKE_LOCK"),
            background.permissions.toSet(),
        )
        assertFalse(background.other)
    }
}
