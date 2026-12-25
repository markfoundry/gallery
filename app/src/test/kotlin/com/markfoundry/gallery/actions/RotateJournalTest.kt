package com.markfoundry.gallery.actions

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The note an in-place rotate leaves before its first byte, and what it says about a photo the app died in (P2-5). */
class RotateJournalTest {
    private val dir = Files.createTempDirectory("journal").toFile()
    private val journal = RotateJournal(File(dir, "j"))
    private val uri = "content://media/external/images/media/42"

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun patch(offset: Long, old: Int, new: Int) = HeifRotate.Patch(offset, byteArrayOf(old.toByte()), byteArrayOf(new.toByte()))

    /** The thumbnail's irot byte, the picture's, then the Exif value, as a HEIC with separate irot properties writes them. */
    private val entry = RotateJournal.Entry(uri, 7_000, listOf(patch(100, 3, 2), patch(200, 3, 2), patch(300, 6, 3)))

    @Test
    fun anEntryComesBackAsItWasWritten() {
        journal.begin(entry)
        val back = journal.pending(uri)!!
        assertEquals(uri, back.uri)
        assertEquals(7_000, back.snapshotSize)
        assertEquals(3, back.patches.size)
        for ((a, b) in entry.patches.zip(back.patches)) {
            assertEquals(a.offset, b.offset)
            assertTrue(a.old.contentEquals(b.old))
            assertTrue(a.bytes.contentEquals(b.bytes))
        }
        assertEquals(emptyList<String>(), File(dir, "j").list()!!.filter { it.endsWith(".tmp") })
    }

    @Test
    fun endRemovesItAndAnotherPhotoHasItsOwn() {
        journal.begin(entry)
        journal.begin(RotateJournal.Entry("content://media/external/images/media/43", 1, listOf(patch(1, 0, 1))))
        journal.end(uri)
        assertNull(journal.pending(uri))
        assertNotNull(journal.pending("content://media/external/images/media/43"))
    }

    @Test
    fun aDamagedOrForeignJournalIsNothingAndGoesAway() {
        journal.begin(entry)
        val file = File(dir, "j").listFiles()!!.single()
        file.writeBytes(file.readBytes().copyOf(file.length().toInt() - 3))
        assertNull(journal.pending(uri))
        assertFalse(file.exists())
        journal.begin(entry)
        File(dir, "j").listFiles()!!.single().appendBytes(byteArrayOf(1))
        assertNull(journal.pending(uri))
    }

    @Test
    fun aJournalThatCannotBeKeptThrowsSoNothingIsWritten() {
        val blocked = File(dir, "file").apply { writeText("x") }
        try {
            RotateJournal(File(blocked, "sub")).begin(entry)
            fail("expected an IOException")
        } catch (_: IOException) {
        }
    }

    @Test
    fun aMonthOldJournalIsSweptWhenTheNextIsWritten() {
        journal.begin(entry)
        File(dir, "j").listFiles()!!.single().setLastModified(System.currentTimeMillis() - 31L * 24 * 3600 * 1000)
        journal.begin(RotateJournal.Entry("content://media/external/images/media/43", 1, listOf(patch(1, 0, 1))))
        assertNull(journal.pending(uri))
    }

    private fun verdict(vararg now: Int) = RotateJournal.verdict(entry, now.map { byteArrayOf(it.toByte()) })

    @Test
    fun everyRangeOldMeansItNeverStartedAndEveryRangeNewMeansItFinished() {
        assertEquals(RotateJournal.Verdict.Untouched, verdict(3, 3, 6))
        assertEquals(RotateJournal.Verdict.Finished, verdict(2, 2, 3))
    }

    @Test
    fun aThumbnailTurnedAndThePictureNotIsHalfAndGoesBackNewestFirst() {
        val v = verdict(2, 3, 6) as RotateJournal.Verdict.Half
        // Only the range that holds the new byte is written back, to its old byte.
        assertEquals(listOf(100L), v.restore.map { it.offset })
        assertEquals(3, v.restore.single().bytes[0].toInt())
        assertEquals(2, v.restore.single().old[0].toInt())
        // The picture turned too but the Exif value not: both go back, the later patch first.
        val w = verdict(2, 2, 6) as RotateJournal.Verdict.Half
        assertEquals(listOf(200L, 100L), w.restore.map { it.offset })
    }

    @Test
    fun aRangeThatMixesOldAndNewBytesIsHalfToo() {
        val twoBytes = RotateJournal.Entry(uri, 10, listOf(HeifRotate.Patch(5, byteArrayOf(1, 2), byteArrayOf(8, 9))))
        val v = RotateJournal.verdict(twoBytes, listOf(byteArrayOf(8, 2))) as RotateJournal.Verdict.Half
        assertEquals(5L, v.restore.single().offset)
        assertEquals(listOf<Byte>(1, 2), v.restore.single().bytes.toList())
    }

    @Test
    fun bytesThatAreNeitherAreSomeoneElsesAndAreLeftAlone() {
        assertEquals(RotateJournal.Verdict.Foreign, verdict(2, 9, 6))
        assertEquals(RotateJournal.Verdict.Foreign, RotateJournal.verdict(entry, listOf(ByteArray(1), ByteArray(1))))
        assertEquals(RotateJournal.Verdict.Foreign, RotateJournal.verdict(entry, listOf(ByteArray(0), ByteArray(0), ByteArray(0))))
    }
}
