package com.markfoundry.gallery.ui.settings

import com.markfoundry.gallery.settings.PrivacyReport
import com.markfoundry.gallery.settings.PrivacyReport.StoreGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The three one-sentence summaries on "On this phone only" (Library index, your choices, temporary copies) are written by hand,
 * so they could drift from [PrivacyReport.stored]. Every file kind of those groups is listed here with the words its group's
 * sentence uses for it (its own name, or a catch-all such as "remembers its work"): a new kind in the report fails until someone
 * decides what the sentence says about it, and a word taken out of a sentence fails for each kind it covered.
 */
class PrivacyStoredTextTest {
    private val covered: Map<StoreGroup, Map<String, List<String>>> = mapOf(
        StoreGroup.INDEXES to mapOf(
            "library-index.db" to listOf("names", "sizes", "dates"),
            "cleanup_index.db" to listOf("fingerprints", "finds duplicates"),
            "places/locations.bin" to listOf("places"),
            "androidx.work.workdb" to listOf("remembers its work"),
            "tag-labels.bin" to listOf("remembers its work"),
            "stats-index.db" to listOf("camera details"),
            "stats-cache.json" to listOf("remembers its work"),
            "cloud-index.journal" to listOf("backed up"),
            // The cloud library's saved list (phase 2): what was backed up, as the bucket lists it.
            "cloud-library" to listOf("backed up", "remembers its work"),
            "backup-ledger.db" to listOf("backed up", "drive names"),
            "freeup" to listOf("freed up", "drive names"),
            // The profile installer's note that the start-up profile was installed: it is what makes the app start fast.
            "profileInstalled" to listOf("starts fast"),
        ),
        StoreGroup.CHOICES to mapOf(
            "settings.json" to listOf("settings"),
            "album_prefs.json" to listOf("albums"),
            "virtual_albums.json" to listOf("albums"),
            "date_overrides.json" to listOf("dates you set"),
            "recent_searches.json" to listOf("recent searches"),
            "search_prefs.json" to listOf("what you set up"),
            "memories.json" to listOf("hidden memories"),
            "onboarding.json" to listOf("what you set up"),
            "grid_hints.xml" to listOf("what you set up"),
            "tags.db" to listOf("tags and ratings"),
            "private_folders.json" to listOf("blurred folders"),
            "cloud-hidden.json" to listOf("the photos you removed from photos"),
            "drives.json" to listOf("drives"),
            "backup.json" to listOf("backup folders"),
            "cloud.json" to listOf("cloud backup goes", "never its keys"),
        ),
        StoreGroup.TEMPORARY to mapOf(
            "share" to listOf("a share", "a shared copy"),
            "motion" to listOf("copies and notes"),
            "edit-save-*" to listOf("an edit"),
            "originals" to listOf("undo", "30 days", "can be settled"),
            "date-write-*" to listOf("an edit"),
            "location-*" to listOf("an edit"),
            "copy-*" to listOf("copies and notes"),
            "rotate-*" to listOf("an edit"),
            "perf/scan-state.json" to listOf("copies and notes"),
            "rotate-journal" to listOf("undo", "an edit"),
            "heic-convert" to listOf("a conversion"),
            "heic-convert/single.jsonl" to listOf("a conversion"),
            "heic-convert/single-preview" to listOf("a conversion"),
            "heic-convert/single" to listOf("a conversion"),
            "cloud-state.json" to listOf("cloud backup's notes", "as long as it runs"),
            "backup-watch.json" to listOf("backup's notes"),
            "drive-copy-request.json" to listOf("a backup", "copies and notes"),
            // Back up on a selection: what is not backed up yet (docs/BACKUP_SELECTED.md).
            "backup-selected.log" to listOf("a backup", "copies and notes"),
            // Phase 2: a restore's queue, the cloud library's kept thumbnails, its saved copies and what is open now.
            "cloud-restore.json" to listOf("copies and notes"),
            // Delete from cloud: the phone's own notes of what it asked to delete (sizes, the last result).
            "cloud-delete-notes.json" to listOf("copies and notes"),
            // The package's own two files of a place: the requests that wait (sealed) and what was erased, left alone or put back (plain).
            "cloud-removals-*" to listOf("copies and notes"),
            "cloud-removed-*" to listOf("copies and notes"),
            "cloud-thumbs" to listOf("copies and notes"),
            // Saved copies (docs/CLOUD_BACKUP.md 13.9): named in the sentence, with when they go (no background work: the app's next run).
            "cloud-media" to listOf("copies and notes", "saved copies of what you opened", "until you next open the app a day (or a week) after you last opened them"),
            "cloud-open" to listOf("copies and notes"),
            // Send from the Cloud library (docs/CLOUD_SEND.md): the copies while they are made; whole, they are shared copies with the day rule.
            "cloud-send" to listOf("a share", "the next time you open the app"),
        ),
    )

    /** The kept thumbnails are also the previews of what Move to cloud moved, never opened in the library: both places that list the folder say so. */
    @Test
    fun theThumbnailFolderIsSaidToHoldThePreviewsOfMovedPhotosToo() {
        val words = "the previews of photos you moved to your cloud"
        assertTrue(words in PrivacyReport.stored.single { it.path == "cloud-thumbs" }.what)
        val repo = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.first { java.io.File(it, "PRIVACY.md").isFile }
        val row = java.io.File(repo, "PRIVACY.md").readLines().single { it.startsWith("| `cloud-thumbs`") }
        assertTrue(row, words in row)
    }

    @Test
    fun everyKindOfAGroupWithASentenceIsCoveredByIt() {
        for ((group, kinds) in covered) {
            val inReport = PrivacyReport.stored.filter { it.group == group }.map { it.path }.toSet()
            assertEquals("$group: a file kind of the report with no words in its sentence (add them here, and to the sentence if it is new):", emptySet<String>(), inReport - kinds.keys)
            assertEquals("$group: a kind listed here that the report no longer has:", emptySet<String>(), kinds.keys - inReport)
        }
    }

    @Test
    fun eachSentenceUsesTheWordsItIsListedWith() {
        for ((group, kinds) in covered) {
            val sentence = storedSummary(group).lowercase()
            for ((path, words) in kinds) for (word in words) assertTrue("$group sentence should say \"$word\" for $path:\n$sentence", word in sentence)
        }
    }

    @Test
    fun theSummariesAreSentencesForTheThreeLongGroupsOnly() {
        assertEquals(setOf(StoreGroup.INDEXES, StoreGroup.CHOICES, StoreGroup.TEMPORARY), covered.keys)
        // The other groups are built from the report itself, so they cannot drift.
        for (group in StoreGroup.entries - covered.keys) {
            val first = PrivacyReport.stored.firstOrNull { it.group == group }?.what ?: continue
            assertTrue("$group: $first", first in storedSummary(group))
        }
    }

    @Test
    fun theRowsOfTheLongGroupsShowOneShortSentenceAndTheSheetKeepsTheWholeOne() {
        for (group in covered.keys) {
            val brief = storedBrief(group)
            assertTrue("$group: $brief", brief.length < 90 && brief != storedSummary(group))
        }
        // The index row still says the lists are never the photos; the row of choices still does not claim to hold keys.
        assertTrue(storedBrief(PrivacyReport.StoreGroup.INDEXES).endsWith("never the photos"))
        // A group with no long sentence has no brief of its own.
        assertEquals(storedSummary(PrivacyReport.StoreGroup.PEOPLE), storedBrief(PrivacyReport.StoreGroup.PEOPLE))
        // The sheet opens with the sentence the row shortens.
        val page = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/settings/PrivacyPage.kt").readText()
        assertTrue(page.contains("if (storedBrief(group) != storedSummary(group)) Text(storedSummary(group)"))
    }

    @Test
    fun theIndexGroupDoesNotClaimItHoldsOnlyNamesAndDates() {
        val line = storedSummary(StoreGroup.INDEXES)
        assertTrue(line, "places" in line && "camera" in line)
        assertTrue(line.endsWith("never the photos"))
    }

    @Test
    fun theSheetOfEachLongGroupNamesTheGroupItLists() {
        assertEquals("What is in the library index", storedSheetTitle(StoreGroup.INDEXES))
        assertEquals("What is in your settings and choices", storedSheetTitle(StoreGroup.CHOICES))
        assertEquals("What is in the temporary copies", storedSheetTitle(StoreGroup.TEMPORARY))
        // Every group that has a "What is in it" button (the three long ones) gets a title of its own, not the button's words.
        for (group in covered.keys) assertTrue("$group", storedSheetTitle(group) != WHAT_IS_IN_IT)
        assertEquals(covered.keys.size, covered.keys.map(::storedSheetTitle).toSet().size)
    }

    @Test
    fun theSentencesPresentTheirListsAsExamplesNotAsTheWholeStory() {
        for (group in covered.keys) {
            val line = storedSummary(group).lowercase()
            assertTrue("$group: $line", "for example" in line || "such as" in line)
        }
    }

    private fun doc(path: String) = java.io.File("..", path).also { assertTrue("${it.absolutePath} not found (run from the app module)", it.isFile) }.readText()

    @Test
    fun privacyMdListsEveryFileTheInAppListHas() {
        // PRIVACY.md says it matches the list on the Privacy page. Each file or folder of the list is named there, in code type: by its
        // own name, or (a folder) by the files in it.
        val page = doc("PRIVACY.md")
        val missing = PrivacyReport.stored.map { it.path }.filterNot { "`$it`" in page || "`$it/" in page }
        assertEquals("in the app's list and not in PRIVACY.md", emptyList<String>(), missing)
    }

    @Test
    fun thePublishedTextsSayThatACloudBackupStartsByItself() {
        // The automatic backup is on by default: a text that says a backup to a bucket runs only after a tap is false.
        val pages = listOf("PRIVACY.md", "docs/play/PRIVACY-POLICY.md", "site/privacy.html", "docs/play/PERMISSIONS.md")
        for (path in pages) {
            val text = doc(path)
            for (old in listOf("runs only after you tap Back up now", "It runs after you tap Back up now", "the only automatic start is the drive setting", "never when you open the app: that is for drives")) {
                assertTrue("$path still says: $old", old !in text)
            }
            assertTrue("$path says it starts by itself while charging", "starts by itself" in text && "charging" in text)
            assertTrue("$path says it is on unless turned off", "Back up automatically while charging on Wi-Fi" in text)
        }
        val list = doc("PRIVACY.md")
        assertTrue("the cloud.json row names the switch", list.substringAfter("| `cloud.json` |").substringBefore("\n").contains("whether it backs up automatically"))
    }
}
