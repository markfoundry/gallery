package com.markfoundry.gallery.actions

import com.markfoundry.gallery.SourceScan
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The working files a killed save left are deleted a day later, by the owners' names only, and never one that is being written. */
class TempSweepTest {
    private val dir: File = Files.createTempDirectory("temp-sweep").toFile()
    private val now = 1_800_000_000_000L
    private val day = TempSweep.MAX_AGE_MS

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun file(name: String, ageMs: Long, parent: File = dir): File = File(parent, name).apply {
        writeText("x")
        assertTrue(setLastModified(now - ageMs))
    }

    private fun folder(name: String, ageMs: Long, inside: Map<String, Long>): File = File(dir, name).apply {
        mkdirs()
        for ((n, age) in inside) file(n, age, this)
        assertTrue(setLastModified(now - ageMs))
    }

    @Test
    fun aDayOldWorkingFileOfEachOwnerGoes() {
        val left = listOf(file("copy-123", day), file("location-456", day + 1), file("date-write-789", 3 * day))
        val save = folder("edit-save-1", 2 * day, mapOf("source.px" to 2 * day, "copy.jpg" to 2 * day))
        assertEquals(4, TempSweep.sweep(dir, now))
        for (f in left + save) assertFalse(f.name, f.exists())
    }

    @Test
    fun aFileWrittenInTheLastDayStays() {
        val fresh = listOf(file("copy-123", day - 1), file("location-456", 0), file("date-write-789", 60_000))
        assertEquals(0, TempSweep.sweep(dir, now))
        for (f in fresh) assertTrue(f.name, f.exists())
    }

    @Test
    fun aSaveFolderStaysWhileAnythingInItIsStillWritten() {
        // The folder itself is as old as the start of the save; the save writes to the files in it.
        val running = folder("edit-save-2", 2 * day, mapOf("source.px" to 2 * day, "copy.jpg" to 1_000))
        assertEquals(0, TempSweep.sweep(dir, now))
        assertTrue(File(running, "source.px").exists())
        assertTrue(File(running, "copy.jpg").exists())
    }

    @Test
    fun nothingElseInTheCacheFolderIsTouched() {
        val others = listOf(file("rotate-5.jpg", 9 * day), file("copies", 9 * day), file("mycopy-1", 9 * day), file("image.tmp", 9 * day))
        val share = folder("share", 9 * day, mapOf("copy-1" to 9 * day))
        assertEquals(0, TempSweep.sweep(dir, now))
        for (f in others) assertTrue(f.name, f.exists())
        assertTrue("only the top of the folder is read", File(share, "copy-1").exists())
    }

    @Test
    fun aTimeThatCannotBeReadOrLiesAheadIsNotOld() {
        val ahead = file("copy-1", -5 * day)
        val unknown = File(dir, "copy-2").apply { writeText("x") }
        unknown.setLastModified(0)
        assertEquals(0, TempSweep.sweep(dir, now))
        assertTrue(ahead.exists())
        assertTrue(unknown.exists())
    }

    @Test
    fun aFolderThatIsNotThereIsNothingToDo() {
        assertEquals(0, TempSweep.sweep(File(dir, "gone"), now))
    }

    @Test
    fun aFileThatVanishedBetweenTheListAndTheCheckIsNotOldAndNothingThrows() {
        assertFalse(TempSweep.old(File(dir, "copy-gone"), now))
    }

    @Test
    fun theNamesAreTheOwnersOwn() {
        // Every working file named in the brief of the sweep: a renamed one must be renamed here too, or it is never deleted.
        val made = Regex("""File\((?:\w+\.)?cacheDir, "([a-z-]+-)\$\{System\.nanoTime\(\)\}""")
        val found = SourceScan.appFiles().flatMap { (_, f) -> made.findAll(f.readText()).map { it.groupValues[1] } }.toSet()
        // "rotate-" is the turn's own: its journal puts an unfinished turn right at the next start and may still want its file.
        assertEquals(TempSweep.PREFIXES.toSet() + "rotate-", found)
    }

    @Test
    fun itRunsOncePerStartOffTheMainThreadAndNotAtTheStartItself() {
        val app = SourceScan.code(File(SourceScan.main, "GalleryApp.kt"))
        assertTrue("TempSweep.afterStart(::getCacheDir)" in app)
        val sweep = SourceScan.code(File(SourceScan.main, "actions/TempSweep.kt"))
        assertTrue("Dispatchers.IO" in sweep)
        assertTrue(Regex("""delay\(START_DELAY_MS\)\s+val removed = sweep\(cacheDir\(\), System\.currentTimeMillis\(\)\)""").containsMatchIn(sweep))
    }
}
