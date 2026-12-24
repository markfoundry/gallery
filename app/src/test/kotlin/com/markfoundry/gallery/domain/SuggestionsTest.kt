package com.markfoundry.gallery.domain

import com.markfoundry.gallery.bestTimeMs
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.OrganizeFixtures.ms
import com.markfoundry.gallery.domain.OrganizeFixtures.now
import com.markfoundry.gallery.domain.OrganizeFixtures.zone
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestionsTest {
    private val library = listOf(
        item(1, ms(2025, 3, 2), name = "IMG_2024_beach.jpg"),
        item(2, ms(2025, 3, 20), name = "IMG_2024_cliff.jpg", bucket = "Coorg trip", path = "Pictures/Coorg trip/"),
        item(3, ms(2024, 7, 1), name = "Screenshot_1.png", bucket = "Screenshots", path = "Pictures/Screenshots/"),
        item(4, ms(2026, 12, 20), name = "PXL_4.jpg"),
    )
    private val index = SearchIndex.build(library, zone)
    private val folders = listOf(
        FolderRef("DCIM/Camera/", "Camera", 2),
        FolderRef("Pictures/Coorg trip/", "Coorg trip", 1),
        FolderRef("Pictures/Screenshots/", "Screenshots", 1),
        FolderRef("Pictures/Empty/", "Coordinates", 0),
    )

    private fun build(q: String) = Suggestions.build(q, index, folders, now, zone, Locale.UK)

    @Test
    fun foldersThenDatesThenFileNames() {
        assertEquals(listOf(Suggestion.Folder("Pictures/Coorg trip/", "Coorg trip", 1)), build("coor"))
        assertEquals(listOf(Suggestion.Date(DateFilter.InMonth(2025, 3), 2)), build("march 2025"))
        assertEquals(listOf(Suggestion.FileName("IMG_2024", 2)), build("IMG_2024"))
        // A year that also appears in file names offers both.
        assertEquals(listOf(Suggestion.Date(DateFilter.Year(2024), 1), Suggestion.FileName("2024", 2)), build("2024"))
    }

    @Test
    fun rowsWithoutItemsAreLeftOut() {
        // Coordinates is empty, there are no photos in March 2026, and no file name has "coor" in it.
        assertEquals(1, build("coor").size)
        assertEquals(emptyList<Suggestion>(), build("march 2026"))
        assertEquals(emptyList<Suggestion>(), build("zzz"))
        assertEquals(emptyList<Suggestion>(), build("  "))
    }

    @Test
    fun eachRowSaysWhatItIs() {
        assertEquals(listOf("Folder", "Date", "File name"), listOf(build("coor")[0], build("march 2025")[0], build("PXL")[0]).map { it.kind })
    }

    @Test
    fun neverMoreThanSixRows() {
        // Three folders, three dates and a file name would be seven rows.
        val idx = SearchIndex.build(listOf(item(1, ms(2026, 12, 15), name = "last_1.jpg"), item(2, ms(2026, 11, 10)), item(3, ms(2025, 5, 5))), zone)
        val many = (1..4).map { FolderRef("f$it/", "Last $it", it) }
        val rows = Suggestions.build("last", idx, many, now, zone, Locale.UK)
        assertEquals(Suggestions.MAX, rows.size)
        assertEquals(listOf("Last 4", "Last 3", "Last 2", "Last week", "Last month", "Last year"), rows.map { it.label })
    }

    @Test
    fun underSixteenMillisecondsPerKeystrokeAtFiftyThousandItems() {
        val big = SearchIndex.build(com.markfoundry.gallery.syntheticLibrary(50_000), zone)
        val bigFolders = (1..200).map { FolderRef("f$it/", "Folder $it", it * 10) }
        val keystrokes = listOf("i", "im", "img", "img_", "img_2", "m", "ma", "mar", "marc", "march", "march 2", "march 2025", "2", "20", "202", "2024")
        val best = bestTimeMs(runs = 3) { for (q in keystrokes) Suggestions.build(q, big, bigFolders, now, zone, Locale.UK) }
        // The bound is per keystroke.
        assertTrue("worst keystroke average ${best / keystrokes.size} ms", best / keystrokes.size < 16)
    }
}
