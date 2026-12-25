package com.markfoundry.gallery.convert

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConvertJournalTest {
    private fun dir(): File = Files.createTempDirectory("journal").toFile()

    private fun planned(id: Long) = Planned(id, FileId("IMG_$id.jpg", "DCIM/Camera/", 4_000_000L + id), width = 4000, height = 3000, takenMs = 1_700_000_000_000L, favorite = id % 2 == 0L)

    private fun options() = RunOptions(QualityPreset.HIGH, includePortraits = true, onlyOlderThanWeek = false, onlyWhileCharging = true)

    private fun heic(id: Long) = FileId("IMG_$id.heic", "DCIM/Camera/", 1_800_000L + id)

    @Test
    fun aRunIsFoldedFromItsEvents() {
        val j = ConvertJournal(File(dir(), "journal.jsonl"))
        j.begin("r1", 1_000, options(), listOf(planned(1), planned(2), planned(3)))
        j.quality(75)
        j.inserted(1, newId = 101)
        j.published(1, newId = 101, file = heic(1), version = 55)
        j.remapped(1)
        j.trashed(1)
        j.inserted(2, newId = 102)
        j.kept(3, SkipReason.MOTION_PHOTO)
        val run = ConvertJournal(j.file).load()!!
        assertEquals("r1", run.id)
        assertEquals(75, run.quality)
        assertEquals(options(), run.options)
        assertEquals(Step.TRASHED, run.entries.getValue(1).step)
        assertEquals(heic(1), run.entries.getValue(1).target)
        assertEquals(101L, run.entries.getValue(1).newId)
        assertEquals(55L, run.entries.getValue(1).version)
        assertEquals(Step.INSERTED, run.entries.getValue(2).step)
        assertEquals(Step.KEPT, run.entries.getValue(3).step)
        assertEquals(SkipReason.MOTION_PHOTO, run.entries.getValue(3).reason)
        assertEquals(listOf(3L, 2L, 1L).sorted(), run.entries.keys.sorted())
        assertEquals(planned(2), run.entries.getValue(2).planned)
        assertEquals(false, run.ended)
    }

    @Test
    fun theChoicesOfARunSurviveTheJournalAndItsCompaction() {
        val o = RunOptions(QualityPreset.SMALLER, includePortraits = false, onlyOlderThanWeek = true, onlyWhileCharging = true, includeUltraHdr = true, includeExtraImages = true, trimOddSizes = false)
        val j = ConvertJournal(File(dir(), "journal.jsonl"))
        j.begin("r1", 1_000, o, listOf(planned(1)))
        assertEquals(o, ConvertJournal(j.file).load()!!.options)
        j.ended(5, cancelled = false)
        j.compact()
        assertEquals(o, ConvertJournal(j.file).load()!!.options)
    }

    @Test
    fun aJournalFromBeforeTheChoicesReadsAsTheOldBehaviour() {
        // Written by the version that trimmed nothing and skipped every Ultra HDR photo.
        val f = File(dir(), "journal.jsonl")
        f.writeText("{\"e\":\"run\",\"run\":\"old\",\"at\":1,\"preset\":\"HIGH\",\"portraits\":true,\"older\":false,\"charging\":true}\n" +
            "{\"e\":\"plan\",\"id\":1,\"name\":\"IMG_1.jpg\",\"path\":\"DCIM/Camera/\",\"size\":4000001,\"w\":4000,\"h\":3000,\"taken\":0,\"fav\":false}\n")
        val o = ConvertJournal(f).load()!!.options
        assertEquals(RunOptions(QualityPreset.HIGH, true, false, true, includeUltraHdr = false, includeExtraImages = false, trimOddSizes = false), o)
    }

    @Test
    fun aDamagedOrHalfWrittenLineIsIgnored() {
        val j = ConvertJournal(File(dir(), "journal.jsonl"))
        j.begin("r1", 1_000, options(), listOf(planned(1)))
        j.inserted(1, newId = 101)
        j.file.appendText("{\"e\":\"pub\",\"id\":1,\"new\":10") // the crash cut this line
        val run = ConvertJournal(j.file).load()!!
        assertEquals(Step.INSERTED, run.entries.getValue(1).step)
        // Appending after a cut line still works: the next event starts on a new line.
        val again = ConvertJournal(j.file)
        again.published(1, newId = 101, file = heic(1), version = 5)
        assertEquals(Step.PUBLISHED, again.load()!!.entries.getValue(1).step)
    }

    @Test
    fun noFileOrNoRunLineIsNoRun() {
        assertNull(ConvertJournal(File(dir(), "none.jsonl")).load())
        val f = File(dir(), "j.jsonl").apply { writeText("garbage\n") }
        assertNull(ConvertJournal(f).load())
    }

    @Test
    fun recoveryRollsBackHalfMadeHeicsAndLeavesFinishedOnesWaiting() {
        val j = ConvertJournal(File(dir(), "journal.jsonl"))
        j.begin("r1", 1_000, options(), (1L..6L).map(::planned))
        j.inserted(1, 101) // crashed while writing bytes
        j.inserted(2, 102); j.published(2, 102, heic(2), 5) // crashed before the remap finished
        j.inserted(3, 103); j.published(3, 103, heic(3), 5); j.remapped(3) // waiting for its trash
        j.inserted(4, 104); j.published(4, 104, heic(4), 5); j.remapped(4); j.trashed(4) // done
        j.kept(5, SkipReason.ULTRA_HDR)
        val plan = ConvertJournal.recovery(j.load()!!)
        assertEquals(listOf(Recovery.DeleteRow(1, 101), Recovery.UndoRemapAndDelete(2, 102)), plan)
        val run = j.load()!!
        assertEquals(listOf(3L), run.waitingForTrash().map { it.sourceId })
        assertEquals(listOf(6L), run.todo().map { it.sourceId })
        assertEquals(listOf(4L), run.converted().map { it.sourceId })
    }

    @Test
    fun aRolledBackPhotoIsToDoAgainAndUndoneOnesAreNotConvertedAnyMore() {
        val j = ConvertJournal(File(dir(), "journal.jsonl"))
        j.begin("r1", 1_000, options(), listOf(planned(1), planned(2)))
        j.inserted(1, 101); j.dropped(1)
        j.inserted(2, 102); j.published(2, 102, heic(2), 5); j.remapped(2); j.trashed(2); j.undone(2)
        val run = j.load()!!
        assertEquals(listOf(1L), run.todo().map { it.sourceId })
        assertTrue(run.converted().isEmpty())
        assertEquals(Step.UNDONE, run.entries.getValue(2).step)
        assertTrue(ConvertJournal.recovery(run).isEmpty())
    }

    @Test
    fun compactionKeepsTheStateInOneLinePerPhoto() {
        val j = ConvertJournal(File(dir(), "journal.jsonl"))
        j.begin("r1", 1_000, options(), (1L..3L).map(::planned))
        j.quality(70)
        j.inserted(1, 101); j.published(1, 101, heic(1), 5); j.remapped(1); j.trashed(1)
        j.kept(2, SkipReason.PORTRAIT)
        j.ended(2_000, cancelled = false)
        val before = j.load()!!
        j.compact()
        val after = j.load()!!
        assertEquals(before.entries, after.entries)
        assertEquals(before.quality, after.quality)
        assertEquals(true, after.ended)
        assertEquals(1 + 3 + 2, j.file.readLines().count { it.isNotBlank() }) // run, three photos, quality, end
    }

    @Test
    fun theJpgThatWasReallyMovedIsRecordedAndSurvivesCompaction() {
        val edited = FileId("IMG_1.jpg", "DCIM/Camera/", 3_500_000)
        val j = ConvertJournal(File(dir(), "journal.jsonl"))
        j.begin("r1", 1_000, options(), (1L..2L).map(::planned))
        j.inserted(1, 101); j.published(1, 101, heic(1), 5, from = edited)
        j.inserted(2, 102); j.published(2, 102, heic(2), 5)
        val run = j.load()!!
        // Edited since the run was planned: the stores were told the edited file, and so is every reversal.
        assertEquals(edited, run.entries.getValue(1).jpg)
        assertEquals(IdChange(1, 101, edited, heic(1)), run.entries.getValue(1).remapChange())
        // A journal without the record (an older one) reads as the planned file.
        assertEquals(planned(2).file, run.entries.getValue(2).jpg)
        assertEquals(IdChange(2, 102, planned(2).file, heic(2)), run.entries.getValue(2).remapChange())
        j.remapped(1); j.remapped(2)
        j.ended(2_000, cancelled = false)
        j.compact()
        assertEquals(run.entries.getValue(1).copy(step = Step.REMAPPED), j.load()!!.entries.getValue(1))
        assertEquals(edited, j.load()!!.entries.getValue(1).jpg)
    }

    @Test
    fun theSavedBytesCountOnlyTrashedJpgs() {
        val j = ConvertJournal(File(dir(), "journal.jsonl"))
        j.begin("r1", 1_000, options(), (1L..3L).map(::planned))
        j.inserted(1, 101); j.published(1, 101, heic(1), 5); j.remapped(1); j.trashed(1)
        j.inserted(2, 102); j.published(2, 102, heic(2), 5); j.remapped(2)
        val run = j.load()!!
        assertEquals(planned(1).file.size - heic(1).size, run.savedBytes())
    }
}
