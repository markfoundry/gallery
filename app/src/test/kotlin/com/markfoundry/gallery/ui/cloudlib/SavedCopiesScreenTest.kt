@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.SourceScan
import com.markfoundry.sealedbucket.backup.cloud.library.CachePolicy
import com.markfoundry.sealedbucket.backup.cloud.library.SavedCopies as SavedCounts
import com.markfoundry.sealedbucket.backup.cloud.library.SealedStore
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Saved copies" (docs/CLOUD_BACKUP.md 13.9) on the Back up page and in the Cloud library's menu: the counts, how long they are kept, the cap and Clear,
 * every read and write off the main thread. Compose does not run on the JVM: the words are tested, and the wiring is read from the source.
 */
class SavedCopiesScreenTest {
    private val uk = Locale.UK

    private fun source(rel: String) = SourceScan.code(SourceScan.files().first { it.first == rel }.second)

    @Test
    fun theCountsTheCapsAndHowLongInTheOwnersWords() {
        assertEquals("Nothing saved on this phone", SavedCopiesText.summary(SavedCounts(0, 0), uk))
        assertEquals("1 item, 20.6 KB saved on this phone", SavedCopiesText.summary(SavedCounts(1, 20_558), uk))
        assertEquals("3 items, 1.2 MB saved on this phone", SavedCopiesText.summary(SavedCounts(3, 1_200_000), uk))
        // The labels are made from the engine's choices, in the app's decimal units: whole gigabytes as the owner chose them.
        assertEquals(listOf("1 GB", "2 GB", "5 GB", "10 GB"), listOf(1_000_000_000L, 2_000_000_000L, 5_000_000_000L, 10_000_000_000L).map { SavedCopiesText.capLabel(it, uk) })
        assertEquals("not a whole number of gigabytes: as any size is written", "1.1 GB", SavedCopiesText.capLabel(1L shl 30, uk))
        assertEquals(CachePolicy.CAP_CHOICES.map { SavedCopiesText.capLabel(it, uk) }, SavedCopiesText.capLabels(uk))
        // Nothing runs in the background: one past its time goes when the app next starts or comes to the front (reviews of 28 and 29 Dec).
        assertEquals(
            "Kept encrypted for 24 hours after you last opened them (7 days for photos and videos taken in the last week), and removed by the next time you open the app after that.",
            SavedCopiesText.KEPT,
        )
        // The sheet shows the short line; the whole sentence is one tap away, word for word.
        assertEquals("Kept for 24 hours after you last open them, 7 days for recent ones.", SavedCopiesText.KEPT_SHORT)
        assertTrue("the whole sentence is in the sheet", source("ui/cloudlib/SavedCopies.kt").contains("DetailsRow(SavedCopiesText.KEPT_DETAILS, listOf(SavedCopiesText.KEPT))"))
        assertTrue("Clear names the copies of what was opened", CloudLibraryText.CLEAR_BODY.contains("the copies of the photos and videos you opened"))
    }

    /** The line under the title is never empty, so TalkBack's live region has words before the counts and says them when they come. */
    @Test
    fun theLineSaysItIsReadingUntilTheCountsCome() {
        assertEquals("Reading saved copies", SavedCopiesText.line(null, uk))
        val saved = SavedCounts(3, 1_200_000)
        assertEquals(SavedCopiesText.summary(saved, uk), SavedCopiesText.line(SavedCopiesNow(saved, CachePolicy.DEFAULT_CAP), uk))
        assertEquals(SavedCopiesText.NONE, SavedCopiesText.line(SavedCopiesNow(SavedCounts(0, 0), CachePolicy.DEFAULT_CAP), uk))
        // The library that counts them did not load: not known, never "nothing".
        assertEquals("Saved copies cannot be read right now. Restart the app and try again.", SavedCopiesText.line(SavedCopiesNow(null, CachePolicy.DEFAULT_CAP), uk))
        assertTrue("the sheet's live line", source("ui/cloudlib/SavedCopies.kt").contains("SavedCopiesText.line(now, locale),\n                style = MaterialTheme.typography.bodyLarge,\n                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },"))
        assertTrue("the Back up page's row", source("ui/backup/BackupEntry.kt").contains("summary = SavedCopiesText.line(saved),"))
    }

    /** Review of 28 Dec: the counts are the destination's set up now, not another key's copies left by a Stop using cut short. */
    @Test
    fun theCountsAreThoseOfTheDestinationSetUpNow() {
        val root = java.nio.file.Files.createTempDirectory("saved").toFile()
        try {
            val now = SealedStore.of(root, "a".repeat(32), { CachePolicy.DEFAULT_CAP }, { 50_000_000_000L })
            val other = SealedStore.of(root, "b".repeat(32), { CachePolicy.DEFAULT_CAP }, { 50_000_000_000L })
            val length = com.markfoundry.sealedbucket.backup.cloud.CloudFormat.objectLength(com.markfoundry.sealedbucket.backup.cloud.CloudFormat.KIND_ORIGINAL, 5_000_000)
            val head = ByteArray(com.markfoundry.sealedbucket.backup.cloud.library.CloudChunks.HEAD) { it.toByte() }
            assertTrue(now.putHead("%064x".format(1), head, length, takenMs = 0))
            assertTrue(other.putHead("%064x".format(2), head, length, takenMs = 0))
            assertTrue(other.putHead("%064x".format(3), head, length, takenMs = 0))
            val counted = SealedStore.savedOf(root, "a".repeat(32), { CachePolicy.DEFAULT_CAP }, { 50_000_000_000L })
            assertEquals(SavedCounts(1, head.size.toLong()), counted)
            assertFalse("the other key's copies went when they were not counted", java.io.File(root, "b".repeat(32)).exists())
            val sheet = source("ui/cloudlib/SavedCopies.kt")
            assertTrue("the counts are the engine's, of the destination set up now", sheet.contains("SavedCopiesNow(CloudCaches.savedCopies(app), CloudCaches.capBytes(app))"))
            assertFalse("the screens make no stamp of their own", sheet.contains("CloudKeys") || sheet.contains("secrets.master"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun theSheetReadsAndWritesOffTheMainThreadAndClearAsksFirst() {
        val sheet = source("ui/cloudlib/SavedCopies.kt")
        assertTrue("counts read off the main thread", sheet.contains("value = withContext(Dispatchers.IO) { SavedCopies.now(context.applicationContext) }"))
        assertTrue("a new cap is set off the main thread, then the counts are read again", sheet.contains("withContext(Dispatchers.IO) { CloudCaches.setCapBytes(context.applicationContext, cap) }\n                        version++"))
        assertTrue("the cap is one of the choices", sheet.contains("val cap = CachePolicy.CAP_CHOICES[i]"))
        assertTrue("Clear is the caller's question, and off with its reason", sheet.contains("onClick = onClear,\n                enabled = clearOff == null,") && sheet.contains("if (clearOff != null) Text(clearOff,"))
        assertTrue("a full touch target", sheet.contains("Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)"))
        // With no visit, Clear clears what the library's does: the package's Repository.clearSaved (RepositoryLibraryTest runs it) over the phone's repository.
        assertEquals(1, Regex(Regex.escape("fun clearAll(context: Context): Boolean = CloudSession.phoneRepository(context).clearSaved()")).findAll(sheet).count())
        val repository = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.oracle("backup/cloud/KotlinRepository.kt"))
        val clearSaved = repository.substring(repository.indexOf("fun clearSaved(): Boolean {")).substringBefore("\n    }")
        assertTrue("the visit's Clear, then the kept originals: $clearSaved", clearSaved.indexOf("caches.forgetSaved()") in 0 until clearSaved.indexOf("caches.clearSaved()"))
    }

    @Test
    fun theLibraryMenuAndTheBackUpPageOfferItAndClearTheSameWay() {
        val library = source("ui/cloudlib/CloudLibraryScreen.kt")
        assertTrue("a menu item opens it", library.contains("text = { Text(SavedCopiesText.TITLE) },") && library.contains("savedSheet = true"))
        val libSheet = library.substring(library.indexOf("if (savedSheet) {")).substringBefore("\n    }")
        assertTrue("its Clear is the menu's, with its question: $libSheet", libSheet.contains("clearOff = CloudLibraryText.clearSavedOff(restoreState.status),") && libSheet.contains("clearing = true"))
        val page = source("ui/backup/BackupEntry.kt")
        assertTrue("only with a bucket set up", page.contains("val saved = if (libraryRow) rememberSavedCopies(savedVersion to savedReturns) else null"))
        assertTrue("the row sits with the library's", Regex("""if \(libraryRow\) \{\s*\n\s*item\(key = "cloud-library"\)[\s\S]*?item\(key = "cloud-saved"\)""").containsMatchIn(page))
        val pageSheet = page.substring(page.indexOf("if (savedSheet) {")).substringBefore("\n    }")
        assertTrue(pageSheet, pageSheet.contains("clearOff = CloudLibraryText.clearSavedOff(restoreNow.status),") && pageSheet.contains("savedClearing = true"))
        val clear = page.substring(page.indexOf("if (savedClearing) {")).substringBefore("dismissButton")
        assertTrue("asked in the library's words: $clear", clear.contains("Text(CloudLibraryText.CLEAR_TITLE)") && clear.contains("Text(CloudLibraryText.CLEAR_BODY)"))
        assertTrue("not under a restore that began meanwhile, and off the main thread: $clear",
            clear.contains("if (CloudLibraryText.clearSavedOff(RestoreScheduler.state.value.status) == null) {") && clear.contains("val cleared = withContext(Dispatchers.IO) { SavedCopies.clearAll(context) }\n                            savedVersion++\n                            if (!cleared) snackbar.showSnackbar(SavedCopiesText.NOT_CLEARED)"))
    }
}
