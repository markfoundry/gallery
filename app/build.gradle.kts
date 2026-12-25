import com.android.build.api.artifact.SingleArtifact
import com.markfoundry.gallerybuild.ManifestPolicy
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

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

    // The release privacy policy lives in buildSrc (so the Gradle check can use it); the unit tests feed it bad files too.
    sourceSets {
        getByName("test").java.srcDir("../buildSrc/src/main/java")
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
    implementation("androidx.heifwriter:heifwriter:1.2.0") // heicconv: Cleanup "Save space: JPG to HEIC" (Apache-2.0)

    testImplementation("junit:junit:4.13.2")
    // org.json is a stub on the JVM; this real implementation is for tests only and is not shipped.
    testImplementation("org.json:json:20240303")
}
