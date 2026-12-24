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

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Tests read the manifest directly (permission hygiene).
        unitTests.all { it.inputs.file("src/main/AndroidManifest.xml").withPropertyName("manifest") }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

// Only Apache-2.0 / MIT / BSD libraries. No network libraries: the app never has the INTERNET permission.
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
