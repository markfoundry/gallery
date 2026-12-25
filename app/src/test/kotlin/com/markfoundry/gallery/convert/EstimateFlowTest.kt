package com.markfoundry.gallery.convert

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The engine's decisions that need no Android: whose estimate is kept, what is sampled, and whether a run may start. */
class EstimateFlowTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun jpg(id: Long, size: Long = 1_000_000) = testItem(id = id, sizeBytes = size)

    private fun scan(generation: Long, key: Long = 7L, candidates: List<Candidate> = listOf(Candidate(jpg(1), portrait = false))) =
        ConvertEngine.Scan(candidates, emptyMap(), nowMs = 0L, key = key, jpgCount = candidates.size, generation = generation)

    private fun decision(canRun: Boolean, preset: QualityPreset = QualityPreset.HIGH): Decision {
        val good = SampleResult(4_000_000, 0.99, 2_000_000)
        val bad = SampleResult(4_000_000, 0.9, 2_000_000)
        return Decision.of(preset, listOf(Round(preset.start, List(6) { if (canRun) good else bad })))
    }

    private fun estimate(generation: Long, preset: QualityPreset = QualityPreset.HIGH, canRun: Boolean = true) =
        ConvertEngine.Estimate(preset, EstimateFlow.estimateKey(generation, preset), decision(canRun, preset))

    private val options = RunOptions(QualityPreset.HIGH, includePortraits = true, onlyOlderThanWeek = false, onlyWhileCharging = false)

    // Whose estimate ----------------------------------------------------------------------------------------------

    @Test
    fun anEstimateForAnEarlierFileCheckIsDroppedEvenWhenTheLibraryKeyIsTheSame() {
        // A forced file check (a location permission was just granted) finds the same library: same key, new generation.
        val now = ConvertEngine.State(scan = scan(generation = 2, key = 7))
        val stale = EstimateFlow.accept(now, generation = 1, estimate = estimate(generation = 1))
        assertSame(now, stale)
        assertTrue(stale.estimates.isEmpty())
        val fresh = EstimateFlow.accept(now, generation = 2, estimate = estimate(generation = 2))
        assertNotNull(fresh.estimates[QualityPreset.HIGH])
    }

    @Test
    fun anEstimateWithNoFileCheckYetIsDropped() {
        val none = ConvertEngine.State(scan = null)
        assertTrue(EstimateFlow.accept(none, 1, estimate(1)).estimates.isEmpty())
    }

    @Test
    fun theEstimateKeyTellsGenerationsAndPresetsApart() {
        val keys = setOf(
            EstimateFlow.estimateKey(1, QualityPreset.HIGH), EstimateFlow.estimateKey(1, QualityPreset.SMALLER),
            EstimateFlow.estimateKey(2, QualityPreset.HIGH), EstimateFlow.estimateKey(2, QualityPreset.SMALLER),
        )
        assertEquals(4, keys.size)
    }

    // What is sampled ---------------------------------------------------------------------------------------------

    @Test
    fun theSamplesAreThePhotosThatNeedNoChoiceAndOnlyAnAllFlaggedLibraryIsSampledFromTheRest() {
        val plain = (1L..3L).map { Candidate(jpg(it), portrait = false) }
        val flagged = listOf(Candidate(jpg(10), false, ultraHdr = true), Candidate(jpg(11), false, extraImages = true))
        assertEquals(plain.map { it.item.id }, EstimateFlow.samplePool(plain + flagged).map { it.item.id })
        assertEquals(flagged.map { it.item.id }, EstimateFlow.samplePool(flagged).map { it.item.id })
        // Portraits and odd sizes are plain photos for this: their choices cost no different encoding.
        val special = listOf(Candidate(jpg(20), portrait = true), Candidate(jpg(21), false, oddSize = true))
        assertEquals(2, EstimateFlow.samplePool(special + flagged).size)
    }

    // Whether a run may start -------------------------------------------------------------------------------------

    @Test
    fun aRunStartsFromOneSnapshotWithTheEstimatesQuality() {
        val s = ConvertEngine.State(scan = scan(1), estimates = mapOf(QualityPreset.HIGH to estimate(1)))
        val go = EstimateFlow.start(s, options) as EstimateFlow.Start.Go
        assertEquals(listOf(1L), go.items.map { it.id })
        assertEquals(70, go.quality)
    }

    @Test
    fun noEstimateOrAClosedGateOrNothingLeftOrABusyRunRefusesWithWords() {
        val scan = scan(1)
        assertEquals(EstimateFlow.Start.Refused(EstimateFlow.WHY_NO_ESTIMATE), EstimateFlow.start(ConvertEngine.State(scan = scan), options))
        assertEquals(EstimateFlow.Start.Refused(EstimateFlow.WHY_NO_ESTIMATE), EstimateFlow.start(ConvertEngine.State(), options))
        val closed = ConvertEngine.State(scan = scan, estimates = mapOf(QualityPreset.HIGH to estimate(1, canRun = false)))
        assertEquals(EstimateFlow.Start.Refused(EstimateFlow.WHY_GATE_CLOSED), EstimateFlow.start(closed, options))
        val open = ConvertEngine.State(scan = scan, estimates = mapOf(QualityPreset.HIGH to estimate(1)))
        // The photo needs Ultra HDR to be included and the run does not allow it: nothing is left.
        val flagged = ConvertEngine.State(scan = scan(1, candidates = listOf(Candidate(jpg(1), false, ultraHdr = true))), estimates = mapOf(QualityPreset.HIGH to estimate(1)))
        assertEquals(EstimateFlow.Start.Refused(EstimateFlow.WHY_NOTHING), EstimateFlow.start(flagged, options))
        assertTrue(EstimateFlow.start(flagged, options.copy(includeUltraHdr = true)) is EstimateFlow.Start.Go)
        assertEquals(EstimateFlow.Start.Refused(EstimateFlow.WHY_BUSY), EstimateFlow.start(open.copy(running = true), options))
        assertTrue(EstimateFlow.start(open, options) is EstimateFlow.Start.Go)
    }

    @Test
    fun aRunWaitingForTrashOrNotEndedRefusesToo() {
        val j = ConvertJournal(File(tmp.root, "journal.jsonl"))
        val planned = ConvertPlan.planned(jpg(5))
        j.begin("r", 1L, options, listOf(planned))
        j.quality(70)
        val open = ConvertEngine.State(scan = scan(1), estimates = mapOf(QualityPreset.HIGH to estimate(1)), run = j.load())
        assertEquals(EstimateFlow.Start.Refused(EstimateFlow.WHY_BUSY), EstimateFlow.start(open, options))
    }

    @Test
    fun theChoicesOfTheRunDecideTheItemsNotTheScreensState() {
        val odd = Candidate(jpg(1), false, oddSize = true)
        val s = ConvertEngine.State(scan = scan(1, candidates = listOf(odd, Candidate(jpg(2), false))), estimates = mapOf(QualityPreset.HIGH to estimate(1)))
        assertEquals(listOf(2L), (EstimateFlow.start(s, options.copy(trimOddSizes = false)) as EstimateFlow.Start.Go).items.map { it.id })
        assertEquals(listOf(1L, 2L), (EstimateFlow.start(s, options.copy(trimOddSizes = true)) as EstimateFlow.Start.Go).items.map { it.id })
    }
}
