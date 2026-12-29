package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * foundation's combinedClickable plays its own long press tick, which ignores Settings > Haptics. Where a long press
 * already ticks through LocalHaptics (the album cards, the recent search chip, a details row's copy), the built-in one
 * is off, so there is one tick and the setting rules (owner review 29 Dec 2026).
 */
class LongPressTickTest {
    private val files = listOf("ui/components/CoverCard.kt", "ui/albums/AlbumTiles.kt", "ui/search/Suggestions.kt", "ui/viewer/InfoSheet.kt")

    @Test
    fun everyLongPressThatTicksItselfSilencesTheBuiltInTick() {
        var longPresses = 0
        for (f in files) {
            val code = SourceScan.code(File(SourceScan.main, f))
            for ((line, args) in SourceScan.calls(code, "combinedClickable")) {
                if (args.none { it.startsWith("onLongClick =") }) continue
                longPresses++
                assertTrue("$f:$line leaves foundation's own long press tick on", "hapticFeedbackEnabled = false" in args)
            }
        }
        // Pinned card x2 (light and Dot), empty card, album tile, recent chip, details row.
        assertEquals(6, longPresses)
    }
}
