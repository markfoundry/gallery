package com.markfoundry.gallery.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyReportTest {
    /** The library, location and media-management permissions. */
    private val library = listOf(
        "android.permission.READ_MEDIA_IMAGES",
        "android.permission.READ_MEDIA_VIDEO",
        "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
        "android.permission.READ_EXTERNAL_STORAGE",
        "android.permission.ACCESS_MEDIA_LOCATION",
        "android.permission.MANAGE_MEDIA",
        "com.markfoundry.gallery.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
    )

    /** Exactly what the merged debug manifest requests today (aapt2 dump permissions). */
    private val merged = library + listOf(
        "android.permission.USE_BIOMETRIC",
        "android.permission.FOREGROUND_SERVICE",
        "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.WAKE_LOCK",
        "android.permission.READ_MEDIA_AUDIO",
    )

    /** The permissions the app's own manifest declares (not the ones it removes from libraries). */
    private fun declared(): List<String> = Regex("""<uses-permission[^>]*android:name="([^"]+)"[^>]*>""")
        .findAll(File("src/main/AndroidManifest.xml").readText())
        .filter { !it.value.contains("tools:node=\"remove\"") }
        .map { it.groupValues[1] }
        .toList()

    @Test
    fun theScreensListCoversTheManifestWithPlainNames() {
        // Design 5.44: the list cannot drift from the manifest. Every declared permission gets a named row of its own
        // kind (not the raw-name fallback), and nothing else appears.
        val declared = declared()
        assertTrue(declared.isNotEmpty())
        val rows = PrivacyReport.rows(declared)
        assertEquals(declared.toSet(), rows.flatMap { it.permissions }.toSet())
        assertTrue(rows.toString(), rows.none { it.other })
        assertFalse(rows.any { it.kind == PrivacyReport.Kind.INTERNET })
        assertTrue(PrivacyReport.offline(declared))
    }

    @Test
    fun thePageNamesEveryPermissionOfTheMergedReleaseManifest() {
        // What ships: the release manifest after every library is merged in (the build makes it before unit tests run,
        // for its own permission check). Each permission is a named row; only androidx's internal one is under Other.
        val manifest = File("build/intermediates/merged_manifest/release").walkTopDown().firstOrNull { it.name == "AndroidManifest.xml" }
        assertTrue("the release merged manifest is built before unit tests (checkReleaseMergedManifest)", manifest != null)
        val requested = Regex("""<uses-permission(?:-sdk-23)?[^>]*android:name="([^"]+)"""").findAll(manifest!!.readText()).map { it.groupValues[1] }.toList()
        val rows = PrivacyReport.rows(requested)
        assertEquals(requested.toSet(), rows.flatMap { it.permissions }.toSet())
        assertTrue(rows.toString(), rows.none { it.kind == PrivacyReport.Kind.OTHER })
        assertTrue(rows.filter { it.other }.all { it.title == "Internal messages" })
        assertTrue(PrivacyReport.offline(requested))
    }

    @Test
    fun photoPermissionsShareOneRowAndLibraryOnesGoUnderOther() {
        val rows = PrivacyReport.rows(merged)
        assertEquals(
            listOf("Photos and videos", "Music and audio", "Photo locations", "Media management", "Fingerprint or face", "Notifications", "Work in the background", "Internal messages"),
            rows.map { it.title },
        )
        assertEquals(4, rows.first().permissions.size)
        assertEquals("To show your library", rows.first().why)
        assertEquals("Only for Library > Audio, asked for when you open it", rows[1].why)
        assertEquals("To show where a photo was taken and to group trips; places stay in a local index on this phone", rows[2].why)
        assertEquals("To move and delete without a prompt each time", rows[3].why)
        assertTrue(rows.last().other)
        assertEquals(merged.toSet(), rows.flatMap { it.permissions }.toSet())
    }

    @Test
    fun anUnknownPermissionIsShownByNameUnderOther() {
        val unknown = PrivacyReport.rows(merged + "android.permission.READ_CONTACTS").single { it.kind == PrivacyReport.Kind.OTHER }
        assertEquals("READ_CONTACTS", unknown.title)
        assertTrue(unknown.other)
    }

    @Test
    fun internetIsReportedFirstIfItEverAppears() {
        val rows = PrivacyReport.rows(merged + PrivacyReport.INTERNET)
        assertEquals(PrivacyReport.Kind.INTERNET, rows.first().kind)
        assertTrue(rows.first().why.startsWith("Requested"))
        assertFalse(PrivacyReport.offline(merged + PrivacyReport.INTERNET))
        assertEquals(1, rows.count { it.kind == PrivacyReport.Kind.INTERNET })
    }

    @Test
    fun statesAreRead() {
        val rows = PrivacyReport.rows(merged).associateBy { it.kind }
        val full = PrivacyReport.Facts("FULL", setOf("android.permission.ACCESS_MEDIA_LOCATION"), canManageMedia = false)
        assertEquals("Allowed", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.PHOTOS), full))
        assertEquals("Allowed", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.LOCATION), full))
        assertEquals("Off", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.MEDIA_MANAGEMENT), full))
        assertNull(PrivacyReport.state(rows.getValue(PrivacyReport.Kind.LIBRARY), full))
        val partial = PrivacyReport.Facts("PARTIAL", emptySet(), canManageMedia = true)
        assertEquals("Selected photos", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.PHOTOS), partial))
        assertEquals("Off", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.LOCATION), partial))
        assertEquals("On", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.MEDIA_MANAGEMENT), partial))
        assertEquals("Needs Android 12", PrivacyReport.state(rows.getValue(PrivacyReport.Kind.MEDIA_MANAGEMENT), partial.copy(canManageMedia = null)))
    }

    @Test
    fun audioIsAllowedByItsOwnPermissionOrByStorageBeforeAndroid13() {
        // formats: READ_MEDIA_AUDIO exists from Android 13; before it READ_EXTERNAL_STORAGE is what lets the app list audio.
        val audio = PrivacyReport.rows(merged).single { it.kind == PrivacyReport.Kind.AUDIO }
        assertEquals(listOf("android.permission.READ_MEDIA_AUDIO"), audio.permissions)
        assertFalse(audio.other)
        assertEquals("Off", PrivacyReport.state(audio, PrivacyReport.Facts("FULL", setOf("android.permission.READ_MEDIA_IMAGES"), canManageMedia = true)))
        assertEquals("Allowed", PrivacyReport.state(audio, PrivacyReport.Facts("NONE", setOf("android.permission.READ_MEDIA_AUDIO"), canManageMedia = true)))
        assertEquals("Allowed", PrivacyReport.state(audio, PrivacyReport.Facts("FULL", setOf("android.permission.READ_EXTERNAL_STORAGE"), canManageMedia = null)))
    }

    @Test
    fun scanNowAndTheVaultAreRealRows() {
        val rows = PrivacyReport.rows(merged)
        assertEquals("To open the Vault", rows.single { it.kind == PrivacyReport.Kind.BIOMETRIC }.why)
        assertEquals("Only for a scan or backup you start", rows.single { it.kind == PrivacyReport.Kind.NOTIFICATIONS }.why)
        // The foreground service, its type and the wake lock WorkManager holds are one row with one reason.
        val background = rows.single { it.kind == PrivacyReport.Kind.BACKGROUND }
        assertEquals(
            setOf("android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_DATA_SYNC", "android.permission.WAKE_LOCK"),
            background.permissions.toSet(),
        )
        assertFalse(background.other)
    }
}
