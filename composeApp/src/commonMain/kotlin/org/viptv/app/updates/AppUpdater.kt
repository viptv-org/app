package org.viptv.app.updates

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.viptv.app.components.PageInUse
import kotlin.concurrent.Volatile

enum class UpdateSetting { InstallApps, ReopenAfterUpdate }

enum class SettingAnswer { Asking, StillOff, Allowed }

sealed interface UpdateStatus {
    data object Unchecked : UpdateStatus
    data object NoServer : UpdateStatus
    data object Checking : UpdateStatus
    data object UpToDate : UpdateStatus
    data class Available(val feed: UpdateFeed) : UpdateStatus
    data class Downloading(val feed: UpdateFeed, val bytes: Long, val paused: Boolean = false) : UpdateStatus
    data class Ready(val feed: UpdateFeed) : UpdateStatus
    data class NeedsSetting(val feed: UpdateFeed, val setting: UpdateSetting, val settingsScreen: Boolean = true,
        val answer: SettingAnswer = SettingAnswer.Asking) : UpdateStatus
    data class Installing(val feed: UpdateFeed, val bytes: Long = 0, val committed: Boolean = false, val confirming: Boolean = false) : UpdateStatus
    data class Failed(val message: String, val feed: UpdateFeed? = null,
        val installAttempt: Boolean = false, val downloadAttempt: Boolean = false) : UpdateStatus
}

data class AppUpdateState(
    val versionName: String,
    val versionCode: Long,
    val status: UpdateStatus = UpdateStatus.Unchecked,
    val lastCheckMillis: Long? = null,
    val snoozed: Set<Long> = emptySet(),
    val required: Boolean = false,
    val asked: Boolean = false,
    val updatedTo: String? = null,
    val rolledBackFrom: String? = null,
)

enum class InstallResult { Success, Cancelled, Failed }

const val UPDATE_NOTICE_MILLIS = 6_000L

const val DOWNLOAD_FAILED_MESSAGE = "Couldn't download the update. Check your connection and try again."
const val DOWNLOAD_DAMAGED_MESSAGE = "The download was damaged. Try again to download it again."

class UpdateVerificationException(message: String) : Exception(message)

data class SavedReopenRoute(val versionCode: Long, val route: String)

@Serializable
data class LeftInstall(val feed: UpdateFeed, val feedUrl: String, val leftMillis: Long)

@Serializable
data class SavedDownload(val feed: UpdateFeed, val feedUrl: String)

interface AppUpdatePlatform {
    val installedVersionCode: Long
    val installedVersionName: String
    val supportedAbis: List<String> get() = emptyList()
    fun nowMillis(): Long
    var lastCheckMillis: Long?
    suspend fun fetchFeed(url: String): String
    suspend fun download(feed: UpdateFeed, progress: (bytes: Long) -> Unit)
    suspend fun hasVerifiedDownload(feed: UpdateFeed): Boolean
    fun deleteDownloads(keep: UpdateFeed?)
    val relaunchesAfterUpdate: Boolean
    fun allows(setting: UpdateSetting): Boolean
    fun allowedChanges(setting: UpdateSetting): Flow<Unit>
    fun hasSettingsScreen(setting: UpdateSetting): Boolean
    fun openSettingsScreen(setting: UpdateSetting): Boolean
    var reopenStepDone: Boolean
    var reopenRoute: SavedReopenRoute?
    var leftInstall: LeftInstall?
        get() = null
        set(_) = Unit
    var savedDownload: SavedDownload?
        get() = null
        set(_) = Unit
    val offline: Boolean get() = false
    val installCopy: UpdateInstallCopy get() = AndroidInstallCopy
    val returnCancelsInstall: Boolean get() = true
    suspend fun install(feed: UpdateFeed, progress: (bytes: Long) -> Unit = {}, confirming: () -> Unit = {}, result: (InstallResult) -> Unit)
}

class AppUpdater(
    private val platform: AppUpdatePlatform,
    private val scope: CoroutineScope,
    private val feeds: () -> UpdateFeeds?,
) {
    private val mutable = MutableStateFlow(AppUpdateState(platform.installedVersionName, platform.installedVersionCode,
        lastCheckMillis = platform.lastCheckMillis))
    val state: StateFlow<AppUpdateState> = mutable.asStateFlow()

    // The one record of whether the player is open; changed only through applyPlaying.
    private var playing = false
    private var check: Job? = null
    private var download: Job? = null
    // Read by progress callbacks on the download thread.
    @Volatile private var downloadGeneration = 0
    private var inFront = true
    // Held for the session write: a return to the app must not hide the Updating screen mid-install.
    private var installing: Job? = null
    private var notice: Job? = null
    private var checkGeneration = 0
    private var knownFeeds: UpdateFeeds? = null
    // The feed address the held update came from.
    private var source: String? = null
    private var acceptWhenFound = false
    private var checkOwed = false
    // Android 11 closes the app when the viewer turns the install setting on.
    private var leftBehind = platform.leftInstall

    private var status: UpdateStatus
        get() = mutable.value.status
        set(value) { mutable.update { it.copy(status = value) } }

    val relaunchesAfterUpdate: Boolean get() = platform.relaunchesAfterUpdate
    val installCopy: UpdateInstallCopy get() = platform.installCopy
    val hasFeed: Boolean get() = feeds()?.urls?.isNotEmpty() == true
    val hasBuiltInFeed: Boolean get() = feeds()?.builtIn != null

    var currentRoute: () -> String? = { null }
    val page = PageInUse()

    init {
        scope.launch {
            state.map { (it.status as? UpdateStatus.NeedsSetting)?.setting }.distinctUntilChanged().collectLatest { setting ->
                if (setting != null) platform.allowedChanges(setting).collect { settingChanged() }
            }
        }
        scope.launch {
            state.map { showUpdatingScreen(it.status) }.distinctUntilChanged().collect { updating ->
                if (!updating && checkOwed) maybeCheck(manual = false)
            }
        }
    }

    fun takeReopenRoute(): String? {
        val saved = platform.reopenRoute ?: return null
        platform.reopenRoute = null
        return saved.route.takeIf { saved.versionCode == platform.installedVersionCode }
    }

    fun nowMillis(): Long = platform.nowMillis()

    fun foreground(playing: Boolean) {
        applyPlaying(playing)
        // A required update asks again on every return, even after Later.
        if (mutable.value.required) mutable.update { it.copy(snoozed = emptySet()) }
        // Back from Android's confirmation without an answer: Install works again. A silent committed install keeps waiting for its status.
        if (platform.returnCancelsInstall) {
            (status as? UpdateStatus.Installing)?.takeIf { it.confirming }?.let { status = UpdateStatus.Ready(it.feed) }
        }
        maybeCheck(manual = false, returning = true)
    }

    fun leftFront() {
        inFront = false
        val step = (status as? UpdateStatus.NeedsSetting)?.takeIf { it.setting == UpdateSetting.InstallApps } ?: return
        platform.leftInstall = source?.let { LeftInstall(step.feed, it, platform.nowMillis()) }
    }

    fun returnedToFront() {
        val wasAway = !inFront
        inFront = true
        if (platform.leftInstall != null) platform.leftInstall = null
        val step = status as? UpdateStatus.NeedsSetting ?: return
        when {
            platform.allows(step.setting) -> install()
            !wasAway -> Unit
            step.setting == UpdateSetting.InstallApps -> status = step.copy(answer = SettingAnswer.StillOff)
            platform.reopenStepDone -> install()
        }
    }

    // An install restarts the app over the settings screen the viewer may still be in.
    private fun settingChanged() {
        val step = status as? UpdateStatus.NeedsSetting ?: return
        when {
            !platform.allows(step.setting) -> if (step.answer == SettingAnswer.Allowed) status = step.copy(answer = SettingAnswer.Asking)
            inFront -> install()
            else -> status = step.copy(answer = SettingAnswer.Allowed)
        }
    }

    fun connectionChanged() = maybeCheck(manual = false)

    suspend fun checkHourlyWhileOpen(): Nothing {
        while (true) {
            val last = mutable.value.lastCheckMillis
            val now = platform.nowMillis()
            delay(if (last == null || now < last) UPDATE_CHECK_INTERVAL_MILLIS
                else (last + UPDATE_CHECK_INTERVAL_MILLIS - now).coerceAtLeast(UPDATE_RETURN_CHECK_INTERVAL_MILLIS))
            maybeCheck(manual = false)
        }
    }

    fun playingChanged(playing: Boolean) {
        applyPlaying(playing)
        if (!playing) maybeCheck(manual = false)
    }

    private fun applyPlaying(playing: Boolean) {
        if (playing && !this.playing) stopInstall()
        this.playing = playing
        val current = status
        if (playing && current is UpdateStatus.NeedsSetting) {
            status = UpdateStatus.Ready(current.feed)
            return
        }
        if (current !is UpdateStatus.Downloading) return
        if (playing && download != null) {
            cancelDownload()
            status = current.copy(paused = true)
        } else if (!playing && current.paused) startDownload(current.feed)
    }

    fun checkNow() = maybeCheck(manual = true)

    fun updateNow() {
        mutable.update { it.copy(snoozed = emptySet()) }
        when {
            status.downloadableFeed != null -> accept()
            status.offeredFeed != null -> install()
            status is UpdateStatus.Downloading || status is UpdateStatus.Installing -> Unit
            else -> { acceptWhenFound = true; checkNow() }
        }
    }

    fun accept() {
        val feed = status.downloadableFeed ?: return
        mutable.update { it.copy(snoozed = it.snoozed - feed.versionCode, asked = true) }
        startDownload(feed)
    }

    fun stopDownload() {
        val current = status as? UpdateStatus.Downloading ?: return
        cancelDownload()
        mutable.update { it.copy(status = UpdateStatus.Available(current.feed), snoozed = it.snoozed + current.feed.versionCode) }
    }

    fun install() {
        val feed = status.offeredFeed ?: return
        mutable.update { it.copy(snoozed = it.snoozed - feed.versionCode, asked = true) }
        if (!platform.allows(UpdateSetting.InstallApps)) {
            val asked = (status as? UpdateStatus.NeedsSetting)?.setting == UpdateSetting.InstallApps
            status = UpdateStatus.NeedsSetting(feed, UpdateSetting.InstallApps, platform.hasSettingsScreen(UpdateSetting.InstallApps),
                if (asked) SettingAnswer.StillOff else SettingAnswer.Asking)
            return
        }
        if (!playing && !platform.allows(UpdateSetting.ReopenAfterUpdate) && !platform.reopenStepDone &&
            platform.hasSettingsScreen(UpdateSetting.ReopenAfterUpdate)) {
            status = UpdateStatus.NeedsSetting(feed, UpdateSetting.ReopenAfterUpdate)
            return
        }
        startInstall(feed)
    }

    val handingOff: Boolean get() = (status as? UpdateStatus.Installing)?.committed == true

    fun cancelInstall(): Boolean {
        val feed = stopInstall() ?: return false
        mutable.update { it.copy(snoozed = it.snoozed + feed.versionCode) }
        return true
    }

    private fun stopInstall(): UpdateFeed? {
        val current = (status as? UpdateStatus.Installing)?.takeUnless { it.committed } ?: return null
        installing?.cancel()
        platform.reopenRoute = null
        status = UpdateStatus.Ready(current.feed)
        return current.feed
    }

    fun openSettings() {
        val step = status as? UpdateStatus.NeedsSetting ?: return
        if (step.setting == UpdateSetting.ReopenAfterUpdate) platform.reopenStepDone = true
        if (step.settingsScreen && platform.openSettingsScreen(step.setting)) leftFront() else install()
    }

    fun skipReopen() {
        if ((status as? UpdateStatus.NeedsSetting)?.setting != UpdateSetting.ReopenAfterUpdate) return
        platform.reopenStepDone = true
        install()
    }

    private fun startInstall(feed: UpdateFeed) {
        status = UpdateStatus.Installing(feed)
        platform.reopenRoute = currentRoute()?.let { SavedReopenRoute(feed.versionCode, it) }
        installing = scope.launch {
            try {
                platform.install(feed, progress = { bytes ->
                    mutable.update { state ->
                        val shown = state.status
                        if (shown is UpdateStatus.Installing && shown.feed == feed && !shown.committed) state.copy(status = shown.copy(bytes = bytes))
                        else state
                    }
                }, confirming = {
                    mutable.update { state ->
                        val shown = state.status
                        if (shown is UpdateStatus.Installing && shown.feed == feed) state.copy(status = shown.copy(confirming = true))
                        else state
                    }
                }) { result ->
                    when (result) {
                        InstallResult.Success -> status = UpdateStatus.Installing(feed, feed.size, committed = true)
                        InstallResult.Cancelled -> {
                            platform.reopenRoute = null
                            status = UpdateStatus.Ready(feed)
                            mutable.update { it.copy(snoozed = it.snoozed + feed.versionCode) }
                        }
                        InstallResult.Failed -> {
                            platform.reopenRoute = null
                            status = UpdateStatus.Failed(platform.installCopy.failure, feed, installAttempt = true)
                        }
                    }
                }
                mutable.update { state ->
                    val shown = state.status
                    if (shown is UpdateStatus.Installing && shown.feed == feed && !shown.committed) {
                        state.copy(status = shown.copy(bytes = feed.size, committed = true))
                    } else state
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                platform.reopenRoute = null
                status = if (error is UpdateVerificationException) UpdateStatus.Failed(DOWNLOAD_DAMAGED_MESSAGE, feed, downloadAttempt = true)
                    else UpdateStatus.Failed(platform.installCopy.failure, feed, installAttempt = true)
            }
        }
    }

    fun announceUpdated(version: String?) {
        val confirmed = version?.takeIf { it.isNotBlank() } ?: return
        mutable.update { it.copy(updatedTo = confirmed) }
        notice?.cancel()
        notice = scope.launch {
            delay(UPDATE_NOTICE_MILLIS)
            mutable.update { it.copy(updatedTo = null) }
        }
    }

    fun announceRolledBack(versionName: String, versionCode: Long) {
        mutable.update { it.copy(rolledBackFrom = versionName, snoozed = it.snoozed + versionCode) }
        notice?.cancel()
        notice = scope.launch {
            delay(UPDATE_NOTICE_MILLIS)
            mutable.update { it.copy(rolledBackFrom = null) }
        }
    }

    fun dismissPendingInstall() = later()

    fun later() {
        acceptWhenFound = false
        val current = status
        val step = current as? UpdateStatus.NeedsSetting
        val feed = current.promptFeed ?: step?.feed ?: return
        if (step != null) status = UpdateStatus.Ready(feed)
        mutable.update { it.copy(snoozed = it.snoozed + feed.versionCode) }
    }

    private fun maybeCheck(manual: Boolean, returning: Boolean = false) {
        val feeds = feeds()
        if (feeds == null) {
            if (manual) { checkOwed = true; mutable.update { it.copy(asked = !acceptWhenFound) } }
            return
        }
        if (showUpdatingScreen(status)) {
            if (feeds != knownFeeds || updateCheckDue(mutable.value.lastCheckMillis, platform.nowMillis(), playing, manual, returning)) oweCheck()
            return
        }
        useFeeds(feeds)
        if (manual) mutable.update { it.copy(asked = !acceptWhenFound) }
        if (feeds.urls.isNotEmpty() && continueLeftInstall(feeds)) return
        if (check?.isActive == true) return
        if (feeds.urls.isEmpty()) {
            if (!status.holdsOffer()) status = UpdateStatus.NoServer
            acceptWhenFound = false
            return
        }
        if (!updateCheckDue(mutable.value.lastCheckMillis, platform.nowMillis(), playing, manual || checkOwed, returning)) return
        if (!status.holdsOffer()) mutable.update { it.copy(status = UpdateStatus.Checking, asked = if (manual) !acceptWhenFound else checkOwed && it.asked) }
        val generation = ++checkGeneration
        check = scope.launch {
            val answer = try {
                firstAnswer(feeds.urls) { it is UpdateDecision.Available || !acceptWhenFound }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val saved = savedUpdate(feeds)
                if (generation == checkGeneration) {
                    if (saved != null) hold(saved)
                    else if (status == UpdateStatus.Checking) status = UpdateStatus.Failed(checkFailure(error, feeds))
                    acceptWhenFound = false
                }
                return@launch
            }
            val saved = savedUpdate(feeds)?.takeIf { it.feedUrl != answer.url }
            if (generation != checkGeneration) return@launch
            if (showUpdatingScreen(status)) { oweCheck(); return@launch }
            checkOwed = false
            // Only a check that reached the feed starts the hourly limit.
            val checked = platform.nowMillis()
            platform.lastCheckMillis = checked
            mutable.update { it.copy(lastCheckMillis = checked) }
            adopt(answer, saved, feeds)
        }
    }

    private fun useFeeds(feeds: UpdateFeeds) {
        val previous = knownFeeds
        knownFeeds = feeds
        if (previous == null || previous == feeds) return
        checkGeneration++
        check?.cancel(); check = null
        platform.lastCheckMillis = null
        mutable.update { it.copy(lastCheckMillis = null, asked = false) }
        if (source in feeds.urls) return
        source = null
        acceptWhenFound = false
        cancelDownload()
        if (previous.urls.any { it !in feeds.urls }) discardDownloads(keep = null)
        mutable.update { it.copy(status = UpdateStatus.Unchecked, required = false, snoozed = emptySet()) }
    }

    private class FeedAnswer(val url: String, val decision: UpdateDecision)

    private suspend fun firstAnswer(urls: List<String>, enough: (UpdateDecision) -> Boolean = { true }): FeedAnswer {
        var first: FeedAnswer? = null
        var failure: Exception? = null
        for (url in urls) {
            try {
                val feed = parseUpdateFeed(platform.fetchFeed(url), url).forAbis(platform.supportedAbis)
                val answer = FeedAnswer(url, decideUpdate(feed, platform.installedVersionCode))
                if (enough(answer.decision)) return answer
                if (first == null) first = answer
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = error
            }
        }
        return first ?: throw failure ?: IllegalStateException("No update feed")
    }

    private suspend fun savedUpdate(feeds: UpdateFeeds): SavedDownload? {
        if (status.holdsOffer()) return null
        val saved = platform.savedDownload?.takeIf {
            it.feedUrl in feeds.urls && it.feed.versionCode > platform.installedVersionCode
        } ?: return null
        return saved.takeIf { platform.hasVerifiedDownload(it.feed) && !status.holdsOffer() }
    }

    private fun hold(saved: SavedDownload) {
        source = saved.feedUrl
        val required = (decideUpdate(saved.feed, platform.installedVersionCode) as? UpdateDecision.Available)?.required == true
        mutable.update { it.copy(status = UpdateStatus.Ready(saved.feed), required = it.required || required) }
        if (acceptWhenFound) acceptFound()
    }

    private suspend fun adopt(answer: FeedAnswer, saved: SavedDownload?, feeds: UpdateFeeds) {
        val decision = answer.decision
        if (saved != null && keepsHeld(saved.feed, taken = true, saved.feedUrl, answer, feeds)) hold(saved)
        else {
            val held = status.feedOrNull()?.takeIf { status.holdsOffer() }
            if (held == null || !keepsHeld(held, taken = status !is UpdateStatus.Available, source, answer, feeds)) {
                when (decision) {
                    UpdateDecision.UpToDate -> {
                        source = null
                        cancelDownload()
                        discardDownloads(keep = null)
                        mutable.update { it.copy(status = UpdateStatus.UpToDate, required = false) }
                    }
                    is UpdateDecision.Available -> {
                        mutable.update { it.copy(required = decision.required) }
                        offer(answer.url, decision.feed)
                    }
                }
                acceptWhenFound = false
                return
            }
            if (acceptWhenFound) acceptFound()
        }
        acceptWhenFound = false
        if (decision is UpdateDecision.Available && decision.required) mutable.update { it.copy(required = true) }
    }

    // Only the address an update came from can take it back; another one can replace it with a newer build.
    private fun keepsHeld(held: UpdateFeed, taken: Boolean, source: String?, answer: FeedAnswer, feeds: UpdateFeeds): Boolean {
        if (source == null || source == answer.url) return false
        return when (val decision = answer.decision) {
            is UpdateDecision.Available -> decision.feed.versionCode < held.versionCode ||
                decision.feed.versionCode == held.versionCode && taken
            UpdateDecision.UpToDate -> taken || feeds.urls.indexOf(answer.url) > feeds.urls.indexOf(source)
        }
    }

    private fun discardDownloads(keep: UpdateFeed?) {
        platform.deleteDownloads(keep)
        if (platform.savedDownload?.feed != keep) platform.savedDownload = null
    }

    private fun acceptFound() {
        acceptWhenFound = false
        when {
            status.offeredFeed == null -> accept()
            playing || page.now -> mutable.update { it.copy(asked = true) }
            else -> install()
        }
    }

    // Forgetting the last check makes the updated app check as soon as it starts.
    private fun oweCheck() {
        checkOwed = true
        platform.lastCheckMillis = null
    }

    private fun continueLeftInstall(feeds: UpdateFeeds): Boolean {
        val left = leftBehind ?: return false
        leftBehind = null
        platform.leftInstall = null
        oweCheck()
        val away = platform.nowMillis() - left.leftMillis
        if (playing || page.now || left.feedUrl !in feeds.urls || left.feed.versionCode <= platform.installedVersionCode ||
            away !in 0..UPDATE_RETURN_CHECK_INTERVAL_MILLIS || !platform.allows(UpdateSetting.InstallApps)) return false
        source = left.feedUrl
        status = UpdateStatus.NeedsSetting(left.feed, UpdateSetting.InstallApps, platform.hasSettingsScreen(UpdateSetting.InstallApps))
        settingChanged()
        return true
    }

    private suspend fun offer(url: String, feed: UpdateFeed) {
        val current = status
        source = url
        if (!current.holdsOffer() || current.feedOrNull() != feed) {
            cancelDownload()
            discardDownloads(keep = feed)
            val downloaded = platform.hasVerifiedDownload(feed)
            if (downloaded) platform.savedDownload = SavedDownload(feed, url)
            status = if (downloaded) UpdateStatus.Ready(feed) else UpdateStatus.Available(feed)
        }
        if (acceptWhenFound) acceptFound()
    }

    private fun finishDownload(feed: UpdateFeed) {
        val hidden = feed.versionCode in mutable.value.snoozed
        platform.savedDownload = source?.let { SavedDownload(feed, it) }
        mutable.update { it.copy(status = UpdateStatus.Ready(feed), snoozed = it.snoozed - feed.versionCode) }
        if (!hidden && !playing && !page.now) install()
    }

    private fun startDownload(wanted: UpdateFeed) {
        cancelDownload()
        if (playing) { status = UpdateStatus.Downloading(wanted, 0, paused = true); return }
        val generation = ++downloadGeneration
        status = UpdateStatus.Downloading(wanted, 0)
        download = scope.launch {
            var feed = wanted
            var attempt = 0
            val givenUp = mutableSetOf<String>()
            while (true) {
                val failure = try {
                    fetchUpdate(feed, generation)
                    if (generation == downloadGeneration) finishDownload(feed)
                    return@launch
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    error
                }
                val damaged = failure is UpdateVerificationException
                val wait = if (damaged) null else downloadRetryDelayMillis(++attempt)
                if (wait == null) { source?.let(givenUp::add); attempt = 0 } else delay(wait)
                val next = elsewhere(feed, givenUp)
                if (generation != downloadGeneration) return@launch
                if (next != null) {
                    source = next.feedUrl
                    feed = next.feed
                    discardDownloads(keep = feed)
                    status = UpdateStatus.Downloading(feed, 0)
                } else if (wait == null) {
                    status = UpdateStatus.Failed(if (damaged) DOWNLOAD_DAMAGED_MESSAGE else DOWNLOAD_FAILED_MESSAGE, feed, downloadAttempt = true)
                    return@launch
                }
            }
        }
    }

    private suspend fun fetchUpdate(feed: UpdateFeed, generation: Int) = platform.download(feed) { bytes ->
        if (generation == downloadGeneration) mutable.update { state ->
            val shown = state.status
            if (shown is UpdateStatus.Downloading && shown.feed == feed) state.copy(status = shown.copy(bytes = bytes)) else state
        }
    }

    private suspend fun elsewhere(feed: UpdateFeed, givenUp: Set<String>): SavedDownload? {
        val urls = knownFeeds?.urls.orEmpty()
        if (urls.none { it != source }) return null
        val answer = try { firstAnswer(urls - givenUp) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return null }
        val found = (answer.decision as? UpdateDecision.Available)?.feed ?: return null
        return if (answer.url != source && found.versionCode >= feed.versionCode) SavedDownload(found, answer.url) else null
    }

    private fun cancelDownload() {
        downloadGeneration++
        download?.cancel()
        download = null
    }

    private fun checkFailure(error: Exception, feeds: UpdateFeeds) = when {
        error !is UpdateFeedException -> if (platform.offline) "You're offline. Connect to the internet to check for updates."
            else "Couldn't check for updates. Check your connection and try again."
        feeds.builtIn != null -> "Couldn't check for updates. Try again later."
        error.missing -> "This server doesn't publish app updates."
        else -> "The server's update information is invalid."
    }
}

val UpdateStatus.offeredFeed: UpdateFeed?
    get() = when (this) {
        is UpdateStatus.Ready -> feed
        is UpdateStatus.NeedsSetting -> feed
        is UpdateStatus.Failed -> feed?.takeIf { installAttempt }
        else -> null
    }

val UpdateStatus.downloadableFeed: UpdateFeed?
    get() = when (this) {
        is UpdateStatus.Available -> feed
        is UpdateStatus.Failed -> feed?.takeIf { downloadAttempt }
        else -> null
    }

val UpdateStatus.promptFeed: UpdateFeed?
    get() = when (this) {
        is UpdateStatus.Available -> feed
        is UpdateStatus.Downloading -> feed
        is UpdateStatus.Ready -> feed
        is UpdateStatus.Failed -> feed?.takeIf { installAttempt || downloadAttempt }
        else -> null
    }

private fun UpdateStatus.holdsOffer() = this is UpdateStatus.Available || this is UpdateStatus.Downloading ||
    this is UpdateStatus.Ready || this is UpdateStatus.NeedsSetting || this is UpdateStatus.Installing ||
    this is UpdateStatus.Failed && installAttempt

private fun UpdateStatus.feedOrNull(): UpdateFeed? = when (this) {
    is UpdateStatus.Available -> feed
    is UpdateStatus.Downloading -> feed
    is UpdateStatus.Ready -> feed
    is UpdateStatus.NeedsSetting -> feed
    is UpdateStatus.Installing -> feed
    is UpdateStatus.Failed -> feed
    else -> null
}
