package com.markfoundry.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The privacy promise, checked: no INTERNET, no backup, and only the permissions the plan allows. */
class ReleaseHygieneTest {
    private val manifest = File("src/main/AndroidManifest.xml").readText()

    @Test
    fun internetIsRemovedFromTheMergedManifest() {
        // tools:node="remove" keeps a dependency from adding it back.
        assertTrue(Regex("""android\.permission\.INTERNET"\s+tools:node="remove"""").containsMatchIn(manifest))
    }

    @Test
    fun networkAndWakeLockPermissionsFromLibrariesAreRemoved() {
        for (p in listOf("ACCESS_NETWORK_STATE", "WAKE_LOCK", "FOREGROUND_SERVICE", "RECEIVE_BOOT_COMPLETED")) {
            assertTrue(p, Regex("""android\.permission\.$p"\s+tools:node="remove"""").containsMatchIn(manifest))
        }
    }

    @Test
    fun appBacksUpNothing() {
        assertTrue(manifest.contains("""android:allowBackup="false""""))
        assertTrue(manifest.contains("@xml/data_extraction_rules"))
        assertTrue(manifest.contains("@xml/backup_rules"))
    }

    @Test
    fun onlyTheAllowedPermissionsAreDeclared() {
        val declared = Regex("""<uses-permission[^>]*android:name="([^"]+)"[^>]*>""")
            .findAll(manifest)
            .filter { !it.value.contains("tools:node=\"remove\"") }
            .map { it.groupValues[1].removePrefix("android.permission.") }
            .toSortedSet()
        assertEquals(
            sortedSetOf(
                "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_MEDIA_VISUAL_USER_SELECTED",
                "READ_EXTERNAL_STORAGE", "ACCESS_MEDIA_LOCATION", "MANAGE_MEDIA",
            ),
            declared,
        )
    }

    @Test
    fun noBroadStorageAccess() {
        assertFalse(manifest.contains("MANAGE_EXTERNAL_STORAGE"))
        assertFalse(manifest.contains("QUERY_ALL_PACKAGES"))
    }
}
