package com.markfoundry.gallery.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumPrefsTest {
    @Test
    fun newestPinGoesFirstAndPinningTwiceMovesIt() {
        val p = AlbumPrefs().pin("a").pin("b").pin("a")
        assertEquals(listOf("a", "b"), p.pinned)
        assertEquals(listOf("b"), p.unpin("a").pinned)
    }

    @Test
    fun hidingUnpinsAndPinningUnhides() {
        val hidden = AlbumPrefs().pin("a").hide("a")
        assertTrue(hidden.isHidden("a"))
        assertFalse(hidden.isPinned("a"))
        val back = hidden.pin("a")
        assertFalse(back.isHidden("a"))
        assertTrue(back.isPinned("a"))
        assertFalse(hidden.unhide("a").isHidden("a"))
    }

    @Test
    fun roundTripsThroughJson() {
        val p = AlbumPrefs(pinned = listOf("DCIM/Camera/", "Pictures/x/"), hidden = setOf("Download/"), sort = AlbumSort.SIZE)
        assertEquals(p, AlbumPrefs.fromJson(p.toJson()))
    }

    @Test
    fun missingOrBrokenFilesGiveDefaults() {
        assertEquals(AlbumPrefs(), AlbumPrefs.fromJson(null))
        assertEquals(AlbumPrefs(), AlbumPrefs.fromJson(""))
        assertEquals(AlbumPrefs(), AlbumPrefs.fromJson("{not json"))
        assertEquals(AlbumPrefs(), AlbumPrefs.fromJson("[]"))
    }

    @Test
    fun badFieldsFallBackOneByOne() {
        val p = AlbumPrefs.fromJson("""{"pinned":["a",3,"",null,"a","b"],"hidden":"oops","sort":"BOGUS"}""")
        assertEquals(listOf("a", "b"), p.pinned)
        assertEquals(emptySet<String>(), p.hidden)
        assertEquals(AlbumSort.RECENT, p.sort)
    }

    @Test
    fun aFolderBothPinnedAndHiddenInTheFileStaysHidden() {
        val p = AlbumPrefs.fromJson("""{"pinned":["a","b"],"hidden":["a"]}""")
        assertEquals(listOf("b"), p.pinned)
        assertEquals(setOf("a"), p.hidden)
    }
}
