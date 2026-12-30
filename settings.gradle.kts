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
// The cloud backup package (sealed-bucket/, the package's own Gradle build in sealed-bucket/kotlin): the pure core, the JDK transport with
// the gateways, the door to the Rust format layer, and the test-only oracle. A composite build: the app names them by their coordinates
// (com.markfoundry.sealedbucket:core and the rest), and Gradle builds them from these sources.
includeBuild("sealed-bucket/kotlin") { name = "sealed-bucket" }
