package org.viptv.app.downloads

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process

internal class DownloadUserStops(private val context: Context) {
    private val memory = context.getSharedPreferences("download_host", Context.MODE_PRIVATE)
    private val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime

    fun hosting(active: Boolean) =
        if (active) memory.edit().putInt(PROCESS, Process.myPid()).putLong(INSTALLED, installed).apply() else memory.edit().clear().apply()

    fun stoppedByUser(): Boolean {
        val process = memory.getInt(PROCESS, 0)
        if (Build.VERSION.SDK_INT < 30 || process == 0 || memory.getLong(INSTALLED, 0) != installed) return false
        val exit = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, process, 1).firstOrNull()
        // Swiping the app out of recents has the same reason as a stop in the task manager.
        return exit?.reason == ApplicationExitInfo.REASON_USER_REQUESTED && exit.description != "remove task"
    }

    private companion object {
        const val PROCESS = "process"
        const val INSTALLED = "installed"
    }
}
