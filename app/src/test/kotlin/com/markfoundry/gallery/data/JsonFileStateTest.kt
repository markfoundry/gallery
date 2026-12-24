package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.AlbumSort
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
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
    fun aBrokenFileStartsFromDefaults() {
        val dir = Files.createTempDirectory("organize-store").toFile()
        try {
            val file = File(dir, "x.json").apply { writeText("{broken") }
            assertEquals(AlbumPrefs(), JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson, writer = now).flow.value)
        } finally {
            dir.deleteRecursively()
        }
    }
}
