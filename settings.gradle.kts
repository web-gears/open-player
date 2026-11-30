rootProject.name = "OpenPlayer"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
    }
}

include(":shared:core-model")
include(":shared:core-billing")
include(":shared:core-provider")
include(":shared:core-provider:provider-jellyfin")
include(":shared:core-provider:provider-navidrome")
include(":shared:core-database")
include(":shared:core-cache")
include(":shared:core-playback")
include(":shared:core-jam")
include(":shared:ui-mobile")
include(":app-android")
include(":app-automotive")
