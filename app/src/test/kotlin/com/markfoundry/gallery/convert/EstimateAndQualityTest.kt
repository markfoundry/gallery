package com.markfoundry.gallery.convert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EstimateAndQualityTest {
    private fun pool(sizes: List<Long>) = sizes.map { PickCandidate(it) }

    @Test
    fun samplesComeFromTheMiddleOfTheSizesAndSpreadOverIt() {
        // 100 photos from 100 KB to 10 MB: the smallest 15 % and anything under 400 KB are not sampled.
        val sizes = List(100) { 100_000L + it * 100_000L }.shuffled(java.util.Random(3))
        val picks = SpaceEstimate.samplePicks(pool(sizes), 6)
        assertEquals(6, picks.size)
        assertEquals(6, picks.toSet().size)
        val picked = picks.map { sizes[it] }
        assertEquals(picked.sorted(), picked)
        // The band is 1.6 MB (the 16th smallest) to 10 MB; its ends are in, the rest evenly between.
        assertEquals(1_600_000L, picked.first())
        assertEquals(10_000_000L, picked.last())
        assertTrue(picked.zipWithNext().all { (a, b) -> b - a in 1_400_000L..2_000_000L })
    }

    @Test
    fun aTinyFileCannotBeSampled() {
        // Mostly small files: the 15 % cut is below 400 KB, so the 400 KB floor decides.
        val sizes = List(40) { 150_000L + it * 20_000L } + List(10) { 1_000_000L + it * 500_000L }
        val picks = SpaceEstimate.samplePicks(pool(sizes), 6)
        assertTrue(picks.all { sizes[it] >= SpaceEstimate.MIN_SAMPLE_BYTES })
        // Fewer big files than samples: the largest ones, never the tiny ones.
        val few = SpaceEstimate.samplePicks(pool(List(20) { 150_000L + it * 10_000L }), 6).map { 150_000L + it * 10_000L }
        assertEquals(6, few.size)
        assertTrue(few.all { it >= 150_000L + 14 * 10_000L })
    }

    @Test
    fun picksAreDeterministicWhateverTheOrderOfTheLibrary() {
        val sizes = List(300) { 300_000L + ((it * 7919L) % 977) * 9_000L }
        val a = SpaceEstimate.samplePicks(pool(sizes), 6).map { sizes[it] }
        val b = SpaceEstimate.samplePicks(pool(sizes), 6).map { sizes[it] }
        assertEquals(a, b)
        // The same photos in another order give the same sizes (ties aside, sizes here repeat only with equal values).
        val shuffled = sizes.shuffled(java.util.Random(11))
        assertEquals(a, SpaceEstimate.samplePicks(pool(shuffled), 6).map { shuffled[it] })
    }

    @Test
    fun onePortraitAndOneNightShotAreIncludedWhenThereAre() {
        val base = List(60) { PickCandidate(500_000L + it * 100_000L) }
        val withBoth = base.mapIndexed { i, c ->
            when (i) {
                20 -> c.copy(portrait = true)
                41 -> c.copy(night = true)
                else -> c
            }
        }
        val picks = SpaceEstimate.samplePicks(withBoth, 6)
        assertEquals(6, picks.toSet().size)
        assertTrue(20 in picks)
        assertTrue(41 in picks)
        // Without them nothing is forced.
        assertEquals(6, SpaceEstimate.samplePicks(base, 6).size)
    }

    @Test
    fun aPortraitAndNightShotNearTheMiddleWinOverOnesAtTheEnds() {
        val base = List(61) { PickCandidate(500_000L + it * 100_000L) }
        val many = base.mapIndexed { i, c -> c.copy(portrait = i in setOf(17, 30, 55), night = i in setOf(18, 31, 58)) }
        val picks = SpaceEstimate.samplePicks(many, 6)
        // The band is photos 9 to 60, its middle 34.5: the portrait at 30 and the night shot at 31 are the closest.
        assertTrue(30 in picks)
        assertTrue(31 in picks)
    }

    @Test
    fun aTinyPortraitIsNotForcedIn() {
        val sizes = List(60) { PickCandidate(500_000L + it * 100_000L) }.toMutableList()
        sizes[0] = sizes[0].copy(sizeBytes = 120_000L, portrait = true)
        assertTrue(0 !in SpaceEstimate.samplePicks(sizes, 6))
    }

    @Test
    fun fewerPhotosThanSamplesTakesThemAllSmallestFirst() {
        assertEquals(listOf(1, 0, 2), SpaceEstimate.samplePicks(pool(listOf(5L, 3L, 9L)), 6))
        assertTrue(SpaceEstimate.samplePicks(emptyList(), 6).isEmpty())
    }

    @Test
    fun nightIsEveningUntilEarlyMorningWhereThePhotoWasTaken() {
        val utc = java.time.ZoneOffset.UTC
        fun at(h: Int, m: Int = 0) = java.time.LocalDateTime.of(2026, 12, 20, h, m).toInstant(utc).toEpochMilli()
        assertTrue(SpaceEstimate.isNight(at(21), utc))
        assertTrue(SpaceEstimate.isNight(at(23, 59), utc))
        assertTrue(SpaceEstimate.isNight(at(0), utc))
        assertTrue(SpaceEstimate.isNight(at(4, 59), utc))
        assertFalse(SpaceEstimate.isNight(at(5), utc))
        assertFalse(SpaceEstimate.isNight(at(12), utc))
        assertFalse(SpaceEstimate.isNight(at(20, 59), utc))
        // The same instant is evening in India and midday in UTC.
        assertTrue(SpaceEstimate.isNight(at(16, 30), java.time.ZoneId.of("Asia/Kolkata")))
        assertFalse(SpaceEstimate.isNight(0L, utc))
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
