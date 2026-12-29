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
