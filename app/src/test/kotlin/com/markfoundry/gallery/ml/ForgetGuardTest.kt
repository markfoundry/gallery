package com.markfoundry.gallery.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When a pass may forget stored photos (review 25 Dec, P0 3). A photo that is still seen but excluded (Trash, hidden
 * album, Vault) is positive evidence and always goes. A photo that is in no list at all may be deleted or may just not
 * have loaded, so those go only in amounts a normal deletion explains.
 */
class ForgetGuardTest {
    private val day = 86_400_000L

    private fun markers(ids: LongRange) = ids.associateWith { PhotoMarker(it, 1, 1) }

    private fun full(eligible: LongRange, alsoSeen: Set<Long> = emptySet()) =
        LibraryView(eligible.reversed().map { ScanItem(it, 1) }, eligible.toSet() + alsoSeen, full = true)

    @Test
    fun anEmptyViewForgetsNothingEvenInATinyLibrary() {
        for (n in listOf(3L, 50L, 5_000L)) {
            val plan = ScanPlanner.plan(LibraryView(emptyList(), emptySet(), full = true), markers(1L..n))
            assertTrue("n=$n", plan.toForget.isEmpty())
            assertEquals(n.toInt(), plan.held.size)
            assertEquals(HoldReason.EMPTY_LIBRARY, plan.hold)
        }
    }

    @Test
    fun aFailedLiveReadNextToAGoodTrashReadForgetsOnlyTheTrash() {
        // The live query gave no cursor (an empty list) but the Trash query answered: something is seen, yet the
        // library itself is not. 50 stored photos, 41..50 in the Trash.
        val view = LibraryView(emptyList(), (41L..50L).toSet(), full = true, anyLive = false)
        val plan = ScanPlanner.plan(view, markers(1L..50L))
        assertEquals((41L..50L).toSet(), plan.toForget)
        assertEquals((1L..40L).toSet(), plan.held)
        assertEquals(HoldReason.EMPTY_LIBRARY, plan.hold)
    }

    @Test
    fun theViewKnowsWhetherTheLibraryItselfHadAnything() {
        val trashed = listOf(com.markfoundry.gallery.testItem(3))
        assertFalse(ScanRules.view(emptyList(), trashed, emptySet(), emptySet(), full = true).anyLive)
        assertTrue(ScanRules.view(listOf(com.markfoundry.gallery.testItem(1)), trashed, emptySet(), emptySet(), full = true).anyLive)
    }

    @Test
    fun aPassThatWouldDropMoreThanHalfAboveTheFloorIsHeld() {
        // 300 stored, 100 still there: 200 vanished is over the floor and over half.
        val plan = ScanPlanner.plan(full(1L..100L), markers(1L..300L))
        assertTrue(plan.toForget.isEmpty())
        assertEquals((101L..300L).toSet(), plan.held)
        assertEquals(HoldReason.TOO_MANY, plan.hold)
    }

    @Test
    fun aNormalDeletionIsForgottenAtOnce() {
        // Under the floor: any share.
        assertEquals((1L..ForgetGuard.FLOOR.toLong()).toSet(), ScanPlanner.plan(full(101L..120L), markers(1L..120L)).toForget)
        // Over the floor but under half.
        val big = ScanPlanner.plan(full(401L..1000L), markers(1L..1000L))
        assertEquals(400, big.toForget.size)
        assertNull(big.hold)
        assertTrue(big.held.isEmpty())
    }

    @Test
    fun photosStillSeenButExcludedAreForgottenInAnyNumber() {
        // The user hid an album holding all 300 photos: they are seen, so People drops them at once.
        val plan = ScanPlanner.plan(LibraryView(emptyList(), (1L..300L).toSet(), full = true), markers(1L..300L))
        assertEquals((1L..300L).toSet(), plan.toForget)
        assertNull(plan.hold)
    }

    @Test
    fun excludedPhotosGoEvenWhenTheVanishedOnesAreHeld() {
        // 1..10 trashed (seen), 11..300 vanished, 301..310 still there.
        val view = LibraryView((310L downTo 301L).map { ScanItem(it, 1) }, (1L..10L).toSet() + (301L..310L), full = true)
        val plan = ScanPlanner.plan(view, markers(1L..310L))
        assertEquals((1L..10L).toSet(), plan.toForget)
        assertEquals((11L..300L).toSet(), plan.held)
    }

    @Test
    fun forgettingHeldPhotosOnRequestReleasesThem() {
        val plan = ScanPlanner.plan(full(1L..100L), markers(1L..300L), forgetHeld = true)
        assertEquals((101L..300L).toSet(), plan.toForget)
        assertNull(plan.hold)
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
