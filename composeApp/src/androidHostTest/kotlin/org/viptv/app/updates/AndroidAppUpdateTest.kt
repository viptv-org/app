package org.viptv.app.updates

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.os.Looper
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowPackageInstaller
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.viptv.app.EngineRequests
import org.viptv.app.RecordedList

@Implements(PackageInstaller::class)
class RecordingPackageInstaller : ShadowPackageInstaller() {
    override fun createSession(params: PackageInstaller.SessionParams): Int {
        recorded += params
        return super.createSession(params)
    }

    companion object { val recorded = RecordedList<PackageInstaller.SessionParams>() }
}

/** app#64: a fake feed on loopback, the real Android download, verification and PackageInstaller session. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [RecordingPackageInstaller::class])
class AndroidAppUpdateTest {
    private val application = RuntimeEnvironment.getApplication()
    private val apk = Random(64).nextBytes(300_000)
    private val splitApk = Random(65).nextBytes(200_000)
    private var feedSha = sha(apk)
    private val splitSha = sha(splitApk)
    private val ranges = EngineRequests<String?>()
    private val splitRanges = EngineRequests<String?>()
    /** Bytes the next APK response sends before dropping the connection; null sends all. */
    private var cutAfter: Int? = null
    private lateinit var server: HttpServer
    private lateinit var feedUrl: String
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Before fun serve() {
        RecordingPackageInstaller.recorded.clear()
        org.robolectric.shadows.ShadowLog.stream = System.out
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/updates/android/update.json") { exchange ->
            val body = """{"version_code":999999,"version_name":"0.1.999+test","url":"viptv-999999.apk","sha256":"$feedSha","size":${apk.size}}"""
                .encodeToByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong()); exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/updates/android/viptv-999999.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            ranges += range
            val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
            exchange.sendResponseHeaders(if (start > 0) 206 else 200, (apk.size - start).toLong())
            val cut = cutAfter.also { cutAfter = null }
            exchange.responseBody.use { out -> out.write(apk, start, (cut ?: (apk.size - start))) }
            exchange.close()
        }
        server.createContext("/updates/android/viptv-999999-arm64-v8a.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            splitRanges += range
            val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
            exchange.sendResponseHeaders(if (start > 0) 206 else 200, (splitApk.size - start).toLong())
            exchange.responseBody.use { out -> out.write(splitApk, start, splitApk.size - start) }
            exchange.close()
        }
        server.createContext("/redirect/feed") { exchange ->
            exchange.responseHeaders.add("Location", "/updates/android/update.json")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/redirect/off-loopback") { exchange ->
            exchange.responseHeaders.add("Location", "http://attacker.example/update.json")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/redirect/apk-off-loopback") { exchange ->
            exchange.responseHeaders.add("Location", "http://attacker.example/viptv-999999.apk")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.start()
        feedUrl = "http://127.0.0.1:${server.address.port}/updates/android/update.json"
    }

    @After fun stop() { scope.cancel(); server.stop(0) }

    private fun platform() = AndroidAppUpdatePlatform(application)
    private fun feed(platform: AndroidAppUpdatePlatform) = runBlocking { parseUpdateFeed(platform.fetchFeed(feedUrl), feedUrl) }
    private fun redirectUrl(path: String) = "http://127.0.0.1:${server.address.port}$path"

    @Test fun theUpdaterDownloadsVerifiesAndHandsTheBuildToThePackageInstaller() {
        val platform = platform()
        val updater = AppUpdater(platform, scope) { UpdateFeeds(feedUrl) }
        updater.foreground(playing = false)
        val available = assertIs<UpdateStatus.Available>(awaitStatus(updater) { it is UpdateStatus.Available || it is UpdateStatus.Failed })
        assertEquals("http://127.0.0.1:${server.address.port}/updates/android/viptv-999999.apk", available.feed.url)
        assertTrue(ranges.isEmpty(), "A check makes no APK request")

        shadowOf(application.packageManager).setCanRequestPackageInstalls(true)
        // Every status the Updating screen would show, in order (app#139). The history is read only once the
        // collector has seen the state that waits for Android: the updater publishes it from the install
        // coroutine after the session is committed, which can land after Robolectric has already reported
        // the session finished on the main looper.
        val seen = RecordedList<UpdateStatus>()
        val confirmed = CompletableDeferred<Unit>()
        val collector = scope.launch {
            updater.state.collect { state ->
                seen += state.status
                if ((state.status as? UpdateStatus.Installing)?.committed == true) confirmed.complete(Unit)
            }
        }
        val installer = application.packageManager.packageInstaller
        val created = RecordedList<Int>()
        val finished = RecordedList<Boolean>()
        installer.registerSessionCallback(object : PackageInstaller.SessionCallback() {
            override fun onCreated(sessionId: Int) { created += sessionId }
            override fun onBadgingChanged(sessionId: Int) = Unit
            override fun onActiveChanged(sessionId: Int, active: Boolean) = Unit
            override fun onProgressChanged(sessionId: Int, progress: Float) = Unit
            override fun onFinished(sessionId: Int, success: Boolean) { finished += success }
        }, android.os.Handler(Looper.getMainLooper()))
        updater.accept()
        // Robolectric commits a session at once; on a device Android now shows its confirmation.
        awaitStatus(updater) { finished.isNotEmpty() }
        assertEquals(1, created.size, "One PackageInstaller session for the verified APK")
        assertEquals(listOf(true), finished, "The session was written and committed")
        // app#139: the Updating screen sees the session write, then waits for Android's confirmation.
        // Robolectric finishes the session as soon as it is committed, so the history is asserted instead
        // of the current status, and only after the collector has recorded that settled state.
        runBlocking { withTimeout(15_000) { confirmed.await() } }
        val progress = seen.toList().filterIsInstance<UpdateStatus.Installing>()
        assertTrue(progress.any { it.bytes in 1 until apk.size.toLong() }, "The session write reports progress: \$progress")
        assertTrue(progress.any { it.bytes == apk.size.toLong() && it.committed },
            "The committed session is installing: \$progress")
        assertFalse((updater.state.value.status as UpdateStatus.Installing).confirming, "Silent until Android asks")
        collector.cancel()

        // Android asks the viewer to confirm: the updater opens the installer's own confirmation.
        val confirm = Intent("android.content.pm.action.CONFIRM_INSTALL")
        application.sendBroadcast(Intent(application.packageName + ".UPDATE_INSTALL_STATUS").setPackage(application.packageName)
            .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION).putExtra(Intent.EXTRA_INTENT, confirm))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("android.content.pm.action.CONFIRM_INSTALL", shadowOf(application).nextStartedActivity?.action)
        assertTrue((updater.state.value.status as UpdateStatus.Installing).confirming, "The pending status switches to confirming")
    }

    @Test fun androidTwelveAndLaterAskTheInstallerNotToRequireUserAction() {
        assertEquals(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED, installedSessionRequireUserAction())
    }

    @Test @Config(sdk = [28]) fun olderAndroidLeavesAndroidToAskForConfirmation() {
        assertEquals(0, installedSessionRequireUserAction())
    }

    private fun installedSessionRequireUserAction(): Int {
        val platform = platform()
        val feed = feed(platform)
        runBlocking { platform.download(feed) {} }
        runBlocking { platform.install(feed) {} }
        val params = RecordingPackageInstaller.recorded.single()
        val field = runCatching { PackageInstaller.SessionParams::class.java.getDeclaredField("requireUserAction") }.getOrNull()
        return field?.getInt(params) ?: 0
    }

    @Test fun androidTenAndLaterReopenTheAppOnlyWithTheOverlayPermission() {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false)
        assertTrue(!platform().relaunchesAfterUpdate, "Android blocks the reopen from the background")
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        assertTrue(platform().relaunchesAfterUpdate, "The overlay permission exempts it")
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false)
    }

    private fun offerOverlayScreen() {
        val overlay = android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            android.net.Uri.parse("package:" + application.packageName))
        shadowOf(application.packageManager).addResolveInfoForIntent(overlay, android.content.pm.ResolveInfo().apply {
            activityInfo = android.content.pm.ActivityInfo().apply { packageName = "com.android.tv.settings"; name = "SystemAlertActivity" }
        })
    }

    @Test @Config(qualifiers = "television") fun aTvWithTheOverlayScreenOffersTheReopenStepAndOpensIt() {
        assertFalse(platform().hasSettingsScreen(UpdateSetting.ReopenAfterUpdate), "No such settings screen on this device")
        offerOverlayScreen()
        val platform = platform()
        assertTrue(platform.hasSettingsScreen(UpdateSetting.ReopenAfterUpdate))
        assertTrue(platform.openSettingsScreen(UpdateSetting.ReopenAfterUpdate))
        val opened = shadowOf(application).nextStartedActivity
        assertEquals(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, opened?.action)
        assertEquals("package:" + application.packageName, opened?.dataString)
        assertTrue(!platform.reopenStepDone)
        platform.reopenStepDone = true
        assertTrue(platform().reopenStepDone, "Remembered across restarts")
    }

    @Test fun theSavedScreenSurvivesTheProcessUntilItIsCleared() {
        assertEquals(null, platform().reopenRoute)
        platform().reopenRoute = SavedReopenRoute(1301, "{\"profile\":\"p1\"}")
        assertEquals(SavedReopenRoute(1301, "{\"profile\":\"p1\"}"), platform().reopenRoute)
        platform().reopenRoute = null
        assertEquals(null, platform().reopenRoute)
    }

    @Test fun theInstallLeftForSettingsSurvivesTheProcessUntilItIsCleared() {
        val feed = parseUpdateFeed("""{"version_code":1301,"version_name":"0.1.1301","url":"viptv-1301.apk","sha256":"${"ab".repeat(32)}","size":100}""",
            "https://viptv.example/updates/android/update.json")
        assertEquals(null, platform().leftInstall)
        val left = LeftInstall(feed, "https://viptv.example/updates/android/update.json", 5)
        platform().leftInstall = left
        assertEquals(left, platform().leftInstall)
        application.getSharedPreferences("viptv.updates", Context.MODE_PRIVATE).edit().putString("left_install", "{}").commit()
        assertEquals(null, platform().leftInstall, "An unreadable record is no install")
        platform().leftInstall = null
        assertFalse(application.getSharedPreferences("viptv.updates", Context.MODE_PRIVATE).contains("left_install"))
    }

    @Test fun theAddressOfADownloadSurvivesTheProcessUntilTheDownloadGoes() {
        val url = "https://releases.example/latest/update.json"
        val feed = parseUpdateFeed("""{"version_code":1301,"version_name":"0.1.1301","url":"viptv-1301.apk","sha256":"${"ab".repeat(32)}","size":100}""", url)
        assertNull(platform().savedDownload)
        platform().savedDownload = SavedDownload(feed, url)
        platform().deleteDownloads(keep = feed)
        assertEquals(SavedDownload(feed, url), platform().savedDownload)
        platform().deleteDownloads(keep = null)
        assertNull(platform().savedDownload)
    }

    @Test fun withoutANetworkTheAppIsOffline() {
        assertFalse(platform().offline)
        shadowOf(application.getSystemService(ConnectivityManager::class.java)).setDefaultNetworkActive(false)
        assertTrue(platform().offline)
    }

    @Test fun aPhoneNeverOffersTheReopenStep() {
        offerOverlayScreen()
        assertFalse(platform().hasSettingsScreen(UpdateSetting.ReopenAfterUpdate), "Phones reopen from the notification")
    }

    private fun operation(setting: UpdateSetting) = when (setting) {
        UpdateSetting.InstallApps -> "android:request_install_packages"
        UpdateSetting.ReopenAfterUpdate -> AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW
    }

    private fun turn(setting: UpdateSetting, mode: Int, packageName: String = application.packageName) {
        shadowOf(application.getSystemService(AppOpsManager::class.java))
            .setMode(operation(setting), android.os.Process.myUid(), packageName, mode)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun reportsWhileWatching(setting: UpdateSetting) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val reports = RecordedList<Unit>()
        val watch = scope.launch { platform().allowedChanges(setting).collect { reports += Unit } }
        try {
            turn(setting, AppOpsManager.MODE_ALLOWED)
            assertEquals(1, reports.size, "$setting: reported without the app being resumed")
            turn(UpdateSetting.entries.first { it != setting }, AppOpsManager.MODE_ALLOWED)
            assertEquals(1, reports.size, "$setting: only its own setting")
            turn(setting, AppOpsManager.MODE_ERRORED)
            assertEquals(2, reports.size, "$setting: turning it off is reported too")
            runBlocking { watch.cancelAndJoin() }
            turn(setting, AppOpsManager.MODE_ALLOWED)
            assertEquals(2, reports.size, "$setting: the watch ends with the step")
        } finally { scope.cancel() }
    }

    @Test fun androidReportsTheInstallSettingWhileItIsWatched() = reportsWhileWatching(UpdateSetting.InstallApps)

    @Test fun androidReportsTheReopenSettingWhileItIsWatched() = reportsWhileWatching(UpdateSetting.ReopenAfterUpdate)

    @Test @Config(sdk = [28]) fun androidNineReportsTheInstallSetting() = reportsWhileWatching(UpdateSetting.InstallApps)

    @Test @Config(sdk = [26]) fun withoutANameForTheInstallSettingTheWatchStaysQuiet() {
        assertNull(AppOpsManager.permissionToOp(android.Manifest.permission.REQUEST_INSTALL_PACKAGES))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val watch = scope.launch { platform().allowedChanges(UpdateSetting.InstallApps).collect {} }
        assertTrue(watch.isActive)
        runBlocking { watch.cancelAndJoin() }
        assertTrue(watch.isCancelled)
    }

    @Test fun aRelativeRedirectOnLoopbackIsFollowedForTheFeed() {
        val platform = platform()
        val redirected = redirectUrl("/redirect/feed")
        val feed = runBlocking { parseUpdateFeed(platform.fetchFeed(redirected), redirected) }
        assertEquals(999999, feed.versionCode)
    }

    @Test fun aRedirectToAnOffLoopbackHttpHostIsRejectedForTheFeed() {
        assertFailsWith<IOException> { runBlocking { platform().fetchFeed(redirectUrl("/redirect/off-loopback")) } }
    }

    @Test fun aRedirectToAnOffLoopbackHttpHostIsRejectedForTheDownload() {
        val platform = platform()
        val feed = feed(platform).copy(url = redirectUrl("/redirect/apk-off-loopback"))
        assertFailsWith<IOException> { runBlocking { platform.download(feed) {} } }
        assertTrue(platform.directory.listFiles().orEmpty().isEmpty(), "No partial file is kept")
    }

    @Test fun theInstallIsRefusedWhenTheFileChangedAfterVerification() {
        val platform = platform()
        val feed = feed(platform)
        runBlocking { platform.download(feed) {} }
        platform.directory.listFiles()!!.single().appendBytes(byteArrayOf(1))
        assertFailsWith<UpdateVerificationException> { runBlocking { platform.install(feed) {} } }
        assertTrue(application.packageManager.packageInstaller.allSessions.isEmpty())
    }

    @Test fun aChecksumMismatchIsRejectedAndNothingIsKept() {
        feedSha = "0".repeat(64)
        val platform = platform()
        val feed = feed(platform)
        assertFailsWith<UpdateVerificationException> { runBlocking { platform.download(feed) {} } }
        assertTrue(platform.directory.listFiles().orEmpty().isEmpty(), "No partial or complete file is left")
        assertTrue(!runBlocking { platform.hasVerifiedDownload(feed) })
    }

    @Test fun anInterruptedDownloadResumesFromWhereItStopped() {
        val platform = platform()
        val feed = feed(platform)
        cutAfter = 100_000
        assertFailsWith<Exception> { runBlocking { platform.download(feed) {} } }
        runBlocking { platform.download(feed) {} }
        assertEquals(listOf(null, "bytes=100000-"), ranges)
        assertTrue(runBlocking { platform.hasVerifiedDownload(feed) })
    }

    @Test fun aPartialOfOneFileIsNotResumedIntoAnother() {
        val platform = platform()
        val universal = feed(platform)
        cutAfter = 100_000
        assertFailsWith<Exception> { runBlocking { platform.download(universal) {} } }
        val split = universal.copy(
            url = "http://127.0.0.1:${server.address.port}/updates/android/viptv-999999-arm64-v8a.apk",
            sha256 = splitSha, size = splitApk.size.toLong())
        runBlocking { platform.download(split) {} }
        assertEquals(listOf(null), ranges.toList(), "Only the universal download asked for a range")
        assertEquals(listOf<String?>(null), splitRanges.toList(), "The split download started from byte zero")
        assertTrue(runBlocking { platform.hasVerifiedDownload(split) })
        val names = platform.directory.listFiles()!!.map { it.name }.sorted()
        assertEquals(2, names.size, "The universal's partial file stays beside the split: $names")
        assertTrue(names.any { it == "viptv-999999-${feedSha.take(12)}.apk.part" }, names.toString())
        assertTrue(names.any { it == "viptv-999999-${splitSha.take(12)}.apk" }, names.toString())
        platform.deleteDownloads(keep = split)
        assertEquals(listOf("viptv-999999-${splitSha.take(12)}.apk"), platform.directory.listFiles()!!.map { it.name })
    }

    @Test fun thePlatformAdvertisesTheDevicesSupportedAbis() {
        assertEquals(android.os.Build.SUPPORTED_ABIS.toList(), platform().supportedAbis)
    }

    @Test fun staleDownloadsAreDeleted() {
        val platform = platform()
        val feed = feed(platform)
        runBlocking { platform.download(feed) {} }
        File(platform.directory, "viptv-1-old.apk").writeText("old")
        platform.deleteDownloads(keep = feed)
        assertEquals(1, platform.directory.listFiles()?.size)
        platform.deleteDownloads(keep = null)
        assertTrue(platform.directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun theLastCheckTimeIsPersisted() {
        platform().lastCheckMillis = 1234
        assertEquals(1234, platform().lastCheckMillis)
    }

    private fun awaitStatus(updater: AppUpdater, done: (UpdateStatus) -> Boolean): UpdateStatus {
        val deadline = System.currentTimeMillis() + 15_000
        while (!done(updater.state.value.status) && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10)
        }
        return updater.state.value.status
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
