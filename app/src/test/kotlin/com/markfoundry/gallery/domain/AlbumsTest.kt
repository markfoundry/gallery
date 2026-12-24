package com.markfoundry.gallery.domain

import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.OrganizeFixtures.ms
import com.markfoundry.gallery.domain.OrganizeFixtures.now
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlbumsTest {
    private val camera = List(3) { item(10L + it, ms(2026, 12, 20 - it), bucket = "Camera", path = "DCIM/Camera/", size = 2_000_000) }
    private val whatsapp = List(5) { item(20L + it, ms(2026, 6, 1), bucket = "WhatsApp Images", path = "Pictures/WhatsApp Images/", size = 100_000) }
    private val apples = listOf(item(30, ms(2025, 1, 1), bucket = "apples", path = "Pictures/apples/", size = 9_000_000))
    private val albums = Albums.from(camera + whatsapp + apples)

    private fun keys(list: List<Album>) = list.map { it.name }

    @Test
    fun foldersAreGroupedByPathAndCountTheirBytes() {
        assertEquals(listOf("Camera", "WhatsApp Images", "apples"), keys(albums))
        assertEquals(6_000_000L, albums.first().totalBytes)
        assertEquals("DCIM/Camera/", Albums.keyOf(camera.first()))
        assertEquals("Camera", Albums.keyOf(item(1, path = "", bucket = "Camera")))
    }

    @Test
    fun sortByRecentNameOrSize() {
        assertEquals(listOf("Camera", "WhatsApp Images", "apples"), keys(Albums.sort(albums, AlbumSort.RECENT)))
        // Case does not matter for names.
        assertEquals(listOf("apples", "Camera", "WhatsApp Images"), keys(Albums.sort(albums, AlbumSort.NAME)))
        assertEquals(listOf("apples", "Camera", "WhatsApp Images"), keys(Albums.sort(albums, AlbumSort.SIZE)))
    }

    @Test
    fun pinnedComeFirstInPinOrderAndHiddenAreSetAside() {
        val prefs = AlbumPrefs().pin("Pictures/apples/").pin("Pictures/WhatsApp Images/").hide("DCIM/Camera/")
        val arranged = Albums.arrange(albums, prefs.copy(sort = AlbumSort.NAME))
        assertEquals(listOf("WhatsApp Images", "apples"), keys(arranged.pinned))
        assertEquals(emptyList<String>(), keys(arranged.others))
        assertEquals(listOf("Camera"), keys(arranged.hidden))
        assertEquals(listOf("WhatsApp Images", "apples"), keys(arranged.visible))
    }

    @Test
    fun pinsOfFoldersThatNoLongerExistAreIgnored() {
        val arranged = Albums.arrange(albums, AlbumPrefs(pinned = listOf("gone/", "DCIM/Camera/")))
        assertEquals(listOf("Camera"), keys(arranged.pinned))
        assertEquals(listOf("WhatsApp Images", "apples"), keys(arranged.others))
    }

    @Test
    fun recentlyAddedUsesTheAddedTimeNotTheCaptureTime() {
        val oldButNew = item(1, ms(2019, 1, 1), addedSec = (now - 86_400_000L) / 1000)
        val newButOld = item(2, ms(2026, 12, 23), addedSec = ms(2026, 1, 1) / 1000)
        val unknownAdded = item(3, ms(2026, 12, 22))
        val got = Albums.collection(CollectionKind.RECENT, listOf(oldButNew, newButOld, unknownAdded), now).map { it.id }
        assertEquals(listOf(1L, 3L), got)
    }

    @Test
    fun summariesCountEveryCollectionAndPickNewestCovers() {
        val items = listOf(
            item(1, ms(2026, 12, 23), favorite = true, addedSec = ms(2026, 12, 1) / 1000),
            item(2, ms(2026, 12, 22), video = true, favorite = true, addedSec = ms(2026, 12, 20) / 1000),
            item(3, ms(2026, 12, 21), bucket = "Screenshots", path = "Pictures/Screenshots/"),
            item(4, ms(2020, 1, 1), video = true, addedSec = ms(2020, 1, 1) / 1000),
        )
        val trashed = listOf(item(9, expiresSec = 1))
        val s = Albums.summaries(items, trashed, now).associateBy { it.kind }
        assertEquals(2, s.getValue(CollectionKind.FAVORITES).count)
        assertEquals(1L, s.getValue(CollectionKind.FAVORITES).cover?.id)
        assertEquals(2, s.getValue(CollectionKind.VIDEOS).count)
        assertEquals(2L, s.getValue(CollectionKind.VIDEOS).cover?.id)
        assertEquals(1, s.getValue(CollectionKind.SCREENSHOTS).count)
        assertEquals(3, s.getValue(CollectionKind.RECENT).count)
        // The most recently added, not the newest capture.
        assertEquals(2L, s.getValue(CollectionKind.RECENT).cover?.id)
        assertEquals(1, s.getValue(CollectionKind.TRASH).count)
        assertNull(s.getValue(CollectionKind.TRASH).cover)
        assertEquals(CollectionKind.entries, Albums.summaries(emptyList(), emptyList(), now).map { it.kind })
    }

    @Test
    fun dateSpanIgnoresUnknownDates() {
        assertEquals(ms(2026, 12, 18) to ms(2026, 12, 20), Albums.dateSpan(camera + item(99, 0)))
        assertNull(Albums.dateSpan(listOf(item(1, 0))))
    }

    @Test
    fun spanLabels() {
        val z = OrganizeFixtures.zone
        val l = java.util.Locale.ENGLISH
        assertEquals("December 2026", Albums.spanLabel(ms(2026, 12, 1) to ms(2026, 12, 20), z, l))
        assertEquals("Jan 2024 – Dec 2026", Albums.spanLabel(ms(2024, 1, 5) to ms(2026, 12, 20), z, l))
        assertNull(Albums.spanLabel(null, z, l))
    }
}
