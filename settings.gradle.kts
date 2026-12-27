pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google\\.(android|testing|firebase).*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google\\.(android|testing|firebase).*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "UniversalRemoteController"
include(":core")
// Set URC_CORE_ONLY=1 to build and test the pure Kotlin part without the Android SDK.
if (System.getenv("URC_CORE_ONLY") == null) include(":app", ":walk")
// The iPhone app is built on a Mac only: tools/iphone.sh device
if (System.getenv("URC_IPHONE") != null) include(":ios")
