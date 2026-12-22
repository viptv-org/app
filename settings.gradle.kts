pluginManagement {
    repositories {
        google()
        if (System.getenv("CI") != null) {
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        if (System.getenv("CI") != null) {
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
    }
}
rootProject.name = "VIPTV"
include(":composeApp", ":androidApp", ":baselineprofile")

include(":media3-ffmpeg")
project(":media3-ffmpeg").projectDir = file("native/media3-ffmpeg")
