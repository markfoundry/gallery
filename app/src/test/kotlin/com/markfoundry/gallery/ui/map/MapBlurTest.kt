package com.markfoundry.gallery.ui.map

import com.markfoundry.gallery.domain.PrivateFolders
import org.junit.Assert.assertEquals
import org.junit.Test

/** The map is a picture of a blurred folder too (dots, places, dates): it leaves the folder out while it is blurred. */
class MapBlurTest {
    private val hidden = setOf("DCIM/Hidden/")
    private val blurred = PrivateFolders().blur("Pictures/Diary/").blur("Pictures/Docs/")

    @Test
    fun blurredFoldersAreLeftOutLikeHiddenAlbums() {
        assertEquals(hidden + setOf("Pictures/Diary/", "Pictures/Docs/"), MapHub.hiddenFor(hidden, blurred))
    }

    @Test
    fun whileTheyAreShownForTheSessionTheyAreOnTheMap() {
        assertEquals(hidden, MapHub.hiddenFor(hidden, blurred.reveal(true)))
    }

    @Test
    fun nothingBlurredLeavesTheHiddenAlbumsAsTheyWere() {
        val same = MapHub.hiddenFor(hidden, PrivateFolders())
        assertEquals(hidden, same)
        assertEquals(true, same === hidden)
    }
}
