package com.markfoundry.gallery.data

import com.markfoundry.gallery.testItem
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dates the user set (owner decision 7: kept by the app only, never written to the file). */
class DateOverridesTest {
    /** Writes run on the caller's thread, so the test needs no polling. */
    private val now = Executor { it.run() }
    private val dir: File = Files.createTempDirectory("date-overrides").toFile()
    private val file = File(dir, DateOverrideStore.FILE_NAME)

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun store() = DateOverrideStore.at(file, now)

    private val a = testItem(1, name = "IMG_1.jpg", sizeBytes = 1_000)
    private val b = testItem(2, name = "IMG_2.jpg", sizeBytes = 2_000)

    private fun DateOverrides.of(item: MediaItem) = millisFor(item.id, item.relativePath, item.name, item.sizeBytes)

    @Test
    fun aSetDateIsSavedAndReadBackOnTheNextStart() {
        val s = store()
        assertTrue(s.flow.value.isEmpty)
        s.set(listOf(a to 1_500_000_000_000L, b to 1_400_000_000_000L))
        assertEquals(1_500_000_000_000L, s.flow.value.of(a))

        val reloaded = store().flow.value
        assertEquals(1_500_000_000_000L, reloaded.of(a))
        assertEquals(1_400_000_000_000L, reloaded.of(b))
        assertEquals(s.flow.value.entries, reloaded.entries)
        assertTrue(file.readText().contains("\"version\":1"))
    }

    @Test
    fun undoPutsBackTheDateBeforeAndNoDateWhereThereWasNone() {
        val s = store()
        s.set(listOf(a to 1_500_000_000_000L))
        val change = s.set(listOf(a to 1_300_000_000_000L, b to 1_200_000_000_000L))
        assertEquals(2, change.count)
        s.undo(change)
        assertEquals(1_500_000_000_000L, s.flow.value.of(a))
        assertNull(s.flow.value.of(b))
        assertEquals(1_500_000_000_000L, store().flow.value.of(a))
    }

    @Test
    fun resetRemovesTheDateAndItsUndoBringsItBack() {
        val s = store()
        s.set(listOf(a to 1_500_000_000_000L))
        val reset = s.reset(listOf(a, b))
        assertEquals("only a had a date of its own", 1, reset.count)
        assertNull(s.flow.value.of(a))
        s.undo(reset)
        assertEquals(1_500_000_000_000L, s.flow.value.of(a))
    }

    @Test
    fun settingTheSameDateAgainIsNoChange() {
        val s = store()
        s.set(listOf(a to 1_500_000_000_000L))
        assertEquals(0, s.set(listOf(a to 1_500_000_000_000L)).count)
        assertEquals(1, s.flow.value.entries.size)
    }

    @Test
    fun aMovedOrRotatedFileKeepsItsDate() {
        val d = DateOverrides.EMPTY.set(listOf(DateKey.of(a) to 1_500_000_000_000L)).first
        // Moved by the app: MediaStore keeps the id and the name, the folder changes.
        assertEquals(1_500_000_000_000L, d.millisFor(a.id, "Pictures/Trip/", a.name, a.sizeBytes))
        // Rotated in place: same id and name, new size.
        assertEquals(1_500_000_000_000L, d.millisFor(a.id, a.relativePath, a.name, a.sizeBytes + 37))
    }

    @Test
    fun anIdThatNowNamesAnotherFileGetsNoDate() {
        val d = DateOverrides.EMPTY.set(listOf(DateKey.of(a) to 1_500_000_000_000L)).first
        assertNull(d.millisFor(a.id, a.relativePath, "Screenshot_1.png", 999))
    }

    @Test
    fun afterMediaStoreRenumbersItsRowsAnotherFileWithTheSameNameDoesNotTakeTheDate() {
        val download = testItem(500, name = "image.jpg", sizeBytes = 1_000).copy(relativePath = "Download/")
        val d = DateOverrides.EMPTY.set(listOf(DateKey.of(download) to 1_500_000_000_000L)).first
        // Id 500 now names Pictures/Telegram/image.jpg, another file of another size.
        assertNull(d.millisFor(500, "Pictures/Telegram/", "image.jpg", 4_242))
        // Editing that file therefore adds its own entry and leaves the first one alone.
        val telegram = download.copy(relativePath = "Pictures/Telegram/", sizeBytes = 4_242)
        val (next, _) = d.set(listOf(DateKey.of(telegram) to 1_400_000_000_000L))
        assertEquals(2, next.entries.size)
        assertEquals(1_500_000_000_000L, next.millisFor(901, "Download/", "image.jpg", 1_000))
    }

    @Test
    fun aDateShiftedFromAnEstimateStaysFlaggedOnDiskAndInTheLibrary() {
        val s = store()
        s.set(listOf(a to 1_500_000_000_000L, b to 1_400_000_000_000L), estimated = setOf(a.id))
        val reloaded = store().flow.value
        assertTrue(reloaded.find(DateKey.of(a))!!.estimated)
        assertFalse(reloaded.find(DateKey.of(b))!!.estimated)
        val row = IndexRow(a.id, false, "image/jpeg", a.name, 0, 1, 2, a.sizeBytes, 1, 1, 0, "Camera", a.relativePath, false, 0, 1)
        val set = reloaded.find(row.id, row.relativePath, row.name, row.sizeBytes)
        assertEquals(DateSource.SET_ESTIMATE, row.item(1_700_000_000_000L, java.time.ZoneId.of("UTC"), set?.ms, set!!.estimated).dateSource)
        // The same date set again by hand is a real change: no longer an estimate.
        assertEquals(1, s.set(listOf(a to 1_500_000_000_000L)).count)
        assertFalse(s.flow.value.find(DateKey.of(a))!!.estimated)
    }

    @Test
    fun movingToTheVaultDropsTheDatesOfTheMovedPhotosOnly() {
        val s = store()
        s.set(listOf(a to 1_500_000_000_000L, b to 1_400_000_000_000L))
        s.forget(setOf(a.id, 99L))
        assertNull(store().flow.value.of(a))
        assertEquals(1_400_000_000_000L, store().flow.value.of(b))
        val d = s.flow.value
        assertTrue("nothing to drop: the same value", d.without(setOf(42L)) === d)
    }

    @Test
    fun aMoveThatMediaStoreRenamedOnACollisionKeepsItsDate() {
        val d = DateOverrides.EMPTY.set(listOf(DateKey.of(a) to 1_500_000_000_000L)).first
        assertEquals(1_500_000_000_000L, d.millisFor(a.id, "Pictures/Trip/", "IMG_1 (1).jpg", a.sizeBytes))
    }

    @Test
    fun aFileWithANewIdFindsItsDateByFolderNameAndSize() {
        val d = DateOverrides.EMPTY.set(listOf(DateKey.of(a) to 1_500_000_000_000L)).first
        assertEquals(1_500_000_000_000L, d.millisFor(77, a.relativePath, a.name, a.sizeBytes))
        assertNull("another size is another file", d.millisFor(77, a.relativePath, a.name, a.sizeBytes + 1))
        assertNull("another folder is another file", d.millisFor(77, "Download/", a.name, a.sizeBytes))
    }

    @Test
    fun aDateSetAgainAfterAnIdChangeReplacesTheOldEntry() {
        val first = DateOverrides.EMPTY.set(listOf(DateKey.of(a) to 1_500_000_000_000L)).first
        val renumbered = a.copy(id = 77)
        val (next, change) = first.set(listOf(DateKey.of(renumbered) to 1_400_000_000_000L))
        assertEquals(1, next.entries.size)
        assertEquals(77L, next.entries.single().id)
        assertEquals(1_500_000_000_000L, next.undo(change).millisFor(77, a.relativePath, a.name, a.sizeBytes))
    }

    @Test
    fun aDamagedFileIsKeptAsBakAndTheAppStartsWithNoDates() {
        file.writeText("""{"version":1,"dates":[{"id":1,""")
        val s = store()
        assertTrue(s.flow.value.isEmpty)
        assertEquals("""{"version":1,"dates":[{"id":1,""", File(dir, "${file.name}.bak").readText())
        s.set(listOf(a to 1_500_000_000_000L))
        assertEquals(1_500_000_000_000L, store().flow.value.of(a))
    }

    @Test
    fun aFileFromANewerVersionIsReadButNeverWrittenOver() {
        val newer = """{"version":2,"dates":[{"id":1,"path":"DCIM/Camera/","name":"IMG_1.jpg","size":1000,"ms":1500000000000,"zone":"x"}],"places":[]}"""
        file.writeText(newer)
        val s = store()
        assertEquals(1_500_000_000_000L, s.flow.value.of(a))
        s.set(listOf(b to 1_400_000_000_000L))
        assertEquals("kept in memory for this run", 1_400_000_000_000L, s.flow.value.of(b))
        assertEquals(newer, file.readText())
    }

    @Test
    fun aCrashMidWriteLeavesTheLastGoodFile() {
        val s = store()
        s.set(listOf(a to 1_500_000_000_000L))
        val good = file.readText()
        // A crash after the temp file was half written and before the rename: the file itself is untouched.
        File(dir, "${file.name}.tmp").writeText("""{"version":1,"dates":[{"id":""")
        assertEquals(good, file.readText())
        assertEquals(1_500_000_000_000L, store().flow.value.of(a))
        // The next write replaces the leftover temp file and does not leave one behind.
        store().set(listOf(b to 1_400_000_000_000L))
        assertFalse(File(dir, "${file.name}.tmp").exists())
        assertEquals(1_400_000_000_000L, store().flow.value.of(b))
    }

    @Test
    fun entriesThatMakeNoSenseAreSkippedNotFatal() {
        val text = """{"version":1,"dates":[{"id":1,"path":"DCIM/Camera/","name":"IMG_1.jpg","size":1000,"ms":0},{"id":2},
            {"id":3,"path":"DCIM/Camera/","name":"IMG_3.jpg","size":3000,"ms":1500000000000}]}"""
        val d = DateOverrides.fromJson(text)
        assertEquals(listOf(3L), d.entries.map { it.id })
        assertTrue(DateOverrides.fromJson(null).isEmpty)
        assertTrue(DateOverrides.fromJson("""{"version":1}""").isEmpty)
    }
}
