package com.markfoundry.gallery.ml.smart

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.ForgetGuard
import com.markfoundry.gallery.ml.HoldReason
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartPlannerTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun stored(item: MediaItem, hasVector: Boolean = true, unreadableAt: Long = 0, missingSince: Long = 0) =
        item.id to StoredMeta(SmartPlanner.key(item), hasVector, unreadableAt, missingSince)

    @Test
    fun newPhotosAndVideosAreEmbeddedNewestFirst() {
        val old = testItem(1, takenMs = 1_000)
        val video = testItem(2, takenMs = 3_000, isVideo = true)
        val newest = testItem(3, takenMs = 5_000)
        val plan = SmartPlanner.plan(SmartLibrary(listOf(old, newest, video)), emptyMap(), now)
        assertEquals(listOf(3L, 2L, 1L), plan.toEmbed.map { it.id })
        assertEquals(3, plan.total)
        assertEquals(0, plan.done)
    }

    @Test
    fun hiddenVaultTrashedAndOtherFilesAreNotEmbedded() {
        val shown = testItem(1)
        val hidden = testItem(2).copy(relativePath = "Pictures/Private/")
        val vault = testItem(3)
        val trashed = testItem(4).copy(expiresSec = 99)
        val audio = testItem(5).copy(mime = "audio/mpeg")
        val plan = SmartPlanner.plan(
            SmartLibrary(listOf(shown, hidden, vault, trashed, audio), hiddenAlbums = setOf("Pictures/Private/"), vaultIds = setOf(3L)),
            emptyMap(), now,
        )
        assertEquals(listOf(1L), plan.toEmbed.map { it.id })
    }

    @Test
    fun aCurrentVectorIsLeftAloneAndAnEditedFileIsRedone() {
        val a = testItem(1)
        val b = testItem(2)
        val edited = b.copy(modifiedSec = b.modifiedSec + 60, sizeBytes = b.sizeBytes + 10)
        val plan = SmartPlanner.plan(SmartLibrary(listOf(a, edited)), mapOf(stored(a), stored(b)), now)
        assertEquals(listOf(2L), plan.toEmbed.map { it.id })
        assertEquals(1, plan.done)
        assertTrue(plan.rekey.isEmpty() && plan.forget.isEmpty())
    }

    @Test
    fun aMovedOrRenamedFileKeepsItsVectorUnderItsNewKey() {
        val a = testItem(1)
        val moved = a.copy(relativePath = "Pictures/Trip/", name = "beach.jpg")
        val plan = SmartPlanner.plan(SmartLibrary(listOf(moved)), mapOf(stored(a)), now)
        assertTrue(plan.toEmbed.isEmpty())
        assertEquals(listOf(1L to SmartPlanner.key(moved)), plan.rekey)
    }

    @Test
    fun anIdThatNowNamesAnotherFileIsEmbeddedAgain() {
        // MediaStore rebuilt: id 1 is a different photo now (other size, name and folder).
        val before = testItem(1, name = "a.jpg", sizeBytes = 500)
        val other = testItem(1, name = "b.jpg", sizeBytes = 900).copy(relativePath = "Download/")
        val plan = SmartPlanner.plan(SmartLibrary(listOf(other)), mapOf(stored(before)), now)
        assertEquals(listOf(1L), plan.toEmbed.map { it.id })
    }

    @Test
    fun aRenumberedFileIsMatchedByNameFolderAndSizeAndMoved() {
        // MediaStore rebuilt: the same file came back as id 900.
        val before = testItem(1, name = "IMG_1.jpg", sizeBytes = 4321)
        val renumbered = before.copy(id = 900)
        val plan = SmartPlanner.plan(SmartLibrary(listOf(renumbered)), mapOf(stored(before)), now)
        assertTrue(plan.toEmbed.isEmpty())
        assertEquals(listOf(1L to SmartPlanner.key(renumbered)), plan.rekey)
        assertTrue(plan.forget.isEmpty())
        // Same name and folder but another size is another file.
        val resized = before.copy(id = 901, sizeBytes = 999)
        assertEquals(listOf(901L), SmartPlanner.plan(SmartLibrary(listOf(resized)), mapOf(stored(before)), now).toEmbed.map { it.id })
    }

    @Test
    fun anUnreadablePhotoIsRetriedAfterAMonthOrWhenItChanges() {
        val a = testItem(1)
        val fresh = mapOf(stored(a, hasVector = false, unreadableAt = now - 2 * day))
        assertTrue(SmartPlanner.plan(SmartLibrary(listOf(a)), fresh, now).toEmbed.isEmpty())
        val stale = mapOf(stored(a, hasVector = false, unreadableAt = now - SmartTuning.RETRY_UNREADABLE_MS))
        assertEquals(listOf(1L), SmartPlanner.plan(SmartLibrary(listOf(a)), stale, now).toEmbed.map { it.id })
        val changed = a.copy(modifiedSec = a.modifiedSec + 1)
        assertEquals(listOf(1L), SmartPlanner.plan(SmartLibrary(listOf(changed)), fresh, now).toEmbed.map { it.id })
    }

    @Test
    fun excludedPhotosAreForgottenAtOnce() {
        val a = testItem(1)
        val b = testItem(2)
        val c = testItem(3)
        val d = testItem(4)
        val lib = SmartLibrary(
            items = listOf(a, b.copy(relativePath = "Hidden/")),
            trashed = listOf(c.copy(expiresSec = 5)),
            hiddenAlbums = setOf("Hidden/"),
            vaultIds = setOf(4L),
        )
        val plan = SmartPlanner.plan(lib, mapOf(stored(a), stored(b), stored(c), stored(d)), now)
        assertEquals(setOf(2L, 3L, 4L), plan.forget)
        assertTrue(plan.missing.isEmpty())
    }

    @Test
    fun aVanishedPhotoGetsAMarkThenGoesAfterThirtyDays() {
        val a = testItem(1)
        val gone = testItem(2)
        val first = SmartPlanner.plan(SmartLibrary(listOf(a)), mapOf(stored(a), stored(gone)), now)
        assertTrue(first.forget.isEmpty())
        assertEquals(mapOf(2L to now), first.missing)
        val later = mapOf(stored(a), stored(gone, missingSince = now))
        assertTrue(SmartPlanner.plan(SmartLibrary(listOf(a)), later, now + 29 * day).forget.isEmpty())
        val due = SmartPlanner.plan(SmartLibrary(listOf(a)), later, now + ForgetGuard.PARTIAL_GRACE_MS)
        assertEquals(setOf(2L), due.forget)
        assertTrue(due.missing.isEmpty())
    }

    @Test
    fun aPhotoThatComesBackLosesItsMark() {
        val a = testItem(1)
        val plan = SmartPlanner.plan(SmartLibrary(listOf(a)), mapOf(stored(a, missingSince = now - day)), now)
        assertEquals(mapOf(1L to 0L), plan.missing)
        assertTrue(plan.toEmbed.isEmpty())
    }

    @Test
    fun aReadThatSawNothingForgetsNothingAndStartsNoTimer() {
        val a = testItem(1)
        val b = testItem(2, takenMs = 7)
        val old = now - ForgetGuard.PARTIAL_GRACE_MS - day
        val plan = SmartPlanner.plan(SmartLibrary(emptyList()), mapOf(stored(a, missingSince = old), stored(b)), now)
        assertTrue(plan.forget.isEmpty())
        assertTrue(plan.missing.isEmpty())
        assertEquals(HoldReason.EMPTY_LIBRARY, plan.hold)
    }

    @Test
    fun tooManyVanishingAtOnceAreHeld() {
        val keep = (1..100).map { testItem(it.toLong()) }
        val gone = (101..400).map { testItem(it.toLong()) }
        val old = now - ForgetGuard.PARTIAL_GRACE_MS
        val store = keep.associate { stored(it) } + gone.associate { stored(it, missingSince = old) }
        val plan = SmartPlanner.plan(SmartLibrary(keep), store, now)
        assertEquals(HoldReason.TOO_MANY, plan.hold)
        assertTrue(plan.forget.isEmpty())
        assertNull(SmartPlanner.plan(SmartLibrary(keep + gone.drop(150)), store, now).hold)
    }

    @Test
    fun thePrintFollowsTheSameFileRule() {
        assertEquals(SmartPlanner.print("IMG_1.jpg", "DCIM/Camera/"), SmartPlanner.print("IMG_1.jpg", "dcim/camera/"))
        assertNotEquals(SmartPlanner.print("IMG_1.jpg", "DCIM/Camera/"), SmartPlanner.print("img_1.jpg", "DCIM/Camera/"))
        // The separator keeps "ab" + "c/" apart from "a" + "bc/".
        assertNotEquals(SmartPlanner.print("ab", "c/"), SmartPlanner.print("a", "bc/"))
    }
}
