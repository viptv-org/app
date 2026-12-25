package org.viptv.app

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.test.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.viptv.app.updates.*

class DesktopInstallersTest {
    private val temp: Path = createTempDirectory("viptv-installers-test")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val files = DesktopUpdateFiles(temp.resolve("data").toFile())
    private val host = RecordingHost()

    @AfterTest fun clean() { scope.cancel(); temp.toFile().deleteRecursively() }

    private fun context(system: DesktopSystem, store: UpdateStateStore = files) = DesktopInstallContext(system, host, store, scope, 1300, "0.1.1300")

    private fun install(installer: DesktopInstaller, file: File, feed: UpdateFeed): List<InstallResult> {
        val results = RecordedList<InstallResult>()
        runBlocking { installer.install(file, feed, {}) { results += it } }
        return results
    }

    @Test fun anArchiveUpdateSwapsTheCurrentLinkAndExitsOnceTheNewBuildStarts() = runBlocking {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val archive = fakeAppArchive(temp, 1301)
        val feed = desktopFeed(1301, archive, "https://viptv.example/a.tar.gz")
        val system = RecordingDesktopSystem(JvmDesktopSystem(temp.resolve("update.log").toFile()))
        var progress = 0L
        val results = RecordedList<InstallResult>()
        LinuxArchiveInstaller(layout, context(system), 10_000).install(archive, feed, { progress = it }) { results += it }
        assertEquals(listOf(InstallResult.Success), results)
        assertEquals(archive.length(), progress, "The bar counts the archive as it is unpacked")
        assertEquals(1301, currentVersionCode(layout))
        assertEquals(PendingUpdate(1300, 1301, "0.1.1301"), files.pending)
        assertTrue(layout.versions.resolve("1300").exists(), "The previous build stays for rollback")
        awaitState(what = "the new build starts") { system.started.isNotEmpty() }
        assertEquals(listOf(layout.launcher().toString()), system.started.single().first)
        assertEquals(listOf("prepare"), host.events, "The old build waits for the new one before it exits")
        files.pending = null
        awaitState(what = "the old build exits") { host.events == listOf("prepare", "exit") }
        assertEquals(1, system.started.size)
    }

    @Test fun cancellingWhileUnpackingLeavesTheInstalledBuildUntouched() = runBlocking {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val archive = fakeAppArchive(temp, 1301)
        val feed = desktopFeed(1301, archive, "https://viptv.example/a.tar.gz")
        val system = RecordingDesktopSystem().apply { runGate = CompletableDeferred() }
        val results = RecordedList<InstallResult>()
        val job = scope.launch { LinuxArchiveInstaller(layout, context(system), 10_000).install(archive, feed, {}) { results += it } }
        awaitState(what = "unpacking starts") { system.ran.isNotEmpty() }
        assertTrue(layout.versions.resolve(".1301.part").exists())
        job.cancelAndJoin()
        assertEquals(emptyList(), results)
        assertEquals(1300, currentVersionCode(layout))
        assertNull(files.pending)
        assertFalse(layout.versions.resolve(".1301.part").exists(), "The partial unpack is removed")
        assertFalse(layout.versions.resolve("1301").exists())
        assertEquals(emptyList(), system.started)
    }

    @Test fun aNewBuildThatDiesBeforeStartingRollsBackAndReopensTheOldOne() = runBlocking {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val archive = fakeAppArchive(temp, 1301)
        val feed = desktopFeed(1301, archive, "https://viptv.example/a.tar.gz")
        val crashed = FakeDesktopProcess(running = false)
        val system = RecordingDesktopSystem(JvmDesktopSystem(temp.resolve("update.log").toFile())).apply {
            onStart = { if (started.size == 1) crashed else FakeDesktopProcess() }
        }
        install(LinuxArchiveInstaller(layout, context(system), 10_000), archive, feed)
        awaitState(what = "the old build exits") { "exit" in host.events }
        assertEquals(1300, currentVersionCode(layout))
        assertNull(files.pending)
        assertFalse(layout.versions.resolve("1301").exists())
        val (command, environment) = system.started.last()
        assertEquals(listOf(layout.launcher().toString()), command)
        assertEquals(mapOf(ROLLED_BACK_ENV to "1301:0.1.1301"), environment)
    }

    @Test fun aNewBuildThatHangsIsStoppedAndRolledBack() = runBlocking {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val archive = fakeAppArchive(temp, 1301)
        val hung = FakeDesktopProcess()
        val system = RecordingDesktopSystem(JvmDesktopSystem(temp.resolve("update.log").toFile())).apply {
            onStart = { if (started.size == 1) hung else FakeDesktopProcess() }
        }
        install(LinuxArchiveInstaller(layout, context(system), 300), archive, desktopFeed(1301, archive, "https://viptv.example/a"))
        awaitState(what = "the old build exits") { "exit" in host.events }
        assertTrue(hung.destroyed)
        assertEquals(1300, currentVersionCode(layout))
    }

    @Test fun anArchiveWhoseNewVersionCannotStartFailsTheInstallAndKeepsTheOldVersion() = runBlocking {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val archive = fakeAppArchive(temp, 1301)
        val feed = desktopFeed(1301, archive, "https://viptv.example/a.tar.gz")
        val system = RecordingDesktopSystem(JvmDesktopSystem(temp.resolve("update.log").toFile())).apply {
            startFailure = { IOException("blocked") }
        }
        val results = install(LinuxArchiveInstaller(layout, context(system), 10_000), archive, feed)
        awaitState(what = "the hand-over fails") { results.size == 2 }
        assertEquals(listOf(InstallResult.Success, InstallResult.Failed), results.toList())
        assertEquals(1300, currentVersionCode(layout))
        assertFalse(layout.versions.resolve("1301").exists())
        assertTrue("prepare" in host.events)
        assertFalse("exit" in host.events, "The old build stays open")
    }

    @Test fun anArchiveRollbackWhoseOldVersionCannotStartFailsTheInstallAndKeepsTheOldVersion() = runBlocking {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val archive = fakeAppArchive(temp, 1301)
        val feed = desktopFeed(1301, archive, "https://viptv.example/a.tar.gz")
        val crashed = FakeDesktopProcess(running = false)
        val system = RecordingDesktopSystem(JvmDesktopSystem(temp.resolve("update.log").toFile())).apply {
            onStart = { if (started.size == 1) crashed else FakeDesktopProcess() }
            startFailure = { if (started.size == 2) IOException("blocked") else null }
        }
        val results = install(LinuxArchiveInstaller(layout, context(system), 10_000), archive, feed)
        awaitState(what = "the rollback start fails") { results.size == 2 }
        assertEquals(listOf(InstallResult.Success, InstallResult.Failed), results.toList())
        assertEquals(1300, currentVersionCode(layout))
        assertFalse(layout.versions.resolve("1301").exists())
        assertTrue(crashed.destroyed)
        assertFalse("exit" in host.events, "The old build stays open")
    }

    @Test fun aFailedInstallRollbackKeepsTheInstalledVersionUsable() {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val archive = fakeAppArchive(temp, 1301)
        val blocker = layout.root.resolve("current.next").also { Files.createDirectories(it.resolve("keep")) }
        val system = RecordingDesktopSystem(JvmDesktopSystem(temp.resolve("update.log").toFile()))
        assertFails {
            install(LinuxArchiveInstaller(layout, context(system), 10_000), archive,
                desktopFeed(1301, archive, "https://viptv.example/a.tar.gz"))
        }
        assertEquals(1300, currentVersionCode(layout))
        assertTrue(layout.current.exists(), "current still points at a folder that exists")
        assertTrue(layout.versions.resolve("1300").exists())
        assertFalse(layout.versions.resolve("1301").exists())
        assertNull(files.pending)
        assertTrue(system.started.isEmpty())
        assertTrue(blocker.resolve("keep").exists())
    }

    @Test fun aFailedHandOverRollbackKeepsTheNewVersionWhenTheLinkCannotBePutBack() = runBlocking {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val archive = fakeAppArchive(temp, 1301)
        val feed = desktopFeed(1301, archive, "https://viptv.example/a.tar.gz")
        val blocker = layout.root.resolve("current.next")
        val system = RecordingDesktopSystem(JvmDesktopSystem(temp.resolve("update.log").toFile())).apply {
            startFailure = {
                Files.createDirectories(blocker.resolve("keep"))
                IOException("blocked")
            }
        }
        val results = install(LinuxArchiveInstaller(layout, context(system), 10_000), archive, feed)
        awaitState(what = "the hand-over fails") { results.size == 2 }
        assertEquals(listOf(InstallResult.Success, InstallResult.Failed), results.toList())
        assertEquals(1301, currentVersionCode(layout))
        assertTrue(layout.current.exists(), "current still points at a folder that exists")
        assertTrue(layout.versions.resolve("1301").exists(), "The started version stays when the link cannot point back")
        assertNull(files.pending)
        assertFalse("exit" in host.events, "The old build stays open")
    }

    @Test fun aWindowsHandOverThatCannotStartFailsTheInstallAndStaysOpen() = runBlocking {
        val msi = temp.resolve("viptv.msi").toFile().apply { writeText("msi") }
        val exe = "C:\\Users\\a\\VIPTV.exe"
        val system = RecordingDesktopSystem().apply { startFailure = { IOException("blocked") } }
        val results = RecordedList<InstallResult>()
        WindowsMsiInstaller(DesktopInstall.WindowsMsi(Path.of(exe), "x64"), context(system))
            .install(msi, desktopFeed(1301, msi, "https://viptv.example/a.msi", "msi"), {}) { results += it }
        awaitState(what = "the hand-over fails") { results.size == 2 }
        assertEquals(listOf(InstallResult.Success, InstallResult.Failed), results.toList())
        assertNull(files.pending)
        assertTrue("prepare" in host.events)
        assertFalse("exit" in host.events, "The app stays open")
    }

    @Test fun aDebInstallWhosePendingStateCannotBeStoredFailsWithTheNormalResult() = runTest {
        val deb = temp.resolve("viptv.deb").toFile().apply { writeText("deb") }
        val store = FailingUpdateStore(temp.resolve("state").toFile())
        val crashes = RecordedList<Throwable>()
        val installScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler) +
            CoroutineExceptionHandler { _, error -> crashes += error })
        val system = RecordingDesktopSystem()
        val results = RecordedList<InstallResult>()
        try {
            DesktopInstallContext(system, host, store, installScope, 1300, "0.1.1300").let { context ->
                LinuxDebInstaller(DesktopInstall.LinuxDeb(Path.of("/opt/x"), "x64"), context)
                    .install(deb, desktopFeed(1301, deb, "https://viptv.example/a.deb", "deb"), {}) { results += it }
            }
            advanceUntilIdle()
            assertEquals(listOf(InstallResult.Failed), results.toList())
            assertTrue(system.ran.isEmpty(), "pkexec never runs when the pending state cannot be stored")
            assertEquals(emptyList(), crashes.toList())
        } finally {
            installScope.cancel()
        }
    }

    @Test fun anArchiveOfAnotherBuildIsRefusedAndNothingChanges() {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val archive = fakeAppArchive(temp, 1301, packagedCode = 1299)
        val system = RecordingDesktopSystem(JvmDesktopSystem(temp.resolve("update.log").toFile()))
        assertFailsWith<UpdateVerificationException> {
            install(LinuxArchiveInstaller(layout, context(system), 1_000), archive, desktopFeed(1301, archive, "https://viptv.example/a"))
        }
        assertEquals(1300, currentVersionCode(layout))
        assertEquals(setOf("1300"), layout.versions.toFile().list()!!.toSet(), "No half-unpacked build is left")
        assertNull(files.pending)
        assertTrue(system.started.isEmpty())
    }

    @Test fun aDamagedArchiveFailsWithoutTouchingTheInstall() {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val broken = temp.resolve("broken.tar.gz").toFile().apply { writeText("not a tarball") }
        val system = RecordingDesktopSystem(JvmDesktopSystem(temp.resolve("update.log").toFile()))
        assertFails { install(LinuxArchiveInstaller(layout, context(system), 1_000), broken, desktopFeed(1301, broken, "https://viptv.example/a")) }
        assertEquals(1300, currentVersionCode(layout))
        assertEquals(setOf("1300"), layout.versions.toFile().list()!!.toSet())
    }

    @Test fun aDebUpdateGoesThroughTheSystemInstallerAndReopensTheApp() = runBlocking {
        val deb = temp.resolve("viptv.deb").toFile().apply { writeText("deb") }
        val launcher = Path.of("/opt/viptv-experiment/bin/VIPTV")
        val system = RecordingDesktopSystem()
        val results = RecordedList<InstallResult>()
        LinuxDebInstaller(DesktopInstall.LinuxDeb(launcher, "x64"), context(system))
            .install(deb, desktopFeed(1301, deb, "https://viptv.example/a.deb", "deb"), {}) { results += it }
        awaitState(what = "the old build exits") { "exit" in host.events }
        assertEquals(listOf("pkexec", "apt-get", "install", "-y", "--allow-downgrades", deb.absolutePath), system.ran.single())
        assertEquals(listOf(InstallResult.Success), results)
        val relaunch = system.started.single().first
        assertEquals(listOf("/bin/sh", "-c"), relaunch.take(2))
        assertTrue("kill -0 4242" in relaunch[2], "The relaunch waits for this process to end")
        assertEquals(launcher.toString(), relaunch.last())
        assertEquals(PendingUpdate(1300, 1301, "0.1.1301"), files.pending)
    }

    @Test fun dismissingThePasswordDialogIsACancelAndAFailedInstallIsAFailure() = runBlocking {
        val deb = temp.resolve("viptv.deb").toFile().apply { writeText("deb") }
        for ((code, expected) in listOf(126 to InstallResult.Cancelled, 100 to InstallResult.Failed)) {
            val system = RecordingDesktopSystem().apply { exitCodes = { code } }
            val results = RecordedList<InstallResult>()
            LinuxDebInstaller(DesktopInstall.LinuxDeb(Path.of("/opt/x"), "x64"), context(system))
                .install(deb, desktopFeed(1301, deb, "https://viptv.example/a.deb", "deb"), {}) { results += it }
            awaitState(what = "the installer answers") { results.isNotEmpty() }
            assertEquals(listOf(expected), results)
            assertNull(files.pending)
            assertTrue(system.started.isEmpty())
        }
        assertTrue(host.events.isEmpty(), "VIPTV stays open")
    }

    @Test fun anMsiUpdateHandsOffToMsiexecAndReopensTheApp() = runBlocking {
        val msi = temp.resolve("viptv.msi").toFile().apply { writeText("msi") }
        val system = RecordingDesktopSystem()
        val exe = "C:\\Users\\a\\AppData\\Local\\Programs\\VIPTV\\VIPTV.exe"
        val results = install(WindowsMsiInstaller(DesktopInstall.WindowsMsi(Path.of(exe), "x64"), context(system)), msi,
            desktopFeed(1301, msi, "https://viptv.example/a.msi", "msi"))
        assertEquals(listOf(InstallResult.Success), results)
        awaitState(what = "the old build exits") { "exit" in host.events }
        assertEquals(listOf("prepare", "exit"), host.events)
        val command = system.started.single().first
        assertEquals("powershell.exe", command.first())
        val script = String(Base64.getDecoder().decode(command.last()), Charsets.UTF_16LE)
        assertEquals(msiHandOffScript(4242, msi.absolutePath, exe), script)
        assertTrue(script.startsWith("Wait-Process -Id 4242"), "msiexec starts once VIPTV has closed")
        assertTrue("'/passive'" in script && "-Wait" in script)
        assertTrue(script.endsWith("Start-Process -FilePath '$exe'"), "VIPTV opens again after msiexec, updated or not")
    }

    @Test fun powerShellQuotingSurvivesApostrophes() {
        assertEquals("'C:\\Users\\O''Brien\\a.msi'", powerShellQuote("C:\\Users\\O'Brien\\a.msi"))
    }

    @Test fun aWritableMacBundleIsReplacedFromTheDiskImageAndReopened() = runBlocking {
        val bundle = temp.resolve("Applications/VIPTV.app").also { Files.createDirectories(it); Files.writeString(it.resolve("v"), "old") }
        val dmg = temp.resolve("viptv.dmg").toFile().apply { writeText("dmg") }
        val system = RecordingDesktopSystem().apply {
            exitCodes = { command ->
                when (command.first()) {
                    "hdiutil" -> if (command[1] == "attach") {
                        val mount = Path.of(command[command.indexOf("-mountpoint") + 1])
                        Files.createDirectories(mount.resolve("VIPTV.app")); Files.writeString(mount.resolve("VIPTV.app/v"), "new")
                    }
                    "ditto" -> File(command[1]).copyRecursively(File(command[2]))
                }
                0
            }
        }
        val results = install(MacDmgInstaller(DesktopInstall.MacDmg(bundle, "arm64", writable = true), context(system)), dmg,
            desktopFeed(1301, dmg, "https://viptv.example/a.dmg", "dmg"))
        assertEquals(listOf(InstallResult.Success), results)
        assertEquals("new", Files.readString(bundle.resolve("v")))
        assertEquals(listOf("hdiutil", "ditto", "hdiutil"), system.ran.map { it.first() })
        assertEquals("detach", system.ran.last()[1])
        awaitState(what = "the old build exits") { "exit" in host.events }
        assertEquals(listOf("open", "-n", bundle.toString()), system.started.single().first.takeLast(3))
    }

    @Test fun aReadOnlyMacInstallOpensTheDiskImageAndStaysOpen() = runBlocking {
        val dmg = temp.resolve("viptv.dmg").toFile().apply { writeText("dmg") }
        val system = RecordingDesktopSystem()
        val results = install(MacDmgInstaller(DesktopInstall.MacDmg(Path.of("/Applications/VIPTV.app"), "x64", writable = false),
            context(system)), dmg, desktopFeed(1301, dmg, "https://viptv.example/a.dmg", "dmg"))
        assertEquals(listOf(InstallResult.Success), results)
        assertEquals(listOf(listOf("open", dmg.absolutePath)), system.ran)
        assertTrue(host.events.isEmpty())
        assertEquals(1301, files.pending?.to)
    }

    @Test fun aBundleSwapThatFailsPutsTheOldBundleBack() {
        val bundle = temp.resolve("VIPTV.app").also { Files.createDirectories(it) }
        assertFails { swapBundle(bundle, temp.resolve("missing.app"), temp.resolve(".old.app")) }
        assertTrue(bundle.exists())
    }
}
