pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Orbynx"
include(":app")
include(":orbynx-noise")
project(":orbynx-noise").projectDir = file("../orbynx-shared/packages/android")
include(":orbynx-protocol")
project(":orbynx-protocol").projectDir = file("../orbynx-shared/packages/android-protocol")
