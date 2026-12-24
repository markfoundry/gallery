package com.markfoundry.gallery.ui.library

import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.testItem
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotosTabTextTest {
    @Test
    fun countSummaryNamesPhotosAndVideos() {
        val photos = (1L..1204L).map { testItem(it) }
        val videos = (2000L..2055L).map { testItem(it, isVideo = true) }
        assertEquals("1,204 photos · 56 videos", countSummary(photos + videos, Locale.US))
        assertEquals("1 photo", countSummary(photos.take(1), Locale.US))
        assertEquals("1 video", countSummary(videos.take(1), Locale.US))
        assertEquals("Nothing here yet", countSummary(emptyList(), Locale.US))
    }

    @Test
    fun orderLabelsReadNaturallyPerKey() {
        assertEquals("Newest first", orderLabel(SortKey.TAKEN, true))
        assertEquals("Oldest first", orderLabel(SortKey.MODIFIED, false))
        assertEquals("A to Z", orderLabel(SortKey.NAME, false))
        assertEquals("Z to A", orderLabel(SortKey.NAME, true))
        assertEquals("Largest first", orderLabel(SortKey.SIZE, true))
        assertEquals("Smallest first", orderLabel(SortKey.SIZE, false))
    }
}
