import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The one way out of the cloud core: the JDK transport (the only class that opens a connection) and the bucket and share gateways,
// which ask for consent before every request. The fake servers the tests run against are its test fixtures.
plugins {
    `java-library`
    `java-test-fixtures`
    // No version: the root build has the Kotlin Gradle plugin on its classpath already, and builds run offline.
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
    // What the core marks @SealedBucketInternal: the tests and fixtures here use it (a host app never opts in). Main does not need it.
    sourceSets.matching { it.name in setOf("test", "testFixtures") }.configureEach {
        languageSettings.optIn("com.markfoundry.gallery.backup.cloud.SealedBucketInternal")
    }
}

dependencies {
    api(project(":cloudcore"))
    // Android has org.json built in; a plain JVM host adds the jar itself. Not shipped by this module.
    compileOnly("org.json:json:20240303")

    // Compile only, like the main code: a debug build that takes the fixtures uses the platform's org.json, and tests add the jar.
    testFixturesCompileOnly("org.json:json:20240303")
    // The core's helpers (the recording log, accessors): these fixtures and the tests here build on them, and so does whoever takes these fixtures.
    testFixturesApi(testFixtures(project(":cloudcore")))

    // The old JCA format code, test-only: the fixed-salt cases and the differential tests judge the Rust-backed classes against it.
    testImplementation(project(":cloudcore-oracle"))
    // The engine's generated types, for the tests that drive the Rust engine itself (the core takes this module with implementation).
    testImplementation(project(":cloudcore-rust"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// The tests seal and open through the Rust library (the core's dependency): JNA and the macOS build of libgcb_ffi are on the test path.
apply(from = rootProject.file("gradle/rust-tests.gradle.kts"))

// The share vector test compares the committed share vectors with what the creator makes: a changed vector must run it again.
tasks.test {
    inputs.files("../vectors").withPropertyName("vectors")
}

// The Kotlin JVM plugin puts its scripting compiler plugin (for .kts script sources) on every compilation's plugin classpath. This module
// has no scripts, and that plugin's 2.5.0 jars are not in the offline Gradle cache.
configurations.matching { it.name.startsWith("kotlinCompilerPluginClasspath") }.configureEach {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-scripting-compiler-embeddable")
}
