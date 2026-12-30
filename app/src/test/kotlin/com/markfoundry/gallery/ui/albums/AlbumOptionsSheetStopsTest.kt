package com.markfoundry.gallery.ui.albums

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The album options sheet opens half way up, pulls up to full height and closes on Back from any height (owner requests 29 Dec 2026). */
@OptIn(ExperimentalMaterial3Api::class)
class AlbumOptionsSheetStopsTest {
    private val code = SourceScan.code(File(SourceScan.main, "ui/albums/AlbumOptionsSheet.kt"))

    @Test
    fun theSheetRestsClosedHalfAndFull() {
        val stops = optionsSheetStops(touchExploration = false)
        assertTrue(SheetValue.PartiallyExpanded in stops)
        assertTrue(SheetValue.Hidden in stops && SheetValue.Expanded in stops)
    }

    @Test
    fun withTouchExplorationEveryRowIsOnScreenSoThereIsNoHalfStop() {
        val stops = optionsSheetStops(touchExploration = true)
        assertFalse(SheetValue.PartiallyExpanded in stops)
        // Closing and the full height stay: the sheet can still be shown and dismissed.
        assertEquals(setOf(SheetValue.Hidden, SheetValue.Expanded), stops)
    }

    @Test
    fun theSheetBuildsItsStateFromThoseStopsAndNothingElse() {
        val states = SourceScan.calls(code, "rememberBottomSheetState")
        assertEquals(1, states.size)
        assertEquals(listOf("SheetValue.Hidden", "optionsSheetStops(rememberTouchExploration())"), states.single().second)
        // No trailing lambda (a confirmValueChange that refuses the half stop) and no way to skip it.
        val open = code.indexOf("rememberBottomSheetState(") + "rememberBottomSheetState".length
        assertFalse(code.substring(SourceScan.close(code, open) + 1).trimStart().startsWith("{"))
        assertFalse(code.contains("confirmValueChange"))
        assertFalse(code.contains("skipPartiallyExpanded"))
    }

    @Test
    fun backClosesTheSheetFromAnyHeight() {
        // Material's own Back handler steps full height down to half first: it is off, and the sheet's own handler closes.
        assertTrue(code.contains("ModalBottomSheetProperties(shouldDismissOnBackPress = false)"))
        assertTrue(code.contains("properties = OPTIONS_SHEET_PROPERTIES"))
        val handler = code.indexOf("PredictiveBackHandler {")
        assertTrue("the sheet needs its own back handler", handler >= 0)
        val body = code.substring(handler, SourceScan.close(code, code.indexOf('{', handler)))
        assertTrue(body.contains("close()"))
    }
}
