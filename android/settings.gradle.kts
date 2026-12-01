pluginManagement {
    repositories {
        // KSP plugin markers are published on Maven Central. Prefer it before
        // Google's plugin mirror to avoid transient Google Maven misses in CI.
        mavenCentral()
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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

rootProject.name = "ALKE"
include(":app")
include(":helioLab")
