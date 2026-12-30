package org.viptv.app.updates

import java.awt.datatransfer.DataFlavor
import java.io.File

internal fun desktopBuildVersionName(): String? =
    DesktopBuild.native?.versionName ?: System.getProperty("viptv.version.name")?.trim()?.takeIf(String::isNotEmpty)

internal fun desktopLauncher(): String? =
    if (System.getProperty("org.graalvm.nativeimage.imagecode") == "runtime") ProcessHandle.current().info().command().orElse(null)
    else System.getProperty("jpackage.app-path")

internal fun verifyDesktopBuild(target: String) {
    check(System.getProperty("org.graalvm.nativeimage.imagecode") == "runtime")
    // AWT initializes its reflective clipboard comparator even when pasting plain text.
    check(DataFlavor.selectBestTextFlavor(arrayOf(DataFlavor.imageFlavor, DataFlavor.stringFlavor)) == DataFlavor.stringFlavor)
    val build = checkNotNull(DesktopBuild.current())
    val path = checkNotNull(desktopLauncher())
    val install = detectDesktopInstall(desktopOs(), desktopArch(), path)
    File(target).writeText(listOf(build.versionCode, build.versionName, build.feedOverride.orEmpty(),
        build.feedFallback.orEmpty(), install?.slug.orEmpty()).joinToString("\n"))
}
