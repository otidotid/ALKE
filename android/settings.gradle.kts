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
        // Use the documented Google-hosted Central mirror first for all Central
        // modules, including plugin transitives. CI repeatedly receives HTTP 429
        // from the canonical endpoint. Keep canonical Central as a later source.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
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

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "ALKE"
include(":app")
