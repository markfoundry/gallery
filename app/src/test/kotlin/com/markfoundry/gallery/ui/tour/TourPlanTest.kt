package com.markfoundry.gallery.ui.tour

import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Page
import com.markfoundry.gallery.ui.Route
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

    private val smartOn = AppSettings(smartSearchEnabled = true)

    private fun stopsNow(
        settings: AppSettings = smartOn,
        allowed: Set<CatalogModel> = emptySet(),
        here: Set<CatalogModel> = emptySet(),
        asked: MutableList<String> = mutableListOf(),
    ) = TourPlan.stopsNow(
        settings,
        consented = { it in allowed },
        onDisk = { asked += it.id; it in here },
    )

    @Test
    fun theLiftNeedsTheCutoutModelOnThePhoneTheSearchTipOnlyThatItIsOnItsWay() {
        val lift = TourStop.LIFT
        assertTrue(lift in stopsNow(here = setOf(ModelCatalog.CUTOUT)))
        assertFalse("allowed and still downloading: the gesture would do nothing", lift in stopsNow(allowed = setOf(ModelCatalog.CUTOUT)))
        assertFalse(lift in stopsNow())
        val search = TourStop.SEARCH
        assertTrue(search in stopsNow(allowed = setOf(ModelCatalog.CLIP)))
        assertTrue(search in stopsNow(here = setOf(ModelCatalog.CLIP)))
        assertFalse(search in stopsNow())
    }

    @Test
    fun theSearchTipNeedsSmartSearchOn() {
        val clip = setOf(ModelCatalog.CLIP)
        assertTrue(TourStop.SEARCH in stopsNow(smartOn, allowed = clip))
        assertFalse("the person turned it off", TourStop.SEARCH in stopsNow(AppSettings(smartSearchEnabled = false), allowed = clip, here = clip))
    }

    @Test
    fun theFilesOfAnAllowedModelAreNeverOpenedAndNoneAreForAHiddenTip() {
        // Opening a model's files hashes them (155 MB for Smart search): only a model that is not allowed is looked for.
        val asked = mutableListOf<String>()
        stopsNow(allowed = setOf(ModelCatalog.CLIP), asked = asked)
        assertEquals("the search model is allowed; the cutout model is looked for", listOf(ModelCatalog.CUTOUT.id), asked)
        asked.clear()
        stopsNow(AppSettings(smartSearchEnabled = false), asked = asked)
        assertEquals("only the cutout model is looked for with Smart search off", listOf(ModelCatalog.CUTOUT.id), asked)
    }

    @Test
    fun theTourTakesBackOnlyWhileItIsOn() {
        // A handler that is registered and switched off still sits in the order of handlers; one that exists only while a tour is on is the newest then.
        val source = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/tour/Tour.kt").readText()
        assertTrue(source.contains("if (on != null) BackHandler(onBack = onSkip)"))
        assertFalse(source.contains("BackHandler(enabled"))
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

    @Test
    fun theLastTipOffersDoneAndNotSkip() {
        val stops = listOf(TourStop.ZOOM, TourStop.VAULT)
        assertTrue(TourFlow.offersSkip(TourState(stops, index = 0)))
        assertFalse(TourFlow.offersSkip(TourState(stops, index = 1)))
        // One tip is the last tip as well.
        assertFalse(TourFlow.offersSkip(TourState(listOf(TourStop.ZOOM))))
    }

    @Test
    fun aTourStartedInSettingsComesBackToThePageItStartedFrom() {
        // Settings keeps its pages inside one route, so the page comes from Settings and the route says only that it was Settings.
        assertEquals(Route.SETTINGS, TourFlow.returnTo(Route.SETTINGS, Page.HOME.key))
        assertEquals("settings/about", TourFlow.returnTo(Route.SETTINGS, Page.ABOUT.key))
        assertEquals("settings/privacy", TourFlow.returnTo(Route.SETTINGS_PAGE, Page.PRIVACY.key))
        // No page known: the home screen, not a made-up page.
        assertEquals(Route.SETTINGS, TourFlow.returnTo(Route.SETTINGS, null))
        assertEquals(Route.SETTINGS, TourFlow.returnTo(Route.SETTINGS_PAGE, null))
    }

    @Test
    fun aTourStartedAnywhereElseGoesBackNowhere() {
        assertNull(TourFlow.returnTo(Route.PHOTOS, null))
        assertNull(TourFlow.returnTo(Route.PHOTOS, Page.ABOUT.key))
        assertNull(TourFlow.returnTo(Route.ALBUMS, null))
        assertNull(TourFlow.returnTo(null, null))
    }

    @Test
    fun theSkipButtonKeepsItsPlaceOnTheLastTipSoTheDotsStayPut() {
        // Not a layout test (there is no UI test here): the card must not drop Skip from its row when it is not offered.
        val card = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/tour/CoachMark.kt").readText()
        assertFalse("Skip left out of the row", card.contains(Regex("""if \(TourFlow\.offersSkip\(state\)\)\s*TextButton""")))
        assertTrue(card.contains("enabled = skip") && card.contains("alpha(0f)"))
    }
}
