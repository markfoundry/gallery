package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.AlbumSort
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonFileStateTest {
    /** Writes run on the caller's thread, so the test needs no polling. */
    private val now = Executor { it.run() }

    @Test
    fun updatesAreVisibleAtOnceAndSurviveAReload() {
        val dir = Files.createTempDirectory("organize-store").toFile()
        try {
            val file = File(dir, "album_prefs.json")
            val store = JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson, writer = now)
            assertEquals(AlbumPrefs(), store.flow.value)

            store.update { it.pin("DCIM/Camera/") }
            store.update { it.copy(sort = AlbumSort.NAME).hide("Download/") }
            assertEquals(listOf("DCIM/Camera/"), store.flow.value.pinned)

            val reloaded = JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson, writer = now).flow.value
            assertEquals(store.flow.value, reloaded)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun writesThatRunOutOfOrderStillLeaveTheLatestValueOnDisk() {
        // Review 1225b, P2 3: reconcile (Default) and Add to album (Main) update at once; the write queued second may
        // run first. Whichever order the queued writes run in, the file must end up with the last value.
        val dir = Files.createTempDirectory("organize-store").toFile()
        try {
            val file = File(dir, "album_prefs.json")
            val queued = ArrayList<Runnable>()
            val store = JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson, writer = Executor { queued += it })
            store.update { it.pin("DCIM/Camera/") }
            store.update { it.hide("Download/") }
            queued.reversed().forEach(Runnable::run)
            val onDisk = JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson, writer = now).flow.value
            assertEquals(store.flow.value, onDisk)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aBrokenFileStartsFromDefaults() {
        val dir = Files.createTempDirectory("organize-store").toFile()
        try {
            val file = File(dir, "x.json").apply { writeText("{broken") }
            assertEquals(AlbumPrefs(), JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson, writer = now).flow.value)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aStoreSaysWhenItHoldsLessThanItsFileDid() {
        val dir = Files.createTempDirectory("organize-store").toFile()
        try {
            val file = File(dir, "album_prefs.json")
            assertTrue(JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson, writer = now).healthy)
            JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson, writer = now).update { it.pin("DCIM/Camera/") }
            assertTrue(JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson, writer = now).healthy)
            // Written by a newer version: read, never written over, and not all of it is understood.
            val newer = JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson, isNewer = { true }, writer = now)
            assertTrue(newer.readOnly)
            assertFalse(newer.healthy)
            // Damaged: put aside as .bak, and the store starts empty.
            file.writeText("{ not json")
            val damaged = JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson, writer = now)
            assertTrue(damaged.movedAside)
            assertFalse(damaged.healthy)
            assertTrue(File(dir, "album_prefs.json.bak").exists())
            // The same for a versioned object store.
            val obj = File(dir, "private.json")
            obj.writeText("[")
            assertFalse(JsonFileState.ofObject(obj, { it }, { it.toString() }, "version", 1, now).healthy)
            obj.writeText("""{"version": 2}""")
            assertFalse(JsonFileState.ofObject(obj, { it }, { it.toString() }, "version", 1, now).healthy)
            obj.writeText("""{"version": 1}""")
            assertTrue(JsonFileState.ofObject(obj, { it }, { it.toString() }, "version", 1, now).healthy)
        } finally {
            dir.deleteRecursively()
        }
    }
}
