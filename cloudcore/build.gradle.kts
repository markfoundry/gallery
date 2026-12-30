import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The cloud backup core: format, keys, ids, the bucket client, the engines and the cloud library. Plain JVM: no Android, no socket. It
// builds calls; the host sends them (cloudcore-jdk on the phone).
plugins {
    `java-library`
    // Helpers the tests of this module, of cloudcore-jdk and of a host app share (a recording log, accessors). Never in a release build.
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
    // What is marked @SealedBucketInternal is the package's own: a compile error for a host app, which never opts in. This module's code
    // uses it too (the marker also binds the module that declares it), so its main, tests and fixtures opt in; no other source set does.
    sourceSets.matching { it.name in setOf("main", "test", "testFixtures") }.configureEach {
        languageSettings.optIn("com.markfoundry.gallery.backup.cloud.SealedBucketInternal")
    }
}

dependencies {
    // The Rust format layer behind its facade. `implementation`, never `api`: a host app must not see the generated bindings.
    implementation(project(":cloudcore-rust"))
    // The library's reads are suspending and its state is a StateFlow (CloudLibraryApi), so a host builds on the same coroutines. The
    // -jvm coordinate: the plain one is not in the offline cache; the app resolves the same version.
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.10.2")
    // Android has org.json built in; a plain JVM host adds the jar itself. Not shipped by this module.
    compileOnly("org.json:json:20240303")
    // Compile only, like the main code: a debug build that takes the fixtures uses the platform's org.json, and tests add the jar.
    testFixturesCompileOnly("org.json:json:20240303")
    // The engine harness (EngineHarnessKit) drives the Rust engine for a host's debug build, as the tests do.
    testFixturesImplementation(project(":cloudcore-rust"))

    // The old JCA format code, test-only: the fixed-salt cases and the differential tests judge the Rust-backed classes against it.
    testImplementation(project(":cloudcore-oracle"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// Tests that reach the Rust library: JNA and the macOS build of libgcb_ffi are on the test path.
apply(from = rootProject.file("gradle/rust-tests.gradle.kts"))

// The signer, code and vector tests compare the committed vectors with what the code makes: a changed vector must run them again.
// The package's own guards (PackageLogTest, PackageTextTest) read the JDK module's files and the API page too: a change there runs them again.
tasks.test {
    inputs.files("../vectors").withPropertyName("vectors")
    inputs.files("../cloudcore-jdk/src", "../cloudcore-jdk/build.gradle.kts", "../cloudcore-rust/src", "../cloudcore-rust/build.gradle.kts", "../docs/PACKAGE_API.md").withPropertyName("packageFiles")
}

// The Kotlin JVM plugin puts its scripting compiler plugin (for .kts script sources) on every compilation's plugin classpath. This module
// has no scripts, and that plugin's 2.5.0 jars are not in the offline Gradle cache.
configurations.matching { it.name.startsWith("kotlinCompilerPluginClasspath") }.configureEach {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-scripting-compiler-embeddable")
}
