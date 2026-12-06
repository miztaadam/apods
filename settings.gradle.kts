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

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Apods"

include(":protocol")
include(":hiddenapi")
include(":engine")
include(":extras:heartrate")
include(":extras:gestures")
include(":extras:audio_pro")
include(":extras:handoff")
include(":extras:findmy")
include(":app")
