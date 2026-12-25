import com.android.build.api.artifact.SingleArtifact
import javax.xml.parsers.DocumentBuilderFactory
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.w3c.dom.Element

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.markfoundry.gallery"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.markfoundry.gallery"
        // 30 = Android 11: trash/delete/write requests, MediaStore generation numbers, loadThumbnail.
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // ONNX Runtime ships ~75 MB of native code for four ABIs; every phone this runs on (Android 11+) is arm64.
        // The App Bundle route (Play) would split by ABI on its own; a sideloaded APK needs this.
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release {
            // No release key yet: signed with the debug key, local use only.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The two face models (assets/models/) are read whole by ONNX Runtime: stored, not compressed, so they load without a decompress.
    androidResources { noCompress += "onnx" }

    packaging {
        // BouncyCastle's post-quantum parameter tables (Picnic): 1.2 MB the Argon2id vault never reads.
        resources.excludes += "org/bouncycastle/pqc/**"
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Tests read the manifest directly (permission hygiene), the network config, and the pages that make claims about them.
        unitTests.all {
            it.inputs.file("src/main/AndroidManifest.xml").withPropertyName("manifest")
            it.inputs.file("src/main/res/xml/network_security_config.xml").withPropertyName("networkConfig")
            it.inputs.files("../README.md", "../PRIVACY.md", "../NOTICE", "../site/index.html", "../docs").withPropertyName("claims")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

/**
 * The privacy promise, checked on what ships: the MERGED release manifest (after every library's manifest is merged
 * in), not the source one. Since the owner's decision of 25 Dec 2026 the app may download model files, so INTERNET and
 * ACCESS_NETWORK_STATE are allowed (and nothing else about the network is: see below). Fails on RECEIVE_BOOT_COMPLETED,
 * on any permission that is not on the allow-list, on any custom permission other than the one androidx.core declares
 * for its own not-exported receivers, on an application that does not turn cleartext traffic off and name a network
 * security config, and on a network security config that allows cleartext for any host, trusts user-installed
 * certificates or has debug overrides. Runs before every unit test task, so `testDebugUnitTest` fails when a dependency
 * sneaks one in.
 */
abstract class MergedManifestPermissionCheck : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    /** The release build's network security config (src/main; a release override is a failure, see [releaseOverride]). */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val networkConfig: RegularFileProperty

    /** True when src/release has its own network security config or manifest, which this check would not see. */
    @get:Input
    abstract val releaseOverride: Property<Boolean>

    @get:Input
    abstract val applicationId: Property<String>

    @TaskAction
    fun check() {
        val android = "http://schemas.android.com/apk/res/android"
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(mergedManifest.get().asFile)
        fun names(tag: String): List<String> {
            val nodes = doc.getElementsByTagName(tag)
            return (0 until nodes.length).map { (nodes.item(it) as Element).getAttributeNS(android, "name") }
        }
        val receiverPermission = "${applicationId.get()}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        val allowed = setOf(
            "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED", "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.ACCESS_MEDIA_LOCATION", "android.permission.MANAGE_MEDIA",
            // People "Scan now" (owner decision 10).
            "android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.POST_NOTIFICATIONS", "android.permission.WAKE_LOCK",
            // Model downloads only (owner decision 12-25): the connection, and whether the phone is on Wi-Fi.
            "android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE",
            // Vault fingerprint unlock.
            "android.permission.USE_BIOMETRIC",
            // Library > Audio, asked for only when it opens (formats).
            "android.permission.READ_MEDIA_AUDIO",
            // androidx.core: a signature permission for the app's own not-exported dynamic receivers.
            receiverPermission,
        )
        val never = setOf("android.permission.RECEIVE_BOOT_COMPLETED")
        val used = names("uses-permission") + names("uses-permission-sdk-23")
        val problems = ArrayList<String>()
        problems += used.filter { it in never }.map { "$it must never be in the release manifest" }
        problems += used.filter { it !in never && it !in allowed }.map { "$it is not on the allow-list (app/build.gradle.kts)" }
        problems += names("permission").filter { it != receiverPermission }.map { "custom permission $it is not on the allow-list" }
        val app = doc.getElementsByTagName("application").item(0) as Element
        if (app.getAttributeNS(android, "usesCleartextTraffic") != "false") problems += "the application must set android:usesCleartextTraffic=\"false\""
        if (app.getAttributeNS(android, "networkSecurityConfig").isEmpty()) problems += "the application must name an android:networkSecurityConfig"
        val config = networkConfig.get().asFile.readText().replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        if (!Regex("""<base-config\s+cleartextTrafficPermitted="false"""").containsMatchIn(config)) problems += "the network security config must turn cleartext off in its base-config"
        if ("cleartextTrafficPermitted=\"true\"" in config) problems += "the network security config must not allow cleartext for any host"
        if ("<domain-config" in config) problems += "the network security config must not have per-domain exceptions"
        if ("debug-overrides" in config) problems += "the network security config must not have debug overrides"
        if ("src=\"user\"" in config) problems += "the network security config must not trust user-installed certificates"
        if (releaseOverride.get()) problems += "src/release must not override the manifest or the network security config"
        if (problems.isNotEmpty()) {
            throw GradleException("Merged release manifest ${mergedManifest.get().asFile}:\n" + problems.joinToString("\n") { "- $it" })
        }
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val check = tasks.register<MergedManifestPermissionCheck>("check${variant.name.replaceFirstChar(Char::uppercase)}MergedManifest") {
            group = "verification"
            description = "Fails when the merged ${variant.name} manifest asks for a permission outside the allow-list."
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            networkConfig.set(layout.projectDirectory.file("src/main/res/xml/network_security_config.xml"))
            releaseOverride.set(
                layout.projectDirectory.file("src/release/res/xml/network_security_config.xml").asFile.exists() ||
                    layout.projectDirectory.file("src/release/AndroidManifest.xml").asFile.exists(),
            )
            applicationId.set(variant.applicationId)
        }
        tasks.withType<Test>().configureEach { dependsOn(check) }
    }
}

// Only Apache-2.0 / MIT / BSD libraries. No network libraries (no OkHttp, Retrofit, Ktor, Coil network): the only connection
// is net/JdkTransport, for model downloads after consent.
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    // Animated GIF / WebP in the viewer (Apache-2.0).
    implementation("io.coil-kt.coil3:coil-gif:3.7.0")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-ui:1.11.2")
    // People: background face scan (Apache-2.0).
    implementation("androidx.work:work-runtime-ktx:2.11.2")
    // People: runs the YuNet and SFace face models on the device (MIT). Models are not bundled, see docs/models.md.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation("com.google.crypto.tink:tink-android:1.24.0") // Vault streaming AEAD (Apache-2.0)
    implementation("org.bouncycastle:bcprov-jdk18on:1.79") // Vault PIN KDF, pure-Java Argon2id (MIT)

    testImplementation("junit:junit:4.13.2")
    // org.json is a stub on the JVM; this real implementation is for tests only and is not shipped.
    testImplementation("org.json:json:20240303")
}
