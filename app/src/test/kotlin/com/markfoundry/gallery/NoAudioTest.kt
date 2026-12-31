package com.markfoundry.gallery

import com.markfoundry.gallery.settings.PrivacyReport
import com.markfoundry.gallery.ui.Route
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Owner request 12-31: the app has no audio section, asks for no audio permission and does not offer itself for audio
 * files. Each test fails when one of those comes back.
 */
class NoAudioTest {
    private val audioPermission = "android.permission.READ_MEDIA_AUDIO"

    /** The app's own manifest, and what ships: the release manifest after every library is merged in (built before unit tests run). */
    private fun manifests(): Map<String, String> {
        val merged = File("build/intermediates/merged_manifest/release").walkTopDown().firstOrNull { it.name == "AndroidManifest.xml" }
        assertTrue("the release merged manifest is built before unit tests (checkReleaseMergedManifest)", merged != null)
        return mapOf("source" to File("src/main/AndroidManifest.xml").readText(), "merged release" to merged!!.readText())
    }

    @Test
    fun noManifestDeclaresAnAudioPermission() {
        for ((which, text) in manifests()) {
            val permissions = Regex("""<uses-permission(?:-sdk-23)?[^>]*android:name="([^"]+)"""").findAll(text).map { it.groupValues[1] }.toList()
            assertTrue("$which manifest: permissions are read", "android.permission.READ_MEDIA_IMAGES" in permissions)
            assertEquals("$which manifest", emptyList<String>(), permissions.filter { it.contains("AUDIO", ignoreCase = true) })
        }
    }

    @Test
    fun noIntentFilterTakesAudioFiles() {
        for ((which, text) in manifests()) {
            val types = Regex("""android:mimeType="([^"]+)"""").findAll(text).map { it.groupValues[1].lowercase() }.toSortedSet()
            assertTrue("$which manifest: types are read", "image/*" in types && "video/*" in types)
            // Ogg has an application type as well as an audio one, and a wildcard would take audio too.
            assertEquals("$which manifest", emptyList<String>(), types.filter { it.startsWith("audio/") || it == "application/ogg" || it.startsWith("*/") })
        }
    }

    @Test
    fun utilitiesHasNoAudioEntryAndNoScreenListsAudio() {
        val tab = File(SourceScan.main, "ui/albums/UtilitiesTab.kt").readText()
        assertFalse("Utilities has no audio row", tab.contains("audio", ignoreCase = true))
        assertEquals(emptyList<String>(), Route.all.filter { it.contains("audio", ignoreCase = true) })
        assertFalse("the audio screens are gone", File(SourceScan.main, "ui/audio").exists())
        val listing = SourceScan.appFiles().filter { (_, f) -> Regex("""MediaStore\.Audio|READ_MEDIA_AUDIO""").containsMatchIn(f.readText()) }.map { it.first }
        assertEquals("nothing reads the phone's audio list or asks for its permission", emptyList<String>(), listing)
    }

    @Test
    fun thePrivacyReportDoesNotMentionAudio() {
        val source = File(SourceScan.main, "settings/PrivacyReport.kt").readText()
        assertFalse(source.contains("audio", ignoreCase = true))
        assertEquals(emptyList<String>(), PrivacyReport.Kind.entries.filter { it.name.contains("AUDIO") })
        // If a library ever adds the permission it is not explained away: it shows by its raw name under Other.
        val row = PrivacyReport.rows(listOf(audioPermission)).single()
        assertEquals(PrivacyReport.Kind.OTHER, row.kind)
        assertEquals("READ_MEDIA_AUDIO", row.title)
    }
}
