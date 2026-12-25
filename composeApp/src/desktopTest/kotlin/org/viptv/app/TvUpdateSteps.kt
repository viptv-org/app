package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.viptv.app.updates.AppUpdater
import org.viptv.app.updates.AppUpdating
import org.viptv.app.updates.UpdateFeeds
import org.viptv.app.updates.UpdateSetting

internal enum class TvUpdateStep(val page: String, val title: String, val buttons: Int = 2) {
    Allow("update-allow", "Allow updates") {
        override fun reach(platform: FakeUpdatePlatform, updater: AppUpdater) = platform.refuses(updater)
    },
    StillOff("update-still-off", "Updates aren't allowed yet") {
        override fun reach(platform: FakeUpdatePlatform, updater: AppUpdater) {
            platform.permissionScreen = false
            platform.refuses(updater)
            updater.openSettings()
        }
    },
    Reopen("update-reopen", "Let VIPTV reopen after updates") {
        override fun reach(platform: FakeUpdatePlatform, updater: AppUpdater) {
            platform.relaunchesAfterUpdate = false
            platform.reopenScreen = true
            updater.updateNow()
        }
    },
    TurnedOn("update-turned-on", "Turned on") {
        override fun reach(platform: FakeUpdatePlatform, updater: AppUpdater) {
            platform.refuses(updater)
            updater.openSettings()
            platform.setAllowed(UpdateSetting.InstallApps, true)
        }
    },
    Installing("update-installing", "Updating VIPTV to 0.1.1301…", buttons = 0) {
        override fun reach(platform: FakeUpdatePlatform, updater: AppUpdater) {
            platform.installGate = CompletableDeferred()
            updater.updateNow()
        }
    };

    protected abstract fun reach(platform: FakeUpdatePlatform, updater: AppUpdater)

    protected fun FakeUpdatePlatform.refuses(updater: AppUpdater) {
        installAllowed = false
        updater.updateNow()
    }

    @Composable fun Page() {
        val scope = rememberCoroutineScope { Dispatchers.Unconfined }
        val updater = remember {
            val platform = FakeUpdatePlatform(feedJson(1301))
            AppUpdater(platform, scope) { UpdateFeeds("https://viptv.example/update.json") }.also { reach(platform, it) }
        }
        AppUpdating(updater, television = true)
    }
}
