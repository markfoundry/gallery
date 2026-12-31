package com.markfoundry.gallery.convert

import com.markfoundry.gallery.data.DateSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleSettleTest {
    private fun jpg(id: Long) = FileId("IMG_$id.jpg", "DCIM/Camera/", 3_000_000)
    private fun heic(id: Long) = FileId("IMG_$id.heic", "DCIM/Camera/", 1_400_000)
    private fun entry(id: Long, step: Step = Step.REMAPPED) = Entry(Planned(id, jpg(id), 4000, 3000, 0, false), step, newId = id + 100, target = heic(id))

    private class FakePort(val trashed: Map<Long, Boolean?>, val reverseWorks: Boolean = true) : SingleSettle.Port {
        val calls = ArrayList<String>()

        override fun inTrash(sourceId: Long) = trashed[sourceId]

        override fun reverse(change: IdChange): Boolean {
            calls += "reverse ${change.oldId}->${change.newId}"
            return reverseWorks
        }

        override fun keepDate(e: Entry, onJpg: Boolean) {
            calls += "date ${e.sourceId} onJpg=$onJpg"
        }

        override fun finish(sourceId: Long, fate: SingleSettle.Fate) {
            calls += "finish $sourceId $fate"
        }
    }

    @Test
    fun aJpgWhoseRowCouldNotBeReadStaysUndecided() {
        val port = object : SingleSettle.Port by FakePort(mapOf(2L to true)) {
            override fun inTrash(sourceId: Long): Boolean? = if (sourceId == 1L) throw IllegalStateException("provider restarting") else true
        }
        val out = SingleSettle.settle(listOf(entry(1), entry(2)), answered = true, port)
        // Not "gone" (which would end it as trashed) and not "declined" (which would move its stores back).
        assertEquals(listOf(1L), out.pending.map { it.sourceId })
        assertEquals(listOf(2L), out.trashed.map { it.sourceId })
        assertTrue(out.declined.isEmpty())
    }

    // --- the wait for the system's dialog

    @Test
    fun theWaitEndsAtOnceWhenEveryJpgIsWhereTheRequestWantedIt() {
        assertEquals(TrashWait.End.DONE, TrashWait(0).poll(10, allThere = true, answeredSinceAsked = false, cancelled = false))
    }

    @Test
    fun anAnswerSeenIsActedOnAFewSecondsLater() {
        val w = TrashWait(0)
        assertNull(w.poll(1_000, allThere = false, answeredSinceAsked = true, cancelled = false))
        assertNull(w.poll(3_999, allThere = false, answeredSinceAsked = true, cancelled = false))
        assertEquals(TrashWait.End.ANSWERED, w.poll(4_000, allThere = false, answeredSinceAsked = true, cancelled = false))
    }

    @Test
    fun noAnswerForTwoMinutesIsNotADecline() {
        // The phone slept with the dialog up: nothing is known, so the JPGs are left waiting, never settled as declined.
        val w = TrashWait(0)
        assertNull(w.poll(119_999, allThere = false, answeredSinceAsked = false, cancelled = false))
        assertEquals(TrashWait.End.WAITED_OUT, w.poll(120_000, allThere = false, answeredSinceAsked = false, cancelled = false))
    }

    @Test
    fun anAnswerThatCameJustBeforeTheLimitStillCountsAsAnswered() {
        val w = TrashWait(0)
        assertNull(w.poll(119_000, allThere = false, answeredSinceAsked = true, cancelled = false))
        assertEquals(TrashWait.End.ANSWERED, w.poll(120_000, allThere = false, answeredSinceAsked = true, cancelled = false))
    }

    @Test
    fun cancelStopsTheWaitButSaysNothingAboutTheAnswer() {
        assertEquals(TrashWait.End.CANCELLED, TrashWait(0).poll(500, allThere = false, answeredSinceAsked = false, cancelled = true))
        // Every JPG already in Trash is still done, cancelled or not.
        assertEquals(TrashWait.End.DONE, TrashWait(0).poll(500, allThere = true, answeredSinceAsked = false, cancelled = true))
    }

    @Test
    fun aRunWhoseScreenIsGoneAskedNothingAndLeavesTheJpgWithItsStores() {
        // No dialog exists, so no answer will ever come: waiting for one would leave the stores on the HEIC for good.
        assertTrue(TrashWait.End.NOT_ASKED.settlesAsAnswered)
        assertTrue(TrashWait.End.DONE.settlesAsAnswered)
        assertTrue(TrashWait.End.ANSWERED.settlesAsAnswered)
        assertFalse(TrashWait.End.WAITED_OUT.settlesAsAnswered)
        assertFalse(TrashWait.End.CANCELLED.settlesAsAnswered)
    }

    // --- what is done with each JPG

    @Test
    fun theFateOfAJpgFollowsTheLibraryAndWhetherTheDialogWasAnswered() {
        assertEquals(SingleSettle.Fate.TRASHED, SingleSettle.fateOf(true, answered = false))
        assertEquals(SingleSettle.Fate.TRASHED, SingleSettle.fateOf(true, answered = true))
        assertEquals(SingleSettle.Fate.GONE, SingleSettle.fateOf(null, answered = false))
        assertEquals(SingleSettle.Fate.DECLINED, SingleSettle.fateOf(false, answered = true))
        assertEquals(SingleSettle.Fate.PENDING, SingleSettle.fateOf(false, answered = false))
    }

    @Test
    fun aJpgInTrashIsDoneAndKeepsTheHeicsDate() {
        val port = FakePort(mapOf(1L to true))
        val out = SingleSettle.settle(listOf(entry(1)), answered = true, port = port)
        assertEquals(listOf("date 1 onJpg=false", "finish 1 TRASHED"), port.calls)
        assertEquals(1, out.trashed.size)
    }

    @Test
    fun aDeclinedTrashPutsTheStoresBackBeforeTheDateIsSet() {
        // The reversal moves a date override back onto the JPG: the HEIC's date must be set after it, never before.
        val port = FakePort(mapOf(1L to false))
        val out = SingleSettle.settle(listOf(entry(1)), answered = true, port = port)
        assertEquals(listOf("reverse 101->1", "date 1 onJpg=true", "finish 1 DECLINED"), port.calls)
        assertEquals(1, out.declined.size)
    }

    @Test
    fun aTimedOutWaitLeavesTheStoresOnTheHeicAndTouchesNothing() {
        // The dialog may still be up: an Allow later must find the albums, tags and dates already on the HEIC.
        val port = FakePort(mapOf(1L to false, 2L to false))
        val out = SingleSettle.settle(listOf(entry(1), entry(2)), answered = false, port = port)
        assertTrue(port.calls.isEmpty())
        assertEquals(2, out.pending.size)
        assertTrue(out.declined.isEmpty() && out.trashed.isEmpty() && out.stuck.isEmpty())
    }

    @Test
    fun aStoreThatCannotGiveThePhotoBackKeepsItUndecidedAndRecordsIt() {
        val port = FakePort(mapOf(1L to false), reverseWorks = false)
        val out = SingleSettle.settle(listOf(entry(1)), answered = true, port = port)
        // No date, no final line: the entry stays REMAPPED so a later settle tries again, and the run says so.
        assertEquals(listOf("reverse 101->1"), port.calls)
        assertEquals(1, out.stuck.size)
        assertTrue(out.declined.isEmpty())
    }

    @Test
    fun aJpgThatIsGoneForGoodLeavesTheHeicAsTheOnlyCopyWithItsStores() {
        val port = FakePort(mapOf(1L to null))
        val out = SingleSettle.settle(listOf(entry(1)), answered = false, port = port)
        assertEquals(listOf("date 1 onJpg=false", "finish 1 TRASHED"), port.calls)
        assertEquals(1, out.trashed.size)
    }

    @Test
    fun photosAreSettledOneByOneWhenTheAnswerSplitsThem() {
        val port = FakePort(mapOf(1L to true, 2L to false))
        val out = SingleSettle.settle(listOf(entry(1), entry(2)), answered = true, port = port)
        assertEquals(listOf(1L), out.trashed.map { it.sourceId })
        assertEquals(listOf(2L), out.declined.map { it.sourceId })
    }

    // --- the journal

    @Test
    fun theJournalIsKeptWhileAnyPhotoIsUndecidedOrHalfDone() {
        fun done(vararg steps: Step, fate: JpgFate = JpgFate.TRASH) = SingleSettle.journalDone(steps.mapIndexed { i, s -> entry(i + 1L, s) }, fate)
        assertTrue(done(Step.TRASHED, Step.KEPT, Step.TODO, Step.UNDONE))
        // A row made but not published, one published but not confirmed: their only record.
        assertFalse(done(Step.TRASHED, Step.INSERTED))
        assertFalse(done(Step.PUBLISHED))
        // A JPG still waiting for Trash.
        assertFalse(done(Step.TRASHED, Step.REMAPPED))
        // With the JPG kept on purpose nothing waits: REMAPPED is done.
        assertTrue(done(Step.REMAPPED, fate = JpgFate.KEEP))
        assertFalse(done(Step.INSERTED, fate = JpgFate.KEEP))
    }

    // --- dates

    @Test
    fun aConvertedPhotoKeepsTheOldFilesDateWhenItHasNoneOfItsOwn() {
        assertEquals(SingleDates.Keep(1_000, estimated = true), SingleDates.forConvert(DateSource.MODIFIED, 1_000, fileDated = true, onJpg = false))
        assertEquals(SingleDates.Keep(1_000, estimated = true), SingleDates.forConvert(DateSource.MODIFIED, 1_000, fileDated = true, onJpg = true))
        assertNull(SingleDates.forConvert(DateSource.MODIFIED, 0, fileDated = true, onJpg = true))
    }

    @Test
    fun aDateSetInPhotosMovesWithTheStoresOrIsKeptWhenTheJpgStays() {
        // Trashed: the stores carry it to the HEIC. Staying on the JPG: the stores stay too, so the HEIC needs it.
        assertNull(SingleDates.forConvert(DateSource.SET, 1_000, fileDated = false, onJpg = false))
        assertEquals(SingleDates.Keep(1_000, estimated = false), SingleDates.forConvert(DateSource.SET, 1_000, fileDated = false, onJpg = true))
        assertEquals(SingleDates.Keep(1_000, estimated = true), SingleDates.forConvert(DateSource.SET_ESTIMATE, 1_000, fileDated = false, onJpg = true))
        assertNull(SingleDates.forConvert(DateSource.TAKEN, 1_000, fileDated = false, onJpg = true))
    }

    @Test
    fun aCompressedCopyOnlyNeedsADateTheFileCannotCarry() {
        assertNull(SingleDates.forCopy(DateSource.TAKEN, 1_000, exifCarried = true))
        assertEquals(SingleDates.Keep(1_000, estimated = false), SingleDates.forCopy(DateSource.TAKEN, 1_000, exifCarried = false))
        // A name date is read from the copy's own name again: not a guess to record.
        assertNull(SingleDates.forCopy(DateSource.FILENAME, 1_000, exifCarried = false))
        // The file's times are a guess, marked as one.
        assertEquals(SingleDates.Keep(1_000, estimated = true), SingleDates.forCopy(DateSource.MODIFIED, 1_000, exifCarried = true))
        assertEquals(SingleDates.Keep(1_000, estimated = true), SingleDates.forCopy(DateSource.UNKNOWN, 1_000, exifCarried = false))
        assertNull(SingleDates.forCopy(DateSource.SET, 1_000, exifCarried = true))
        assertEquals(SingleDates.Keep(1_000, estimated = true), SingleDates.forCopy(DateSource.SET_ESTIMATE, 1_000, exifCarried = true))
        assertNull(SingleDates.forCopy(DateSource.MODIFIED, 0, exifCarried = false))
    }
}
