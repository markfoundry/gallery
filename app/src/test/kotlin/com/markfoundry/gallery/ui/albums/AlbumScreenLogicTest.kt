package com.markfoundry.gallery.ui.albums

import com.markfoundry.gallery.domain.AlbumView
import com.markfoundry.gallery.domain.CollectionKind
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.Look
import com.markfoundry.gallery.settings.LookPresets
import com.markfoundry.gallery.settings.SortKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumScreenLogicTest {
    private val app = AppSettings(sortKey = SortKey.MODIFIED, sortDescending = true, grouping = Granularity.DAY)

    @Test
    fun albumWithoutItsOwnViewFollowsTheApp() {
        assertEquals(app, albumGridSettings(app, AlbumView()))
    }

    @Test
    fun albumSortAndGroupingOverrideTheApp() {
        val s = albumGridSettings(app, AlbumView(sortKey = SortKey.NAME, descending = false, grouping = Granularity.MONTH))
        assertEquals(SortKey.NAME, s.sortKey)
        assertFalse(s.sortDescending)
        assertEquals(Granularity.MONTH, s.grouping)
    }

    @Test
    fun albumLookChangesTheGridButKeepsTheAppSort() {
        // The app groups by month and shows 4 columns; Compact shows 5 and groups by day, so the album's look is what shows.
        val monthly = app.copy(grouping = Granularity.MONTH)
        val s = albumGridSettings(monthly, AlbumView(look = Look.COMPACT))
        val compact = LookPresets.apply(monthly, Look.COMPACT)
        assertEquals(compact.columnsPortrait, s.columnsPortrait)
        assertNotEquals(monthly.columnsPortrait, s.columnsPortrait)
        assertEquals(compact.grouping, s.grouping)
        assertEquals(Granularity.DAY, s.grouping)
        assertEquals(SortKey.MODIFIED, s.sortKey)
    }

    @Test
    fun collectionsSortAndGroupPerDesign() {
        assertEquals(SortKey.ADDED to Granularity.DAY, collectionLayout(CollectionKind.RECENT))
        assertEquals(SortKey.TAKEN to Granularity.MONTH, collectionLayout(CollectionKind.SCREENSHOTS))
        assertEquals(SortKey.TAKEN to null, collectionLayout(CollectionKind.FAVORITES))
    }

    @Test
    fun countersRollUpOnlyWhenTheyGrow() {
        assertTrue(rollsUp(4, 214))
        assertFalse(rollsUp(214, 4))
        assertFalse(rollsUp(7, 7))
    }
}
