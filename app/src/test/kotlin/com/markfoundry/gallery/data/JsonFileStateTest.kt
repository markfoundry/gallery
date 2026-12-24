package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.AlbumSort
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

class JsonFileStateTest {
    private fun waitFor(file: File, timeoutMs: Long = 3_000, check: (String) -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (file.isFile && check(file.readText())) return
            Thread.sleep(10)
        }
    }

    @Test
    fun updatesAreVisibleAtOnceAndSurviveAReload() {
        val dir = Files.createTempDirectory("organize-store").toFile()
        try {
            val file = File(dir, "album_prefs.json")
            val store = JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson)
            assertEquals(AlbumPrefs(), store.flow.value)

            store.update { it.pin("DCIM/Camera/") }
            store.update { it.copy(sort = AlbumSort.NAME).hide("Download/") }
            assertEquals(listOf("DCIM/Camera/"), store.flow.value.pinned)

            waitFor(file) { AlbumPrefs.fromJson(it).sort == AlbumSort.NAME }
            val reloaded = JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson).flow.value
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
            assertEquals(AlbumPrefs(), JsonFileState(file, AlbumPrefs::fromJson, AlbumPrefs::toJson).flow.value)
        } finally {
            dir.deleteRecursively()
        }
    }
}
