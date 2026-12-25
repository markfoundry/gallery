package com.markfoundry.gallery.ml.smart

import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartVectorsTest {
    private fun random(seed: Int) = FloatArray(SmartVectors.DIM) { Random(seed * 131 + it).nextFloat() * 2 - 1 }

    @Test
    fun normalisingGivesUnitLengthAndRefusesZero() {
        val v = SmartVectors.normalized(floatArrayOf(3f, 4f))!!
        assertArrayEquals(floatArrayOf(0.6f, 0.8f), v, 1e-6f)
        assertNull(SmartVectors.normalized(FloatArray(4)))
        assertNull(SmartVectors.normalized(floatArrayOf(Float.NaN, 1f)))
    }

    @Test
    fun ensemblingAveragesTheUnitVectorsThenNormalises() {
        // (1, 0) and (0, 2): unit (1, 0) and (0, 1), mean (0.5, 0.5), unit (0.7071, 0.7071). Not the raw mean (0.5, 1).
        val e = SmartVectors.ensemble(floatArrayOf(1f, 0f), floatArrayOf(0f, 2f))!!
        val h = (1 / sqrt(2.0)).toFloat()
        assertArrayEquals(floatArrayOf(h, h), e, 1e-6f)
        // One prompt alone is just normalised; an empty one is skipped; opposite ones cancel to nothing.
        assertArrayEquals(floatArrayOf(0.6f, 0.8f), SmartVectors.ensemble(floatArrayOf(3f, 4f))!!, 1e-6f)
        assertArrayEquals(floatArrayOf(0.6f, 0.8f), SmartVectors.ensemble(floatArrayOf(3f, 4f), floatArrayOf(0f, 0f))!!, 1e-6f)
        assertNull(SmartVectors.ensemble(floatArrayOf(1f, 0f), floatArrayOf(-1f, 0f)))
    }

    @Test
    fun int8KeepsTheCosineWithinAHundredth() {
        var worst = 0f
        repeat(200) { n ->
            val v = SmartVectors.normalized(random(n))!!
            val q = SmartVectors.normalized(random(n + 1000))!!
            val back = SmartVectors.dequantize(SmartVectors.quantize(v))
            assertEquals(1f, SmartVectors.norm(back), 1e-5f)
            worst = maxOf(worst, kotlin.math.abs(SmartVectors.dot(q, back) - SmartVectors.dot(q, v)))
        }
        assertTrue("worst cosine error $worst", worst < 0.01f)
    }

    @Test
    fun quantisingUsesTheFullInt8Range() {
        val q = SmartVectors.quantize(SmartVectors.normalized(floatArrayOf(0.4f, -1f, 0.25f, 0f))!!)
        assertEquals(listOf<Byte>(51, -127, 32, 0), q.values.toList())
    }

    @Test
    fun theThresholdKeepsTheClusterNearTheBestAndNeverGoesUnderTheFloor() {
        val ranked = listOf(SmartHit(1, 0.30f), SmartHit(2, 0.27f), SmartHit(3, 0.25f), SmartHit(4, 0.23f), SmartHit(5, 0.20f))
        assertEquals(listOf(1L, 2L, 3L), SmartVectors.select(ranked, floor = 0.2f, delta = 0.05f).map { it.id })
        // The floor wins over the delta.
        assertEquals(listOf(1L, 2L), SmartVectors.select(ranked, floor = 0.26f, delta = 0.2f).map { it.id })
        // Nothing reaches the floor: nothing at all (a query with no real match).
        assertTrue(SmartVectors.select(ranked, floor = 0.31f, delta = 0.1f).isEmpty())
        assertTrue(SmartVectors.select(emptyList()).isEmpty())
        // And never more than the cap.
        val many = (1..500).map { SmartHit(it.toLong(), 0.3f) }
        assertEquals(SmartTuning.MAX_RESULTS, SmartVectors.select(many).size)
    }

    @Test
    fun theDefaultsOnScoresMeasuredOnTheEmulator() {
        // "car" over the emulator's app-icon photos: no car anywhere, so nothing is listed.
        val car = listOf(SmartHit(1, 0.2332f), SmartHit(2, 0.2325f), SmartHit(3, 0.2278f), SmartHit(4, 0.2040f))
        assertTrue(SmartVectors.select(car).isEmpty())
        // "a red image" over synthetic drawings: the red one first, then the two that are mostly red.
        val red = listOf(SmartHit(1, 0.2803f), SmartHit(2, 0.2579f), SmartHit(3, 0.2563f), SmartHit(4, 0.2260f))
        assertEquals(listOf(1L, 2L, 3L), SmartVectors.select(red).map { it.id })
        // "christmas tree": the tree only; the plain green square (0.239) is not a Christmas tree.
        val tree = listOf(SmartHit(1, 0.3012f), SmartHit(2, 0.2390f), SmartHit(3, 0.2168f))
        assertEquals(listOf(1L), SmartVectors.select(tree).map { it.id })
        // "qwzx vbnm", no word the model knows: over the photos it reached 0.2585, over synthetic noise 0.2601.
        val gibberish = listOf(SmartHit(1, 0.2601f), SmartHit(2, 0.2592f), SmartHit(3, 0.2425f))
        assertTrue(SmartVectors.select(gibberish, floor = SmartTuning.FLOOR_UNKNOWN_WORDS).isEmpty())
    }

    @Test
    fun theDefaultsAreTheDocumentedOnes() {
        // Changing a tuning constant is a decision: update docs/SMART-SEARCH.md ("Tuning") with it.
        assertEquals(0.25f, SmartTuning.FLOOR)
        assertEquals(0.06f, SmartTuning.DELTA)
        assertEquals(0.27f, SmartTuning.FLOOR_UNKNOWN_WORDS)
        assertEquals(300, SmartTuning.MAX_RESULTS)
        assertEquals("a photo of %s", SmartTuning.PROMPT)
    }

    @Test
    fun topKKeepsTheBestAndSortsThem() {
        val rnd = Random(1)
        val scores = FloatArray(5000) { rnd.nextFloat() }
        val top = TopK(10)
        scores.forEachIndexed { i, s -> top.offer(i.toLong(), s) }
        val expected = scores.withIndex().sortedByDescending { it.value }.take(10).map { it.index.toLong() }
        assertEquals(expected, top.sorted().map { it.id })
        // Merging two halves gives the same.
        val a = TopK(10)
        val b = TopK(10)
        scores.forEachIndexed { i, s -> (if (i % 2 == 0) a else b).offer(i.toLong(), s) }
        a.addAll(b)
        assertEquals(expected, a.sorted().map { it.id })
        // Not full: no threshold yet; NaN never enters.
        val small = TopK(3)
        small.offer(1, Float.NaN)
        assertEquals(0, small.size)
        assertEquals(Float.NEGATIVE_INFINITY, small.threshold)
    }
}
