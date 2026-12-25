package com.markfoundry.gallery.ui.search

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.domain.Snippet
import com.markfoundry.gallery.ml.ocr.TextHit
import com.markfoundry.gallery.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTextInSearchTest {
    private fun item(id: Long) = MediaItem(
        id = id, isVideo = false, mime = "image/jpeg", name = "p$id.jpg", takenMs = id, dateSource = DateSource.TAKEN, sizeBytes = 1,
        width = 10, height = 10, durationMs = 0, bucket = "b", relativePath = "p", favorite = false,
    )

    private fun hit(id: Long) = TextHit(id, Snippet("text $id", listOf(0..3)))

    private val visible = (1L..9L).associateWith { item(it) }

    @Test
    fun textSearchIsOnWhenLiveTextAndItsIndexAreOn() {
        assertTrue(LiveTextInSearch.on(AppSettings()))
        assertFalse(LiveTextInSearch.on(AppSettings(liveTextEnabled = false)))
        assertFalse(LiveTextInSearch.on(AppSettings(liveTextIndex = false)))
    }

    @Test
    fun matchesKeepTheSearchsOrderAndCarryTheirPhotoAndSnippet() {
        val m = LiveTextInSearch.matches(listOf(hit(5), hit(2), hit(7)), visible, inGrid = emptySet())
        assertEquals(listOf(5L, 2L, 7L), m.map { it.item.id })
        assertEquals("text 5", m[0].snippet.text)
    }

    @Test
    fun aPhotoAlreadyInTheNameAndDateResultsIsNotListedTwice() {
        val m = LiveTextInSearch.matches(listOf(hit(5), hit(2), hit(7)), visible, inGrid = setOf(2L))
        assertEquals(listOf(5L, 7L), m.map { it.item.id })
    }

    @Test
    fun aPhotoThatLeftTheLibraryIsSkipped() {
        val m = LiveTextInSearch.matches(listOf(hit(5), hit(99)), visible, inGrid = emptySet())
        assertEquals(listOf(5L), m.map { it.item.id })
    }

    @Test
    fun aPhotoOfABlurredFolderIsLeftOutBecauseItsExcerptIsItsOwnText() {
        val all = LiveTextInSearch.matches(listOf(hit(5), hit(2)), visible, inGrid = emptySet())
        val blurred = PrivateFolders(keys = setOf(Albums.keyOf(item(5))))
        assertTrue(LiveTextInSearch.unblurred(all, blurred).isEmpty())
        // Lifted for the session (the Vault's Show), they are listed again; nothing marked changes nothing.
        assertEquals(listOf(5L, 2L), LiveTextInSearch.unblurred(all, blurred.reveal(true)).map { it.item.id })
        assertEquals(listOf(5L, 2L), LiveTextInSearch.unblurred(all, PrivateFolders()).map { it.item.id })
    }

    @Test
    fun onlyThePhotosOfAMarkedFolderAreLeftOut() {
        val other = item(3).copy(relativePath = "elsewhere/", bucket = "elsewhere")
        val all = LiveTextInSearch.matches(listOf(hit(5), hit(3)), visible + (3L to other), inGrid = emptySet())
        val blurred = PrivateFolders(keys = setOf(Albums.keyOf(item(5))))
        assertEquals(listOf(3L), LiveTextInSearch.unblurred(all, blurred).map { it.item.id })
    }

    @Test
    fun theCountReadsAsPhotos() {
        assertEquals("1 photo", LiveTextInSearch.count(1))
        assertEquals("12 photos", LiveTextInSearch.count(12))
        assertEquals("1,204 photos", LiveTextInSearch.count(1204))
    }

    @Test
    fun theNoResultsSentenceNamesTextInPhotosOnlyWhenItIsSearched() {
        assertTrue(LiveTextInSearch.scope(textSearch = true, smartUsable = false).contains("text in photos"))
        assertFalse(LiveTextInSearch.scope(textSearch = false, smartUsable = false).contains("text in photos"))
        assertTrue(LiveTextInSearch.scope(textSearch = true, smartUsable = true).contains("what is in a photo"))
    }
}
