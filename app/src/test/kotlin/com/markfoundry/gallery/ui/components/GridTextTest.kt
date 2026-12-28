package com.markfoundry.gallery.ui.components

import androidx.compose.ui.unit.Density
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.PhonePatterns
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.HeaderStyle
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.testItem
import com.markfoundry.gallery.ui.theme.galleryTypography
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words the grid shows or speaks (design 5.4 to 5.6). */
class GridTextTest {
    private val zone = ZoneId.of("UTC")

    @Test
    fun orderLabelsReadNaturallyPerKey() {
        assertEquals("Newest first", orderLabel(SortKey.TAKEN, true))
        assertEquals("Oldest first", orderLabel(SortKey.MODIFIED, false))
        assertEquals("A to Z", orderLabel(SortKey.NAME, false))
        assertEquals("Z to A", orderLabel(SortKey.NAME, true))
        assertEquals("Largest first", orderLabel(SortKey.SIZE, true))
        assertEquals("Smallest first", orderLabel(SortKey.SIZE, false))
        assertEquals("Date changed", SortKey.MODIFIED.label())
        assertEquals("Group by month", groupLabel(Granularity.MONTH))
    }

    @Test
    fun snackbarsUseSingularAndPlural() {
        assertEquals("Moved 1 item to Trash", trashMessage(1))
        assertEquals("Moved 12 items to Trash", trashMessage(12))
        assertEquals("Added to Favourites", favoriteMessage(true))
        assertEquals("Removed from Favourites", favoriteMessage(false))
    }

    @Test
    fun durationsAreSpokenInWords() {
        assertEquals("42 seconds", spokenDuration(42_000))
        assertEquals("1 second", spokenDuration(1_400))
        assertEquals("0 seconds", spokenDuration(-5))
        assertEquals("1 minute 5 seconds", spokenDuration(65_000))
        assertEquals("2 minutes", spokenDuration(120_000))
        assertEquals("1 hour 2 minutes", spokenDuration(3_720_000))
        assertEquals("3 hours", spokenDuration(3 * 3_600_000L + 30_000))
    }

    @Test
    fun tilesDescribeKindDateAndFavourite() {
        val ms = LocalDateTime.of(2026, 12, 24, 9, 0).atZone(zone).toInstant().toEpochMilli()
        val photo = testItem(1, takenMs = ms)
        val video = testItem(2, takenMs = ms, isVideo = true).copy(durationMs = 42_000, favorite = true)
        PhonePatterns.phone {
            assertEquals("Photo, Dec 24, 2026", tileDescription(photo, zone, Locale.US))
            assertEquals("Video, 42 seconds, Dec 24, 2026, favourite", tileDescription(video, zone, Locale.US))
            assertEquals("Photo", tileDescription(testItem(3, takenMs = 0), zone, Locale.US))
        }
    }

    @Test
    fun detailsCountKindsAndAddSizes() {
        val items: List<MediaItem> = listOf(
            testItem(1, sizeBytes = 2_000_000),
            testItem(2, sizeBytes = 3_000_000),
            testItem(3, sizeBytes = 1_200_000, isVideo = true),
        )
        assertEquals("2 photos, 1 video. 6.2 MB in total.", selectionDetails(items))
        assertEquals("1 photo. 2.0 MB in total.", selectionDetails(items.take(1)))
    }

    @Test
    fun durationBadgeText() {
        assertEquals("0:42", formatDuration(42_000))
        assertEquals("1:02:03", formatDuration(3_723_000))
    }

    @Test
    fun headerHeightsAddPaddingAndLineHeights() {
        val type = galleryTypography()
        val one = Density(1f, 1f)
        // STANDARD: 18 + 10 padding, titleMedium 24 sp line, + 1 for rounding.
        assertEquals(53, HeaderMetrics.heightPx(HeaderStyle.STANDARD, one, type))
        // COMPACT: 8 + 6, labelLarge 20 sp line (taller than the count).
        assertEquals(35, HeaderMetrics.heightPx(HeaderStyle.COMPACT, one, type))
        // LARGE: 22 + 14, displaySmall 44 + bodyMedium 20.
        assertEquals(101, HeaderMetrics.heightPx(HeaderStyle.LARGE, one, type))
        assertEquals(41, HeaderMetrics.heightPx(HeaderStyle.OVERLINE, one, type))
        // Padding follows the density; text also the font scale, through the same (non-linear) conversion as Text.
        val big = Density(2f, 1.5f)
        val line = with(big) { type.titleMedium.lineHeight.toPx() }
        assertTrue(line > 48f)
        assertEquals((56 + line).toInt() + 1, HeaderMetrics.heightPx(HeaderStyle.STANDARD, big, type))
        assertTrue(HeaderMetrics.heightPx(HeaderStyle.LARGE, Density(3f, 2f), type) > 3 * 101)
    }
}
