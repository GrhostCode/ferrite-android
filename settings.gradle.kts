pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    plugins {
        id("com.android.application") version "9.5.2"
        id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://maven.mozilla.org/maven2/")
        maven("https://raw.githubusercontent.com/guardianproject/gpmaven/master") {
            content { includeModule("info.guardianproject", "tor-android") }
        }
    }
}
rootProject.name = "ferrite-android"
include(":app")
