package com.markfoundry.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The privacy promise in the SOURCE manifest: no INTERNET, no backup, and only the permissions the plan allows. What
 * ships is checked on the merged release manifest by the Gradle task `checkReleaseMergedManifest` (app/build.gradle.kts),
 * which every unit test run depends on.
 */
class ReleaseHygieneTest {
    private val manifest = File("src/main/AndroidManifest.xml").readText()

    @Test
    fun internetIsMarkedForRemovalFromTheMergedManifest() {
        // tools:node="remove" keeps a dependency from adding it back.
        assertTrue(Regex("""android\.permission\.INTERNET"\s+tools:node="remove"""").containsMatchIn(manifest))
    }

    @Test
    fun networkAndBootPermissionsFromLibrariesAreRemoved() {
        for (p in listOf("ACCESS_NETWORK_STATE", "RECEIVE_BOOT_COMPLETED")) {
            assertTrue(p, Regex("""android\.permission\.$p"\s+tools:node="remove"""").containsMatchIn(manifest))
        }
    }

    @Test
    fun scanNowForegroundServiceIsDeclaredWithItsType() {
        // Android 14+ refuses a foreground service whose type is not in the manifest (People "Scan now", docs/models.md).
        val service = Regex("""<service[^>]*SystemForegroundService[^>]*>""").find(manifest)?.value
        assertTrue("WorkManager's foreground service entry is missing", service != null)
        assertTrue(service!!, service.contains("""android:foregroundServiceType="dataSync""""))
        assertTrue(service, service.contains("""tools:node="merge""""))
        // Its permissions are declared, not removed: WorkManager holds a wake lock while the worker is in the foreground.
        for (p in listOf("FOREGROUND_SERVICE", "FOREGROUND_SERVICE_DATA_SYNC", "WAKE_LOCK", "POST_NOTIFICATIONS")) {
            assertFalse(p, Regex("""android\.permission\.$p"\s+tools:node="remove"""").containsMatchIn(manifest))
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
                // People "Scan now" only (owner decision 10).
                "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_DATA_SYNC", "POST_NOTIFICATIONS", "WAKE_LOCK",
                // Vault fingerprint unlock.
                "USE_BIOMETRIC",
                // Library > Audio, asked for only when it opens (formats).
                "READ_MEDIA_AUDIO",
            ),
            declared,
        )
    }

    @Test
    fun otherAppsCanOnlyAskToViewShareInOrPick() {
        // formats: "Open with" (VIEW), share-in (SEND, SEND_MULTIPLE) and the picker (GET_CONTENT, PICK); nothing else
        // (no BROWSABLE, so no web link opens the app) and no exported provider, service or receiver of its own.
        val actions = Regex("""<action\s+android:name="([^"]+)"""").findAll(manifest).map { it.groupValues[1].removePrefix("android.intent.action.") }.toSortedSet()
        assertEquals(sortedSetOf("GET_CONTENT", "MAIN", "PICK", "SEND", "SEND_MULTIPLE", "VIEW"), actions)
        assertFalse(manifest.contains("android.intent.category.BROWSABLE"))
        val exported = Regex("""<(activity|provider|service|receiver)\b[^>]*android:exported="true"[^>]*>""").findAll(manifest)
            .map { Regex("""android:name="([^"]+)"""").find(it.value)!!.groupValues[1] }.toSortedSet()
        assertEquals(sortedSetOf(".MainActivity", ".ui.open.OpenWithActivity", ".ui.open.PickActivity"), exported)
        // The viewer takes photos, videos and audio, only from content: and file: Uris; share-in and the picker photos and videos.
        val schemes = Regex("""android:scheme="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toSortedSet()
        assertEquals(sortedSetOf("content", "file"), schemes)
        val types = Regex("""android:mimeType="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toSortedSet()
        assertEquals(
            sortedSetOf("application/ogg", "audio/*", "image/*", "video/*", "vnd.android.cursor.dir/image", "vnd.android.cursor.dir/video"),
            types,
        )
    }

    @Test
    fun noBroadStorageAccess() {
        assertFalse(manifest.contains("MANAGE_EXTERNAL_STORAGE"))
        assertFalse(manifest.contains("QUERY_ALL_PACKAGES"))
    }

    @Test
    fun onnxRuntimeKeepsItsNamesBecauseItsNativeCodeLooksClassesUpByName() {
        // 12-25 on the S24: Smart search and People crashed in OrtSession.run with "JNI DETECTED ERROR: java_class == null in
        // GetMethodID". The native library finds ai.onnxruntime classes by name and R8 had renamed them. Unit tests and the
        // emulator ran debug builds, which are not shrunk, so only a release build on a phone showed it.
        val rules = File("proguard-rules.pro").readText()
        assertTrue(Regex("""(?m)^-keep\s+class\s+ai\.onnxruntime\.\*\*\s*\{\s*\*;\s*\}""").containsMatchIn(rules))
    }
}
