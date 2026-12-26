package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Test

class CutoutResultLayersTest {
    private val s = CutoutSizing.MODEL_SIZE

    private fun result(vararg layers: MatteLayer) = CutoutResult(40, 20, FloatArray(s * s), 1f, 0.5f).withLayers(layers.toList())

    private fun at(r: CutoutResult, x: Int, y: Int) = r.alpha()[y * 40 + x].toInt() and 0xFF

    @Test
    fun theCropLayerReplacesTheBaseOnlyInsideItsRectangle() {
        val base = MatteLayer(0f, 0f, 1f, 1f, FloatArray(s * s) { 0.2f })
        val crop = MatteLayer(0.25f, 0.5f, 0.75f, 1f, FloatArray(s * s) { 1f })
        val r = result(base, crop)
        // The crop is x 10..30 and y 10..20 of the 40 x 20 picture.
        assertEquals(255, at(r, 10, 10))
        assertEquals(255, at(r, 29, 19))
        assertEquals(51, at(r, 9, 10))
        assertEquals(51, at(r, 10, 9))
        assertEquals(51, at(r, 30, 15))
        assertEquals(51, at(r, 0, 0))
    }

    @Test
    fun aResultWithoutLayersIsTheWholeMatte() {
        val r = CutoutResult(40, 20, FloatArray(s * s) { 0.5f }, 1f, 1f)
        assertEquals(128, at(r, 7, 7))
    }

    @Test
    fun theSameCropLandsInTheSamePlaceAtAnySize() {
        val base = MatteLayer(0f, 0f, 1f, 1f, FloatArray(s * s))
        val crop = MatteLayer(0.5f, 0f, 1f, 0.5f, FloatArray(s * s) { 1f })
        val r = CutoutResult(40, 20, FloatArray(s * s), 1f, 0.5f).withLayers(listOf(base, crop))
        val big = r.alpha(400, 200)
        assertEquals(255, big[50 * 400 + 300].toInt() and 0xFF)
        assertEquals(0, big[150 * 400 + 300].toInt() and 0xFF)
        assertEquals(0, big[50 * 400 + 100].toInt() and 0xFF)
    }
}
