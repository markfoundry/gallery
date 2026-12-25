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
    fun theRatioNeedsThreePassingSamples() {
        val s = listOf(
            SpaceEstimate.Sample(4_000_000, 2_000_000),
            SpaceEstimate.Sample(2_000_000, 800_000),
            SpaceEstimate.Sample(3_000_000, null),
            SpaceEstimate.Sample(5_000_000, 2_200_000),
        )
        assertEquals(5_000_000.0 / 11_000_000.0, SpaceEstimate.ratio(s)!!, 1e-9)
        assertNull(SpaceEstimate.ratio(s.take(3)))
    }

    @Test
    fun savingAndTheSpaceARunNeeds() {
        val total = 6_600_000_000L
        assertEquals(3_630_000_000L, SpaceEstimate.saving(total, 0.45))
        // The HEICs must fit while the JPGs sit in Trash, plus a 500 MB margin.
        assertEquals(2_970_000_000L + 500_000_000L, SpaceEstimate.neededFree(total, 0.45))
        assertEquals(0L, SpaceEstimate.saving(total, 1.2))
    }

    @Test
    fun theLadderStepsUpUntilEverySampleMeetsTheFloor() {
        val ssimAt = mapOf(70 to listOf(0.985, 0.975), 75 to listOf(0.99, 0.979), 80 to listOf(0.995, 0.99))
        val tried = ArrayList<Int>()
        val q = QualityLadder.choose(QualityPreset.HIGH) { quality -> tried += quality; ssimAt.getValue(quality) }
        assertEquals(80, q)
        assertEquals(listOf(70, 75, 80), tried)
    }

    @Test
    fun theLadderGivesUpAboveNinety() {
        val q = QualityLadder.choose(QualityPreset.HIGH) { listOf(0.9) }
        assertNull(q)
        val smaller = QualityLadder.choose(QualityPreset.SMALLER) { quality -> listOf(if (quality >= 65) 0.961 else 0.9) }
        assertEquals(65, smaller)
    }

    @Test
    fun noSampleMadeAHeicMeansNoQuality() {
        // Every sample failed (a broken full-size encoder): nothing proves the phone can do it, so no run is offered.
        assertNull(QualityLadder.choose(QualityPreset.HIGH) { emptyList() })
        // Some samples failing for their own reasons does not stop the others from choosing.
        assertEquals(70, QualityLadder.choose(QualityPreset.HIGH) { listOf(0.99) })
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
