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

if (System.getenv("CI") != null) {
    val versionedPackage = Regex("create(Release)?Distributable|package(Release)?(Deb|Msi|Dmg)|package\\w*(Debug|Release)|wasmJsBrowserDistribution|writeBuildVersion")
    val shallow = providers.exec {
        workingDir(rootDir)
        commandLine("git", "rev-parse", "--is-shallow-repository")
        isIgnoreExitValue = true
    }.standardOutput.asText
    gradle.taskGraph.whenReady {
        val packaging = allTasks.filter { versionedPackage.matches(it.name) }
        if (packaging.isNotEmpty() && shallow.get().trim() == "true") {
            throw GradleException("The version is the commit count, which this shallow clone doesn't have: set fetch-depth: 0 on actions/checkout. Packaging tasks: ${packaging.joinToString { it.path }}")
        }
    }
}
