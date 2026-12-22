package org.viptv.app

import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.*

class DesktopApplicationIdentityTest {
    private val temp = createTempDirectory("viptv-identity-test")

    @AfterTest fun clean() { temp.toFile().deleteRecursively() }

    @Test fun theLegacyUserMenuEntryFollowsTheRenamedLauncher() {
        val applications = Files.createDirectories(temp.resolve("applications")).toFile()
        val entry = applications.resolve("viptv-experiment.desktop")
        entry.writeText("""
            [Desktop Entry]
            Type=Application
            Name=VIPTV
            Exec="$temp/viptv-experiment/app/current/bin/VIPTV-Experiment"
            Icon=$temp/viptv-experiment/app/current/lib/VIPTV-Experiment.png
            Categories=AudioVideo;Video;Player;
            Terminal=false
        """.trimIndent() + "\n")
        refreshLegacyLinuxDesktopEntry(dataHome = temp.toString(), userHome = temp.toString())
        val lines = entry.readText().lines()
        assertTrue(lineEquals(lines, "Exec=\"$temp/viptv-experiment/app/current/bin/VIPTV\""))
        assertTrue(lineEquals(lines, "Icon=$temp/viptv-experiment/app/current/lib/VIPTV.png"))
        assertTrue(lineEquals(lines, "StartupWMClass=$DESKTOP_APP_ID"))
    }

    private fun lineEquals(lines: List<String>, expected: String) = lines.any { it == expected }
}
