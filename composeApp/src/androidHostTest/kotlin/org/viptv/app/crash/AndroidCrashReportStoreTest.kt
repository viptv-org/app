package org.viptv.app.crash

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidCrashReportStoreTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val activityManager get() = app.getSystemService(ActivityManager::class.java)

    @Before fun attach() {
        AndroidCrashReports.attach(app, appVersion = "0.1.2592+abc1234", buildCommit = "abc1234")
        CrashReportStore.deletePending()
    }

    @After fun clean() {
        CrashReportStore.deletePending()
    }

    private fun recordExit(
        reason: Int,
        pid: Int = 1001,
        timestamp: Long = 1_700_000_000_000L,
        description: String = "",
        processName: String = app.packageName,
    ) {
        val info = ApplicationExitInfoBuilder.newBuilder()
            .setPid(pid)
            .setProcessName(processName)
            .setReason(reason)
            .setTimestamp(timestamp)
            .setDescription(description)
            .build()
        shadowOf(activityManager).addApplicationExitInfo(info)
    }

    @Test fun reportRoundTripsThroughAppPrivateStorage() {
        val report = CrashReport(appVersion = "0.1.9+abc", buildCommit = "abc", deviceModel = "Pixel", androidVersion = "14", thread = "main", stack = "boom")
        CrashReportStore.storeReport(report)
        val pending = assertNotNull(CrashReportStore.pendingReport())
        assertEquals("abc", pending.buildCommit)
        assertEquals("main", pending.thread)
        assertFalse(pending.nativeDuringPlaybackStart)
    }

    @Test fun playbackMarkerAloneWithoutCrashExitProducesNoReport() {
        CrashReportStore.writePlaybackMarker(PlaybackAttempt(sourceId = "s1", providerLabel = "Torrentio", delivery = "gateway"))
        assertNull(CrashReportStore.pendingReport())
        assertFalse(File(app.filesDir, "playback-marker.json").exists())
    }

    @Test fun packageUpdateAndNonCrashExitsWithPlaybackMarkerProduceNoReport() {
        val nonCrashReasons = listOf(
            ApplicationExitInfo.REASON_PACKAGE_UPDATED,
            ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_EXIT_SELF,
            ApplicationExitInfo.REASON_USER_REQUESTED,
            ApplicationExitInfo.REASON_USER_STOPPED,
            ApplicationExitInfo.REASON_SIGNALED,
            ApplicationExitInfo.REASON_FREEZER,
            ApplicationExitInfo.REASON_OTHER,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE,
            ApplicationExitInfo.REASON_DEPENDENCY_DIED,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
            ApplicationExitInfo.REASON_UNKNOWN,
        )
        nonCrashReasons.forEachIndexed { index, reason ->
            CrashReportStore.writePlaybackMarker(PlaybackAttempt(sourceId = "s$index", providerLabel = "Torrentio", delivery = "gateway"))
            recordExit(reason = reason, pid = 2000 + index, timestamp = 1_700_000_000_000L + index * 1000L, description = "non-crash-$reason")
            assertNull(CrashReportStore.pendingReport(), "exit reason $reason must not produce a crash report")
            assertFalse(File(app.filesDir, "playback-marker.json").exists(), "stale playback marker must be cleared for exit reason $reason")
        }
    }

    @Test fun nativeCrashWithPlaybackMarkerProducesNativePlaybackCrashReport() {
        val attempt = PlaybackAttempt(sourceId = "s1", providerLabel = "Torrentio", delivery = "gateway")
        CrashReportStore.writePlaybackMarker(attempt)
        recordExit(reason = ApplicationExitInfo.REASON_CRASH_NATIVE, description = "signal 11 (SIGSEGV)")
        val pending = assertNotNull(CrashReportStore.pendingReport())
        assertTrue(pending.nativeDuringPlaybackStart)
        assertEquals("s1", pending.playback?.sourceId)
        assertEquals("gateway", pending.playback?.delivery)
        assertEquals("0.1.2592+abc1234", pending.appVersion)
        assertEquals("abc1234", pending.buildCommit)
        assertTrue(pending.stack.contains("CRASH_NATIVE"))
        assertTrue(pending.stack.contains("SIGSEGV"))
    }

    @Test fun nativeCrashWithoutPlaybackMarkerProducesCrashReport() {
        recordExit(reason = ApplicationExitInfo.REASON_CRASH_NATIVE, description = "signal 6 (SIGABRT)")
        val pending = assertNotNull(CrashReportStore.pendingReport())
        assertFalse(pending.nativeDuringPlaybackStart)
        assertNull(pending.playback)
        assertTrue(pending.stack.contains("CRASH_NATIVE"))
    }

    @Test fun javaCrashExitProducesCrashReportAndDismissingPreventsDuplicate() {
        recordExit(reason = ApplicationExitInfo.REASON_CRASH, description = "IllegalStateException")
        val pending = assertNotNull(CrashReportStore.pendingReport())
        assertFalse(pending.nativeDuringPlaybackStart)
        assertTrue(pending.stack.contains("CRASH"))
        CrashReportStore.deletePending()
        assertNull(CrashReportStore.pendingReport())
    }

    @Test fun explicitStoredReportTakesPrecedenceAndDismissingAcknowledgesCrashExit() {
        CrashReportStore.storeReport(CrashReport(appVersion = "0.1.2592+abc1234", buildCommit = "abc1234", thread = "main", stack = "java.lang.RuntimeException: boom"))
        recordExit(reason = ApplicationExitInfo.REASON_CRASH, description = "RuntimeException")
        val pending = assertNotNull(CrashReportStore.pendingReport())
        assertEquals("main", pending.thread)
        assertTrue(pending.stack.contains("boom"))
        CrashReportStore.deletePending()
        assertNull(CrashReportStore.pendingReport())
    }

    @Test fun anrExitProducesCrashReport() {
        recordExit(reason = ApplicationExitInfo.REASON_ANR, description = "Input dispatching timed out")
        val pending = assertNotNull(CrashReportStore.pendingReport())
        assertFalse(pending.nativeDuringPlaybackStart)
        assertTrue(pending.stack.contains("ANR"))
        assertTrue(pending.stack.contains("Input dispatching timed out"))
    }

    @Test fun subsequentCrashExitAfterDismissalIsDetected() {
        recordExit(reason = ApplicationExitInfo.REASON_CRASH_NATIVE, pid = 1001, timestamp = 1_700_000_001_000L)
        assertNotNull(CrashReportStore.pendingReport())
        CrashReportStore.deletePending()
        assertNull(CrashReportStore.pendingReport())

        recordExit(reason = ApplicationExitInfo.REASON_ANR, pid = 1002, timestamp = 1_700_000_002_000L)
        val second = assertNotNull(CrashReportStore.pendingReport())
        assertTrue(second.stack.contains("ANR"))
    }

    @Test fun secondaryProcessExitsDoNotMaskOrFabricateMainProcessCrashes() {
        recordExit(reason = ApplicationExitInfo.REASON_EXIT_SELF, pid = 3001, timestamp = 1_700_000_001_000L, processName = app.packageName)
        recordExit(reason = ApplicationExitInfo.REASON_CRASH_NATIVE, pid = 3002, timestamp = 1_700_000_002_000L, processName = "${app.packageName}:torrent_runtime")
        assertNull(CrashReportStore.pendingReport())

        recordExit(reason = ApplicationExitInfo.REASON_CRASH_NATIVE, pid = 3003, timestamp = 1_700_000_003_000L, processName = app.packageName)
        recordExit(reason = ApplicationExitInfo.REASON_DEPENDENCY_DIED, pid = 3004, timestamp = 1_700_000_004_000L, processName = "${app.packageName}:torrent_runtime")
        val pending = assertNotNull(CrashReportStore.pendingReport())
        assertTrue(pending.stack.contains("CRASH_NATIVE"))
    }

    @Test fun cleanStopClearsMarker() {
        CrashReportStore.writePlaybackMarker(PlaybackAttempt(sourceId = "s1"))
        CrashReportStore.clearPlaybackMarker()
        recordExit(reason = ApplicationExitInfo.REASON_CRASH_NATIVE)
        val pending = assertNotNull(CrashReportStore.pendingReport())
        assertFalse(pending.nativeDuringPlaybackStart)
        assertNull(pending.playback)
    }

    @Test fun deletePendingRemovesReportAndMarker() {
        CrashReportStore.storeReport(CrashReport(appVersion = "v"))
        CrashReportStore.writePlaybackMarker(PlaybackAttempt(sourceId = "s1"))
        CrashReportStore.deletePending()
        assertNull(CrashReportStore.pendingReport())
    }

    @Test fun storedReportScrubsUrlsAndTokensFromExceptionMessage() {
        CrashReportStore.storeReport(CrashReport(
            appVersion = "0.1.9+abc",
            buildCommit = "abc",
            deviceModel = "Pixel",
            androidVersion = "14",
            thread = "main",
            stack = RuntimeException("Failed to fetch https://user:pw@real-debrid.example/d/ABCDEF0123456789ABCDEF0123456789/file.mkv?token=SECRET").stackTraceToString(),
            lastScreen = "Player",
        ))
        val json = File(app.filesDir, "crash-report.json").readText()
        assertFalse(json.contains("real-debrid.example/d/ABCDEF"), json)
        assertFalse(json.contains("file.mkv"), json)
        assertFalse(json.contains("token=SECRET"), json)
        assertFalse(json.contains("user:pw"), json)
        assertFalse(json.contains("SECRET"), json)
        assertFalse(json.contains("ABCDEF0123456789ABCDEF0123456789"), json)
    }

    @Test fun exitDescriptionScrubsUrlsAndTokensBeforePersisting() {
        recordExit(
            reason = ApplicationExitInfo.REASON_CRASH_NATIVE,
            description = "Abort at https://user:pw@real-debrid.example/d/ABCDEF0123456789ABCDEF0123456789/file.mkv?token=SECRET",
        )
        val pending = assertNotNull(CrashReportStore.pendingReport())
        val json = File(app.filesDir, "crash-report.json").readText()
        assertFalse(pending.stack.contains("SECRET"), pending.stack)
        assertFalse(json.contains("user:pw"), json)
        assertFalse(json.contains("file.mkv"), json)
        assertFalse(json.contains("ABCDEF0123456789ABCDEF0123456789"), json)
    }

    @Test
    @Config(sdk = [28])
    fun belowApi30PlaybackMarkerNeverCountsAsCrashButExplicitCrashReportStillDoes() {
        CrashReportStore.writePlaybackMarker(PlaybackAttempt(sourceId = "s1", providerLabel = "Torrentio", delivery = "gateway"))
        assertNull(CrashReportStore.pendingReport())
        assertFalse(File(app.filesDir, "playback-marker.json").exists())

        CrashReportStore.storeReport(CrashReport(appVersion = "0.1.2592+abc1234", buildCommit = "abc1234", thread = "main", stack = "boom"))
        val pending = assertNotNull(CrashReportStore.pendingReport())
        assertEquals("main", pending.thread)
        assertEquals("boom", pending.stack)

        CrashReportStore.deletePending()
        assertNull(CrashReportStore.pendingReport())
    }
}
