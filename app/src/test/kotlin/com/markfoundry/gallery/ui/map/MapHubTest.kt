package com.markfoundry.gallery.ui.map

import com.markfoundry.gallery.data.LocationTable
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MapHubTest {
    // The hub keeps its newest build for the process: every test starts and ends without one.
    @Before
    @After
    fun forgetTheLastBuild() = MapHub.reset()

    private fun inFolder(item: MediaItem, path: String) = item.copy(relativePath = path, bucket = path.trim('/'))

    private val items = listOf(
        testItem(1, modifiedSec = 10), // Delhi
        testItem(2, modifiedSec = 10), // read, no GPS
        testItem(3, modifiedSec = 10), // not read yet (the table has no row for it)
        inFolder(testItem(4, modifiedSec = 10), "Pictures/Private/"), // Sydney, but in a hidden album
        testItem(5, isVideo = true, modifiedSec = 10), // a video
    )

    private val table = LocationTable.of(
        mapOf(
            1L to LocationTable.Entry(10, 28.61f, 77.21f),
            2L to LocationTable.Entry.none(10),
            4L to LocationTable.Entry(10, -33.87f, 151.21f),
        ),
    )

    @Test
    fun theMapCountsEveryItemOnceAndKeepsHiddenAlbumsOffIt() {
        val data = MapHub.build(items, hidden = setOf("Pictures/Private/"), table = table, canRead = true, previous = null)
        assertEquals(listOf(1L), data.points.ids.toList())
        // The hidden photo is not part of the library the map sees at all: 4 items, 1 on the map.
        assertEquals(4, data.summary.total)
        assertEquals(1, data.summary.located)
        assertEquals(1, data.summary.unread)
        assertEquals(2, data.summary.unlocated) // the photo without GPS and the video
        assertEquals(data.summary.total, data.summary.located + data.summary.unlocated + data.summary.unread)
        // The "no location" page lists what its chip counts: the photo without GPS and the video, not the one still unread.
        assertEquals(setOf(2L, 5L), data.unlocated.map { it.id }.toSet())
        assertEquals(data.summary.unlocated, data.unlocated.size)
        assertTrue(data.bounds != null)
    }

    @Test
    fun withoutAHiddenAlbumTheSamePhotoShows() {
        val data = MapHub.build(items, hidden = emptySet(), table = table, canRead = true, previous = null)
        assertEquals(listOf(1L, 4L), data.points.ids.toList())
        assertEquals(5, data.summary.total)
    }

    @Test
    fun withoutLocationAccessNothingIsOnTheMapAndNothingIsClaimed() {
        val data = MapHub.build(items, emptySet(), LocationTable.EMPTY, canRead = false, previous = null)
        assertEquals(0, data.points.size)
        assertEquals(false, data.canRead)
        assertNull(data.bounds)
        assertEquals(5, data.summary.total)
    }

    @Test
    fun aReloadThatMovedNothingKeepsTheClusters() {
        val first = MapHub.build(items, emptySet(), table, canRead = true, previous = null)
        first.clusters.level(4)
        // Another list (a favourite was toggled) with the same photos at the same places.
        val again = MapHub.build(items.map { it.copy(favorite = !it.favorite) }, emptySet(), table, canRead = true, previous = first)
        assertSame(first.clusters, again.clusters)
        val grown = MapHub.build(items, emptySet(), table.merge(mapOf(3L to LocationTable.Entry(10, 1f, 2f)), keep = null), canRead = true, previous = first)
        assertEquals(3, grown.points.size)
    }

    @Test
    fun theSameInputsGiveTheSameResult() {
        val a = MapHub.build(items, emptySet(), table, canRead = true, previous = null)
        val b = MapHub.build(items, emptySet(), table, canRead = true, previous = a)
        assertSame(a, b)
    }

    @Test
    fun aScreenThatOpensLaterStartsFromTheLastBuildAndTheLastToLeaveDropsIt() {
        MapHub.enter() // the Utilities card
        val a = MapHub.build(items, emptySet(), table, canRead = true, previous = null)
        assertSame(a, MapHub.peek())
        // The Library card and the Map screen each start with no previous result of their own, and the second opens
        // while the first is still on the screen.
        MapHub.enter()
        assertSame(a, MapHub.build(items, emptySet(), table, canRead = true, previous = null))
        MapHub.leave()
        assertSame("one screen is still open", a, MapHub.peek())
        MapHub.leave()
        assertNull("nobody is left to start from it: the library list is not kept alive", MapHub.peek())
    }

    @Test
    fun aBuildThatFinishesAfterTheLastScreenLeftIsNotKept() {
        MapHub.enter()
        MapHub.leave()
        MapHub.build(items, emptySet(), table, canRead = true, previous = null)
        assertNull(MapHub.peek())
    }

    @Test
    fun leavingMoreThanEnteringNeverGoesNegative() {
        MapHub.leave()
        MapHub.enter()
        val a = MapHub.build(items, emptySet(), table, canRead = true, previous = null)
        assertSame(a, MapHub.peek())
    }
}
