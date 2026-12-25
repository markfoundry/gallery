package com.markfoundry.gallery.convert

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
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
        val all = ConvertPlan.eligible(listOf(old, fresh, portrait), before, now, Allow(portraits = true), olderThanWeek = false)
        assertEquals(listOf(1L, 2L, 3L), all.items.map { it.id })
        assertEquals(12_000_000L, all.bytes)
        assertEquals(before, all.skipped)

        val strict = ConvertPlan.eligible(listOf(old, fresh, portrait), before, now, Allow(portraits = false), olderThanWeek = true)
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

    @Test
    fun aJpgGoesToTrashOnlyWhileItsHeicIsThere() {
        fun waiting(id: Long) = Entry(
            Planned(id, FileId("IMG_$id.jpg", "DCIM/Camera/", 4_000_000), 4000, 3000, 0, false), Step.REMAPPED,
            newId = id + 100, target = FileId("IMG_$id.heic", "DCIM/Camera/", 1_500_000),
        )
        val entries = listOf(waiting(1), waiting(2), waiting(3), waiting(4).copy(newId = null))
        // HEIC 101 is in the library, 102 was trashed (in Cleanup's review, say), 103 is gone; 4 has no HEIC id.
        val heics = mapOf(101L to false, 102L to true)
        val (trash, keep) = ConvertPlan.trashable(entries) { heics[it] }
        assertEquals(listOf(1L), trash.map { it.sourceId })
        assertEquals(listOf(2L, 3L, 4L), keep.map { it.sourceId })
    }

    private fun cand(id: Long, portrait: Boolean = false, ultraHdr: Boolean = false, extra: Boolean = false, odd: Boolean = false, ageDays: Int = 30) =
        Candidate(testItem(id, takenMs = now - ageDays * day, sizeBytes = 4_000_000), portrait, ultraHdr, extra, odd)

    @Test
    fun ultraHdrExtraImagesAndOddSizesAreChoicesThatChangeWhatIsEligible() {
        val plain = cand(1)
        val odd = cand(2, odd = true)
        val hdr = cand(3, ultraHdr = true)
        val extra = cand(4, extra = true)
        val hdrOdd = cand(5, ultraHdr = true, odd = true)
        val all = listOf(plain, odd, hdr, extra, hdrOdd)
        val hard = mapOf(SkipReason.MOTION_PHOTO to 3, SkipReason.ALREADY_SMALL to 4)

        // The defaults: odd sizes are trimmed, Ultra HDR and extra images stay.
        val d = ConvertPlan.eligible(all, hard, now, Allow(), olderThanWeek = false)
        assertEquals(listOf(1L, 2L), d.items.map { it.id })
        assertEquals(mapOf(SkipReason.MOTION_PHOTO to 3, SkipReason.ALREADY_SMALL to 4, SkipReason.ULTRA_HDR to 2, SkipReason.EXTRA_IMAGES to 1), d.skipped)
        assertEquals(3 + 4 + 3, d.stay)

        val hdrOn = ConvertPlan.eligible(all, hard, now, Allow(ultraHdr = true), olderThanWeek = false)
        assertEquals(listOf(1L, 2L, 3L, 5L), hdrOn.items.map { it.id })
        assertEquals(1, hdrOn.skipped[SkipReason.EXTRA_IMAGES])
        assertEquals(null, hdrOn.skipped[SkipReason.ULTRA_HDR])

        val extraOn = ConvertPlan.eligible(all, hard, now, Allow(extraImages = true), olderThanWeek = false)
        assertEquals(listOf(1L, 2L, 4L), extraOn.items.map { it.id })

        // Trimming off: the odd ones stay (the Ultra HDR one is allowed here, so odd is its only reason).
        val noTrim = ConvertPlan.eligible(all, hard, now, Allow(trimOdd = false, ultraHdr = true), olderThanWeek = false)
        assertEquals(listOf(1L, 3L), noTrim.items.map { it.id })
        assertEquals(2, noTrim.skipped[SkipReason.ODD_SIZE])
        assertEquals(1, noTrim.skipped[SkipReason.EXTRA_IMAGES])
        assertEquals(3 + 4 + 3, noTrim.stay)
    }

    @Test
    fun everyJpgIsEitherConvertedOrStayingExactlyOnceWhateverTheOptions() {
        val all = listOf(
            cand(1), cand(2, odd = true), cand(3, ultraHdr = true), cand(4, extra = true), cand(5, portrait = true),
            cand(6, ultraHdr = true, extra = true, odd = true, portrait = true, ageDays = 2),
        )
        val hard = mapOf(SkipReason.ALREADY_SMALL to 7, SkipReason.MOTION_PHOTO to 2)
        val jpgs = all.size + hard.values.sum()
        for (mask in 0 until 32) {
            val allow = Allow(portraits = mask and 1 != 0, ultraHdr = mask and 2 != 0, extraImages = mask and 4 != 0, trimOdd = mask and 8 != 0)
            val e = ConvertPlan.eligible(all, hard, now, allow, olderThanWeek = mask and 16 != 0)
            assertEquals("mask $mask", jpgs, e.items.size + e.stay)
            // Overlapping counts never undercount the photos that stay.
            assertTrue("mask $mask", e.skipped.values.sum() >= e.stay)
            assertEquals("mask $mask", e.items.sumOf { it.sizeBytes }, e.bytes)
        }
    }

    @Test
    fun theEligibleSetCountsTheChoicesOfItsOwnPhotosOnly() {
        val all = listOf(cand(1, odd = true), cand(2, ultraHdr = true), cand(3, extra = true, odd = true), cand(4, portrait = true), cand(5, odd = true, ageDays = 2))
        // Ultra HDR is off, extra images are off: their photos are not in the run, so the run loses nothing of theirs.
        val e = ConvertPlan.eligible(all, emptyMap(), now, Allow(), olderThanWeek = true)
        assertEquals(listOf(1L, 4L), e.items.map { it.id })
        assertEquals(ConvertPlan.ChoiceCounts(portraits = 1, ultraHdr = 0, extraImages = 0, oddSizes = 1), e.choices)
        // The screen's counts over every candidate stay as they were.
        assertEquals(ConvertPlan.ChoiceCounts(portraits = 1, ultraHdr = 1, extraImages = 1, oddSizes = 3), ConvertPlan.choiceCounts(all))
    }

    @Test
    fun theBytesLikeTheSamplesLeaveOutTheSmallerPhotos() {
        val big = Candidate(testItem(1, sizeBytes = 4_000_000), false)
        val small = Candidate(testItem(2, sizeBytes = 150_000), false)
        val e = ConvertPlan.eligible(listOf(big, small), emptyMap(), now, Allow(), olderThanWeek = false)
        assertEquals(4_150_000L, e.bytes)
        assertEquals(4_000_000L, e.bytesAtLeast(400_000))
        assertEquals(1, e.countAtLeast(400_000))
        assertEquals(4_150_000L, e.bytesAtLeast(0))
    }

    @Test
    fun theChoicesShowHowManyPhotosTheyWouldAdd() {
        val all = listOf(cand(1), cand(2, odd = true), cand(3, odd = true), cand(4, ultraHdr = true), cand(5, extra = true), cand(6, portrait = true), cand(7, ultraHdr = true, extra = true))
        assertEquals(ConvertPlan.ChoiceCounts(portraits = 1, ultraHdr = 2, extraImages = 2, oddSizes = 2), ConvertPlan.choiceCounts(all))
        assertEquals(ConvertPlan.ChoiceCounts(0, 0, 0, 0), ConvertPlan.choiceCounts(emptyList()))
    }

    @Test
    fun theRunsChoicesAreWhatTheConverterAllows() {
        val o = RunOptions(QualityPreset.HIGH, includePortraits = false, onlyOlderThanWeek = true, onlyWhileCharging = false, includeUltraHdr = true, includeExtraImages = false, trimOddSizes = true)
        assertEquals(Allow(portraits = false, ultraHdr = true, extraImages = false, trimOdd = true), o.allow)
        assertEquals(Allow(portraits = true, ultraHdr = true, extraImages = true, trimOdd = true), Allow.ALL)
        // The defaults of a new run.
        assertEquals(Allow(portraits = true, ultraHdr = false, extraImages = false, trimOdd = true), Allow())
    }
}
