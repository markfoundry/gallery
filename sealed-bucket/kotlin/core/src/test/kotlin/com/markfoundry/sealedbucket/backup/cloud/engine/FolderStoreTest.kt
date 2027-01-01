package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.ffi.HostException
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A folder of the device as the engine's `Store`: whole replaces, appends, ranges, listings, and names that stay inside the folder. */
class FolderStoreTest {
    private val dir: File = Files.createTempDirectory("folderstore").toFile()
    private val store = FolderStore(dir)

    @After
    fun clean() {
        dir.deleteRecursively()
    }

    @Test
    fun aReplaceIsReadBackWholeAndAMissingNameIsNull() {
        assertNull(store.read("secrets"))
        store.replace("secrets", byteArrayOf(1, 2, 3))
        store.replace("secrets", byteArrayOf(9))
        assertArrayEquals(byteArrayOf(9), store.read("secrets"))
        store.replace("cloud-library/x/seg-1", ByteArray(10) { it.toByte() })
        assertArrayEquals(ByteArray(10) { it.toByte() }, File(dir, "cloud-library/x/seg-1").readBytes())
    }

    @Test
    fun anAppendIsSyncedToTheDiskBeforeItAnswersAndAReplaceBeforeItsRename() {
        // What the name held each time a file was synced.
        val held = ArrayList<String>()
        val watched = FolderStore(dir, sync = { fd ->
            held += File(dir, "log").takeIf { it.isFile }?.readText().orEmpty()
            fd.sync()
        })
        watched.append("log", "ab".toByteArray())
        watched.append("log", "cd".toByteArray())
        assertEquals("one sync an append, after its bytes were written", listOf("ab", "abcd"), held)
        held.clear()
        watched.replace("log", "xy".toByteArray())
        assertEquals("the new bytes are synced beside the name, before they take it", listOf("abcd"), held)
        assertEquals("xy", File(dir, "log").readText())
    }

    @Test
    fun aReplaceLeavesNoOtherFileBehindAndIsNeverListed() {
        repeat(5) { store.replace("cloud-restore.json", ByteArray(it)) }
        assertEquals(listOf("cloud-restore.json"), store.list("").map { it.name })
        // A kill between the write and the rename leaves a file in the store's own temp folder: it is never a name of the store.
        File(dir, ".store-temp").mkdirs()
        File(dir, ".store-temp/left-by-a-kill").writeBytes(ByteArray(3))
        assertEquals(listOf("cloud-restore.json"), store.list("").map { it.name })
    }

    @Test
    fun aStoreBuiltOverTheFolderClearsWhatAKillLeftInItsTempFolderButNotAWriteInFlight() {
        val temp = File(dir, ".store-temp").also { it.mkdirs() }
        val left = File(temp, "left-by-a-kill").also { it.writeBytes(ByteArray(3)) }
        left.setLastModified(System.currentTimeMillis() - 2 * 60 * 60_000L)
        val inFlight = File(temp, "another-store-writing").also { it.writeBytes(ByteArray(3)) }
        FolderStore(dir)
        assertTrue("an hour-old leftover is gone", !left.exists())
        assertTrue("a second store's write in flight is left alone", inFlight.exists())
        FolderStore(File(dir, "no-folder-yet"))
    }

    @Test
    fun aRangeIsTheBytesAtItsOffsetAndFewerAtTheEnd() {
        store.replace("o/a", ByteArray(100) { it.toByte() })
        assertArrayEquals(ByteArray(10) { (it + 40).toByte() }, store.readRange("o/a", 40, 10))
        assertArrayEquals(ByteArray(5) { (it + 95).toByte() }, store.readRange("o/a", 95, 10))
        assertEquals(0, checkNotNull(store.readRange("o/a", 200, 10)).size)
        assertNull(store.readRange("o/b", 0, 10))
    }

    @Test
    fun appendsAddToTheEnd() {
        store.append("journal", byteArrayOf(1, 2))
        store.append("journal", byteArrayOf(3))
        assertArrayEquals(byteArrayOf(1, 2, 3), store.read("journal"))
    }

    @Test
    fun aListingIsEveryNameWithThePrefixWithItsSize() {
        store.replace("cloud-library/x/a", ByteArray(3))
        store.replace("cloud-library/x/b", ByteArray(4))
        store.replace("cloud-library/list.json", ByteArray(5))
        store.replace("cloud-libraryish", ByteArray(6))
        assertEquals(mapOf("cloud-library/x/a" to 3L, "cloud-library/x/b" to 4L), store.list("cloud-library/x/").associate { it.name to it.size })
        assertEquals(setOf("cloud-library/x/a", "cloud-library/x/b", "cloud-library/list.json", "cloud-libraryish"), store.list("cloud-library").map { it.name }.toSet())
        assertTrue(store.list("nothing/").isEmpty())
    }

    @Test
    fun aDeleteOfAMissingNameIsFineAndATouchKeepsTheBytes() {
        store.delete("never")
        store.replace("t/a", byteArrayOf(7))
        File(dir, "t/a").setLastModified(1_000_000)
        store.touch("t/a")
        assertTrue(File(dir, "t/a").lastModified() > 1_000_000)
        assertArrayEquals(byteArrayOf(7), store.read("t/a"))
        store.touch("t/missing")
        store.delete("t/a")
        assertNull(store.read("t/a"))
    }

    @Test
    fun aNameOutsideTheFolderIsRefusedAndLocatesNowhere() {
        for (bad in listOf("", "/etc/passwd", "../x", "a/../../x", "a//b", "a/./b", "a\\b", ".store-temp/x")) {
            assertTrue(bad, runCatching { store.read(bad) }.exceptionOrNull() is HostException.Failed)
            assertNull(bad, store.locate(bad))
        }
    }

    @Test
    fun twoStoresOverOneFolderLocateANameAtOneAddress() {
        val again = FolderStore(File(dir.path + "/./"))
        val here = store.locate("cloud-restore.json")
        assertNotNull(here)
        assertEquals(here, again.locate("cloud-restore.json"))
        assertTrue(store.freeBytes() > 0)
    }
}
