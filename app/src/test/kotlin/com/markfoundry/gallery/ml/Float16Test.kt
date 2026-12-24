package com.markfoundry.gallery.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Float16Test {
    @Test
    fun exactValuesRoundTrip() {
        for (f in listOf(0f, 1f, -1f, 0.5f, -2.5f, 65504f, 0.000061035156f, 5.9604645e-8f)) {
            assertEquals(f, Float16.toFloat(Float16.fromFloat(f)), 0f)
        }
    }

    @Test
    fun knownBitPatterns() {
        assertEquals(0x3C00, Float16.fromFloat(1f).toInt() and 0xFFFF)
        assertEquals(0xC000, Float16.fromFloat(-2f).toInt() and 0xFFFF)
        assertEquals(0x7BFF, Float16.fromFloat(65504f).toInt() and 0xFFFF)
        // Smallest subnormal, 2^-24.
        assertEquals(0x0001, Float16.fromFloat(5.9604645e-8f).toInt() and 0xFFFF)
    }

    @Test
    fun roundsToNearestEven() {
        // 1 + 2^-11 is exactly between 1 and the next half (1 + 2^-10): ties go to the even mantissa (1).
        assertEquals(1f, Float16.toFloat(Float16.fromFloat(1f + 1f / 2048)), 0f)
        // 1 + 3 * 2^-11 is between 1 + 2^-10 (odd) and 1 + 2^-9 (even): goes up to the even one.
        assertEquals(1f + 1f / 512, Float16.toFloat(Float16.fromFloat(1f + 3f / 2048)), 0f)
    }

    @Test
    fun overflowUnderflowAndSpecials() {
        assertEquals(Float.POSITIVE_INFINITY, Float16.toFloat(Float16.fromFloat(1e6f)), 0f)
        assertEquals(Float.NEGATIVE_INFINITY, Float16.toFloat(Float16.fromFloat(Float.NEGATIVE_INFINITY)), 0f)
        assertTrue(Float16.toFloat(Float16.fromFloat(Float.NaN)).isNaN())
        assertEquals(0f, Float16.toFloat(Float16.fromFloat(1e-10f)), 0f)
    }

    @Test
    fun unitEmbeddingsSurviveWithinAThousandth() {
        val s = Synth(1)
        repeat(50) {
            val v = s.unit()
            val back = Float16.decode(Float16.encode(v))
            for (i in v.indices) assertEquals(v[i], back[i], 1e-3f)
            assertEquals(1f, Vec.dot(v, Vec.normalized(back)), 1e-5f)
        }
    }

    @Test
    fun anEmbeddingIs256Bytes() {
        assertEquals(256, Float16.encode(FloatArray(128)).size)
    }
}
