pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

// The Kotlin side of the package, a build of its own: the gallery app includes it (includeBuild), and it builds and tests alone.
rootProject.name = "sealed-bucket"
// The pure core, the JDK transport with the gateways, and the door to the Rust format layer (the generated bindings, and the tasks that build
// the native libraries).
include(":core", ":transport-jdk", ":rust-bridge")
// Test-only: the old JCA format code and Kotlin readers as the oracle the Rust layer is held to (never in a release build).
include(":oracle")
