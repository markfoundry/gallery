package com.markfoundry.gallery.data

import java.io.File
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The one store of the private folders' marks: a damaged file is put aside, and the store says so only until the marks are written whole again. */
class PrivateFoldersStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val now = Executor { it.run() }

    @Test
    fun aDamagedFileIsPutAsideAndTheStoreIsHealthyAgainOnceTheMarksAreWrittenWhole() {
        val file = File(tmp.newFolder(), PrivateFoldersStore.FILE_NAME).apply { writeText("{ not json") }
        val store = PrivateFoldersStore.at(file, now)
        assertFalse("put aside: not all the marks are known", store.healthy)
        store.update { it.blur("Pictures/Diary/") }
        assertTrue("the marks are written whole: known again", store.healthy)
        assertTrue(PrivateFoldersStore.at(file, now).flow.value.isMarked("Pictures/Diary/"))
    }

    @Test
    fun aWriteThatDidNotTakeLeavesItNotHealthy() {
        val dir = tmp.newFolder()
        val file = File(dir, PrivateFoldersStore.FILE_NAME).apply { writeText("{ not json") }
        val store = PrivateFoldersStore.at(file, now)
        // The folder is gone: the write cannot take.
        dir.deleteRecursively()
        store.update { it.blur("Pictures/Diary/") }
        assertFalse(store.healthy)
    }

    @Test
    fun aFileOfANewerVersionIsNeverWrittenOverAndStaysNotHealthy() {
        val file = File(tmp.newFolder(), PrivateFoldersStore.FILE_NAME).apply { writeText("""{"version":99}""") }
        val store = PrivateFoldersStore.at(file, now)
        assertFalse(store.healthy)
        store.update { it.blur("Pictures/Diary/") }
        assertFalse(store.healthy)
        assertEquals("""{"version":99}""", file.readText())
    }
}
