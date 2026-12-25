package com.markfoundry.gallery.ui.search

import com.markfoundry.gallery.domain.Suggestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Typing "sna" crashed the app: two folders named "Snapchat" gave the suggestion list the key "Folder:Snapchat" twice. */
class SuggestionKeysTest {
    @Test
    fun twoFoldersWithTheSameNameGetDifferentKeys() {
        val rows = listOf(
            Suggestion.Folder("DCIM/Snapchat/", "Snapchat", 12),
            Suggestion.Folder("Pictures/Snapchat/", "Snapchat", 3),
        )
        val keys = uniqueSuggestionKeys(rows)
        assertEquals(2, keys.toSet().size)
    }

    @Test
    fun noKeyRepeatsEvenForIdenticalRows() {
        val same = Suggestion.Folder("DCIM/Snapchat/", "Snapchat", 12)
        val keys = uniqueSuggestionKeys(listOf(same, same, null, null, Suggestion.FileName("sna", 4), Suggestion.FileName("sna", 4)))
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun keysStayTheSameForTheSameRowsSoItemsKeepTheirPlace() {
        val rows = listOf(Suggestion.Folder("DCIM/Camera/", "Camera", 9), Suggestion.FileName("cam", 2))
        assertEquals(uniqueSuggestionKeys(rows), uniqueSuggestionKeys(rows))
        assertTrue(uniqueSuggestionKeys(rows).all { it.isNotEmpty() })
    }
}
