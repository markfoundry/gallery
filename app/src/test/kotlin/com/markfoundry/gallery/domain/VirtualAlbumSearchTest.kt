package com.markfoundry.gallery.domain

import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.OrganizeFixtures.ms
import com.markfoundry.gallery.domain.OrganizeFixtures.now
import com.markfoundry.gallery.domain.OrganizeFixtures.zone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Albums the user made in Search: the folder filter finds their photos, their names are searched, suggestions say "Album". */
class VirtualAlbumSearchTest {
    private val beach = item(1, takenMs = ms(2026, 12, 20), name = "IMG_1.jpg")
    private val sunset = item(2, takenMs = ms(2026, 12, 21), name = "IMG_2.jpg", path = "Pictures/WhatsApp/", bucket = "WhatsApp")
    private val other = item(3, takenMs = ms(2026, 12, 22), name = "IMG_3.jpg")
    private val library = listOf(other, sunset, beach)

    private val albums = VirtualAlbums().create("g", "Goa trip", listOf(beach, sunset), now).first
    private val goa = albums.resolve(library)
    private val key = VirtualAlbums.keyOf("g")
    private val index = SearchIndex.build(library, zone, albums = goa)

    @Test
    fun theFolderFilterWithAnAlbumKeyFindsItsPhotosFromAnyFolder() {
        val terms = SearchFilters(folder = key).terms { "Goa trip" }
        assertEquals(listOf(2L, 1L), Search.run(index, terms, nowMs = now, zone = zone).map { it.id })
        assertEquals("the filter sheet's live count agrees", 2, Search.count(index, terms, nowMs = now, zone = zone))
    }

    @Test
    fun aFolderKeyStillMeansThatFolderOnly() {
        val terms = listOf(Term.Folder("DCIM/Camera/", "Camera"))
        assertEquals(listOf(3L, 1L), Search.run(index, terms, nowMs = now, zone = zone).map { it.id })
    }

    @Test
    fun typedWordsMatchTheNamesOfTheUsersAlbums() {
        assertEquals(listOf(2L, 1L), Search.run(index, QueryParser.parse("goa"), nowMs = now, zone = zone).map { it.id })
        // A word never matches across the folder path and the album's name.
        assertTrue(Search.run(index, QueryParser.parse("camera/goa"), nowMs = now, zone = zone).isEmpty())
    }

    @Test
    fun withoutAlbumsTheIndexIsWhatItWas() {
        val plain = SearchIndex.build(library, zone)
        assertTrue(Search.run(plain, QueryParser.parse("goa"), nowMs = now, zone = zone).isEmpty())
        assertEquals(0, Search.count(plain, listOf(Term.Folder(key, "Goa trip")), nowMs = now, zone = zone))
    }

    @Test
    fun suggestionsOfferTheAlbumAsAnAlbum() {
        val refs = listOf(FolderRef("DCIM/Camera/", "Camera", 2), FolderRef(key, "Goa trip", 2, virtual = true))
        val first = Suggestions.build("goa", index, refs, nowMs = now, zone = zone).first() as Suggestion.Folder
        assertEquals(key, first.key)
        assertEquals("Album", first.kind)
        assertEquals("Folder", Suggestion.Folder("DCIM/Camera/", "Camera", 2).kind)
    }

    @Test
    fun theFilterChipSaysAlbumForAnAlbumOfYourOwn() {
        assertEquals("Goa trip, album", SearchFilters(folder = key).chips { "Goa trip" }.single().description)
        assertEquals("Camera, folder", SearchFilters(folder = "DCIM/Camera/").chips { "Camera" }.single().description)
    }

    @Test
    fun aTrashedPhotoLeavesTheAlbumsResultsWithTheLibrary() {
        val afterTrash = listOf(other, beach)
        val idx = SearchIndex.build(afterTrash, zone, albums = albums.resolve(afterTrash))
        assertEquals(listOf(1L), Search.run(idx, listOf(Term.Folder(key, "Goa trip")), nowMs = now, zone = zone).map { it.id })
    }
}
