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

rootProject.name = "Glass"

// UI modules of the AndroidLiquidGlass-kmp template are included when they are present in the
// repository. This lets the file manager build on its own (Phase 1) and still merge cleanly
// into the full template project.
for (module in listOf("backdrop", "app", "androidApp")) {
    if (file("$module/build.gradle.kts").isFile) include(":$module")
}
include(":backdrop-android")
include(":filemanager")
