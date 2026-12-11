pluginManagement {
    resolutionStrategy {
        eachPlugin {
            // Resolve the actual KSP implementation directly if the marker is unavailable.
            if (requested.id.id == "com.google.devtools.ksp") {
                useModule("com.google.devtools.ksp:symbol-processing-gradle-plugin:${requested.version}")
            }
        }
    }
    repositories {
        // Maven Central's Google-hosted mirror, restricted to the KSP plugin group.
        maven("https://maven-central.storage-download.googleapis.com/maven2") {
            content { includeGroup("com.google.devtools.ksp") }
        }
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
