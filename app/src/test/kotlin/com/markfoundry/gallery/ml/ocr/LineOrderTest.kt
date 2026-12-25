package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.Pt
import org.junit.Assert.assertEquals
import org.junit.Test

class LineOrderTest {
    /** A box at (x, y) of size (w, h) in a 100 x 100 image, as fractions. */
    private fun line(text: String, x: Float, y: Float, w: Float = 0.3f, h: Float = 0.05f) =
        OcrLine(text, Quad(Pt(x, y), Pt(x + w, y), Pt(x + w, y + h), Pt(x, y + h)), 0.9f)

    @Test
    fun linesReadTopToBottom() {
        val sorted = LineOrder.sort(listOf(line("three", 0.1f, 0.5f), line("one", 0.1f, 0.1f), line("two", 0.1f, 0.3f)))
        assertEquals(listOf("one", "two", "three"), sorted.map { it.text })
    }

    @Test
    fun boxesOnTheSameRowReadLeftToRightEvenWhenTheirTopsDiffer() {
        // "right" is a hair higher than "left", but they share a row (centres within half a box height).
        val sorted = LineOrder.sort(listOf(line("right", 0.6f, 0.098f), line("left", 0.1f, 0.1f), line("below", 0.1f, 0.2f)))
        assertEquals(listOf("left", "right", "below"), sorted.map { it.text })
    }

    @Test
    fun aBoxJustUnderAnotherIsTheNextRowNotTheSameOne() {
        val sorted = LineOrder.sort(listOf(line("b", 0.1f, 0.16f), line("a", 0.5f, 0.1f)))
        assertEquals(listOf("a", "b"), sorted.map { it.text })
    }

    @Test
    fun emptyAndSingleInputsPassThrough() {
        assertEquals(emptyList<OcrLine>(), LineOrder.sort(emptyList()))
        val one = line("only", 0.2f, 0.2f)
        assertEquals(listOf(one), LineOrder.sort(listOf(one)))
    }
}
