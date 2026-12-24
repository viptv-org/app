package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import org.viptv.app.features.settings.SettingsInformation
import org.viptv.app.features.settings.TvAboutSettings
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.app.updates.*
import org.junit.Rule
import java.io.File
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class AppUpdateUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val platform = FakeUpdatePlatform(feedJson(1301)).apply { verified += 1301 }
    private val updater = AppUpdater(platform, scope) { UpdateFeeds("https://viptv.example/updates/android/update.json") }

    @AfterTest fun close() { scope.cancel() }

    private class Scene(width: Int, height: Int, content: @androidx.compose.runtime.Composable () -> Unit) : AutoCloseable {
        val scene = ImageComposeScene(width, height, Density(1f), content = content)
        private var frame = 0L
        fun render() = repeat(12) { scene.render(frame++ * 16_666_667L).close() }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()
        fun shows(value: String) = nodes().any { value in text(it) }
        fun clickable(value: String) = nodes().any { it.config.contains(SemanticsActions.OnClick) && value in text(it) }
        fun press(value: String) {
            val node = nodes().first { it.config.contains(SemanticsActions.OnClick) && (value in text(it) ||
                it.children.any { child -> value in text(child) }) }
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
        }
        fun clickContaining(value: String) { press(value); render() }
        fun hasControl(label: String) = nodes().any { node ->
            node.config.getOrNull(SemanticsActions.OnClick)?.label == label ||
                node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains(label)
        }
        fun pressControl(label: String) {
            val node = nodes().first { node ->
                node.config.getOrNull(SemanticsActions.OnClick)?.label == label ||
                    node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains(label)
            }
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
            render()
        }
        fun renderOneFrame() = scene.render(frame++ * 16_666_667L).close()
        fun capture(name: String) {
            val dir = System.getenv("VIPTV_UPDATE_CAPTURE_DIR") ?: return
            File(dir).mkdirs()
            scene.render(frame++ * 16_666_667L).use { image -> image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) } }
        }
        override fun close() = scene.close()
    }

    @androidx.compose.runtime.Composable
    private fun Page() = Box(Modifier.fillMaxSize().background(Palette.background))

    @androidx.compose.runtime.Composable
    private fun Updates(television: Boolean, allowed: Boolean = true) =
        AppWithUpdates(updater, television, promptAllowed = allowed) { Page() }

    @Test fun phonesShowANonBlockingBannerOutsideThePlayerUntilLater() {
        updater.foreground(playing = false)
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
        var allowed by mutableStateOf(false)
        Scene(390, 844) { ViptvTheme { AppUpdatePrompt(updater, television = false, allowed = allowed) } }.use { scene ->
            scene.render()
            assertFalse(scene.shows("Update ready"), "Never over the player")
            allowed = true; scene.render()
            assertTrue(scene.shows("Update ready"))
            assertTrue(scene.shows("VIPTV 0.1.1301 is ready to install."))
            scene.clickContaining("Later")
            assertFalse(scene.shows("Update ready"))
            assertEquals(setOf(1301L), updater.state.value.snoozed)
        }
    }

    @Test fun installWithoutThePermissionKeepsTheUpdatingScreenAndOpensTheSettingsScreen() {
        platform.installAllowed = false
        updater.foreground(playing = false)
        Scene(390, 844) { ViptvTheme { Updates(television = false) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            assertTrue(scene.shows("Allow updates"), "The Updating screen explains the permission step")
            assertTrue(scene.shows("Allow VIPTV to install apps in the screen that opens, then come back to finish the update."))
            assertFalse(scene.shows("Update ready"), "The prompt is gone once Install was chosen")
            scene.capture("phone-allow-updates")
            scene.clickContaining("Open settings")
            assertEquals(1, platform.permissionOpened)
            updater.leftFront(); updater.returnedToFront(); scene.render()
            assertTrue(scene.shows("Updates aren't allowed yet"), "Coming back without it is answered")
            assertTrue(scene.clickable("Open settings") && scene.clickable("Later"))
            scene.capture("phone-not-allowed-yet")
        }
    }

    @Test fun theStepShowsItsAnswerOnEveryLayout() {
        for ((name, width, height) in listOf(Triple("phone", 390, 844), Triple("tv", 1920, 1080))) for (setting in UpdateSetting.entries) {
            if (name == "phone" && setting == UpdateSetting.ReopenAfterUpdate) continue
            platform.installAllowed = setting != UpdateSetting.InstallApps
            platform.relaunchesAfterUpdate = false
            platform.reopenScreen = true
            platform.reopenStepDone = false
            updater.foreground(playing = false)
            val television = name == "tv"
            Scene(width, height) { ViptvTheme(television) { Updates(television) } }.use { scene ->
                scene.render()
                updater.install(); scene.render()
                scene.capture("$name-$setting-asking")
                scene.clickContaining("Open settings"); updater.leftFront()
                platform.setAllowed(setting, true); scene.render()
                assertTrue(scene.shows("Turned on") && scene.shows("Go back to continue the update."), "$name $setting")
                assertTrue(scene.clickable("Continue") && scene.clickable("Later"))
                assertFalse(scene.shows("Open settings"))
                scene.capture("$name-$setting-turned-on")
                platform.setAllowed(setting, false); scene.render()
                assertTrue(scene.shows("Open settings"))
                if (setting == UpdateSetting.InstallApps) {
                    updater.returnedToFront(); scene.render()
                    assertTrue(scene.shows("Updates aren't allowed yet"))
                    scene.capture("$name-$setting-still-off")
                }
                updater.dismissPendingInstall()
            }
        }
    }

    private fun androidBack(): Boolean = when (updatingBack(updater.state.value.status)) {
        UpdatingBack.Ignored -> true
        UpdatingBack.Later -> { updater.dismissPendingInstall(); true }
        UpdatingBack.Page -> false
    }

    @Test fun backOnThePermissionStepActsAsLaterOnAPhone() {
        platform.installAllowed = false
        updater.foreground(playing = false)
        Scene(390, 844) { ViptvTheme { Updates(television = false) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            assertTrue(scene.shows("Allow updates"))
            assertTrue(androidBack(), "The permission step takes Back, so the page behind never sees it")
            scene.render()
            assertFalse(scene.shows("Allow updates"), "Back leaves the Updating screen")
            assertTrue(platform.installs.isEmpty(), "Back never starts an install")
            assertEquals(setOf(1301L), updater.state.value.snoozed, "Back puts that version off for this session")
            assertFalse(scene.shows("Update ready"), "Back acted as Later, so the prompt does not come back")
        }
    }

    @Test fun backOnThePermissionStepActsAsLaterOnATv() {
        platform.installAllowed = false
        updater.foreground(playing = false)
        Scene(1920, 1080) { ViptvTheme(television = true) { Updates(television = true) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            assertTrue(scene.shows("Allow updates"))
            assertTrue(androidBack(), "The TV remote's Back is the same press")
            scene.render()
            assertFalse(scene.shows("Allow updates"))
            assertTrue(platform.installs.isEmpty())
            assertEquals(setOf(1301L), updater.state.value.snoozed)
        }
    }

    @Test fun aTvThatCannotReopenItselfAsksOnceAndSkipShowsTheUpdateAtOnce() {
        platform.relaunchesAfterUpdate = false
        platform.reopenScreen = true
        platform.installGate = CompletableDeferred()
        updater.foreground(playing = false)
        Scene(1920, 1080) { ViptvTheme(television = true) { Updates(television = true) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            assertTrue(scene.shows("Let VIPTV reopen after updates"))
            assertTrue(scene.shows("In the screen that opens, find VIPTV and turn it on, then come back. " +
                "VIPTV then opens by itself after each update."))
            assertTrue(scene.shows("The update continues when you come back."))
            assertTrue(scene.clickable("Open settings") && scene.clickable("Skip"))
            assertFalse(scene.shows("Update ready"))
            scene.capture("tv-reopen-step")
            scene.press("Skip"); scene.renderOneFrame()
            assertTrue(scene.shows("Updating VIPTV to 0.1.1301…"), "Skip shows the writing state in the next frame")
            assertTrue(scene.shows("VIPTV closes when the update is installed. Open it again from your apps."))
        }
    }

    @Test fun openSettingsOnTheReopenStepWaitsForTheViewerToComeBack() {
        platform.relaunchesAfterUpdate = false
        platform.reopenScreen = true
        platform.installGate = CompletableDeferred()
        updater.foreground(playing = false)
        Scene(1920, 1080) { ViptvTheme(television = true) { Updates(television = true) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            scene.clickContaining("Open settings")
            assertEquals(1, platform.reopenOpened)
            updater.leftFront()
            platform.setAllowed(UpdateSetting.ReopenAfterUpdate, true)
            updater.returnedToFront(); scene.render()
            assertTrue(scene.shows("Updating VIPTV to 0.1.1301…"))
            assertTrue(scene.shows("VIPTV restarts by itself when the update is installed."))
            assertTrue(androidBack(), "Back is still taken by the Updating screen")
        }
    }

    @Test fun backOnTheReopenStepActsAsLater() {
        platform.relaunchesAfterUpdate = false
        platform.reopenScreen = true
        updater.foreground(playing = false)
        Scene(1920, 1080) { ViptvTheme(television = true) { Updates(television = true) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            assertTrue(androidBack())
            scene.render()
            assertFalse(scene.shows("Let VIPTV reopen after updates"))
            assertTrue(platform.installs.isEmpty())
            assertEquals(setOf(1301L), updater.state.value.snoozed)
        }
    }

    @Test fun onATvTheUpdatingScreenCoversThePageWithProgressAndTheRestartLine() {
        updater.foreground(playing = false)
        platform.installGate = CompletableDeferred()
        Scene(1920, 1080) { ViptvTheme(television = true) { Updates(television = true) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            assertTrue(scene.shows("Updating VIPTV to 0.1.1301…"))
            assertTrue(scene.shows("Writing the update."))
            assertEquals(1, scene.nodes().count { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null },
                "A progress indicator is on screen")
            assertTrue(scene.shows("VIPTV restarts by itself when the update is installed."))
            assertFalse(scene.shows("Update ready"))
            scene.capture("tv-updating")
        }
    }

    @Test fun phonesGetTheSameFullScreenWithProgress() {
        updater.foreground(playing = false)
        platform.installGate = CompletableDeferred()
        Scene(390, 844) { ViptvTheme { Updates(television = false) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            assertTrue(scene.shows("Updating VIPTV to 0.1.1301…"))
            assertTrue(scene.shows("Writing the update."))
            scene.capture("phone-updating")
        }
    }

    @Test fun aPlatformWithoutARelaunchTellsTheViewerToOpenTheAppAgain() {
        platform.relaunchesAfterUpdate = false
        updater.foreground(playing = false)
        platform.installGate = CompletableDeferred()
        Scene(390, 844) { ViptvTheme { Updates(television = false) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            assertTrue(scene.shows("VIPTV closes when the update is installed. Open it again from the notification or your apps."))
        }
    }

    @Test fun aTvWithoutARelaunchSaysToOpenTheAppFromItsApps() {
        platform.relaunchesAfterUpdate = false
        updater.foreground(playing = false)
        platform.installGate = CompletableDeferred()
        Scene(1920, 1080) { ViptvTheme(television = true) { Updates(television = true) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            assertTrue(scene.shows("VIPTV closes when the update is installed. Open it again from your apps."),
                "A TV's notification panel does not list the reopen notification")
        }
    }

    @Test fun aPhoneSilentInstallNeverShowsTheConfirmLineUntilAndroidAsks() {
        updater.foreground(playing = false)
        Scene(390, 844) { ViptvTheme { Updates(television = false) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            assertTrue(scene.shows("Installing the update."))
            assertFalse(scene.shows("Confirm the update in the dialog Android is showing."))
            scene.capture("phone-updating-installing")
            platform.askConfirmation(); scene.render()
            assertTrue(scene.shows("Confirm the update in the dialog Android is showing."))
            assertFalse(scene.shows("Installing the update."))
            scene.capture("phone-updating-confirm")
        }
    }

    @Test fun aTvSilentInstallNeverShowsTheConfirmLineUntilAndroidAsks() {
        updater.foreground(playing = false)
        Scene(1920, 1080) { ViptvTheme(television = true) { Updates(television = true) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            assertTrue(scene.shows("Installing the update."))
            assertFalse(scene.shows("Confirm the update in the dialog Android is showing."))
            scene.capture("tv-updating-installing")
            platform.askConfirmation(); scene.render()
            assertTrue(scene.shows("Confirm the update in the dialog Android is showing."))
            assertFalse(scene.shows("Installing the update."))
            scene.capture("tv-updating-confirm")
        }
    }

    @Test fun aFailedInstallLeavesTheUpdatingScreenAndOffersTryAgain() {
        updater.foreground(playing = false)
        platform.installGate = CompletableDeferred()
        Scene(390, 844) { ViptvTheme { Updates(television = false) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            assertTrue(scene.shows("Updating VIPTV to 0.1.1301…"))
            platform.installGate!!.complete(Unit); scene.render()
            platform.installResult!!(InstallResult.Failed); scene.render()
            assertFalse(scene.shows("Updating VIPTV to 0.1.1301…"), "Never stuck on the Updating screen")
            assertTrue(scene.shows("Couldn't update VIPTV"))
            assertTrue(scene.shows("Android didn't install the update."))
            scene.clickContaining("Try again")
            assertEquals(2, platform.installs.size)
        }
    }

    @Test fun aCancelledInstallLeavesTheUpdatingScreen() {
        updater.foreground(playing = false)
        Scene(390, 844) { ViptvTheme { Updates(television = false) } }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            platform.installResult!!(InstallResult.Cancelled); scene.render()
            assertFalse(scene.shows("Updating VIPTV to 0.1.1301…"))
            assertFalse(scene.shows("Update ready"), "Backing out of Android's confirmation acts as Later")
        }
    }

    @Test fun theNewVersionIsConfirmedBrieflyAfterTheRelaunch() {
        updater.announceUpdated("0.1.301+bbbbbbb")
        Scene(390, 844) { ViptvTheme { Updates(television = false) } }.use { scene ->
            scene.render()
            assertTrue(scene.shows("Updated to 0.1.301+bbbbbbb"))
            scene.capture("phone-updated")
        }
    }

    @Test fun desktopInstallsDescribeTheirOwnInstaller() {
        val sizes = listOf(390 to 844, 1280 to 800, 1440 to 900)
        for ((copy, name) in listOf(SelfInstallCopy to "linux", DebInstallCopy to "deb", MsiInstallCopy to "msi", DmgOpenCopy to "dmg")) {
            for ((width, height) in sizes) {
                val platform = FakeUpdatePlatform(feedJson(1301)).apply {
                    verified += 1301
                    installCopy = copy
                    relaunchesAfterUpdate = copy != DmgOpenCopy
                    installGate = CompletableDeferred()
                }
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
                val updater = AppUpdater(platform, scope) { UpdateFeeds("https://viptv.example/updates/desktop/linux-x64/update.json") }
                updater.foreground(playing = false)
                Scene(width, height) { DesktopUpdates(updater) }.use { scene ->
                    scene.render()
                    scene.clickContaining(if (scene.clickable("Install")) "Install" else "Update")
                    assertTrue(scene.shows("Updating VIPTV to 0.1.1301…"))
                    assertTrue(scene.hasControl("Minimise") && scene.hasControl("Close"), "The window controls stay above the Updating screen")
                    assertTrue(scene.shows(copy.writing))
                    assertTrue(scene.shows(if (copy == DmgOpenCopy) copy.closes else copy.restarts))
                    assertFalse(scene.shows("Android"), "$name copy never mentions Android")
                    scene.capture("desktop-updating-$name-$width")
                }
                scope.cancel()
            }
        }
    }

    private val windowEvents = mutableListOf<String>()

    @androidx.compose.runtime.Composable
    private fun DesktopUpdates(updater: AppUpdater) = ViptvTheme(pointer = true) {
        val controls = DesktopWindowControls(minimize = { windowEvents += "minimize" }, maximize = { windowEvents += "maximize" },
            close = { windowEvents += updater.windowClose().name })
        AppWithUpdates(updater, television = false, promptAllowed = true,
            updatingChrome = { DesktopWindowOnlyTitleBar(mac = false, controls) }) { Page() }
    }

    @Test fun closingTheWindowBeforeTheHandoffCancelsTheUpdateAndAfterItLetsTheInstallFinish() {
        platform.installGate = CompletableDeferred()
        platform.returnCancelsInstall = false
        updater.foreground(playing = false)
        Scene(1280, 800) { DesktopUpdates(updater) }.use { scene ->
            scene.render()
            scene.clickContaining("Install")
            assertTrue(scene.shows("Updating VIPTV to 0.1.1301…"))
            scene.pressControl("Minimise")
            assertEquals(listOf("minimize"), windowEvents)
            scene.pressControl("Close")
            assertEquals(listOf("minimize", "Stay"), windowEvents, "Before the handoff, Close cancels and the window stays")
            assertFalse(scene.shows("Updating VIPTV to 0.1.1301…"), "The Updating screen goes in the same frame")
            assertIs<UpdateStatus.Ready>(updater.state.value.status)
            assertTrue(platform.installCancelled)

            platform.installGate = null
            updater.install(); scene.render()
            platform.installResult!!(InstallResult.Success); scene.render()
            assertTrue(scene.shows("Updating VIPTV to 0.1.1301…"))
            scene.pressControl("Close")
            assertEquals("ExitAfterInstall", windowEvents.last(), "After the handoff, the window closes and the install proceeds")
            assertTrue(updater.handingOff)
        }
    }

    @Test fun aRolledBackUpdateSaysWhichVersionIsBack() {
        updater.announceRolledBack("0.1.301+bbbbbbb", 1301)
        assertEquals(setOf(1301L), updater.state.value.snoozed, "The broken build is not offered again at once")
        for ((width, height) in listOf(390 to 844, 1280 to 800, 1440 to 900)) {
            Scene(width, height) { ViptvTheme { Updates(television = false) } }.use { scene ->
                scene.render()
                assertTrue(scene.shows("VIPTV 0.1.301+bbbbbbb didn't start, so VIPTV 0.1.300+aaaaaaa is back."))
                scene.capture("desktop-rolled-back-$width")
            }
        }
    }

    @Test fun theTvPromptIsADpadDialogWithInstallAndLater() {
        updater.foreground(playing = false)
        Scene(1920, 1080) { ViptvTheme(television = true) { AppUpdatePrompt(updater, television = true, allowed = true) } }.use { scene ->
            scene.render()
            assertTrue(scene.shows("Update ready"))
            scene.clickContaining("Install")
            assertEquals(listOf(1301L), platform.installs.map { it.versionCode })
        }
    }

    @Test fun phoneAboutShowsTheVersionTheStateAndChecksOnDemand() {
        platform.feed = feedJson(1300)
        Scene(390, 1200) {
            ViptvTheme { CompositionLocalProvider(LocalAppUpdater provides updater) {
                SettingsInformation("About", local = false, address = "https://viptv.example/")
            } }
        }.use { scene ->
            scene.render()
            assertTrue(scene.shows("Version 0.1.300+aaaaaaa"))
            assertTrue(scene.shows("Not checked yet"))
            scene.clickContaining("Check for updates")
            assertEquals(1, platform.fetched.size)
            assertTrue(scene.shows("Up to date"))
            assertTrue(scene.shows("Checked just now"))
        }
    }

    @Test fun tvAboutHasOneUpdateRowThatDownloadsOnlyWhenChosen() {
        platform.verified.clear()
        platform.downloadGate = CompletableDeferred()
        Scene(1920, 1080) {
            ViptvTheme(television = true) { CompositionLocalProvider(LocalAppUpdater provides updater) {
                TvAboutSettings(local = false, address = "https://viptv.example/", profileName = null, addonCount = 0, enabledCount = 0,
                    error = null, notice = null, scale = 1f, initial = FocusRequester(), sidebar = FocusRequester())
            } }
        }.use { scene ->
            scene.render()
            assertTrue(scene.shows("0.1.300+aaaaaaa"))
            scene.clickContaining("Check for updates")
            assertTrue(scene.shows("VIPTV 0.1.1301 is available · 0.1\u00A0MB"))
            assertEquals(0, platform.downloads)
            scene.clickContaining("Download update")
            assertTrue(scene.shows("Downloading VIPTV 0.1.1301 · 50%"))
            scene.clickContaining("Cancel download")
            assertIs<UpdateStatus.Available>(updater.state.value.status)
            assertTrue(platform.installs.isEmpty())
        }
    }

    @Test fun phonesAskBeforeDownloadingAndShowProgressFromTheTap() {
        platform.verified.clear()
        platform.downloadGate = CompletableDeferred()
        updater.foreground(playing = false)
        assertIs<UpdateStatus.Available>(updater.state.value.status)
        assertEquals(0, platform.downloads)
        Scene(390, 844) { ViptvTheme { Updates(television = false) } }.use { scene ->
            scene.render()
            assertTrue(scene.shows("Update available"))
            assertTrue(scene.shows("VIPTV 0.1.1301 is available. The download is 0.1\u00A0MB."))
            scene.press("Update")
            scene.renderOneFrame()
            assertTrue(scene.shows("Downloading update"), "The tap shows the download in the next frame")
            assertTrue(scene.nodes().any { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null })
            assertTrue(scene.shows("50%"))
            scene.clickContaining("Hide")
            assertFalse(scene.shows("Downloading update"), "Hide closes the prompt")
            assertIs<UpdateStatus.Downloading>(updater.state.value.status, "and the download goes on")
            platform.downloadGate!!.complete(Unit); scene.render()
            assertTrue(scene.shows("Update ready"), "The hidden download asks to install once it finishes")
        }
    }

    @Test fun phoneDownloadCancelStopsItWithoutInstalling() {
        platform.verified.clear()
        platform.downloadGate = CompletableDeferred()
        updater.foreground(playing = false)
        Scene(390, 844) { ViptvTheme { Updates(television = false) } }.use { scene ->
            scene.render()
            updater.accept(); scene.render()
            scene.clickContaining("Cancel")
            assertFalse(scene.shows("Downloading update"))
            assertIs<UpdateStatus.Available>(updater.state.value.status)
            platform.downloadGate!!.complete(Unit); scene.render()
            assertTrue(platform.installs.isEmpty())
        }
    }

    @Test fun theTvPromptAsksFirstThenShowsTheDownload() {
        platform.verified.clear()
        platform.downloadGate = CompletableDeferred()
        updater.foreground(playing = false)
        Scene(1920, 1080) { ViptvTheme(television = true) { Updates(television = true) } }.use { scene ->
            scene.render()
            assertTrue(scene.shows("Update available"))
            scene.clickContaining("Update")
            assertTrue(scene.shows("Downloading update"))
            assertTrue(scene.clickable("Hide"))
            platform.downloadGate!!.complete(Unit); scene.render()
            assertEquals(listOf(1301L), platform.installs.map { it.versionCode }, "The accepted download installs when it finishes")
            assertTrue(scene.shows("Updating VIPTV to 0.1.1301…"))
        }
    }

    @Test fun aRequiredUpdateStillAsksBeforeDownloading() {
        platform.verified.clear()
        platform.feed = feedJson(1301, minimum = 1301)
        updater.foreground(playing = false)
        Scene(390, 844) { ViptvTheme { Updates(television = false) } }.use { scene ->
            scene.render()
            assertTrue(scene.shows("Update required"))
            assertTrue(scene.shows("This version is no longer supported."))
            assertEquals(0, platform.downloads)
        }
    }

    @Test fun phoneAboutShowsTheDownloadProgress() {
        platform.verified.clear()
        platform.downloadGate = CompletableDeferred()
        updater.foreground(playing = false)
        updater.accept()
        Scene(390, 1200) {
            ViptvTheme { CompositionLocalProvider(LocalAppUpdater provides updater) {
                SettingsInformation("About", local = false, address = "https://viptv.example/")
            } }
        }.use { scene ->
            scene.render()
            assertTrue(scene.shows("Downloading VIPTV 0.1.1301 · 50%"))
            assertTrue(scene.nodes().any { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null })
            scene.clickContaining("Cancel download")
            assertIs<UpdateStatus.Available>(updater.state.value.status)
        }
    }

    @Test fun tvBuildPanelSaysWhenVIPTVChecks() {
        Scene(1920, 1080) {
            ViptvTheme(television = true) { CompositionLocalProvider(LocalAppUpdater provides updater) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    TvAboutSettings(local = false, address = "https://viptv.example/", profileName = null, addonCount = 0, enabledCount = 0,
                        error = null, notice = null, scale = 1f, initial = FocusRequester(), sidebar = FocusRequester())
                }
            } }
        }.use { scene ->
            scene.render()
            scene.clickContaining("Version")
            scene.capture("tv-about-build")
            assertTrue(scene.shows("VIPTV checks when you open the app or come back to it, never while you watch"))
            assertTrue(scene.shows("downloads it only after you choose Update"))
        }
    }

    @Test fun theServerRequiredNoticeOffersTheUpdaterAndPutsItOff() {
        var updates = 0
        var dismissed = 0
        Scene(390, 844) {
            ViptvTheme { AppUpdateRequiredNotice(television = false, update = { updates++ }, dismiss = { dismissed++ }) }
        }.use { scene ->
            scene.render()
            assertTrue(scene.shows("Update required"))
            assertTrue(scene.shows("Update VIPTV to use this server's current catalog and playback APIs."))
            scene.clickContaining("Update")
            assertEquals(1, updates)
            scene.clickContaining("Not now")
            assertEquals(1, dismissed)
            scene.capture("phone-update-required")
        }
    }

    @Test fun aPlatformWithoutAnUpdaterOffersOnlyNotNow() {
        Scene(390, 844) { ViptvTheme { AppUpdateRequiredNotice(television = false, update = null, dismiss = {}) } }.use { scene ->
            scene.render()
            assertTrue(scene.shows("Update required"))
            assertFalse(scene.clickable("Update"), "Nothing can install a build on this platform")
            assertTrue(scene.clickable("Not now"))
        }
    }

    @Test fun theTvServerRequiredNoticeOffersUpdate() {
        var updates = 0
        Scene(1920, 1080) {
            ViptvTheme(television = true) { AppUpdateRequiredNotice(television = true, update = { updates++ }, dismiss = {}) }
        }.use { scene ->
            scene.render()
            assertTrue(scene.shows("Update required"))
            scene.clickContaining("Update")
            assertEquals(1, updates)
        }
    }
}
