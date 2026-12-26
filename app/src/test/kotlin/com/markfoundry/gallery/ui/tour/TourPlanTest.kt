package com.markfoundry.gallery.ui.tour

import com.markfoundry.gallery.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TourPlanTest {
    private val full = TourPlan.stops(liftAvailable = true, searchAvailable = true)

    @Test
    fun withTheSmartFeaturesTheTourHasFourTipsInOrder() {
        assertEquals(listOf(TourStop.LIFT, TourStop.ZOOM, TourStop.SEARCH, TourStop.VAULT), full)
    }

    @Test
    fun aPersonWhoSaidNotNowGetsTheTwoPlainTips() {
        assertEquals(listOf(TourStop.ZOOM, TourStop.VAULT), TourPlan.stops(liftAvailable = false, searchAvailable = false))
    }

    @Test
    fun eachTipFollowsItsOwnFeature() {
        assertEquals(listOf(TourStop.LIFT, TourStop.ZOOM, TourStop.VAULT), TourPlan.stops(liftAvailable = true, searchAvailable = false))
        assertEquals(listOf(TourStop.ZOOM, TourStop.SEARCH, TourStop.VAULT), TourPlan.stops(liftAvailable = false, searchAvailable = true))
        // Zoom and the Vault are always there.
        for (lift in listOf(false, true)) for (search in listOf(false, true)) {
            val stops = TourPlan.stops(lift, search)
            assertTrue(TourStop.ZOOM in stops && TourStop.VAULT in stops)
            assertEquals(lift, TourStop.LIFT in stops)
            assertEquals(search, TourStop.SEARCH in stops)
            assertEquals("always in this order", stops.sortedBy { it.ordinal }, stops)
        }
    }

    @Test
    fun aModelIsOnItsWayWhenItIsHereOrAllowed() {
        assertTrue(TourPlan.available(consented = true, ready = false))
        assertTrue(TourPlan.available(consented = false, ready = true))
        assertTrue(TourPlan.available(consented = true, ready = true))
        assertFalse(TourPlan.available(consented = false, ready = false))
    }

    @Test
    fun theSearchTipNeedsSmartSearchOn() {
        assertTrue(TourPlan.searchAvailable(clipAvailable = true, settings = AppSettings(smartSearchEnabled = true)))
        assertFalse("the person turned it off", TourPlan.searchAvailable(clipAvailable = true, settings = AppSettings(smartSearchEnabled = false)))
        assertFalse(TourPlan.searchAvailable(clipAvailable = false, settings = AppSettings(smartSearchEnabled = true)))
    }

    // The state machine

    @Test
    fun nextWalksThroughEveryStopThenEnds() {
        var phase: TourPhase = TourFlow.start(full)
        val seen = mutableListOf<TourStop>()
        while (phase is TourPhase.On) {
            seen += phase.state.stop
            phase = TourFlow.next(phase)
        }
        assertEquals(full, seen)
        assertEquals(TourPhase.Off, phase)
        assertEquals("nothing happens off", TourPhase.Off, TourFlow.next(TourPhase.Off))
    }

    @Test
    fun theLastStopIsDone() {
        val state = TourState(full)
        assertFalse(state.isLast)
        assertEquals(full.size, state.count)
        val last = TourState(full, index = full.lastIndex)
        assertTrue(last.isLast)
        assertNull(last.next())
        assertEquals(1, state.next()!!.index)
    }

    @Test
    fun skipEndsTheTourAtEveryStop() {
        for (i in full.indices) assertEquals(TourPhase.Off, TourFlow.skip(TourPhase.On(TourState(full, i))))
        assertEquals(TourPhase.Off, TourFlow.skip(TourPhase.Off))
    }

    @Test
    fun aTourOfTwoHasTwoStopsAndTheDotsShowTwo() {
        val plain = TourFlow.start(TourPlan.stops(false, false)) as TourPhase.On
        assertEquals(2, plain.state.count)
        val second = TourFlow.next(plain) as TourPhase.On
        assertTrue(second.state.isLast)
        assertEquals(TourStop.VAULT, second.state.stop)
        assertEquals(TourPhase.Off, TourFlow.next(second))
    }

    @Test
    fun aTourNeedsAStop() {
        assertTrue(runCatching { TourState(emptyList()) }.isFailure)
        assertTrue(runCatching { TourState(full, index = 9) }.isFailure)
    }

    @Test
    fun finishingOrSkippingMarksTheTourSeenAndTheCardGone() {
        val before = AppSettings()
        val after = TourFlow.ended(before)
        assertTrue(after.tourSeen)
        assertTrue(after.tourOfferDismissed)
        assertEquals(before.copy(tourSeen = true, tourOfferDismissed = true), after)
    }

    @Test
    fun closingTheCardOnlyClosesTheCard() {
        val after = TourFlow.cardClosed(AppSettings())
        assertTrue(after.tourOfferDismissed)
        assertFalse("the tour was not taken", after.tourSeen)
    }

    @Test
    fun replayingNeedsNoFlagAndChangesNothingUntilItEnds() {
        // The About row starts a tour whatever the flags say; ending it writes the same two flags again.
        val seen = AppSettings(tourSeen = true, tourOfferDismissed = true)
        assertTrue(TourFlow.start(full) is TourPhase.On)
        assertEquals(seen, TourFlow.ended(seen))
    }

    @Test
    fun aTourSurvivesARotation() {
        val phase = TourFlow.next(TourFlow.start(full))
        val back = TourFlow.restore(TourFlow.save(phase))
        assertEquals(phase, back)
        assertEquals(1, (back as TourPhase.On).state.index)
        assertEquals(full, back.state.stops)
    }

    @Test
    fun offIsSavedAsNothingAndReadsBackAsOff() {
        assertEquals(emptyList<Int>(), TourFlow.save(TourPhase.Off))
        assertEquals(TourPhase.Off, TourFlow.restore(emptyList()))
    }

    @Test
    fun aDamagedSavedTourIsOffAndNeverACrash() {
        assertEquals(TourPhase.Off, TourFlow.restore(listOf(0)))
        assertEquals(TourPhase.Off, TourFlow.restore(listOf(2, 0, 1)))
        assertEquals(TourPhase.Off, TourFlow.restore(listOf(-1, 0, 1)))
        assertEquals(TourPhase.Off, TourFlow.restore(listOf(0, 0, 9)))
        assertEquals(TourPhase.Off, TourFlow.restore(listOf(0, -3)))
    }

    @Test
    fun theSearchAndVaultTipsPointAtTheirScreensAndTheViewerTipsAtNothing() {
        assertEquals(TourTarget.SEARCH_TAB, tourTargetForStop(TourStop.SEARCH))
        assertEquals(TourTarget.VAULT_TOOL, tourTargetForStop(TourStop.VAULT))
        assertNull(tourTargetForStop(TourStop.LIFT))
        assertNull(tourTargetForStop(TourStop.ZOOM))
    }
}
