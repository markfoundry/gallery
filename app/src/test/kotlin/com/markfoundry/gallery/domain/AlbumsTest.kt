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

    @Test
    fun hiddenAlbumsLeaveTheLibraryEverywhere() {
        val all = camera + whatsapp + apples
        assertEquals(all, Albums.visibleItems(all, emptySet()))
        assertEquals(camera + apples, Albums.visibleItems(all, setOf("Pictures/WhatsApp Images/")))
    }

    @Test
    fun collectionsRowOrder() {
        val summaries = listOf(
            CollectionSummary(CollectionKind.FAVORITES, 0, null),
            CollectionSummary(CollectionKind.VIDEOS, 0, null),
            CollectionSummary(CollectionKind.SCREENSHOTS, 4, camera[0]),
            CollectionSummary(CollectionKind.RECENT, 2, camera[1]),
            CollectionSummary(CollectionKind.TRASH, 9, null),
        )
        val prefs = AlbumPrefs().showInRow("Pictures/apples/").showInRow("gone/").showInRow("DCIM/Camera/")
        val row = Albums.row(summaries, Albums.rowAlbums(albums, prefs), newest = camera[0])
        // Memories, Favorites even when empty, the rest only with items, Trash never; then added albums in order.
        assertEquals(listOf("memories", "c:FAVORITES", "c:SCREENSHOTS", "c:RECENT", "a:Pictures/apples/", "a:DCIM/Camera/"), row.map { it.key })
        assertEquals(listOf("c:FAVORITES"), Albums.row(summaries.take(2), emptyList(), newest = null).map { it.key })
        assertEquals(listOf("DCIM/Camera/"), Albums.rowAlbums(albums, prefs.hide("Pictures/apples/")).map { it.key })
    }

    @Test
    fun collectionChips() {
        val clip = item(1, ms(2026, 12, 23), video = true).copy(durationMs = 30_000)
        val film = item(2, ms(2026, 12, 2), video = true).copy(durationMs = 61_000)
        val photo = item(3, ms(2025, 12, 25))
        val old = item(4, ms(2024, 1, 1))
        val undated = item(5, 0)
        val all = listOf(clip, film, photo, old, undated)
        fun ids(chip: CollectionChip) = Albums.applyChip(chip, all, now, OrganizeFixtures.zone).map { it.id }
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), ids(CollectionChip.ALL))
        assertEquals(listOf(3L, 4L, 5L), ids(CollectionChip.PHOTOS))
        assertEquals(listOf(1L, 2L), ids(CollectionChip.VIDEOS))
        assertEquals(listOf(2L), ids(CollectionChip.LONGER_THAN_A_MINUTE))
        assertEquals(listOf(1L, 2L), ids(CollectionChip.THIS_MONTH))
        assertEquals(listOf(4L), ids(CollectionChip.OLDER_THAN_A_YEAR))
        assertEquals(CollectionChip.ALL, Albums.chips(CollectionKind.SCREENSHOTS).first())
        assertEquals(emptyList<CollectionChip>(), Albums.chips(CollectionKind.RECENT))
    }

    @Test
    fun linesAndDescriptionsUseGroupingSeparators() {
        val l = java.util.Locale.US
        val big = Album("DCIM/Camera/", "Camera", "DCIM/Camera/", List(9412) { item(it.toLong()) })
        assertEquals("9,412 items, DCIM/Camera", Albums.detailLine(big, l))
        // core-22: the folder is not said again under a title that is already its name.
        val download = Album("Download/", "Download", "Download/", List(3) { item(it.toLong()) })
        assertEquals("3 items", Albums.detailLine(download, l, title = "Download"))
        assertEquals("3 items, Download", Albums.detailLine(download, l, title = "Saved files"))
        assertEquals("Album, Camera, 9,412 items, pinned", Albums.describe("Camera", 9412, pinned = true, locale = l))
        assertEquals("Album, Camera, 1 item", Albums.describe("Camera", 1, pinned = false, locale = l))
    }

    @Test
    fun toolStatusLines() {
        assertEquals("Empty", ToolStatus.trash(0))
        assertEquals("12 items", ToolStatus.trash(12))
        assertEquals("Locked", ToolStatus.vault(true))
        assertEquals("Not set up", ToolStatus.vault(false))
        assertNull(ToolStatus.vault(null))
        assertEquals("Off", ToolStatus.people(false, given = "8 people"))
        assertEquals("8 people", ToolStatus.people(true, given = "8 people"))
        assertNull(ToolStatus.people(null))
    }
}
