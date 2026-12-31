package com.markfoundry.gallery

import com.markfoundry.gallerybuild.ManifestPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The privacy promise in the SOURCE manifest: the internet permission is there for one purpose, downloading model files
 * after the user says yes (so INTERNET and ACCESS_NETWORK_STATE are declared and cleartext is off), nothing else is
 * added to the network surface, no backup, and only the permissions the plan allows. What ships is checked on the merged
 * release manifest by the Gradle task `checkReleaseMergedManifest` (app/build.gradle.kts), which every unit test run
 * depends on. The code side of the promise (one gateway, consent first, a host list) is in `net/` and its tests.
 */
class ReleaseHygieneTest {
    private val manifest = File("src/main/AndroidManifest.xml").readText()
    private val config = File("src/main/res/xml/network_security_config.xml")

    private fun declared(permission: String) =
        Regex("""<uses-permission\s+android:name="android\.permission\.$permission"\s*/>""").containsMatchIn(manifest)

    @Test
    fun internetAndNetworkStateAreDeclaredForModelDownloadsOnly() {
        // Owner decision 12-25: the app downloads model files itself. INTERNET is an install-time permission, so it is declared;
        // the ask is the in-app consent that gates every connection (net/ModelGateway), and the host list.
        assertTrue(declared("INTERNET"))
        assertTrue(declared("ACCESS_NETWORK_STATE"))
        assertFalse(Regex("""android\.permission\.(INTERNET|ACCESS_NETWORK_STATE)"\s+tools:node="remove"""").containsMatchIn(manifest))
    }

    @Test
    fun theNetworkPermissionsExplainThemselvesInTheManifest() {
        val at = manifest.indexOf("android.permission.INTERNET")
        assertTrue(at > 0)
        val before = manifest.substring((at - 1500).coerceAtLeast(0), at)
        assertTrue("a comment above INTERNET says it is for downloading model files after consent", before.contains("model files") && before.contains("consent"))
    }

    @Test
    fun bootCompletedFromLibrariesStaysRemoved() {
        assertTrue(Regex("""android\.permission\.RECEIVE_BOOT_COMPLETED"\s+tools:node="remove"""").containsMatchIn(manifest))
    }

    @Test
    fun cleartextIsOffInTheManifestAndInTheNetworkConfig() {
        // The same parser-based policy the Gradle check runs on the merged files (ManifestPolicyTest feeds it bad ones).
        assertTrue("run from the app module: ${config.absolutePath}", config.isFile)
        assertEquals(emptyList<String>(), ManifestPolicy.checkNetworkConfig(config.readText()))
        assertEquals("network_security_config", ManifestPolicy.networkConfigName(manifest))
        // The source manifest is not a merged one (its permissions are tools:node edits), so only its cleartext attribute is read here.
        assertTrue(manifest.contains("""android:usesCleartextTraffic="false""""))
    }

    @Test
    fun noBuildTypeOtherThanDebugChangesTheNetworkConfig() {
        // Cleartext to the emulator's host (10.0.2.2) exists for the debug harness only. A release override would not be seen
        // by the check on the main file, so none may exist.
        assertFalse(File("src/release/res/xml/network_security_config.xml").exists())
        assertFalse(File("src/release/AndroidManifest.xml").exists())
        val debug = File("src/debug/res/xml/network_security_config.xml")
        if (debug.exists()) assertEquals(emptyList<String>(), ManifestPolicy.checkDebugNetworkConfig(debug.readText(), setOf("10.0.2.2")))
        // No flavor or build-type folder may carry a config or a manifest of its own that the main files do not show: the
        // Gradle check reads the merged resources, but a new variant should show up here as a deliberate decision.
        val extra = File("src").listFiles().orEmpty().filter { it.isDirectory && it.name !in setOf("main", "debug", "test") }.map { it.name }
        assertEquals("a new source set (flavor or build type) needs the privacy policy checked for it", emptyList<String>(), extra)
    }

    @Test
    fun noNetworkLibraryOrServiceIsDeclaredByTheApp() {
        for (word in listOf("WebView", "android:usesCleartextTraffic=\"true\"", "android.permission.CHANGE_NETWORK_STATE", "ACCESS_WIFI_STATE", "CHANGE_WIFI_STATE", "NEARBY_WIFI_DEVICES", "BLUETOOTH")) {
            assertFalse(word, manifest.contains(word))
        }
    }

    @Test
    fun scanNowForegroundServiceIsDeclaredWithItsType() {
        // Android 14+ refuses a foreground service whose type is not in the manifest (People "Scan now", docs/models.md).
        val service = Regex("""<service[^>]*SystemForegroundService[^>]*>""").find(manifest)?.value
        assertTrue("WorkManager's foreground service entry is missing", service != null)
        assertTrue(service!!, service.contains("""android:foregroundServiceType="dataSync|mediaProcessing""""))
        assertTrue(service, service.contains("""tools:node="merge""""))
        // Its permissions are declared, not removed: WorkManager holds a wake lock while the worker is in the foreground.
        for (p in listOf("FOREGROUND_SERVICE", "FOREGROUND_SERVICE_DATA_SYNC", "FOREGROUND_SERVICE_MEDIA_PROCESSING", "WAKE_LOCK", "POST_NOTIFICATIONS")) {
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
                // People "Scan now" (owner decision 10), Smart search indexing and model downloads: a foreground service the user started.
                "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_DATA_SYNC", "FOREGROUND_SERVICE_MEDIA_PROCESSING", "POST_NOTIFICATIONS", "WAKE_LOCK",
                // "Back up now" to a bucket as a user-initiated data transfer job (Android 14+).
                "RUN_USER_INITIATED_JOBS",
                // Model downloads only (owner decision 12-25): the connection, and whether the phone is on Wi-Fi.
                "INTERNET", "ACCESS_NETWORK_STATE",
                // Vault fingerprint unlock.
                "USE_BIOMETRIC",
                // Utilities > Audio, asked for only when it opens (formats).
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
        // The two launcher entries are exported aliases of MainActivity (icon/AppIconSwitcher); `<activity-alias` matches the pattern above.
        assertEquals(sortedSetOf(".LauncherDark", ".LauncherLight", ".MainActivity", ".ui.open.OpenWithActivity", ".ui.open.PickActivity"), exported)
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
