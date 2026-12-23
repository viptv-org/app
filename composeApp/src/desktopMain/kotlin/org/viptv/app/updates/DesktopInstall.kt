package org.viptv.app.updates

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isExecutable
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readLines

internal const val DESKTOP_PACKAGE_NAME = "VIPTV"
internal const val DEB_PACKAGE_NAME = "viptv-experiment"
internal const val LINUX_LAUNCHER = "bin/$DESKTOP_PACKAGE_NAME"

internal enum class DesktopOs { Linux, Windows, Mac }

internal fun desktopOs(name: String = System.getProperty("os.name").orEmpty()): DesktopOs = when {
    name.startsWith("Windows") -> DesktopOs.Windows
    name.startsWith("Mac") -> DesktopOs.Mac
    else -> DesktopOs.Linux
}

internal fun desktopArch(arch: String = System.getProperty("os.arch").orEmpty()): String = when (arch.lowercase()) {
    "amd64", "x86_64" -> "x64"
    "aarch64", "arm64" -> "arm64"
    else -> arch.lowercase()
}

internal sealed interface DesktopInstall {
    val kind: String
    val slug: String
    val extension: String
    val copy: UpdateInstallCopy
    val relaunches: Boolean

    data class LinuxArchive(val root: Path, val arch: String) : DesktopInstall {
        override val kind get() = "archive"
        override val slug get() = "linux-$arch"
        override val extension get() = ".tar.gz"
        override val copy get() = SelfInstallCopy
        override val relaunches get() = true
        val versions: Path get() = root.resolve("versions")
        val current: Path get() = root.resolve("current")
        fun launcher(version: Path = current): Path = version.resolve(LINUX_LAUNCHER)
    }

    data class LinuxDeb(val launcher: Path, val arch: String) : DesktopInstall {
        override val kind get() = "deb"
        override val slug get() = "linux-$arch-deb"
        override val extension get() = ".deb"
        override val copy get() = DebInstallCopy
        override val relaunches get() = true
    }

    data class WindowsMsi(val executable: Path, val arch: String) : DesktopInstall {
        override val kind get() = "msi"
        override val slug get() = "windows-$arch"
        override val extension get() = ".msi"
        override val copy get() = MsiInstallCopy
        override val relaunches get() = true
    }

    data class MacDmg(val bundle: Path, val arch: String, val writable: Boolean) : DesktopInstall {
        override val kind get() = "dmg"
        override val slug get() = "macos-$arch"
        override val extension get() = ".dmg"
        override val copy get() = if (writable) SelfInstallCopy else DmgOpenCopy
        override val relaunches get() = writable
    }
}

internal val SelfInstallCopy = UpdateInstallCopy(
    writing = "Installing the update.",
    confirming = "Starting the new version…",
    restarts = "VIPTV restarts by itself when the update is installed.",
    closes = "VIPTV restarts by itself when the update is installed.",
    closesOnTv = "VIPTV restarts by itself when the update is installed.",
    failure = "VIPTV couldn't install the update.",
)

internal val DebInstallCopy = SelfInstallCopy.copy(
    writing = "Checking the update.",
    confirming = "Enter your password in the system dialog to install the update.",
    failure = "The system installer didn't install the update.",
)

internal val MsiInstallCopy = SelfInstallCopy.copy(
    writing = "Checking the update.",
    confirming = "VIPTV closes while Windows installs the update.",
    restarts = "VIPTV opens again when the update is installed.",
    failure = "Windows didn't install the update.",
)

internal val DmgOpenCopy = SelfInstallCopy.copy(
    writing = "Checking the update.",
    confirming = "Drag VIPTV into Applications in the window that opened.",
    closes = "Quit VIPTV and open it again once it is copied.",
    closesOnTv = "Quit VIPTV and open it again once it is copied.",
    failure = "macOS couldn't open the update.",
)

internal fun detectDesktopInstall(
    os: DesktopOs,
    arch: String,
    appPath: String?,
    dpkgList: Path = Paths.get("/var/lib/dpkg/info/$DEB_PACKAGE_NAME.list"),
    windowsProgramDirs: List<String> = listOfNotNull(
        System.getenv("ProgramFiles"),
        System.getenv("LOCALAPPDATA")?.let { "$it\\VIPTV" },
        System.getenv("LOCALAPPDATA")?.let { "$it\\Programs" },
    ),
): DesktopInstall? {
    if (appPath.isNullOrBlank()) return null
    return when (os) {
        DesktopOs.Linux -> {
            val launcher = runCatching { Paths.get(appPath).toRealPath() }.getOrNull() ?: return null
            linuxArchiveRoot(launcher)?.let { DesktopInstall.LinuxArchive(it, arch) }
                ?: if (dpkgOwns(dpkgList, launcher)) DesktopInstall.LinuxDeb(launcher, arch) else null
        }
        DesktopOs.Windows -> {
            val inProgramDir = windowsProgramDirs.any { appPath.startsWith(it.trimEnd('\\') + "\\", ignoreCase = true) }
            if (inProgramDir) DesktopInstall.WindowsMsi(Paths.get(appPath), arch) else null
        }
        DesktopOs.Mac -> {
            var bundle: Path? = Paths.get(appPath)
            while (bundle != null && !bundle.name.endsWith(".app")) bundle = bundle.parent
            bundle?.let { DesktopInstall.MacDmg(it, arch, Files.isWritable(it) && it.parent?.let(Files::isWritable) == true) }
        }
    }
}

private fun linuxArchiveRoot(launcher: Path): Path? {
    val version = launcher.parent?.parent ?: return null
    val versions = version.parent ?: return null
    val root = versions.parent ?: return null
    if (versions.name != "versions" || !Files.isSymbolicLink(root.resolve("current"))) return null
    return root
}

private fun dpkgOwns(list: Path, launcher: Path): Boolean =
    list.exists() && runCatching { launcher.toString() in list.readLines() }.getOrDefault(false)

internal fun pointCurrentAt(install: DesktopInstall.LinuxArchive, versionCode: Long) {
    val next = install.root.resolve("current.next")
    Files.deleteIfExists(next)
    Files.createSymbolicLink(next, Paths.get("versions", versionCode.toString()))
    Files.move(next, install.current, StandardCopyOption.ATOMIC_MOVE)
}

internal fun currentVersionCode(install: DesktopInstall.LinuxArchive): Long? =
    runCatching { Files.readSymbolicLink(install.current).name.toLong() }.getOrNull()

private val versionCodeOption = Regex("-Dviptv\\.version\\.code=(\\d+)")

internal fun packagedVersionCode(appImage: Path): Long? {
    val app = appImage.resolve("lib/app")
    if (!app.isDirectory()) return null
    return app.listDirectoryEntries("*.cfg").firstNotNullOfOrNull { cfg ->
        cfg.readLines().firstNotNullOfOrNull { versionCodeOption.find(it)?.groupValues?.get(1)?.toLongOrNull() }
    }
}

internal fun isLaunchable(appImage: Path): Boolean = appImage.resolve(LINUX_LAUNCHER).let { it.exists() && it.isExecutable() }

internal fun pruneVersions(install: DesktopInstall.LinuxArchive, keep: Set<Long>) {
    val entries = runCatching { install.versions.listDirectoryEntries() }.getOrDefault(emptyList())
    entries.filter { entry -> entry.name.toLongOrNull().let { it == null || it !in keep } }.forEach { it.toFile().deleteRecursively() }
}
