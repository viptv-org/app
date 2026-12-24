package org.viptv.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import org.viptv.app.updates.*

internal val FAKE_UPDATE_SHA = "ab".repeat(32)

internal fun feedJson(code: Long, minimum: Long? = null) = """{"version_code":$code,"version_name":"0.1.$code","url":"viptv-$code.apk",""" +
    """"sha256":"$FAKE_UPDATE_SHA","size":100${minimum?.let { ",\"min_supported_version_code\":$it" } ?: ""}}"""

internal class FakeUpdatePlatform(var feed: String) : AppUpdatePlatform {
    override var installedVersionCode = 1300L
    override val installedVersionName = "0.1.300+aaaaaaa"
    override var supportedAbis: List<String> = emptyList()
    var now = 100 * 3_600_000L
    override fun nowMillis() = now
    override var lastCheckMillis: Long? = null
    val fetched = RecordedList<String>()
    var fetchFails = false
    val answers = mutableMapOf<String, () -> String>()
    var fetchGate: CompletableDeferred<Unit>? = null
    val downloadOutcomes = ArrayDeque<Exception?>()
    var downloadGate: CompletableDeferred<Unit>? = null
    var downloads = 0
    val downloaded = RecordedList<String>()
    var unreachableFiles: (String) -> Boolean = { false }
    val verified = mutableSetOf<Long>()
    val kept = RecordedList<UpdateFeed?>()
    var installAllowed = true
    var permissionScreen = true
    var permissionOpened = 0
    val installs = RecordedList<UpdateFeed>()
    var installResult: ((InstallResult) -> Unit)? = null
    var installConfirming: (() -> Unit)? = null
    var installGate: CompletableDeferred<Unit>? = null
    var installProgress: Long? = 50L
    var installFailure: Exception? = null
    override var relaunchesAfterUpdate = true
    override var installCopy: UpdateInstallCopy = AndroidInstallCopy
    override var returnCancelsInstall = true
    var installCancelled = false
    var reopenScreen = false
    var reopenScreenOpens = true
    var reopenOpened = 0
    override var reopenStepDone = false
    override var reopenRoute: SavedReopenRoute? = null
    override var leftInstall: LeftInstall? = null
    override var savedDownload: SavedDownload? = null
    override var offline = false

    override suspend fun fetchFeed(url: String): String {
        fetched += url
        fetchGate?.await()
        if (fetchFails) throw IllegalStateException("offline")
        return (answers[url] ?: return feed)()
    }
    override suspend fun download(feed: UpdateFeed, progress: (Long) -> Unit) {
        downloads++
        downloaded += feed.url
        progress(50)
        downloadGate?.await()
        if (unreachableFiles(feed.url)) throw IllegalStateException("unreachable")
        downloadOutcomes.removeFirstOrNull()?.let { throw it }
        verified += feed.versionCode
        progress(feed.size)
    }
    override suspend fun hasVerifiedDownload(feed: UpdateFeed) = feed.versionCode in verified
    override fun deleteDownloads(keep: UpdateFeed?) { kept += keep; verified.retainAll(setOfNotNull(keep?.versionCode)) }
    override fun allows(setting: UpdateSetting) = when (setting) {
        UpdateSetting.InstallApps -> installAllowed
        UpdateSetting.ReopenAfterUpdate -> relaunchesAfterUpdate
    }
    private val changes = MutableSharedFlow<UpdateSetting>(extraBufferCapacity = 8)
    val watched = RecordedList<UpdateSetting>()
    var watching: UpdateSetting? = null
    override fun allowedChanges(setting: UpdateSetting): Flow<Unit> = changes.filter { it == setting }.map {}
        .onStart { watched += setting; watching = setting }.onCompletion { watching = null }
    fun setAllowed(setting: UpdateSetting, allowed: Boolean, reported: Boolean = true) {
        when (setting) {
            UpdateSetting.InstallApps -> installAllowed = allowed
            UpdateSetting.ReopenAfterUpdate -> relaunchesAfterUpdate = allowed
        }
        if (reported) changes.tryEmit(setting)
    }
    override fun hasSettingsScreen(setting: UpdateSetting) = when (setting) {
        UpdateSetting.InstallApps -> permissionScreen
        UpdateSetting.ReopenAfterUpdate -> reopenScreen
    }
    override fun openSettingsScreen(setting: UpdateSetting): Boolean = when (setting) {
        UpdateSetting.InstallApps -> { permissionOpened++; permissionScreen }
        UpdateSetting.ReopenAfterUpdate -> { reopenOpened++; reopenScreenOpens }
    }
    fun askConfirmation() { installConfirming?.invoke() }

    override suspend fun install(feed: UpdateFeed, progress: (Long) -> Unit, confirming: () -> Unit, result: (InstallResult) -> Unit) {
        installFailure?.let { throw it }
        installs += feed; installConfirming = confirming; installResult = result
        installProgress?.let(progress)
        try {
            installGate?.await()
        } catch (cancelled: CancellationException) {
            installCancelled = true
            throw cancelled
        }
    }
}

