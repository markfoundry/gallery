package com.markfoundry.gallery.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When a pass may forget stored photos (review 25 Dec, P0 3; review 1225b, P1 1). A photo that is still seen but
 * excluded (Trash, hidden album, Vault) is positive evidence and always goes. A photo that is in no list at all may be
 * deleted, may not have loaded, or may sit on a memory card that is out: owner decision 25 Dec, it is never forgotten
 * at once, whatever the access. It is due after the 30-day grace, and then goes only in amounts a normal deletion
 * explains, and never while storage People saw before is not mounted.
 */
class ForgetGuardTest {
    private val day = 86_400_000L
    private val t0 = 1_000 * day
    private val grace = ForgetGuard.PARTIAL_GRACE_MS

    private fun markers(ids: LongRange) = ids.associateWith { PhotoMarker(it, 1, 1) }

    private fun full(eligible: LongRange, alsoSeen: Set<Long> = emptySet(), volumes: Set<String>? = null) =
        LibraryView(eligible.reversed().map { ScanItem(it, 1) }, eligible.toSet() + alsoSeen, full = true, volumes = volumes)

    /** [view] seen at t0 (the timers start) and again once the grace is over. */
    private fun afterGrace(view: LibraryView, m: Map<Long, PhotoMarker>, forgetHeld: Boolean = false, known: Set<String> = emptySet()): ScanPlan {
        val first = ScanPlanner.plan(view, m, nowMs = t0, knownVolumes = known)
        return ScanPlanner.plan(view, m, first.missingSince, nowMs = t0 + grace, forgetHeld = forgetHeld, knownVolumes = first.volumes)
    }

    @Test
    fun anEmptyViewForgetsNothingAndStartsNoTimerEvenInATinyLibrary() {
        for (n in listOf(3L, 50L, 5_000L)) {
            val plan = ScanPlanner.plan(LibraryView(emptyList(), emptySet(), full = true), markers(1L..n), nowMs = t0)
            assertTrue("n=$n", plan.toForget.isEmpty())
            assertTrue("n=$n", plan.missingSince.isEmpty())
            assertNull(plan.hold)
        }
    }

    @Test
    fun anEmptyViewOnceTheGraceIsOverHoldsWhatIsDue() {
        val m = markers(1L..3L)
        // Photo 3 went missing in a real read; 30 days later a read comes back empty.
        val first = ScanPlanner.plan(full(1L..2L), m, nowMs = t0)
        val plan = ScanPlanner.plan(LibraryView(emptyList(), emptySet(), full = true), m, first.missingSince, nowMs = t0 + grace)
        assertTrue(plan.toForget.isEmpty())
        assertEquals(setOf(3L), plan.held)
        assertEquals(HoldReason.EMPTY_LIBRARY, plan.hold)
    }

    @Test
    fun aFailedLiveReadNextToAGoodTrashReadForgetsOnlyTheTrash() {
        // The live query gave no cursor (an empty list) but the Trash query answered: something is seen, yet the
        // library itself is not. 50 stored photos, 41..50 in the Trash.
        val view = LibraryView(emptyList(), (41L..50L).toSet(), full = true, anyLive = false)
        val plan = ScanPlanner.plan(view, markers(1L..50L), nowMs = t0)
        assertEquals((41L..50L).toSet(), plan.toForget)
        assertTrue("no timer starts on a failed read", plan.missingSince.isEmpty())
        assertNull(plan.hold)
    }

    @Test
    fun theViewKnowsWhetherTheLibraryItselfHadAnything() {
        val trashed = listOf(com.markfoundry.gallery.testItem(3))
        assertFalse(ScanRules.view(emptyList(), trashed, emptySet(), emptySet(), full = true).anyLive)
        assertTrue(ScanRules.view(listOf(com.markfoundry.gallery.testItem(1)), trashed, emptySet(), emptySet(), full = true).anyLive)
        assertEquals(setOf("external_primary"), ScanRules.view(emptyList(), trashed, emptySet(), emptySet(), true, setOf("external_primary")).volumes)
    }

    @Test
    fun withFullAccessAMissingPhotoIsNeverForgottenAtOnce() {
        val first = ScanPlanner.plan(full(2L..3L), markers(1L..3L), nowMs = t0)
        assertTrue(first.toForget.isEmpty())
        assertEquals(mapOf(1L to t0), first.missingSince)
        assertTrue(ScanPlanner.plan(full(2L..3L), markers(1L..3L), first.missingSince, nowMs = t0 + grace - 1).toForget.isEmpty())
    }

    @Test
    fun aPassThatWouldDropMoreThanHalfAboveTheFloorIsHeld() {
        // 300 stored, 100 still there: 200 vanished is over the floor and over half.
        val plan = afterGrace(full(1L..100L), markers(1L..300L))
        assertTrue(plan.toForget.isEmpty())
        assertEquals((101L..300L).toSet(), plan.held)
        assertEquals(HoldReason.TOO_MANY, plan.hold)
        assertEquals("timers kept while held", 200, plan.missingSince.size)
    }

    @Test
    fun aNormalDeletionIsForgottenOnceTheGraceIsOver() {
        // Under the floor: any share.
        assertEquals((1L..ForgetGuard.FLOOR.toLong()).toSet(), afterGrace(full(101L..120L), markers(1L..120L)).toForget)
        // Over the floor but under half.
        val big = afterGrace(full(401L..1000L), markers(1L..1000L))
        assertEquals(400, big.toForget.size)
        assertNull(big.hold)
        assertTrue(big.held.isEmpty())
        assertTrue(big.missingSince.isEmpty())
    }

    @Test
    fun photosStillSeenButExcludedAreForgottenInAnyNumber() {
        // The user hid an album holding all 300 photos: they are seen, so People drops them at once.
        val plan = ScanPlanner.plan(LibraryView(emptyList(), (1L..300L).toSet(), full = true), markers(1L..300L))
        assertEquals((1L..300L).toSet(), plan.toForget)
        assertNull(plan.hold)
    }

    @Test
    fun excludedPhotosGoAtOnceAndTheVanishedOnesAreHeldOnceDue() {
        // 1..10 trashed (seen), 11..300 vanished, 301..310 still there.
        val view = LibraryView((310L downTo 301L).map { ScanItem(it, 1) }, (1L..10L).toSet() + (301L..310L), full = true)
        val m = markers(1L..310L)
        assertEquals((1L..10L).toSet(), ScanPlanner.plan(view, m, nowMs = t0).toForget)
        val plan = afterGrace(view, m - (1L..10L).toSet())
        assertTrue(plan.toForget.isEmpty())
        assertEquals((11L..300L).toSet(), plan.held)
    }

    @Test
    fun forgettingHeldPhotosOnRequestReleasesThem() {
        val plan = afterGrace(full(1L..100L), markers(1L..300L), forgetHeld = true)
        assertEquals((101L..300L).toSet(), plan.toForget)
        assertNull(plan.hold)
    }

    @Test
    fun whileAMemoryCardIsOutNothingMissingIsEverForgotten() {
        val both = setOf("external_primary", "1234-5678")
        val m = markers(1L..10L)
        // First pass with the card in: People learns both volumes.
        val seen = ScanPlanner.plan(full(1L..10L, volumes = both), m, nowMs = t0)
        assertEquals(both, seen.volumes)
        // The card is out: its 3 photos (8..10) vanish, well under the floor.
        val out = full(1L..7L, volumes = setOf("external_primary"))
        var plan = ScanPlanner.plan(out, m, seen.missingSince, nowMs = t0, knownVolumes = seen.volumes)
        assertEquals("the card is still remembered", both, plan.volumes)
        // Many passes, long past the grace: held every time, nothing forgotten.
        for (d in listOf(31L, 60L, 400L)) {
            plan = ScanPlanner.plan(out, m, plan.missingSince, nowMs = t0 + d * day, knownVolumes = plan.volumes)
            assertTrue(plan.toForget.isEmpty())
            assertEquals(setOf(8L, 9L, 10L), plan.held)
            assertEquals(HoldReason.VOLUME_MISSING, plan.hold)
            assertEquals(both, plan.volumes)
        }
        // The card is back: nothing is missing, the hold and the timers clear.
        val back = ScanPlanner.plan(full(1L..10L, volumes = both), m, plan.missingSince, nowMs = t0 + 401 * day, knownVolumes = plan.volumes)
        assertNull(back.hold)
        assertTrue(back.toForget.isEmpty())
        assertTrue(back.missingSince.isEmpty())
        assertEquals(both, back.volumes)
    }

    @Test
    fun forgettingWhileACardIsOutLetsTheCardGo() {
        val both = setOf("external_primary", "1234-5678")
        val out = full(1L..7L, volumes = setOf("external_primary"))
        val m = markers(1L..10L)
        val forgot = afterGrace(out, m, forgetHeld = true, known = both)
        assertEquals(setOf(8L, 9L, 10L), forgot.toForget)
        assertEquals(setOf("external_primary"), forgot.volumes)
        // Later deletions from internal storage go through the usual guard again.
        val left = m - forgot.toForget
        assertNull(afterGrace(full(2L..7L, volumes = setOf("external_primary")), left, known = forgot.volumes).hold)
    }

    @Test
    fun aCardThatHeldNothingPeopleKeptIsLetGo() {
        val both = setOf("external_primary", "1234-5678")
        val plan = ScanPlanner.plan(full(1L..5L, volumes = setOf("external_primary")), markers(1L..5L), nowMs = t0, knownVolumes = both)
        assertEquals(setOf("external_primary"), plan.volumes)
    }

    @Test
    fun aPhoneWithOnlyInternalStorageKeepsTheUsualLimits() {
        val only = setOf("external_primary")
        val plan = afterGrace(full(101L..120L, volumes = only), markers(1L..120L), known = only)
        assertEquals(100, plan.toForget.size)
        assertNull(plan.hold)
        assertEquals(only, plan.volumes)
        // Volumes unknown (MediaStore would not say): only the grace and the usual limits apply, nothing is learnt.
        val unknown = afterGrace(full(101L..120L), markers(1L..120L), known = only)
        assertEquals(100, unknown.toForget.size)
        assertEquals(only, unknown.volumes)
    }

    @Test
    fun knownVolumesSurviveTheirTextForm() {
        val tables = InMemoryFaceTables()
        val store = FaceStore(tables, testCipher())
        assertTrue(store.knownVolumes.isEmpty())
        store.knownVolumes = setOf("external_primary", "1234-5678")
        assertEquals(setOf("external_primary", "1234-5678"), FaceStore(tables, testCipher()).knownVolumes)
        store.knownVolumes = emptySet()
        assertTrue(FaceStore(tables, testCipher()).knownVolumes.isEmpty())
    }

    @Test
    fun underPartialAccessAMissingPhotoGoesOnlyAfterTheGrace() {
        val t0 = 1_000 * day
        val m = markers(1L..3L)
        // Photos 2 and 3 are out of sight: deleted, or no longer selected.
        val view = LibraryView(listOf(ScanItem(1, 1)), setOf(1L), full = false)
        val first = ScanPlanner.plan(view, m, nowMs = t0)
        assertTrue(first.toForget.isEmpty())
        assertEquals(mapOf(2L to t0, 3L to t0), first.missingSince)
        val later = ScanPlanner.plan(view, m, first.missingSince, nowMs = t0 + ForgetGuard.PARTIAL_GRACE_MS - 1)
        assertTrue(later.toForget.isEmpty())
        assertEquals(first.missingSince, later.missingSince)
        val due = ScanPlanner.plan(view, m, first.missingSince, nowMs = t0 + ForgetGuard.PARTIAL_GRACE_MS)
        assertEquals(setOf(2L, 3L), due.toForget)
        assertTrue(due.missingSince.isEmpty())
    }

    @Test
    fun underPartialAccessAPhotoThatComesBackKeepsItsFacesAndLosesItsTimer() {
        val t0 = 1_000 * day
        val m = markers(1L..2L)
        val away = ScanPlanner.plan(LibraryView(listOf(ScanItem(1, 1)), setOf(1L), full = false), m, nowMs = t0)
        val back = ScanPlanner.plan(
            LibraryView(listOf(ScanItem(2, 1), ScanItem(1, 1)), setOf(1L, 2L), full = false), m, away.missingSince,
            nowMs = t0 + 40 * day,
        )
        assertTrue(back.toForget.isEmpty())
        assertTrue(back.missingSince.isEmpty())
    }

    @Test
    fun underPartialAccessAnEmptyViewStartsNoTimer() {
        val plan = ScanPlanner.plan(LibraryView(emptyList(), emptySet(), full = false), markers(1L..5L), nowMs = 10 * day)
        assertTrue(plan.toForget.isEmpty())
        assertTrue(plan.missingSince.isEmpty())
    }

    @Test
    fun switchingToSelectedPhotosGoesThroughTheSameGuard() {
        // 1,000 photos scanned with full access; the user then allows 20. After the grace 980 are due: held, not dropped.
        val t0 = 1_000 * day
        val view = LibraryView((20L downTo 1L).map { ScanItem(it, 1) }, (1L..20L).toSet(), full = false)
        val m = markers(1L..1000L)
        val start = ScanPlanner.plan(view, m, nowMs = t0)
        val due = ScanPlanner.plan(view, m, start.missingSince, nowMs = t0 + ForgetGuard.PARTIAL_GRACE_MS)
        assertTrue(due.toForget.isEmpty())
        assertEquals(980, due.held.size)
        assertEquals(HoldReason.TOO_MANY, due.hold)
        // Timers are kept while held, so the same photos stay due.
        assertEquals(980, due.missingSince.size)
    }

    @Test
    fun missingTimersSurviveTheirTextForm() {
        val m = mapOf(5L to 1_700_000_000_000L, 12L to 1L)
        assertEquals(m, FaceStore.decodeMissing(FaceStore.encodeMissing(m)))
        assertTrue(FaceStore.decodeMissing(null).isEmpty())
        assertEquals(mapOf(5L to 9L), FaceStore.decodeMissing("5:9,junk,7:,:3"))
    }
}
