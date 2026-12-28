package com.markfoundry.gallery.settings

import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.SearchHistory
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review P2 "Settings durability": damaged files are kept, newer files are never downgraded, writes are atomic. */
class DurableStoresTest {
    private val dir = Files.createTempDirectory("durable-stores").toFile()
    private val now = Executor { it.run() }

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun settingsFile(text: String? = null) = File(dir, "settings.json").apply { if (text != null) writeText(text) }

    @Test
    fun aDamagedSettingsFileIsKeptAsBakAndTheAppStartsFromDefaults() {
        val file = settingsFile("""{"columnsPortrait":3,"themeMo""")
        val store = SettingsStore(file, now)
        assertEquals(LookPresets.normalize(AppSettings()), store.flow.value)
        val bak = File(dir, "settings.json.bak")
        assertEquals("""{"columnsPortrait":3,"themeMo""", bak.readText())

        store.update { it.copy(themeMode = ThemeMode.DARK) }
        assertEquals(ThemeMode.DARK, AppSettings.fromJson(file.readText()).themeMode)
        // The rescued copy is never touched by later writes.
        assertEquals("""{"columnsPortrait":3,"themeMo""", bak.readText())
    }

    @Test
    fun aSettingsFileFromANewerVersionIsReadButNeverWrittenOver() {
        val newer = """{"schemaVersion":${AppSettings.SCHEMA_VERSION + 1},"themeMode":"DARK","tileShape":"HEXAGON","futureKey":42}"""
        val file = settingsFile(newer)
        val store = SettingsStore(file, now)
        assertEquals(ThemeMode.DARK, store.flow.value.themeMode)

        store.update { it.copy(columnsPortrait = 3) }
        assertEquals(3, store.flow.value.columnsPortrait)
        assertEquals(newer, file.readText())
        assertFalse(File(dir, "settings.json.tmp").exists())
    }

    @Test
    fun anOlderOrCurrentFileIsWrittenThroughATempFileThatDoesNotStay() {
        val file = settingsFile("""{"schemaVersion":${AppSettings.SCHEMA_VERSION},"columnsPortrait":5}""")
        val store = SettingsStore(file, now)
        store.update { it.copy(videoLoop = !it.videoLoop) }
        val saved = AppSettings.fromJson(file.readText())
        assertEquals(store.flow.value, LookPresets.normalize(saved))
        assertFalse(File(dir, "settings.json.tmp").exists())
        assertFalse(File(dir, "settings.json.bak").exists())
    }

    @Test
    fun anOldFileWithWallpaperColoursOnReadsOffAtOnceAndIsSavedAtTheCurrentVersionOnTheFirstChange() {
        // The owner's phone: a schema 4 file holding "dynamicColor":true (the old default).
        val old = JSONObject(AppSettings(dynamicColor = true).toJson()).put("schemaVersion", 4).toString()
        val file = settingsFile(old)
        val store = SettingsStore(file, now)
        assertFalse(store.flow.value.dynamicColor)
        // The store never writes at load: the file is still the old one, so the next start moves it again.
        assertEquals(old, file.readText())
        assertFalse(SettingsStore(file, now).flow.value.dynamicColor)
        // An unrelated change saves the whole file at the current version, wallpaper colours off.
        store.update { it.copy(haptics = false) }
        val saved = JSONObject(file.readText())
        assertEquals(AppSettings.SCHEMA_VERSION, saved.getInt("schemaVersion"))
        assertFalse(saved.getBoolean("dynamicColor"))
        assertFalse(SettingsStore(file, now).flow.value.dynamicColor)
        // A deliberate "on" now is kept: a new store (the next start) still reads it.
        store.update { it.copy(dynamicColor = true) }
        assertTrue(SettingsStore(file, now).flow.value.dynamicColor)
        assertEquals(AppSettings.SCHEMA_VERSION, JSONObject(file.readText()).getInt("schemaVersion"))
    }

    @Test
    fun noFileMeansDefaultsAndTheFirstChangeCreatesIt() {
        val file = settingsFile()
        val store = SettingsStore(file, now)
        assertFalse(file.exists())
        store.update { it.copy(haptics = false) }
        assertFalse(AppSettings.fromJson(file.readText()).haptics)
    }

    @Test
    fun hiddenAlbumsFromANewerVersionAreNotDowngradedOnWrite() {
        val newer = """{"version":${AlbumPrefs.VERSION + 1},"hidden":["Private/"],"smartAlbums":[{"id":1}]}"""
        val file = File(dir, "album_prefs.json").apply { writeText(newer) }
        val store = OrganizeStores.albumPrefsAt(file, now)
        assertEquals(setOf("Private/"), store.flow.value.hidden)

        store.update { it.hide("Download/") }
        assertTrue("Download/" in store.flow.value.hidden)
        assertEquals(newer, file.readText())
    }

    @Test
    fun damagedHiddenAlbumsAreKeptAsBak() {
        val file = File(dir, "album_prefs.json").apply { writeText("""{"hidden":["Priv""") }
        val store = OrganizeStores.albumPrefsAt(file, now)
        assertEquals(AlbumPrefs(), store.flow.value)
        assertEquals("""{"hidden":["Priv""", File(dir, "album_prefs.json.bak").readText())

        store.update { it.hide("Private/") }
        assertEquals(setOf("Private/"), AlbumPrefs.fromJson(file.readText()).hidden)
    }

    @Test
    fun currentHiddenAlbumsAreWrittenAndReadBack() {
        val file = File(dir, "album_prefs.json")
        OrganizeStores.albumPrefsAt(file, now).update { it.hide("Private/").pin("DCIM/Camera/") }
        assertEquals(OrganizeStores.albumPrefsAt(file, now).flow.value, AlbumPrefs().hide("Private/").pin("DCIM/Camera/"))
    }

    @Test
    fun recentSearchesMustBeAnArray() {
        val file = File(dir, "recent_searches.json").apply { writeText("""{"not":"a list"}""") }
        val store = JsonFileState(file, SearchHistory::fromJson, SearchHistory::toJson, isValid = DurableJson::isArray, writer = now)
        assertEquals(emptyList<String>(), store.flow.value)
        assertTrue(File(dir, "recent_searches.json.bak").isFile)
        store.update { SearchHistory.add(it, "beach") }
        assertEquals(listOf("beach"), SearchHistory.fromJson(file.readText()))
    }

    @Test
    fun theDefaultCheckKeepsAnyValidJsonSoNoOtherStoreLosesItsFile() {
        // Stores that do not say what they hold (memories, search prefs, onboarding) keep an array or an object.
        val list = File(dir, "list.json").apply { writeText("""["a","b"]""") }
        assertEquals(listOf("a", "b"), JsonFileState(list, SearchHistory::fromJson, SearchHistory::toJson, writer = now).flow.value)
        assertFalse(File(dir, "list.json.bak").exists())
        val obj = File(dir, "obj.json").apply { writeText("""{"hidden":["x"]}""") }
        JsonFileState(obj, { it }, { it ?: "" }, writer = now)
        assertFalse(File(dir, "obj.json.bak").exists())
        // Only text that is not JSON at all is moved aside.
        val bad = File(dir, "bad.json").apply { writeText("not json") }
        JsonFileState(bad, { it }, { it ?: "" }, writer = now)
        assertTrue(File(dir, "bad.json.bak").exists())
    }

    @Test
    fun durableWriteReplacesTheWholeFile() {
        val file = File(dir, "x.json").apply { writeText("""{"a":"a much longer old value than the new one"}""") }
        assertTrue(DurableJson.write(file, """{"a":1}"""))
        assertEquals("""{"a":1}""", file.readText())
    }

    @Test
    fun newerThanReadsOnlyIntegerVersionsAbove() {
        assertTrue(DurableJson.newerThan("""{"v":4}""", "v", 3))
        assertFalse(DurableJson.newerThan("""{"v":3}""", "v", 3))
        assertFalse(DurableJson.newerThan("""{}""", "v", 3))
        assertFalse(DurableJson.newerThan("""[1]""", "v", 3))
    }
}
