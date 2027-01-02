import com.android.build.api.artifact.SingleArtifact
import com.markfoundry.gallerybuild.ManifestPolicy
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The Play upload key. tools/play/make-upload-key.sh (run by the owner) writes the gitignored keystore.properties at the repo
// root, with the keys storeFile (absolute path), storePassword, keyAlias and keyPassword; no key material is ever in the repo.
// Without it `assembleRelease` still works (signed with the debug key, for the emulator and for measuring) and says so, but
// `bundleRelease`, the file Play takes, fails with a message until the key is there.
val uploadKeyFile = rootProject.file("keystore.properties")
val uploadKeyProblem: String? = if (!uploadKeyFile.isFile) {
    "keystore.properties not found at ${uploadKeyFile.path}"
} else {
    val found = Properties().apply { uploadKeyFile.inputStream().use { load(it) } }
    val missing = listOf("storeFile", "storePassword", "keyAlias", "keyPassword").filter { found.getProperty(it).isNullOrBlank() }
    when {
        missing.isNotEmpty() -> "keystore.properties has no value for ${missing.joinToString()}"
        !File(found.getProperty("storeFile")).isFile -> "keystore.properties names a storeFile that does not exist"
        else -> null
    }
}
val uploadKey: Properties? = if (uploadKeyProblem == null) Properties().apply { uploadKeyFile.inputStream().use { load(it) } } else null

// The app's version for the store: gradle.properties (appVersionCode, appVersionName). Bump both there, see docs/play/BUILD-AND-RELEASE.md.
val appVersionCodeValue = providers.gradleProperty("appVersionCode").get().toInt()
val appVersionNameValue = providers.gradleProperty("appVersionName").get()

// The app's name (gradle.properties, appName): the launcher label as the generated string app_name, and AppInfo.NAME / AppInfo.SLUG for the texts.
val appNameValue = providers.gradleProperty("appName").get()
val appNameIsFinalValue = providers.gradleProperty("appNameIsFinal").get().toBooleanStrict()
val appSlugValue = appNameValue.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
check(Regex("""[\p{L}\p{N}][\p{L}\p{N} ._-]*""").matches(appNameValue)) { "appName in gradle.properties may hold letters, digits, spaces, dots, dashes and underscores only: $appNameValue" }
check(appSlugValue.isNotEmpty()) { "appName in gradle.properties needs at least one letter or digit" }

android {
    namespace = "com.markfoundry.gallery"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.markfoundry.gallery"
        // 30 = Android 11: trash/delete/write requests, MediaStore generation numbers, loadThumbnail.
        minSdk = 30
        // OldTargetApi: 36 is Play's minimum and what the app is reviewed for (docs/play/BUILD-AND-RELEASE.md); raising it means reading API 37's behaviour changes first.
        //noinspection OldTargetApi
        targetSdk = 36
        versionCode = appVersionCodeValue
        versionName = appVersionNameValue
        resValue("string", "app_name", appNameValue)
        buildConfigField("String", "APP_NAME", "\"$appNameValue\"")
        buildConfigField("String", "APP_SLUG", "\"$appSlugValue\"")
        buildConfigField("boolean", "APP_NAME_IS_FINAL", "$appNameIsFinalValue")
        // ONNX Runtime ships ~75 MB of native code for four ABIs; every phone this runs on (Android 11+) is arm64.
        // Kept for the bundle too: the .aab carries arm64-v8a native code only.
        //noinspection ChromeOsAbiSupport
        ndk { abiFilters += "arm64-v8a" }
    }

    if (uploadKey != null) {
        signingConfigs.create("upload") {
            storeFile = File(uploadKey.getProperty("storeFile"))
            storePassword = uploadKey.getProperty("storePassword")
            keyAlias = uploadKey.getProperty("keyAlias")
            keyPassword = uploadKey.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            // The upload key when keystore.properties is there, else the debug key (local use only, see requireUploadKey below).
            signingConfig = signingConfigs.getByName(if (uploadKey != null) "upload" else "debug")
            // Play shows native crash frames by function name when the bundle carries the symbol table.
            ndk { debugSymbolLevel = "SYMBOL_TABLE" }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        buildConfig = true
        resValues = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The two face models (assets/models/) are read whole by ONNX Runtime: stored, not compressed, so they load without a decompress.
    androidResources { noCompress += "onnx" }

    packaging {
        // Native libraries stay uncompressed in the APK and are page aligned (16 KB), so Android 15+ maps them from the file.
        jniLibs {
            useLegacyPackaging = false
            // Cargo already strips this one. Keeping AGP's hands off it makes the shipped file the very one sealed-bucket/rust/ builds, which verify-release.sh compares.
            keepDebugSymbols += "**/libgcb_ffi.so"
        }
        // BouncyCastle's post-quantum parameter tables (Picnic): 1.2 MB the Argon2id vault never reads.
        resources.excludes += "org/bouncycastle/pqc/**"
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    sourceSets {
        // The release privacy policy lives in buildSrc (so the Gradle check can use it); the unit tests feed it bad files too.
        getByName("test").java.srcDir("../buildSrc/src/main/java")
        // The Rust format layer's native library (:rust-bridge builds it from sealed-bucket/rust/): arm64-v8a only, like every other native library here.
        getByName("main").jniLibs.srcDir("../sealed-bucket/kotlin/rust-bridge/build/jniLibs")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Tests read the manifest directly (permission hygiene), the network config, and the pages that make claims about them.
        unitTests.all {
            it.inputs.file("src/main/AndroidManifest.xml").withPropertyName("manifest")
            it.inputs.file("src/main/res/xml/network_security_config.xml").withPropertyName("networkConfig")
            it.inputs.file("../tools/play/release-manifest.reviewed.txt").withPropertyName("reviewedManifest")
            it.inputs.files("../README.md", "../PRIVACY.md", "../NOTICE", "../site", "../docs", "../sealed-bucket/spec").withPropertyName("claims")
            // The vector tests compare the committed vectors with what the format code makes: a changed vector must run them again.
            it.inputs.files("../sealed-bucket/vectors").withPropertyName("vectors")
            // The guards over every line of code read the cloud package's sources as text (SourceScan.packageModules).
            it.inputs.files("../sealed-bucket/kotlin/core/src", "../sealed-bucket/kotlin/core/build.gradle.kts", "../sealed-bucket/kotlin/transport-jdk/src", "../sealed-bucket/kotlin/transport-jdk/build.gradle.kts", "../sealed-bucket/kotlin/rust-bridge/src").withPropertyName("packageSources")
            // RustNativeBuildTest reads how the Rust library is built, packed and kept in a release, and the licence texts it ships with.
            it.inputs.files("../sealed-bucket/kotlin/rust-bridge/build.gradle.kts", "../sealed-bucket/kotlin/gradle/rust-tests.gradle.kts", "../settings.gradle.kts", "../sealed-bucket/kotlin/settings.gradle.kts", "../licenses", "build.gradle.kts", "proguard-rules.pro").withPropertyName("rustBuildFiles")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

// Every variant packs the Rust library, so it is built before anything else of the app (the .so is a source folder of the build, not a task output of this module).
tasks.named("preBuild") { dependsOn(gradle.includedBuild("sealed-bucket").task(":rust-bridge:androidLib")) }

// A variant that packs libgcb_ffi.so without JNA's libjnidispatch.so cannot use the format layer on a phone (decision D1): its build fails, unless
// -Pjna.missing.ok=true names it a build that is never installed.
val jnaMissingOk = providers.gradleProperty("jna.missing.ok").map { it == "true" }.orElse(false)
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("NativeLibs") }.configureEach {
    val missingOk = jnaMissingOk
    // The check runs on every build: the property is an input, and the task is never up to date or taken from the cache (a flagged build's
    // result must not let an unflagged one through).
    inputs.property("jnaMissingOk", missingOk)
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
    doLast {
        val packed = outputs.files.asFileTree.files.map { it.name }.toSet()
        if ("libgcb_ffi.so" in packed && "libjnidispatch.so" !in packed) {
            val what = "$name packs libgcb_ffi.so without JNA's libjnidispatch.so: on a phone every cloud call would refuse"
            if (!missingOk.get()) throw GradleException("$what. Add JNA (D1), or pass -Pjna.missing.ok=true for a build that is never installed")
            logger.warn("NOT INSTALLABLE: $what (-Pjna.missing.ok=true)")
        }
    }
}

// The unit tests run on this Mac: JNA and the macOS build of the same Rust library are on their path.
apply(from = rootProject.file("sealed-bucket/kotlin/gradle/rust-tests.gradle.kts"))

/**
 * The privacy promise, checked on what ships: the MERGED release manifest (after every library's manifest is merged in)
 * and the MERGED resources (after every flavor, build type and library is merged in), parsed as XML by
 * buildSrc `ManifestPolicy`, the same code the unit tests feed bad files to. Since the owner's decision of 25 Dec 2026 the
 * app may download model files, so INTERNET and ACCESS_NETWORK_STATE are allowed and nothing else about the network is:
 * the task fails on RECEIVE_BOOT_COMPLETED, on any permission that is not on the allow-list, on an application that does
 * not set usesCleartextTraffic to false and name a network security config, and on a merged config that allows cleartext
 * anywhere, has an exception or a debug override, or trusts anything but the system certificates. It runs before
 * assembleRelease, bundleRelease, the package tasks and every unit test task, so neither a build nor a test run can
 * skip it.
 */
abstract class MergedManifestPermissionCheck : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    /** The variant's merged resources (app, build type, flavors and libraries): the `<name>.xml` the manifest names is checked in every xml folder (also the qualified ones). */
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedResources: DirectoryProperty

    @get:Input
    abstract val applicationId: Property<String>

    @TaskAction
    fun check() {
        val manifest = mergedManifest.get().asFile
        val xml = manifest.readText()
        val problems = ArrayList<String>(ManifestPolicy.checkManifest(xml, applicationId.get()))
        val name = ManifestPolicy.networkConfigName(xml)
        if (name != null) {
            val configs = mergedResources.get().asFile.listFiles().orEmpty()
                .filter { it.isDirectory && (it.name == "xml" || it.name.startsWith("xml-")) }
                .map { File(it, "$name.xml") }.filter { it.isFile }
            if (configs.isEmpty()) problems += "the merged resources have no xml/$name.xml, which the manifest names as its network security config"
            for (config in configs) problems += ManifestPolicy.checkNetworkConfig(config.readText()).map { "${config.parentFile.name}/${config.name}: $it" }
        }
        if (problems.isNotEmpty()) {
            throw GradleException("Merged release manifest $manifest:\n" + problems.joinToString("\n") { "- $it" })
        }
    }
}

/**
 * The Play artefact needs the upload key: `bundleRelease` stops here, before anything is compiled, unless keystore.properties is
 * complete (or Android Studio's "Generate Signed Bundle" passes its own key). `-Pplay.localBundle=true` builds the bundle with the
 * debug key for inspection only (tools/play/verify-release.sh uses it and reports the signing check as FAIL); Play rejects it.
 * `assembleRelease` without the key prints a warning instead.
 */
val requireUploadKey = tasks.register("requireUploadKey") {
    group = "verification"
    description = "Fails bundleRelease without the Play upload key; warns on assembleRelease without it."
    val problem = uploadKeyProblem
    val studioKey = providers.gradleProperty("android.injected.signing.store.file").isPresent
    val localBundle = providers.gradleProperty("play.localBundle").orNull == "true"
    onlyIf { gradle.taskGraph.hasTask(":app:bundleRelease") || gradle.taskGraph.hasTask(":app:assembleRelease") }
    doLast {
        if (problem == null || studioKey) return@doLast
        if (gradle.taskGraph.hasTask(":app:bundleRelease")) {
            if (!localBundle) {
                throw GradleException(
                    "bundleRelease needs the Play upload key: $problem.\n" +
                        "Create it with `tools/play/make-upload-key.sh` (it asks for the passwords and writes keystore.properties),\n" +
                        "or pass -Pplay.localBundle=true to build a debug-signed bundle for inspection only (Play rejects it).",
                )
            }
            logger.warn("WARNING: -Pplay.localBundle=true: this bundle is signed with the DEBUG key. Inspection only, Play rejects it.")
        } else {
            logger.warn("WARNING: assembleRelease is signed with the DEBUG key ($problem). Fine for the emulator, never for sharing.")
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(requireUploadKey) }

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val title = variant.name.replaceFirstChar(Char::uppercase)
        val check = tasks.register<MergedManifestPermissionCheck>("check${title}MergedManifest") {
            group = "verification"
            description = "Fails when the merged ${variant.name} manifest or network config breaks the privacy policy."
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            mergedResources.set(layout.buildDirectory.dir("intermediates/packaged_res/${variant.name}/package${title}Resources"))
            applicationId.set(variant.applicationId)
            dependsOn("package${title}Resources")
        }
        tasks.withType<Test>().configureEach { dependsOn(check) }
        // A build cannot skip it: the APK, the bundle and their package steps all run it first.
        val shipping = setOf("assemble$title", "bundle$title", "package$title", "package${title}Bundle")
        tasks.matching { it.name in shipping }.configureEach { dependsOn(check) }
    }
}

/**
 * What ships, library by library: every `group:name` on the release runtime classpath, transitive ones included, one per
 * line. The unit tests compare it with the checked-in `src/test/resources/shipped-artifacts.txt` and fail on ANY difference,
 * and on any library that can open a connection (OkHttp, Cronet, Ktor, Coil's network module, a data source for http...), so
 * a new dependency, or a new transitive one a version bump brings in, is a reviewed change and cannot arrive unnoticed.
 */
abstract class ShippedArtifacts : DefaultTask() {
    @get:Input
    abstract val artifacts: SetProperty<String>

    @get:OutputFile
    abstract val list: RegularFileProperty

    @TaskAction
    fun write() {
        list.get().asFile.apply { parentFile.mkdirs() }.writeText(artifacts.get().sorted().joinToString("\n", postfix = "\n"))
    }
}

val shippedArtifacts = tasks.register<ShippedArtifacts>("shippedArtifacts") {
    group = "verification"
    description = "Writes the group:name of every library on the release runtime classpath."
    artifacts.set(
        provider {
            configurations.getByName("releaseRuntimeClasspath").incoming.resolutionResult.allComponents
                .filter { it.id !is ProjectComponentIdentifier }
                .mapNotNull { it.moduleVersion?.let { m -> "${m.group}:${m.name}" } }
                .toSet()
        },
    )
    list.set(layout.buildDirectory.file("generated/shipped-artifacts.txt"))
}

tasks.withType<Test>().configureEach {
    dependsOn(shippedArtifacts)
    inputs.file(shippedArtifacts.flatMap { it.list }).withPropertyName("shippedArtifactsList")
}

// Apache-2.0 / MIT / BSD libraries, and one exception: UniFFI, inside the Rust library (libgcb_ffi.so), is MPL-2.0 (NOTICE says where its
// source is; the owner decides whether that stands). No network libraries (no OkHttp, Retrofit, Ktor, Coil network): the only connection
// is net/JdkTransport, for model downloads after consent and for the user's own cloud backup (the cloud package).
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
    // People: runs the face models (bundled in assets/models/) and the downloaded models on the device (MIT), see docs/models.md.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation("com.google.crypto.tink:tink-android:1.24.0") // Vault streaming AEAD (Apache-2.0)
    implementation("org.bouncycastle:bcprov-jdk18on:1.79") // Vault PIN KDF, pure-Java Argon2id (MIT)
    implementation("androidx.heifwriter:heifwriter:1.2.0") // heicconv: Cleanup "Save space: JPG to HEIC" (Apache-2.0)
    // The cloud backup package: the core, and the JDK transport that is its only way to the network.
    implementation("com.markfoundry.sealedbucket:core")
    implementation("com.markfoundry.sealedbucket:transport-jdk")

    testImplementation("junit:junit:4.13.2")
    // The fake bucket and share service the cloud tests run against, and the loopback network of the tests and debug harnesses.
    // Never in a release build.
    testImplementation(testFixtures("com.markfoundry.sealedbucket:transport-jdk"))
    debugImplementation(testFixtures("com.markfoundry.sealedbucket:transport-jdk"))
    // The core's own test helpers (the recording log, accessors for what the tests and debug harnesses check). Never in a release build.
    testImplementation(testFixtures("com.markfoundry.sealedbucket:core"))
    debugImplementation(testFixtures("com.markfoundry.sealedbucket:core"))
    // org.json is a stub on the JVM; this real implementation is for tests only and is not shipped.
    testImplementation("org.json:json:20240303")
    // JNA for the Rust bindings (:rust-bridge, a runtime dependency of the core): the aar carries libjnidispatch.so for the phone (the other
    // ABIs are dropped by abiFilters). Apache-2.0, see NOTICE.
    implementation("net.java.dev.jna:jna:${providers.gradleProperty("jnaVersion").get()}@aar")
}
