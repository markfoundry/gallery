package com.markfoundry.gallery.ui.viewer

import android.net.Uri
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.Pt
import com.markfoundry.gallery.ml.ocr.OcrLine
import com.markfoundry.gallery.ml.ocr.Quad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTextPickTest {
    private fun box(x: Float, y: Float, w: Float, h: Float) = Quad(Pt(x, y), Pt(x + w, y), Pt(x + w, y + h), Pt(x, y + h))

    private fun line(text: String, x: Float, y: Float, w: Float = 100f, h: Float = 20f) = OcrLine(text, box(x, y, w, h), 0.9f)

    private val lines = listOf(line("first", 10f, 10f), line("second", 10f, 50f), line("third", 10f, 90f))

    @Test
    fun aTapInsideALineHitsIt() {
        assertEquals(1, LiveTextPick.hit(lines.map { it.quad }, 50f, 60f, slop = 0f))
    }

    @Test
    fun aTapJustOutsideHitsTheNearestLineWithinTheSlop() {
        // 6 px above "second" (top edge at 50), the first line ends at 30: the second is the nearer one.
        assertEquals(1, LiveTextPick.hit(lines.map { it.quad }, 50f, 44f, slop = 12f))
    }

    @Test
    fun aTapFartherThanTheSlopHitsNothing() {
        assertNull(LiveTextPick.hit(lines.map { it.quad }, 300f, 300f, slop = 12f))
        assertNull(LiveTextPick.hit(lines.map { it.quad }, 50f, 40f, slop = 5f)) // 10 px from each neighbour
    }

    @Test
    fun whenBoxesOverlapTheOneCentredNearerTheTapWins() {
        val big = box(0f, 0f, 200f, 200f)
        val small = box(80f, 80f, 20f, 20f)
        assertEquals(1, LiveTextPick.hit(listOf(big, small), 90f, 90f, slop = 0f))
        assertEquals(0, LiveTextPick.hit(listOf(big, small), 10f, 10f, slop = 0f))
    }

    @Test
    fun noLinesNoHit() {
        assertNull(LiveTextPick.hit(emptyList(), 1f, 1f, slop = 10f))
    }

    @Test
    fun distanceToAQuadIsZeroInsideAndTheGapOutside() {
        val q = box(0f, 0f, 10f, 10f)
        assertEquals(0f, q.distanceTo(5f, 5f), 0.0001f)
        assertEquals(3f, q.distanceTo(13f, 5f), 0.0001f)
        assertEquals(5f, q.distanceTo(13f, 14f), 0.0001f) // the corner (10, 10): 3-4-5
    }

    @Test
    fun aGrownQuadIsLargerOnEverySideAlongItsOwnAxes() {
        val g = box(10f, 10f, 10f, 4f).grown(2f)
        assertEquals(Pt(8f, 8f), g.tl)
        assertEquals(Pt(22f, 8f), g.tr)
        assertEquals(Pt(22f, 16f), g.br)
        assertEquals(Pt(8f, 16f), g.bl)
    }

    @Test
    fun aRotatedQuadGrowsAlongItsOwnEdgesNotTheScreensAxes() {
        // Text running straight down: its "right" edge points down the screen.
        val down = Quad(Pt(10f, 0f), Pt(10f, 10f), Pt(0f, 10f), Pt(0f, 0f))
        val g = down.grown(1f)
        assertEquals(Pt(11f, -1f), g.tl)
        assertEquals(Pt(11f, 11f), g.tr)
        assertEquals(Pt(-1f, 11f), g.br)
        assertEquals(Pt(-1f, -1f), g.bl)
    }

    @Test
    fun toggleAddsAndRemoves() {
        val once = LiveTextPick.toggle(emptySet(), 2)
        assertEquals(setOf(2), once)
        assertEquals(emptySet<Int>(), LiveTextPick.toggle(once, 2))
    }

    @Test
    fun selectedTextIsInReadingOrderWhateverOrderItWasPicked() {
        val picked = LiveTextPick.toggle(LiveTextPick.toggle(emptySet(), 2), 0)
        assertEquals("first\nthird", LiveTextPick.text(lines, picked))
    }

    @Test
    fun nothingSelectedIsNoText() {
        assertEquals("", LiveTextPick.text(lines, emptySet()))
    }

    @Test
    fun aSelectionThatNoLongerFitsTheLinesIsIgnored() {
        assertEquals("second", LiveTextPick.text(lines, setOf(1, 9)))
    }

    @Test
    fun allTextIsEveryLineOnItsOwnRow() {
        assertEquals("first\nsecond\nthird", LiveTextPick.allText(lines))
    }

    @Test
    fun theShareTextIsTheSelectionOrElseEverything() {
        assertEquals("second", LiveTextPick.shareText(lines, setOf(1)))
        assertEquals("first\nsecond\nthird", LiveTextPick.shareText(lines, emptySet()))
    }

    @Test
    fun theChipSaysWhatToDoThenHowManyAreSelected() {
        assertEquals("Tap a line", LiveTextPick.hint(0))
        assertEquals("1 selected", LiveTextPick.hint(1))
        assertEquals("3 selected", LiveTextPick.hint(3))
    }

    private fun item(
        isVideo: Boolean = false,
        expiresSec: Long = 0,
        source: Uri? = null,
        untyped: Boolean = false,
    ) = MediaItem(
        id = 5, isVideo = isVideo, mime = "image/jpeg", name = "a.jpg", takenMs = 1, dateSource = DateSource.TAKEN, sizeBytes = 1,
        width = 10, height = 10, durationMs = 0, bucket = "b", relativePath = "p", favorite = false,
        expiresSec = expiresSec, untyped = untyped, source = source,
    )

    @Test
    fun onlyPhotosOfTheLibraryAreRead() {
        assertTrue(LiveTextPick.readable(item()))
        assertFalse(LiveTextPick.readable(item(isVideo = true)))
        assertFalse(LiveTextPick.readable(item(expiresSec = 5)))
        assertFalse(LiveTextPick.readable(item(untyped = true)))
    }
}
