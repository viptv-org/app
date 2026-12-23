package org.viptv.app.downloads

import android.app.Activity
import android.app.Application
import android.os.Bundle
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

object AndroidDownloads {
    internal var hosting: DownloadHosting? = null
        private set
    internal val engine: DownloadEngine? get() = hosting?.engine

    fun attach(application: Application) {
        if (hosting != null) return
        if (processName() != application.packageName) return
        val directory = File(application.getExternalFilesDir(null) ?: application.filesDir, "downloads")
        val network = AndroidNetworkState(application)
        attach(application, DownloadEngine(FileDownloadFiles(directory), HttpClient(OkHttp), network.kind, CoroutineScope(SupervisorJob() + Dispatchers.IO),
            probe = MediaExtractorProbe, validated = network.validated, hosted = false))
    }

    internal fun attach(application: Application, engine: DownloadEngine, scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)) {
        val created = DownloadHosting(application, engine, scope)
        hosting = created
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) = created.opened()
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        created.begin()
    }

    private fun processName(): String =
        if (android.os.Build.VERSION.SDK_INT >= 28) Application.getProcessName()
        else File("/proc/self/cmdline").readText().trimEnd('\u0000')
}
