package com.markfoundry.gallery.convert

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ConvertTextTest {
    private val en = Locale.UK

    @Test
    fun progressLine() {
        assertEquals("Converted 120 of 1,508, 310 MB smaller so far", ConvertText.progress(120, 1508, 310_000_000, en))
        assertEquals("Converted 0 of 3", ConvertText.progress(0, 3, 0, en))
    }

    @Test
    fun skippedReasonsMostFirst() {
        val counts = mapOf(SkipReason.ULTRA_HDR to 6, SkipReason.MOTION_PHOTO to 14, SkipReason.PORTRAIT to 6, SkipReason.ALREADY_SMALL to 2)
        assertEquals("14 Motion Photos, 6 Portraits, 6 Ultra HDR photos, 2 already small", ConvertText.reasons(counts))
        assertEquals("", ConvertText.reasons(emptyMap()))
    }

    @Test
    fun finalSummarySaysWhenTheSpaceComesBack() {
        val counts = mapOf(SkipReason.MOTION_PHOTO to 14, SkipReason.ULTRA_HDR to 14)
        assertEquals(
            "2.4 GB smaller once Trash empties. 1,480 converted, 28 skipped: 14 Motion Photos, 14 Ultra HDR photos.",
            ConvertText.summary(converted = 1480, savedBytes = 2_400_000_000, skipped = counts, failed = 0, locale = en),
        )
        assertEquals(
            "12 MB smaller once Trash empties. 3 converted, 1 couldn't be converted.",
            ConvertText.summary(converted = 3, savedBytes = 12_000_000, skipped = emptyMap(), failed = 1, locale = en),
        )
        assertEquals("Nothing was converted.", ConvertText.summary(0, 0, emptyMap(), 0, en))
    }

    @Test
    fun theEstimateLine() {
        assertEquals("About 3.4 GB", ConvertText.estimate(3_400_000_000, en))
        assertEquals("About 820 MB", ConvertText.estimate(820_000_000, en))
        assertEquals("1,508 JPGs, 6.6 GB", ConvertText.eligible(1508, 6_600_000_000, en))
        assertEquals("1 JPG, 4 MB", ConvertText.eligible(1, 4_000_000, en))
    }

    private fun runOf(vararg entries: Entry): RunState {
        val options = RunOptions(QualityPreset.HIGH, includePortraits = true, onlyOlderThanWeek = false, onlyWhileCharging = false)
        return RunState("r", 0, options, 70, entries.associateByTo(LinkedHashMap()) { it.sourceId }, ended = true)
    }

    private fun entry(id: Long, step: Step, reason: SkipReason? = null) = Entry(
        Planned(id, FileId("IMG_$id.jpg", "DCIM/Camera/", 4_000_000), 4000, 3000, 0, false), step,
        newId = if (step == Step.TRASHED || step == Step.REMAPPED) id + 100 else null,
        target = if (step == Step.TRASHED || step == Step.REMAPPED) FileId("IMG_$id.heic", "DCIM/Camera/", 1_500_000) else null,
        reason = reason,
    )

    @Test
    fun theEndOfARunInOneLine() {
        val done = runOf(entry(1, Step.TRASHED), entry(2, Step.TRASHED), entry(3, Step.KEPT, SkipReason.MOTION_PHOTO), entry(4, Step.KEPT, SkipReason.NOT_SAVED))
        assertEquals(
            "5 MB smaller once Trash empties. 2 converted, 1 skipped: 1 Motion Photo, 1 couldn't be converted.",
            ConvertText.ended(ConvertRun.End.DONE, done, en),
        )
        val waiting = runOf(entry(1, Step.TRASHED), entry(2, Step.REMAPPED), entry(3, Step.REMAPPED))
        assertEquals("2 HEICs are ready. Open Cleanup to move their JPGs to Trash.", ConvertText.ended(ConvertRun.End.DONE, waiting, en))
        assertEquals("Stopped: this phone is nearly full. Free some space, then resume in Cleanup.", ConvertText.ended(ConvertRun.End.NO_SPACE, done, en))
        assertEquals(
            "Stopped: your tags could not be read or saved, so nothing more was converted. Open Tags and choose Try again, then come back to Cleanup.",
            ConvertText.ended(ConvertRun.End.NOT_READY, done, en),
        )
        assertEquals(null, ConvertText.ended(ConvertRun.End.STOPPED, done, en))
        assertEquals(null, ConvertText.ended(ConvertRun.End.DONE, null, en))
        assertEquals(mapOf(SkipReason.MOTION_PHOTO to 1) to 1, ConvertText.keptCounts(done))
    }

    @Test
    fun undoAllThatCouldNotPutThingsBackSaysNothingWasDeletedAndWhatToDo() {
        assertEquals(
            "Undo all stopped: your tags could not be put back on the JPGs, so nothing was deleted. Open Tags and choose Try again, then Undo all again.",
            ConvertText.undoBlocked(listOf("albums", "tags")),
        )
        assertEquals(
            "Undo all stopped: albums, dates could not be put back on the JPGs, so nothing was deleted. Try Undo all again.",
            ConvertText.undoBlocked(listOf("albums", "dates")),
        )
        assertEquals("Its tags couldn't be moved to the HEIC, so the JPG stayed.", SkipReason.DATA_NOT_MOVED.why)
    }
}
