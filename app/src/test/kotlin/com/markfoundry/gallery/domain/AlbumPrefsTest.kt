package com.markfoundry.gallery.domain

import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.Look
import com.markfoundry.gallery.settings.SortKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    private val camera = Album("DCIM/Camera/", "Camera", "DCIM/Camera/", listOf(OrganizeFixtures.item(1)))

    @Test
    fun theCollectionsRowKeepsTheOrderAlbumsWereAddedIn() {
        val p = AlbumPrefs().showInRow("a").showInRow("b").showInRow("a")
        assertEquals(listOf("b", "a"), p.inRow)
        assertEquals(listOf("b"), p.removeFromRow("a").inRow)
        // Hiding takes the album out of the row and off the pins; showing it in the row unhides it.
        val hidden = p.pin("a").hide("a")
        assertEquals(listOf("b"), hidden.inRow)
        assertFalse(hidden.isPinned("a"))
        assertFalse(hidden.showInRow("a").isHidden("a"))
    }

    @Test
    fun undoPutsOneAlbumBackWhereItWas() {
        val before = AlbumPrefs().pin("x").pin("a").pin("y").showInRow("a").showInRow("z")
        val hidden = before.hide("a").pin("w")
        val undone = hidden.restore("a", before)
        assertEquals(listOf("w", "a", "y", "x"), undone.pinned)
        assertEquals(listOf("a", "z"), undone.inRow)
        assertFalse(undone.isHidden("a"))
        // And the other way: undo of an unhide hides it again.
        assertTrue(before.hide("a").unhide("a").restore("a", before.hide("a")).isHidden("a"))
    }

    @Test
    fun renamingIsAnInAppNameOnly() {
        val p = AlbumPrefs().rename(camera, "  Phone camera ")
        assertEquals("Phone camera", p.nameOf(camera))
        assertEquals("Camera", p.rename(camera, "").nameOf(camera))
        assertEquals(emptyMap<String, String>(), p.rename(camera, "Camera").names)
    }

    @Test
    fun perAlbumViewsAreStoredOnlyWhenTheyDifferFromTheApp() {
        val v = AlbumView(sortKey = SortKey.NAME, descending = false, grouping = Granularity.MONTH, look = Look.MINIMAL)
        val p = AlbumPrefs().withView("k", v)
        assertEquals(v, p.viewOf("k"))
        assertEquals(AlbumView(), p.viewOf("other"))
        assertEquals(emptyMap<String, AlbumView>(), p.withView("k", AlbumView()).views)
    }

    @Test
    fun newFieldsRoundTripAndOldFilesStillRead() {
        val p = AlbumPrefs(
            pinned = listOf("a"), hidden = setOf("h"), sort = AlbumSort.NAME, inRow = listOf("b", "a"),
            names = mapOf("a" to "Mine"), views = mapOf("a" to AlbumView(grouping = Granularity.YEAR), "b" to AlbumView(look = Look.COMPACT, descending = true)),
        )
        assertEquals(p, AlbumPrefs.fromJson(p.toJson()))
        // A version 1 file (before the row, names and views) reads with empty new fields.
        val v1 = AlbumPrefs.fromJson("""{"version":1,"pinned":["a"],"hidden":["h"],"sort":"SIZE"}""")
        assertEquals(AlbumPrefs(pinned = listOf("a"), hidden = setOf("h"), sort = AlbumSort.SIZE), v1)
        // Junk inside the new fields falls back one by one; a hidden album never sits in the row.
        val junk = AlbumPrefs.fromJson("""{"inRow":["h","c",3],"hidden":["h"],"names":{"a":"","b":5,"c":"Cee"},"views":{"a":{"look":"CUSTOM","sortKey":"NOPE"},"b":3}}""")
        assertEquals(listOf("c"), junk.inRow)
        assertEquals(mapOf("c" to "Cee"), junk.names)
        assertEquals(emptyMap<String, AlbumView>(), junk.views)
    }

    @Test
    fun anAlbumLookThatNoLongerExistsReadsAsTheAppsOwn() {
        // Magazine (removed in schema 6) and an unknown name both read as no look of its own, and the album keeps its other choices.
        val p = AlbumPrefs.fromJson("""{"views":{"a":{"look":"MAGAZINE","sortKey":"NAME"},"b":{"look":"HOLOGRAM","grouping":"YEAR"},"c":{"look":"MAGAZINE"}}}""")
        assertEquals(AlbumView(sortKey = SortKey.NAME), p.viewOf("a"))
        assertEquals(AlbumView(grouping = Granularity.YEAR), p.viewOf("b"))
        assertNull(p.viewOf("c").look)
        // An album that had only that look has nothing left to remember.
        assertEquals(setOf("a", "b"), p.views.keys)
    }
}
