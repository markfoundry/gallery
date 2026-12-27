package com.markfoundry.gallery.actions

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Remove location" reads the original into a temp file first. A file that went away before the tap makes that read throw
 * an IOException; it ended the viewer. The read counts as "cannot be read" ([ReplaceProblem.GONE], the existing message).
 */
class RemoveLocationCopyTest {
    private val dir = Files.createTempDirectory("location-copy").toFile()
    private val item: MediaItem = testItem(7)

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    /** Only [copyOriginal] is used; [error] is what the read throws (null: it works). */
    private class Port(private val error: Throwable?) : OriginalPort {
        override val canManage = true
        override val canReadLocation = true

        override fun copyOriginal(item: MediaItem, to: File): Boolean {
            error?.let { throw it }
            to.writeBytes(byteArrayOf(1, 2, 3))
            return true
        }

        override fun fingerprint(item: MediaItem): Fingerprint? = null
        override fun read(item: MediaItem): java.io.InputStream? = null
        override fun overwrite(item: MediaItem, from: File) = Unit
        override suspend fun ask(items: List<MediaItem>): Boolean? = null
        override fun decodes(file: File, mime: String) = false
        override fun originalDecodes(item: MediaItem) = false
        override fun freeBytes() = Long.MAX_VALUE
        override fun saveAsCopy(item: MediaItem, file: File, name: String) = false
        override fun changed(item: MediaItem) = Unit
    }

    @Test
    fun aFileThatWentAwayIsNotReadableInsteadOfAnException() {
        val to = File(dir, "temp")
        assertEquals(ReplaceProblem.GONE, Port(IOException("gone")).copyOriginalOrProblem(item, to))
        assertEquals(ReplaceProblem.GONE, Port(java.io.FileNotFoundException("gone")).copyOriginalOrProblem(item, to))
        assertEquals(ReplaceProblem.GONE, Port(SecurityException("access taken back")).copyOriginalOrProblem(item, to))
    }

    @Test
    fun aCopyThatRunsOutOfRoomInTheCacheSaysNoSpaceNotUnreadable() {
        val to = File(dir, "temp")
        assertEquals(ReplaceProblem.NO_SPACE, Port(IOException("write failed: ENOSPC (No space left on device)")).copyOriginalOrProblem(item, to))
        assertEquals(ReplaceProblem.NO_SPACE, Port(IOException("copy failed", IOException("EDQUOT (Disk quota exceeded)"))).copyOriginalOrProblem(item, to))
        assertEquals(ReplaceProblem.NO_SPACE, Port(IOException("copy failed", IllegalStateException("No space left on device"))).copyOriginalOrProblem(item, to))
        assertTrue("the words the screen shows for it", com.markfoundry.gallery.ui.editor.EditorCopy.replaceFailed(ReplaceProblem.NO_SPACE).startsWith("Not enough free space"))
    }

    @Test
    fun aReadableFileIsCopiedAsBefore() {
        val to = File(dir, "temp")
        assertNull(Port(null).copyOriginalOrProblem(item, to))
        assertEquals(listOf<Byte>(1, 2, 3), to.readBytes().toList())
    }

    @Test
    fun otherFailuresStillSurface() {
        assertThrows(IllegalStateException::class.java) { Port(IllegalStateException("a bug")).copyOriginalOrProblem(item, File(dir, "t")) }
    }

    @Test
    fun removeLocationReadsTheOriginalOnlyThroughTheGuardedCopy() {
        val file = SourceScan.files().single { it.first == "actions/OriginalWrites.kt" }.second
        val code = SourceScan.code(file)
        val start = code.indexOf("suspend fun removeLocationLocked(") // the body behind the per-photo lock
        val open = code.lastIndexOf('{', code.indexOf('\n', start)) // `= withContext(Dispatchers.IO) {` ends the signature line
        val body = code.substring(open, SourceScan.close(code, open) + 1)
        assertTrue("removeLocationLocked must copy through copyOriginalOrProblem", body.contains("phone.copyOriginalOrProblem(item, temp)"))
        assertFalse("a raw copyOriginal can throw", body.contains("phone.copyOriginal("))
    }
}
