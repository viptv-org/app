package org.viptv.app.crash

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import kotlinx.serialization.json.Json

object AndroidCrashReports {
    private const val REPORT_FILE = "crash-report.json"
    private const val PLAYBACK_MARKER_FILE = "playback-marker.json"
    private const val LAST_EXIT_KEY_FILE = "last-exit-key.txt"
    private const val MAX_EXIT_REASONS = 16

    private var appContext: Context? = null
    private var configuredAppVersion: String = ""
    private var configuredBuildCommit: String = ""
    private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun attach(context: Context, appVersion: String = "", buildCommit: String = "") {
        appContext = context.applicationContext
        configuredAppVersion = appVersion
        configuredBuildCommit = buildCommit
    }

    private fun write(file: File, value: String) = try { file.writeText(value) } catch (_: Exception) { }
    private fun delete(file: File) = try { file.delete(); Unit } catch (_: Exception) { }
    private fun text(file: File): String? = try { if (file.isFile) file.readText() else null } catch (_: Exception) { null }

    internal fun storeReport(report: CrashReport) {
        val dir = appContext?.filesDir ?: return
        write(File(dir, REPORT_FILE), codec.encodeToString(CrashReport.serializer(), report))
    }

    internal fun pendingReport(): CrashReport? {
        val context = appContext ?: return null
        val dir = context.filesDir ?: return null
        val stored = readReport(File(dir, REPORT_FILE))
        if (stored != null) return stored

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            delete(File(dir, PLAYBACK_MARKER_FILE))
            return null
        }

        val exit = Api30ProcessExits.latestMainProcessExit(context, MAX_EXIT_REASONS)
        if (exit == null) {
            delete(File(dir, PLAYBACK_MARKER_FILE))
            return null
        }
        val lastKey = text(File(dir, LAST_EXIT_KEY_FILE))?.trim()
        if (exit.key == lastKey) return null

        write(File(dir, LAST_EXIT_KEY_FILE), exit.key)
        val marker = playbackMarker(File(dir, PLAYBACK_MARKER_FILE))
        delete(File(dir, PLAYBACK_MARKER_FILE))

        val report = crashReportFromExit(
            exit = exit,
            playbackMarker = marker,
            appVersion = resolvedAppVersion(context),
            buildCommit = configuredBuildCommit,
            deviceModel = Build.MODEL.orEmpty(),
            androidVersion = Build.VERSION.RELEASE.orEmpty(),
        ) ?: return null
        storeReport(report)
        return report
    }

    internal fun deletePending() {
        val context = appContext ?: return
        val dir = context.filesDir ?: return
        delete(File(dir, REPORT_FILE))
        delete(File(dir, PLAYBACK_MARKER_FILE))
        // Record the latest exit so dismissing an explicit report does not re-emit the same exit as a second report.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Api30ProcessExits.latestMainProcessExit(context, MAX_EXIT_REASONS)?.let {
                write(File(dir, LAST_EXIT_KEY_FILE), it.key)
            }
        }
    }

    internal fun writePlaybackMarker(attempt: PlaybackAttempt) {
        val dir = appContext?.filesDir ?: return
        write(File(dir, PLAYBACK_MARKER_FILE), codec.encodeToString(PlaybackAttempt.serializer(), attempt))
    }

    internal fun clearPlaybackMarker() {
        val dir = appContext?.filesDir ?: return
        delete(File(dir, PLAYBACK_MARKER_FILE))
    }

    @Suppress("DEPRECATION")
    private fun resolvedAppVersion(context: Context): String {
        if (configuredAppVersion.isNotBlank()) return configuredAppVersion
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun readReport(file: File): CrashReport? = text(file)?.let { raw ->
        try { codec.decodeFromString(CrashReport.serializer(), raw) } catch (_: Exception) { null }
    }

    private fun playbackMarker(file: File): PlaybackAttempt? = text(file)?.let { raw ->
        try { codec.decodeFromString(PlaybackAttempt.serializer(), raw) } catch (_: Exception) { null }
    }
}

private object Api30ProcessExits {
    fun latestMainProcessExit(context: Context, maxNum: Int): ProcessExit? {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return null
        val exits = try {
            manager.getHistoricalProcessExitReasons(context.packageName, 0, maxNum)
        } catch (_: Exception) {
            return null
        }
        val exit = exits.firstOrNull { it.processName.isNullOrEmpty() || it.processName == context.packageName }
            ?: return null
        return ProcessExit(
            key = "${exit.pid}:${exit.timestamp}:${exit.reason}",
            reason = classify(exit.reason),
            description = exit.description.orEmpty(),
        )
    }

    private fun classify(reason: Int): ProcessExitReason = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> ProcessExitReason.Crash
        ApplicationExitInfo.REASON_CRASH_NATIVE -> ProcessExitReason.NativeCrash
        ApplicationExitInfo.REASON_ANR -> ProcessExitReason.Anr
        else -> ProcessExitReason.Other
    }
}

internal actual fun platformStoreCrashReport(report: CrashReport) = AndroidCrashReports.storeReport(report)
internal actual fun platformPendingCrashReport(): CrashReport? = AndroidCrashReports.pendingReport()
internal actual fun platformDeletePendingCrashReport() = AndroidCrashReports.deletePending()
internal actual fun platformWritePlaybackMarker(attempt: PlaybackAttempt) = AndroidCrashReports.writePlaybackMarker(attempt)
internal actual fun platformClearPlaybackMarker() = AndroidCrashReports.clearPlaybackMarker()
