// The Kotlin Gradle plugin by its artifact (no plugin marker: builds run offline, and the cache holds the artifact the app's build uses).
// The modules apply `org.jetbrains.kotlin.jvm` without a version.
buildscript {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
        // The version the app's build settles on (its Android plugin asks for it): one set of artifacts for both builds, so either builds offline
        // from the same cache.
        constraints { classpath("com.google.errorprone:error_prone_annotations:2.28.0") }
    }
}

// The coordinates a host build names: com.markfoundry.sealedbucket:core, :transport-jdk, :rust-bridge, :oracle. An including build
// (the gallery app) gets these projects in place of the coordinates.
subprojects {
    group = "com.markfoundry.sealedbucket"
}
