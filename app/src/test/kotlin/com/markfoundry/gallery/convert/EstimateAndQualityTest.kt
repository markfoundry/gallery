package com.markfoundry.gallery.convert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EstimateAndQualityTest {
    @Test
    fun samplesSpreadOverTheSizeRange() {
        val sizes = List(100) { (it + 1) * 10_000L }.shuffled(java.util.Random(3))
        val picks = SpaceEstimate.samplePicks(sizes, 6)
        assertEquals(6, picks.size)
        assertEquals(6, picks.toSet().size)
        val picked = picks.map { sizes[it] }.sorted()
        // The smallest and the largest are in, the rest evenly between.
        assertEquals(10_000L, picked.first())
        assertEquals(1_000_000L, picked.last())
        assertTrue(picked.zipWithNext().all { (a, b) -> b - a in 150_000L..250_000L })
    }

    @Test
    fun fewerPhotosThanSamplesTakesThemAll() {
        assertEquals(listOf(0, 1, 2), SpaceEstimate.samplePicks(listOf(5L, 3L, 9L), 6).sorted())
        assertTrue(SpaceEstimate.samplePicks(emptyList(), 6).isEmpty())
    }

    @Test
    fun aPhotoIsKeptOnlyWhenItPassesAndIsSmallerEnough() {
        assertEquals(QualityLadder.Check.KEEP_HEIC, QualityLadder.judge(QualityPreset.HIGH, ssim = 0.985, heicBytes = 2_000_000, jpgBytes = 4_000_000))
        assertEquals(QualityLadder.Check.RETRY_HIGHER, QualityLadder.judge(QualityPreset.HIGH, ssim = 0.97, heicBytes = 2_000_000, jpgBytes = 4_000_000))
        assertEquals(QualityLadder.Check.TOO_LITTLE_GAIN, QualityLadder.judge(QualityPreset.HIGH, ssim = 0.99, heicBytes = 3_700_000, jpgBytes = 4_000_000))
        assertEquals(QualityLadder.Check.TOO_LITTLE_GAIN, QualityLadder.judge(QualityPreset.HIGH, ssim = 0.99, heicBytes = 4_100_000, jpgBytes = 4_000_000))
        assertEquals(85, QualityLadder.retry(75))
        assertEquals(95, QualityLadder.retry(90))
        assertNull(QualityLadder.retry(95))
    }
}
