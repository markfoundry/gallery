package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.OrganizeFixtures.now
import com.markfoundry.gallery.domain.OrganizeFixtures.zone
import java.time.ZoneId
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The search index keeps its library part while only the user's albums change (docs/PERFORMANCE.md, round 4): an
 * album edit rebuilds just the album names on their members, and the result is the index a full build gives.
 */
class SearchIndexReuseTest {
    private val folders = listOf("Camera" to "DCIM/Camera/", "WhatsApp" to "Pictures/WhatsApp/", "Screenshots" to "Pictures/Screenshots/")

    private val library: List<MediaItem> = List(600) { i ->
        val (bucket, path) = folders[i % folders.size]
        item(i + 1L, takenMs = now - i * 3_600_000L, name = "IMG_${(i * 37) % 997}.jpg", bucket = bucket, path = path)
    }

    @Test
    fun anAlbumEditKeepsTheLibraryPartOfTheIndex() {
        val one = VirtualAlbums().create("a", "Goa trip", library.take(10), now).first
        val two = one.add(VirtualAlbums.keyOf("a"), library.subList(20, 30), now).first
        val first = SearchIndex.build(library, zone, one.resolve(library))
        val second = SearchIndex.build(library, zone, two.resolve(library))
        assertSame("the sorted library is not sorted again", first.items, second.items)
        assertEquals(20, Search.count(second, QueryParser.parse("goa"), nowMs = now, zone = zone))
    }

    @Test
    fun anotherLibraryListOrZoneBuildsAfresh() {
        val first = SearchIndex.build(library, zone)
        val renamed = library.map { if (it.id == 5L) it.copy(name = "Beach.jpg") else it }
        val second = SearchIndex.build(renamed, zone)
        assertNotSame(first.items, second.items)
        assertEquals(listOf(5L), Search.run(second, QueryParser.parse("beach"), nowMs = now, zone = zone).map { it.id })
        val elsewhere = SearchIndex.build(renamed, ZoneId.of("America/New_York"))
        assertNotSame(second.items, elsewhere.items)
    }

    @Test
    fun afterRandomAlbumEditsTheIndexIsTheOneAFullBuildGives() {
        val rnd = Random(7)
        var albums = VirtualAlbums()
        val ids = mutableListOf<String>()
        repeat(150) { step ->
            val pick = { library.shuffled(rnd).take(rnd.nextInt(1, 40)) }
            albums = when {
                ids.isEmpty() || rnd.nextInt(5) == 0 -> {
                    val id = "a$step"
                    ids += id
                    albums.create(id, "Album $step ${if (rnd.nextBoolean()) "beach" else "hills"}", pick(), now).first
                }
                rnd.nextInt(3) == 0 -> albums.rename(VirtualAlbums.keyOf(ids.random(rnd)), "Renamed $step")
                rnd.nextBoolean() -> albums.add(VirtualAlbums.keyOf(ids.random(rnd)), pick(), now).first
                else -> albums.remove(VirtualAlbums.keyOf(ids.random(rnd)), pick().map { it.id }).first
            }
            val resolved = albums.resolve(library)
            val reused = SearchIndex.build(library, zone, resolved)
            // A copy of the list is another list: that one is built from scratch.
            val full = SearchIndex.build(ArrayList(library), zone, resolved)
            assertSameIndex(full, reused, resolved.map { it.key })
        }
    }

    @Test
    fun hiddenFoldersGiveTheSameVisibleListEachTime() {
        val hidden = setOf("Pictures/WhatsApp/")
        val first = Albums.visibleItems(library, hidden)
        assertSame(first, Albums.visibleItems(library, setOf("Pictures/WhatsApp/")))
        assertTrue(first.none { it.relativePath == "Pictures/WhatsApp/" })
        assertNotSame(first, Albums.visibleItems(library, setOf("Pictures/Screenshots/")))
    }

    private fun assertSameIndex(expected: SearchIndex, actual: SearchIndex, keys: List<String>) {
        assertEquals(expected.items, actual.items)
        for (i in 0 until expected.size) {
            assertEquals(expected.name(i), actual.name(i))
            assertEquals("folder text of item $i", expected.folder(i), actual.folder(i))
            assertEquals(expected.key(i), actual.key(i))
            assertEquals(expected.ymd(i), actual.ymd(i))
            assertEquals(expected.isScreenshot(i), actual.isScreenshot(i))
            for (k in keys) assertEquals("item $i in $k", expected.inAlbum(i, setOf(k)), actual.inAlbum(i, setOf(k)))
        }
    }
}
