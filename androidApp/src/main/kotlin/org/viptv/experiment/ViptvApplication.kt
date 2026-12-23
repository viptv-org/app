package org.viptv.experiment

import android.app.Application
import android.content.res.Configuration
import android.os.Build
import org.viptv.app.connection.ClientPlatform
import org.viptv.app.connection.ViptvClientIdentity
import org.viptv.app.crash.AndroidCrashReports
import org.viptv.app.crash.CrashFacts
import org.viptv.app.crash.CrashReport
import org.viptv.app.crash.CrashReportStore
import org.viptv.app.format.AndroidTimeOfDay
import org.viptv.app.state.AndroidSourceMemory
import org.viptv.app.state.SourceMemory

class ViptvApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val television = resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
        ViptvClientIdentity.install(if (television) ClientPlatform.AndroidTv else ClientPlatform.AndroidPhone, BuildConfig.VERSION_NAME)
        AndroidCrashReports.attach(this, BuildConfig.VERSION_NAME, BuildConfig.BUILD_COMMIT)
        AndroidSourceMemory.attach(this)
        AndroidTimeOfDay.attach(this)
        if (!television) {
            org.viptv.app.downloads.AndroidDownloads.attach(this)
            org.viptv.app.cast.AndroidCast.attach(this, MainActivity::class.java.name)
        } else org.viptv.app.watchnext.AndroidWatchNext.attach(this, MainActivity::class.java.name)
        SourceMemory.useDeviceStorage()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                CrashReportStore.storeReport(CrashReport(
                    appVersion = BuildConfig.VERSION_NAME,
                    buildCommit = BuildConfig.BUILD_COMMIT,
                    deviceModel = Build.MODEL,
                    androidVersion = Build.VERSION.RELEASE,
                    thread = thread.name,
                    stack = error.stackTraceToString(),
                    lastScreen = CrashFacts.lastScreen,
                    playback = CrashFacts.playbackAttempt,
                ))
            } catch (_: Throwable) { }
            previous?.uncaughtException(thread, error)
        }
    }
}