package org.viptv.app

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.readSymbolicLink
import kotlin.test.*
import org.viptv.app.updates.*

class DesktopInstallTest {
    private val temp: Path = createTempDirectory("viptv-install-test")

    @AfterTest fun clean() { temp.toFile().deleteRecursively() }

    @Test fun aLauncherInsideTheVersionedLayoutIsTheUserOwnedLinuxInstall() {
        val install = installedArchiveLayout(temp.resolve("app"), 1300)
        val launcher = install.current.resolve(LINUX_LAUNCHER).toString()
        val found = assertIs<DesktopInstall.LinuxArchive>(detectDesktopInstall(DesktopOs.Linux, "x64", launcher))
        assertEquals(temp.resolve("app").toRealPath(), found.root)
        assertEquals("linux-x64", found.slug)
        assertEquals("archive", found.kind)
        assertEquals("/updates/desktop/linux-x64/update.json", desktopUpdateFeedPath(found.slug))
    }

    @Test fun aLauncherTheDebPackageOwnsIsTheDebInstall() {
        val launcher = fakeAppImage(temp, 1300).resolve(LINUX_LAUNCHER)
        val list = temp.resolve("viptv-experiment.list").also { Files.writeString(it, "/.\n${launcher.toRealPath()}\n") }
        val found = assertIs<DesktopInstall.LinuxDeb>(detectDesktopInstall(DesktopOs.Linux, "x64", launcher.toString(), dpkgList = list))
        assertEquals("linux-x64-deb", found.slug)
        assertNull(detectDesktopInstall(DesktopOs.Linux, "x64", launcher.toString(), dpkgList = temp.resolve("missing.list")),
            "A loose copy is not updated in place")
    }

    @Test fun aDevelopmentRunHasNoInstall() {
        assertNull(detectDesktopInstall(DesktopOs.Linux, "x64", null))
        assertNull(detectDesktopInstall(DesktopOs.Windows, "x64", null))
    }

    @Test fun windowsUpdatesOnlyAnInstallUnderTheProgramDirectories() {
        val programs = listOf("C:\\Program Files", "C:\\Users\\a\\AppData\\Local\\VIPTV", "C:\\Users\\a\\AppData\\Local\\Programs")
        val found = assertIs<DesktopInstall.WindowsMsi>(detectDesktopInstall(DesktopOs.Windows, "x64",
            "C:\\Program Files\\VIPTV\\VIPTV.exe", windowsProgramDirs = programs))
        assertEquals("windows-x64", found.slug)
        assertEquals("msi", found.kind)
        assertNull(detectDesktopInstall(DesktopOs.Windows, "x64", "D:\\Downloads\\VIPTV\\VIPTV.exe",
            windowsProgramDirs = programs))
        val userInstall = assertIs<DesktopInstall.WindowsMsi>(detectDesktopInstall(DesktopOs.Windows, "x64",
            "C:\\Users\\a\\AppData\\Local\\VIPTV\\VIPTV.exe", windowsProgramDirs = programs))
        assertEquals("windows-x64", userInstall.slug)
    }

    @Test fun macReplacesAWritableBundleAndOtherwiseOpensTheDiskImage() {
        val bundle = temp.resolve("Applications/VIPTV.app").also { Files.createDirectories(it.resolve("Contents/MacOS")) }
        val launcher = bundle.resolve("Contents/MacOS/VIPTV").toString()
        val writable = assertIs<DesktopInstall.MacDmg>(detectDesktopInstall(DesktopOs.Mac, "arm64", launcher))
        assertTrue(writable.writable)
        assertTrue(writable.relaunches)
        assertEquals("macos-arm64", writable.slug)
        bundle.parent.toFile().setWritable(false)
        try {
            val locked = assertIs<DesktopInstall.MacDmg>(detectDesktopInstall(DesktopOs.Mac, "arm64", launcher))
            assertFalse(locked.writable)
            assertFalse(locked.relaunches)
            assertEquals(DmgOpenCopy, locked.copy)
        } finally { bundle.parent.toFile().setWritable(true) }
    }

    @Test fun theCurrentLinkMovesInOneRename() {
        val install = installedArchiveLayout(temp.resolve("app"), 1300)
        Files.move(fakeAppImage(Files.createTempDirectory(temp, "n"), 1301), install.versions.resolve("1301"))
        pointCurrentAt(install, 1301)
        assertEquals(Path.of("versions", "1301"), install.current.readSymbolicLink(), "The link stays relative so the root can move")
        assertEquals(1301, currentVersionCode(install))
        assertFalse(Files.exists(install.root.resolve("current.next")))
    }

    @Test fun thePackagedVersionComesFromTheLauncherOptions() {
        val image = fakeAppImage(temp, 1312)
        assertEquals(1312, packagedVersionCode(image))
        assertTrue(isLaunchable(image))
        assertNull(packagedVersionCode(temp.resolve("nothing")))
    }

    @Test fun pruningKeepsTheCurrentAndPreviousVersions() {
        val install = installedArchiveLayout(temp.resolve("app"), 1300)
        listOf("1298", "1299", "1301", ".1302.part").forEach { Files.createDirectories(install.versions.resolve(it)) }
        pruneVersions(install, setOf(1300, 1301))
        assertEquals(setOf("1300", "1301"), install.versions.toFile().list()!!.toSet())
    }

    @Test fun startedLaunchersDoNotInheritTheRunningLaunchersJpackageState() {
        val environment = mutableMapOf("_JPACKAGE_LAUNCHER" to "-Xmx1g", "_JPACKAGE_OTHER" to "x", "HOME" to "/home/v")
        childEnvironment(environment, mapOf(ROLLED_BACK_ENV to "1301:1.3"))
        assertEquals(mapOf("HOME" to "/home/v", ROLLED_BACK_ENV to "1301:1.3"), environment)
    }

    @Test fun startedLaunchersDropTheRunningBuildsLibrariesFromTheLibraryPath() {
        val own = runningAppLibraries("/opt/viptv/app/versions/1300/bin/VIPTV")
        assertEquals("/opt/viptv/app/versions/1300/lib/app", own)
        val environment = mutableMapOf("LD_LIBRARY_PATH" to ":$own")
        childEnvironment(environment, appLibraries = own)
        assertFalse("LD_LIBRARY_PATH" in environment, "The new launcher adds its own lib/app")
        val shared = mutableMapOf("LD_LIBRARY_PATH" to "/usr/local/lib:$own")
        childEnvironment(shared, appLibraries = own)
        assertEquals("/usr/local/lib", shared["LD_LIBRARY_PATH"])
    }

    @Test fun architecturesUseTheFeedNames() {
        assertEquals("x64", desktopArch("amd64"))
        assertEquals("x64", desktopArch("x86_64"))
        assertEquals("arm64", desktopArch("aarch64"))
        assertEquals(DesktopOs.Mac, desktopOs("Mac OS X"))
        assertEquals(DesktopOs.Windows, desktopOs("Windows 11"))
        assertEquals(DesktopOs.Linux, desktopOs("Linux"))
    }
}
