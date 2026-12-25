package com.markfoundry.gallery.edit

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review P1 #14: a failed save never leaves a pending row behind, and the save path never opens the original to write. */
class SaverPublishTest {
    private val dir = Files.createTempDirectory("saver").toFile()
    private val out = File(dir, "copy.jpg").apply { writeBytes(ByteArray(64) { it.toByte() }) }

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private class Row(
        val writes: Boolean = true,
        val throwOnWrite: Boolean = false,
        val throwOnPublish: Boolean = false,
        val publishes: Boolean = true,
    ) : PendingCopy {
        val events = ArrayList<String>()
        override fun write(from: File): Boolean {
            events += "write"
            if (throwOnWrite) throw IOException("disk full")
            return writes
        }

        override fun publish(takenMs: Long): Boolean {
            events += "publish $takenMs"
            if (throwOnPublish) throw IllegalStateException("gone")
            return publishes
        }

        override fun discard() {
            events += "discard"
        }
    }

    private fun fails(row: Row): Throwable =
        runCatching { Saver.publish(row, out, takenMs = 42) }.exceptionOrNull() ?: throw AssertionError("expected the save to fail")

    @Test
    fun aCompleteWriteIsPublishedAndKept() {
        val row = Row()
        Saver.publish(row, out, takenMs = 42)
        assertEquals(listOf("write", "publish 42"), row.events)
    }

    @Test
    fun everyFailureRemovesTheHiddenRow() {
        for (row in listOf(Row(writes = false), Row(throwOnWrite = true), Row(throwOnPublish = true), Row(publishes = false))) {
            fails(row)
            assertEquals("discard", row.events.last())
            assertEquals(1, row.events.count { it == "discard" })
        }
    }

    @Test
    fun aPublishThatShowsNothingIsAFailedSaveNotSaved() {
        // MediaStore changed no row (the row went away, access was lost): the editor must say the save failed.
        val row = Row(publishes = false)
        val e = fails(row)
        assertTrue("$e", e is SaveFailedException && !e.tooLarge)
        assertEquals(listOf("write", "publish 42", "discard"), row.events)
    }

    @Test
    fun theSavePathOpensTheOriginalOnlyForReading() {
        // Saver and EditSource read the original through these calls only; any write mode on it would be a bug.
        val root = File("src/main/kotlin/com/markfoundry/gallery/edit")
        for (name in listOf("Saver.kt", "EditSource.kt")) {
            val text = File(root, name).readText()
            assertTrue(name, !Regex("""openFileDescriptor\([^)]*"(w|rw|wt|rwt|wa)"""").containsMatchIn(text))
            assertTrue(name, !Regex("""openOutputStream\((item\.uri|readUri|uri\s*=\s*item)""").containsMatchIn(text))
        }
    }
}
