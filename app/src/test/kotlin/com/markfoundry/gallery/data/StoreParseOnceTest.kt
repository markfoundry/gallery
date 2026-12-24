package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.OrganizeFixtures.now
import com.markfoundry.gallery.domain.VirtualAlbums
import com.markfoundry.gallery.settings.DurableJson
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The album stores parse their file once at start (docs/PERFORMANCE.md, round 4), with the same rules as before. */
class StoreParseOnceTest {
    private val dir: File = Files.createTempDirectory("parse-once").toFile()
    private val sync = Executor { it.run() }

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun oneObjectIsCheckedVersionTestedAndHandedOver() {
        val file = File(dir, "a.json").apply { writeText("""{"version":2,"x":1}""") }
        val current = DurableJson.loadObject(file, "version", 2)
        assertEquals(1, current.obj!!.getInt("x"))
        assertFalse(current.readOnly)
        assertTrue(DurableJson.loadObject(file, "version", 1).readOnly)
        assertFalse(File(dir, "a.json.bak").exists())
    }

    @Test
    fun noFileIsNoObjectAndWritable() {
        val loaded = DurableJson.loadObject(File(dir, "none.json"), "version", 1)
        assertNull(loaded.obj)
        assertFalse(loaded.readOnly)
    }

    @Test
    fun anythingButAnObjectIsDamagedAndKeptAside() {
        for ((name, text) in listOf("broken.json" to """{"albums":[""", "array.json" to """[1,2]""")) {
            val file = File(dir, name).apply { writeText(text) }
            val loaded = DurableJson.loadObject(file, "version", 1)
            assertNull(loaded.obj)
            assertFalse(loaded.readOnly)
            assertEquals(text, File(dir, "$name.bak").readText())
        }
    }

    @Test
    fun albumsOfYourOwnRoundTripThroughTheStore() {
        val file = File(dir, "virtual_albums.json")
        val made = VirtualAlbums().create("g", "Goa trip", listOf(item(1), item(2)), now).first
        OrganizeStores.virtualAlbumsAt(file, sync).update { made }
        assertEquals(made, OrganizeStores.virtualAlbumsAt(file, sync).flow.value)
        assertEquals(made, VirtualAlbums.fromJson(file.readText()))
    }

    @Test
    fun albumsFromANewerVersionAreReadButNeverWrittenOver() {
        val made = VirtualAlbums().create("g", "Goa trip", listOf(item(1)), now).first
        val newer = made.toJson().replaceFirst("\"version\":${VirtualAlbums.VERSION}", "\"version\":${VirtualAlbums.VERSION + 1}")
        val file = File(dir, "virtual_albums.json").apply { writeText(newer) }
        val store = OrganizeStores.virtualAlbumsAt(file, sync)
        assertEquals(listOf("Goa trip"), store.flow.value.albums.map { it.name })
        store.update { it.rename(VirtualAlbums.keyOf("g"), "Goa") }
        assertEquals(newer, file.readText())
    }

    @Test
    fun theObjectDecodersMatchTheTextOnes() {
        val prefs = AlbumPrefs().hide("Private/").pin("DCIM/Camera/")
        val text = prefs.toJson()
        assertEquals(AlbumPrefs.fromJson(text), AlbumPrefs.fromJsonObject(org.json.JSONObject(text)))
        assertEquals(AlbumPrefs(), AlbumPrefs.fromJsonObject(null))
        assertEquals(VirtualAlbums(), VirtualAlbums.fromJsonObject(null))
    }
}
