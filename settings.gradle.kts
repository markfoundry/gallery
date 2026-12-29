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
// The cloud backup package, built in place until it has a repository of its own: the pure core, and the JDK transport with the gateways.
include(":cloudcore", ":cloudcore-jdk")
// Test-only: the old JCA format code as the oracle the Rust layer is held to (never in a release build).
include(":cloudcore-oracle")
