package com.markfoundry.gallery.ui.albums

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The album options sheet opens half way up and pulls up to full height (owner request 29 Dec 2026). */
@OptIn(ExperimentalMaterial3Api::class)
class AlbumOptionsSheetStopsTest {
    @Test
    fun theSheetCanRestClosedHalfAndFull() {
        assertEquals(setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded), OPTIONS_SHEET_STOPS)
    }

    @Test
    fun theSheetBuildsItsStateFromThoseStops() {
        val code = SourceScan.code(File(SourceScan.main, "ui/albums/AlbumOptionsSheet.kt"))
        val states = SourceScan.calls(code, "rememberBottomSheetState")
        assertEquals(1, states.size)
        assertEquals(listOf("SheetValue.Hidden", "OPTIONS_SHEET_STOPS"), states.single().second)
        assertTrue("the sheet must not open straight to full height", !code.contains("skipPartiallyExpanded = true"))
    }
}
