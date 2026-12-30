import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The ORACLE: the JCA format code of trunk 44c47874 and its text readers (index lines and segments, headers, Content-Range, the object
// address check, the share manifest), copied by copy.py under com.markfoundry.gallery.oracle (one change, the namespace),
// plus the differential harness (oracle.diff: generators, tamper catalogue, subjects, the runner). Test-only: only test configurations
// and the app's debug harness take it, never a release build. The copied classes call nothing of this repository (OracleCopyTest), so the
// oracle cannot call the code it judges; only the harness's Bindings subject compiles against the generated bindings.
plugins {
    `java-library`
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
    sourceSets.configureEach {
        languageSettings.optIn("com.markfoundry.gallery.oracle.backup.cloud.SealedBucketInternal")
    }
    // The tests also drive the package's own classes (the subject that, after the swap, is Rust through its wrappers).
    sourceSets.matching { it.name == "test" }.configureEach {
        languageSettings.optIn("com.markfoundry.gallery.backup.cloud.SealedBucketInternal")
    }
}

dependencies {
    // Android has org.json built in (the oracle reads entries as the phone did); a plain JVM run adds the jar.
    compileOnly("org.json:json:20240303")
    // The Bindings subject calls the generated classes; whoever runs it (these tests, the app's debug build through :cloudcore) brings them.
    compileOnly(project(":cloudcore-rust"))

    testImplementation(project(":cloudcore"))
    testImplementation(project(":cloudcore-rust"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

tasks.test {
    // The copy check reads the sources; the host subject runs a gcb binary built outside Gradle (build-host.sh), named by -Poracle.gcb.
    inputs.files("src/main", "oracle-sources.txt", "../tools/vectors/OracleDriver.java").withPropertyName("oracleSources")
    systemProperty("oracle.root", projectDir.path)
    systemProperty("oracle.work", layout.buildDirectory.dir("oracle-work").get().asFile.path)
    providers.gradleProperty("oracle.gcb").orNull?.let {
        systemProperty("oracle.gcb", it)
        inputs.file(it).withPropertyName("gcb")
    }
    providers.gradleProperty("oracle.seeds").orNull?.let { systemProperty("oracle.seeds", it) }
    providers.gradleProperty("oracle.cases").orNull?.let { systemProperty("oracle.cases", it) }
    testLogging {
        showStandardStreams = true
    }
}

// JNA and the macOS libgcb_ffi on the test path, built first (G1's one place for it).
apply(from = rootProject.file("gradle/rust-tests.gradle.kts"))

// A planted-bug run points the tests at a library built from a scratch copy of rust/ (under tmp/): -Poracle.lib=<folder of libgcb_ffi.dylib>
// takes the place of the library path the line above sets.
providers.gradleProperty("oracle.lib").orNull?.let { lib ->
    tasks.test {
        inputs.dir(lib).withPropertyName("plantedLib")
        val test = this
        doFirst { test.jvmArgs = test.jvmArgs.orEmpty().filterNot { it.startsWith("-Djna.library.path=") } + "-Djna.library.path=$lib" }
    }
}

// The Kotlin JVM plugin puts its scripting compiler plugin (for .kts script sources) on every compilation's plugin classpath. This module
// has no scripts, and that plugin's 2.5.0 jars are not in the offline Gradle cache.
configurations.matching { it.name.startsWith("kotlinCompilerPluginClasspath") }.configureEach {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-scripting-compiler-embeddable")
}
