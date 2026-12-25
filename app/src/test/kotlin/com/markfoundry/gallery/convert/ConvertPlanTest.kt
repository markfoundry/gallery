package com.markfoundry.gallery.convert

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ConvertPlanTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    @Test
    fun onlyLibraryJpgsAreConsidered() {
        val items = listOf(
            testItem(1),
            testItem(2).copy(mime = "image/png"),
            testItem(3, isVideo = true),
            testItem(4).copy(mime = "IMAGE/JPEG"),
        )
        assertEquals(listOf(1L, 4L), ConvertPlan.jpgs(items).map { it.id })
    }

    @Test
    fun theOptionsApplyWithoutReadingFilesAgain() {
        val old = Candidate(testItem(1, takenMs = now - 30 * day, sizeBytes = 4_000_000), portrait = false)
        val fresh = Candidate(testItem(2, takenMs = now - 2 * day, sizeBytes = 3_000_000), portrait = false)
        val portrait = Candidate(testItem(3, takenMs = now - 30 * day, sizeBytes = 5_000_000), portrait = true)
        val before = mapOf(SkipReason.MOTION_PHOTO to 4, SkipReason.PORTRAIT to 1)
        val all = ConvertPlan.eligible(listOf(old, fresh, portrait), before, now, portraits = true, olderThanWeek = false)
        assertEquals(listOf(1L, 2L, 3L), all.items.map { it.id })
        assertEquals(12_000_000L, all.bytes)
        assertEquals(before, all.skipped)

        val strict = ConvertPlan.eligible(listOf(old, fresh, portrait), before, now, portraits = false, olderThanWeek = true)
        assertEquals(listOf(1L), strict.items.map { it.id })
        assertEquals(4_000_000L, strict.bytes)
        assertEquals(mapOf(SkipReason.MOTION_PHOTO to 4, SkipReason.PORTRAIT to 2, SkipReason.TOO_RECENT to 1), strict.skipped)
    }

    @Test
    fun theJournalKeepsTheCameraDateOnly() {
        val taken = testItem(7, takenMs = now).copy(favorite = true, relativePath = "DCIM/Camera/")
        val p = ConvertPlan.planned(taken)
        assertEquals(Planned(7, FileId("IMG_7.jpg", "DCIM/Camera/", 7_000), 4000, 3000, now, favorite = true), p)
        // A date set in Photos is moved by the remap; it must not become the HEIC's DATE_TAKEN.
        assertEquals(0L, ConvertPlan.planned(taken.copy(dateSource = DateSource.SET)).takenMs)
        assertEquals(0L, ConvertPlan.planned(taken.copy(dateSource = DateSource.FILENAME)).takenMs)
    }

    @Test
    fun aJournalEntryBecomesTheItemTheSystemDialogsTake() {
        val p = Planned(7, FileId("IMG_7.jpg", "DCIM/Camera/", 7_000), 4000, 3000, now, favorite = true)
        val item = ConvertPlan.itemOf(p)
        assertEquals(7L, item.id)
        assertEquals("image/jpeg", item.mime)
        assertEquals("DCIM/Camera/", item.relativePath)
        assertEquals(ConvertPlan.planned(item).copy(takenMs = now), p)
    }

    @Test
    fun theFingerprintChangesWithTheLibrary() {
        val a = listOf(testItem(1), testItem(2))
        assertEquals(ConvertPlan.fingerprint(a), ConvertPlan.fingerprint(listOf(testItem(1), testItem(2))))
        assertNotEquals(ConvertPlan.fingerprint(a), ConvertPlan.fingerprint(listOf(testItem(1))))
        assertNotEquals(ConvertPlan.fingerprint(a), ConvertPlan.fingerprint(listOf(testItem(1), testItem(2).copy(sizeBytes = 9))))
    }
}
