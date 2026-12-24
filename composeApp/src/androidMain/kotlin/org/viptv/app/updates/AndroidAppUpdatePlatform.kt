package org.viptv.app.updates

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

class AndroidAppUpdatePlatform(context: Context) : AppUpdatePlatform {
    private val application = context.applicationContext
    private val preferences = application.getSharedPreferences("viptv.updates", Context.MODE_PRIVATE)
    private val downloads = UpdateDownloads(File(application.filesDir, "updates")) { ".apk" }
    internal val directory get() = downloads.directory
    private val installAction = application.packageName + ".UPDATE_INSTALL_STATUS"
    // Set where the install starts; the status receiver reads it on the main thread.
    @Volatile private var pendingResult: ((InstallResult) -> Unit)? = null
    @Volatile private var pendingConfirmation: (() -> Unit)? = null
    private var receiverRegistered = false

    private val packageInfo get() = application.packageManager.getPackageInfo(application.packageName, 0)
    override val installedVersionCode: Long
        get() = if (Build.VERSION.SDK_INT >= 28) packageInfo.longVersionCode else @Suppress("DEPRECATION") packageInfo.versionCode.toLong()
    override val installedVersionName: String get() = packageInfo.versionName.orEmpty()
    override val supportedAbis: List<String> get() = Build.SUPPORTED_ABIS.toList()

    override fun nowMillis() = System.currentTimeMillis()
    override var lastCheckMillis: Long?
        get() = preferences.getLong("last_check", -1).takeIf { it >= 0 }
        set(value) { preferences.edit().apply { if (value == null) remove("last_check") else putLong("last_check", value) }.apply() }

    override suspend fun fetchFeed(url: String): String = try {
        downloads.fetchFeed(url)
    } catch (error: IOException) {
        Log.w("VIPTV_UPDATE", "Update check failed: $url", error)
        throw error
    }

    override suspend fun download(feed: UpdateFeed, progress: (bytes: Long) -> Unit) = downloads.download(feed, progress)

    override suspend fun hasVerifiedDownload(feed: UpdateFeed): Boolean = downloads.hasVerifiedDownload(feed)

    override fun deleteDownloads(keep: UpdateFeed?) = downloads.deleteDownloads(keep)
    override var savedDownload by downloads::saved
    override val offline get() = application.getSystemService(ConnectivityManager::class.java).activeNetwork == null

    // Android 10+ lets UpdateRelaunchReceiver reopen the app only while it holds the overlay permission.
    override val relaunchesAfterUpdate: Boolean
        get() = Build.VERSION.SDK_INT < 29 || Settings.canDrawOverlays(application)

    override fun allows(setting: UpdateSetting): Boolean = when (setting) {
        UpdateSetting.InstallApps -> application.packageManager.canRequestPackageInstalls()
        UpdateSetting.ReopenAfterUpdate -> relaunchesAfterUpdate
    }

    override fun allowedChanges(setting: UpdateSetting): Flow<Unit> = callbackFlow {
        val ops = application.getSystemService(AppOpsManager::class.java)
        val changed = AppOpsManager.OnOpChangedListener { _, _ -> trySend(Unit) }
        AppOpsManager.permissionToOp(when (setting) {
            UpdateSetting.InstallApps -> Manifest.permission.REQUEST_INSTALL_PACKAGES
            UpdateSetting.ReopenAfterUpdate -> Manifest.permission.SYSTEM_ALERT_WINDOW
        })?.let { ops.startWatchingMode(it, application.packageName, changed) }
        awaitClose { ops.stopWatchingMode(changed) }
    }

    private fun settingsIntent(setting: UpdateSetting) = Intent(when (setting) {
        UpdateSetting.InstallApps -> Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
        UpdateSetting.ReopenAfterUpdate -> Settings.ACTION_MANAGE_OVERLAY_PERMISSION
    }, Uri.parse("package:" + application.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private val television get() = application.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK ==
        Configuration.UI_MODE_TYPE_TELEVISION

    override fun hasSettingsScreen(setting: UpdateSetting): Boolean =
        (setting == UpdateSetting.InstallApps || Build.VERSION.SDK_INT >= 29 && television) &&
            settingsIntent(setting).resolveActivity(application.packageManager) != null

    override fun openSettingsScreen(setting: UpdateSetting): Boolean = try {
        application.startActivity(settingsIntent(setting)); true
    } catch (_: RuntimeException) { false }

    override var reopenStepDone: Boolean
        get() = preferences.getBoolean("reopen_step_done", false)
        set(value) { preferences.edit().putBoolean("reopen_step_done", value).apply() }

    // Written with commit(): Android kills the process as soon as the install starts.
    override var reopenRoute: SavedReopenRoute?
        get() {
            val route = preferences.getString("reopen_route", null) ?: return null
            return SavedReopenRoute(preferences.getLong("reopen_route_version", -1), route)
        }
        set(value) {
            preferences.edit().apply {
                if (value == null) { remove("reopen_route"); remove("reopen_route_version") }
                else { putString("reopen_route", value.route); putLong("reopen_route_version", value.versionCode) }
            }.commit()
        }

    // Written with commit(): Android 11 kills the process the moment the install setting changes.
    override var leftInstall: LeftInstall?
        get() = preferences.getString("left_install", null)?.let { saved ->
            try { Json.decodeFromString(LeftInstall.serializer(), saved) } catch (_: IllegalArgumentException) { null }
        }
        set(value) {
            preferences.edit().apply {
                if (value == null) remove("left_install") else putString("left_install", Json.encodeToString(LeftInstall.serializer(), value))
            }.commit()
        }

    override suspend fun install(feed: UpdateFeed, progress: (bytes: Long) -> Unit, confirming: () -> Unit, result: (InstallResult) -> Unit) {
        // The file sat on disk since it was verified: check it again right before Android reads it.
        val apk = downloads.requireVerified(feed)
        registerReceiver()
        pendingResult = result
        pendingConfirmation = confirming
        withContext(Dispatchers.IO) {
            val installer = application.packageManager.packageInstaller
            // A confirmation the viewer walked away from leaves its session open: start clean.
            installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(application.packageName)
                setSize(apk.length())
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = installer.createSession(params)
            try {
                installer.openSession(id).use { session ->
                    session.openWrite("base.apk", 0, apk.length()).use { output ->
                        var written = 0L
                        apk.inputStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                written += count
                                progress(written)
                            }
                        }
                        session.fsync(output)
                    }
                    val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    val status = PendingIntent.getBroadcast(application, id, Intent(installAction).setPackage(application.packageName),
                        PendingIntent.FLAG_UPDATE_CURRENT or mutable)
                    session.commit(status.intentSender)
                }
            } catch (error: Exception) {
                Log.w("VIPTV_UPDATE", "Could not start the install session", error)
                runCatching { installer.abandonSession(id) }
                pendingResult = null
                pendingConfirmation = null
                throw error
            }
        }
    }

    private val installStatus = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!intent.hasExtra(PackageInstaller.EXTRA_STATUS)) return
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION") val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    if (confirm == null) finish(InstallResult.Failed)
                    else try {
                        application.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        pendingConfirmation?.invoke()
                    } catch (_: RuntimeException) { finish(InstallResult.Failed) }
                }
                PackageInstaller.STATUS_SUCCESS -> finish(InstallResult.Success)
                PackageInstaller.STATUS_FAILURE_ABORTED -> finish(InstallResult.Cancelled)
                else -> {
                    Log.w("VIPTV_UPDATE", "Install failed ($status): ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                    finish(InstallResult.Failed)
                }
            }
        }
    }

    private fun finish(result: InstallResult) {
        val callback = pendingResult ?: return
        pendingResult = null
        pendingConfirmation = null
        callback(result)
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerReceiver() {
        if (receiverRegistered) return
        receiverRegistered = true
        val filter = IntentFilter(installAction)
        if (Build.VERSION.SDK_INT >= 33) application.registerReceiver(installStatus, filter, Context.RECEIVER_NOT_EXPORTED)
        else application.registerReceiver(installStatus, filter)
    }
}
