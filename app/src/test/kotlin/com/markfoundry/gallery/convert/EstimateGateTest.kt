package com.markfoundry.gallery.convert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The estimate's gate (HEIC-CONVERT.md, "Why the button is off"): data-driven, lenient, and it says why. */
class EstimateGateTest {
    private val mb = 1_000_000L

    /** Six samples of 4 MB: [ssim] and the HEIC's share of the JPG (null: no HEIC came back). */
    private fun results(ssims: List<Double?>, ratio: Double = 0.5, jpg: Long = 4 * mb): List<SampleResult> =
        ssims.map { s -> SampleResult(jpg, s, s?.let { (jpg * ratio).toLong() }) }

    @Test
    fun theLadderStopsAtTheFirstQualityWhereFourOfSixReachTheFloor() {
        val bySsim = mapOf(
            70 to listOf(0.99, 0.99, 0.99, 0.97, 0.96, 0.95), // 3 of 6: not enough
            75 to listOf(0.99, 0.99, 0.99, 0.99, 0.97, 0.90), // 4 of 6: this one
            80 to List(6) { 0.995 },
        )
        val tried = ArrayList<Int>()
        val d = QualityLadder.decide(QualityPreset.HIGH) { q -> tried += q; results(bySsim.getValue(q)) }
        // One hard photo (the last) must not push the whole run to a higher quality.
        assertEquals(75, d.quality)
        assertEquals(listOf(70, 75), tried)
        assertEquals(4, d.reached)
        assertEquals(4, d.passed)
    }

    @Test
    fun samplesOfZeroBytesGiveNoRatioNotANaN() {
        // A file that reads as 0 bytes: 0 / 0 is NaN, and the Convert text rounds this ratio to a percentage (NaN cannot be rounded).
        val d = QualityLadder.decide(QualityPreset.HIGH) { List(6) { SampleResult(0, 0.99, 0) } }
        assertNull(d.ratio)
        assertNull(d.ratioAtFloor)
        assertEquals(0L, d.savingFor(10 * mb))
    }

    @Test
    fun theLadderKeepsGoingWhenTheSamplesLookTheSameButTheHeicIsNotSmaller() {
        // Seen on the emulator: small, easy photos reach the floor at the first quality but their HEIC is bigger than the JPG;
        // only the bigger photos get smaller, and only from the next quality up. Stopping at the first would hide that.
        fun at(q: Int) = when (q) {
            70 -> List(4) { SampleResult(300_000, 0.9999, 500_000) } + listOf(SampleResult(4 * mb, 0.981, 2 * mb), SampleResult(4 * mb, 0.97, 2 * mb))
            75 -> List(4) { SampleResult(300_000, 0.9999, 500_000) } + listOf(SampleResult(4 * mb, 0.988, 2 * mb), SampleResult(4 * mb, 0.983, 2 * mb))
            else -> List(6) { SampleResult(4 * mb, 0.99, 3 * mb) }
        }
        val tried = ArrayList<Int>()
        val d = QualityLadder.decide(QualityPreset.HIGH) { q -> tried += q; at(q) }
        assertEquals(listOf(70, 75), tried)
        assertEquals(75, d.quality)
        assertEquals(2, d.passed)
        assertEquals(GateVerdict.CAN_RUN, d.verdict)
    }

    @Test
    fun withNoQualityThatPassesTheMostPassingRoundIsChosen() {
        // Four reach the floor at 70 but nothing passes; at 75 one passes; at 80 and up nothing again: the answer is 75, not CAN_RUN.
        fun at(q: Int) = when (q) {
            75 -> List(4) { SampleResult(4 * mb, 0.99, 5 * mb) } + listOf(SampleResult(4 * mb, 0.97, 2 * mb), SampleResult(4 * mb, 0.99, 2 * mb))
            else -> List(6) { SampleResult(4 * mb, 0.99, 5 * mb) }
        }
        val tried = ArrayList<Int>()
        val d = QualityLadder.decide(QualityPreset.HIGH) { q -> tried += q; at(q) }
        assertEquals(listOf(70, 75, 80, 85, 90), tried)
        assertEquals(75, d.quality)
        assertEquals(1, d.passed)
        assertEquals(GateVerdict.NOT_SMALLER, d.verdict)
    }

    @Test
    fun anEasyPhoneStaysAtTheStartQuality() {
        val tried = ArrayList<Int>()
        val d = QualityLadder.decide(QualityPreset.HIGH) { q -> tried += q; results(List(6) { 0.99 }) }
        assertEquals(70, d.quality)
        assertEquals(listOf(70), tried)
        assertEquals(GateVerdict.CAN_RUN, d.verdict)
        assertEquals(6, d.passed)
    }

    @Test
    fun requiredIsTwoThirdsRoundedUp() {
        assertEquals(4, QualityLadder.required(6))
        assertEquals(2, QualityLadder.required(3))
        assertEquals(2, QualityLadder.required(2))
        assertEquals(1, QualityLadder.required(1))
        assertEquals(3, QualityLadder.required(4))
        assertEquals(4, QualityLadder.required(5))
    }

    @Test
    fun twoPassingSamplesAreEnoughToRun() {
        // Two samples look the same and are smaller; the other four stay JPG (they would at run time too).
        val two = results(listOf(0.99, 0.99, 0.9, 0.9, null, null))
        val d = Decision.of(QualityPreset.HIGH, listOf(Round(70, two)))
        assertEquals(2, d.passed)
        assertEquals(GateVerdict.CAN_RUN, d.verdict)
        assertTrue(d.canRun)
        val one = results(listOf(0.99, 0.9, 0.9, 0.9, null, null))
        val d1 = Decision.of(QualityPreset.HIGH, listOf(Round(70, one)))
        assertEquals(1, d1.passed)
        assertFalse(d1.canRun)
    }

    @Test
    fun aLibraryWithOneSamplePhotoNeedsThatOneToPass() {
        val d = Decision.of(QualityPreset.HIGH, listOf(Round(70, results(listOf(0.99)))))
        assertEquals(GateVerdict.CAN_RUN, d.verdict)
        assertEquals(GateVerdict.TOO_FEW_GOOD, Decision.of(QualityPreset.HIGH, listOf(Round(70, results(listOf(0.9))))).verdict)
    }

    @Test
    fun aSampleIsPassedOnlyWhenItLooksTheSameAndIsAtLeastTenPercentSmaller() {
        val p = QualityPreset.HIGH
        assertTrue(SampleResult(1000, 0.98, 900).passed(p))
        assertFalse(SampleResult(1000, 0.98, 901).passed(p))
        assertFalse(SampleResult(1000, 0.979, 500).passed(p))
        assertTrue(SampleResult(1000, 0.979, 500).passed(QualityPreset.SMALLER))
        assertFalse(SampleResult(1000, null, null).passed(p))
    }

    @Test
    fun anEncoderThatCannotBeatTheJpgSaysSoWithTheMeasuredNumber() {
        // The phone looks the same at 75, but its HEIC is 94 % of the JPG: nothing to gain.
        val d = QualityLadder.decide(QualityPreset.HIGH) { q ->
            results(if (q >= 75) List(6) { 0.985 } else List(6) { 0.95 }, ratio = 0.94)
        }
        assertEquals(75, d.quality)
        assertEquals(GateVerdict.NOT_SMALLER, d.verdict)
        assertFalse(d.canRun)
        assertEquals(6, d.reached)
        assertEquals(0, d.passed)
        assertEquals(0.94, d.ratioAtFloor!!, 1e-6)
        assertNull(d.ratio)
    }

    @Test
    fun tooFewGoodSamplesPicksTheBestQualityTriedAndSaysSo() {
        // Only one sample ever reaches the floor, at 80 and above; every quality is tried up to 90.
        val tried = ArrayList<Int>()
        val d = QualityLadder.decide(QualityPreset.HIGH) { q ->
            tried += q
            results(listOf(if (q >= 80) 0.99 else 0.9, 0.9, 0.9, 0.9, 0.9, 0.9))
        }
        assertEquals(listOf(70, 75, 80, 85, 90), tried)
        assertEquals(GateVerdict.TOO_FEW_GOOD, d.verdict)
        assertEquals(1, d.reached)
        // The best round is the first one that has it (the lowest quality on a tie).
        assertEquals(80, d.quality)
    }

    @Test
    fun whenNoQualityReachesTheShareTheOneWithMostPassingSamplesIsChosen() {
        // 3 of 6 reach the floor at 70 and at 75 (not the 4 needed); 75 has the same passes: the lower one wins.
        val d = QualityLadder.decide(QualityPreset.HIGH) { q ->
            results(listOf(0.99, 0.99, 0.99, 0.9, 0.9, 0.9), ratio = if (q == 70) 0.5 else 0.6)
        }
        assertEquals(70, d.quality)
        assertEquals(GateVerdict.CAN_RUN, d.verdict)
        assertEquals(3, d.passed)
    }

    @Test
    fun noSampleMadeAHeicStopsAtOnceAndSaysThat() {
        val tried = ArrayList<Int>()
        val d = QualityLadder.decide(QualityPreset.HIGH) { q -> tried += q; results(List(6) { null }) }
        assertEquals(listOf(70), tried)
        assertEquals(GateVerdict.NO_HEIC, d.verdict)
        assertFalse(d.canRun)
        assertEquals(GateVerdict.NO_SAMPLES, Decision.of(QualityPreset.HIGH, emptyList()).verdict)
    }

    @Test
    fun theExpectationIsTheShareOfSamplesThatPassed() {
        val d = Decision.of(QualityPreset.HIGH, listOf(Round(75, results(listOf(0.99, 0.99, 0.99, 0.99, 0.9, null)))))
        assertEquals(4, d.passed)
        assertEquals(6, d.samples)
        assertEquals(2 to 3, d.expectedShare())
        assertEquals(5 to 6, Decision.of(QualityPreset.HIGH, listOf(Round(75, results(listOf(0.99, 0.99, 0.99, 0.99, 0.99, 0.9))))).expectedShare())
        assertEquals(1 to 2, Decision.of(QualityPreset.HIGH, listOf(Round(75, results(listOf(0.99, 0.99, 0.99, 0.9, 0.9, 0.9))))).expectedShare())
        assertEquals(1 to 1, Decision.of(QualityPreset.HIGH, listOf(Round(75, results(List(6) { 0.99 })))).expectedShare())
    }

    @Test
    fun savingAndSpaceFollowTheExpectedShareNotAllEligiblePhotos() {
        // 4 of 6 pass at a HEIC half the JPG's size: of the 24 MB sampled, 4 x 4 MB save half = 8 MB, a third, so 3 GB of JPGs free 1 GB.
        val d = Decision.of(QualityPreset.HIGH, listOf(Round(75, results(listOf(0.99, 0.99, 0.99, 0.99, 0.9, null)))))
        assertEquals(0.5, d.ratio!!, 1e-9)
        assertEquals(1_000_000_000.0, d.savingFor(3_000_000_000L).toDouble(), 1.0)
        // The HEICs of the photos that convert must fit while the JPGs wait in Trash.
        assertEquals(1_000_000_000.0 + SpaceEstimate.FREE_MARGIN, d.neededFor(3_000_000_000L).toDouble(), 1.0)
        assertEquals(0L, Decision.of(QualityPreset.HIGH, listOf(Round(75, results(List(6) { null })))).savingFor(1_000_000L))
    }

    @Test
    fun theLogLineHoldsTheDecision() {
        val d = Decision.of(QualityPreset.HIGH, listOf(Round(70, results(List(6) { 0.9 })), Round(75, results(List(4) { 0.99 } + listOf(0.9, 0.9)))))
        val line = d.logLine()
        assertNotNull(line)
        assertTrue(line, "decision=CAN_RUN" in line && "q=75" in line && "passed=4/6" in line && "preset=HIGH" in line)
    }

    @Test
    fun theDecisionKnowsWhyTheSamplesThatMadeNoHeicStayedAndHowSmallTheSmallestWas() {
        val rows = listOf(
            SampleResult(1_000_000, 0.99, 400_000),
            SampleResult(3_000_000, 0.99, 1_200_000),
            SampleResult(2_000_000, reason = SkipReason.UNREADABLE),
            SampleResult(2_500_000, reason = SkipReason.UNREADABLE),
            SampleResult(4_000_000, reason = SkipReason.TOO_LARGE),
        )
        val d = Decision.of(QualityPreset.HIGH, listOf(Round(70, rows)))
        assertEquals(mapOf(SkipReason.UNREADABLE to 2, SkipReason.TOO_LARGE to 1), d.stayReasons)
        assertEquals(1_000_000L, d.smallestSample)
    }
}
