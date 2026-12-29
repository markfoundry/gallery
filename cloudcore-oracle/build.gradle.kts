import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The ORACLE: the JCA format code of trunk 44c47874, copied by copy.py under com.markfoundry.gallery.oracle (one change, the namespace),
// plus the differential harness (oracle.diff: generators, tamper catalogue, the subject interface). Test-only: only test configurations
// and the app's debug harness take it, never a release build. Main depends on nothing of this repository, so the oracle cannot call the
// code it judges.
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

    testImplementation(project(":cloudcore"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

tasks.test {
    // The copy check reads the sources; the host subject runs a gcb binary built outside Gradle (build-host.sh), named by -Poracle.gcb.
    inputs.files("src/main", "oracle-sources.txt").withPropertyName("oracleSources")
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

// The Kotlin JVM plugin puts its scripting compiler plugin (for .kts script sources) on every compilation's plugin classpath. This module
// has no scripts, and that plugin's 2.5.0 jars are not in the offline Gradle cache.
configurations.matching { it.name.startsWith("kotlinCompilerPluginClasspath") }.configureEach {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-scripting-compiler-embeddable")
}
