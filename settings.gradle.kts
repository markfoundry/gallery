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

rootProject.name = "gallery"
include(":app")
// The cloud backup package, built in place until it has a repository of its own: the pure core, the JDK transport with the gateways, and
// the door to the Rust format layer (the generated bindings, and the tasks that build the native libraries).
include(":cloudcore", ":cloudcore-jdk", ":cloudcore-rust")
// Test-only: the old JCA format code and Kotlin readers as the oracle the Rust layer is held to (never in a release build).
include(":cloudcore-oracle")
