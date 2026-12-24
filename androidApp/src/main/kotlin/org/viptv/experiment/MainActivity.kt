package org.viptv.experiment

import android.app.UiModeManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import org.viptv.app.state.*
import org.viptv.app.state.Screen
import org.viptv.app.features.search.AndroidSystemSearch
import org.viptv.app.App
import org.viptv.app.updates.AppWithUpdates
import org.viptv.app.updates.UpdateRelaunchReceiver
import org.viptv.app.updates.UpdatingBack
import org.viptv.app.updates.updatingBack
import org.viptv.app.updates.updatePromptAllowed
import org.viptv.app.updates.updateServerOrigin
import org.viptv.app.preview.UiPreview
import org.viptv.app.connection.AndroidSecrets
import org.viptv.app.player.AndroidPictureInPicture
import org.viptv.app.connection.AndroidAccountAuthorization
import org.viptv.app.connection.AndroidCredentials
import org.viptv.app.watchnext.AndroidWatchNext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import android.content.Intent

open class MainActivity : ComponentActivity() {
    private var applicationModel: ApplicationModel? = null
    private var television = false
    private var behindBars = false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AndroidSecrets.attach(applicationContext)
        AndroidAccountAuthorization.attach(applicationContext)
        org.viptv.app.connection.AndroidDisplayCapability.attach(applicationContext)
        org.viptv.app.connection.AndroidTorrentRuntime.attach(applicationContext, TorrentRuntimeService::class.java)
        org.viptv.app.connection.observeAddonFetches { android.util.Log.i("VIPTV_ADDON", it) }
        org.viptv.app.connection.observeSourceFailures { android.util.Log.w("VIPTV_SOURCES", it) }
        val tv = getSystemService(UiModeManager::class.java).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        television = tv
        drawPhoneBehindBars()
        if (intent.getBooleanExtra("ui_preview", false)) {
            val screen = runCatching { Screen.valueOf(intent.getStringExtra("ui_screen") ?: "Home") }.getOrDefault(Screen.Home)
            setContent {
                var current by remember { mutableStateOf(screen) }
                var entryBack by remember { mutableStateOf<(() -> Unit)?>(null) }
                LaunchedEffect(current) { configurePlayerWindow(current == Screen.Player, tv, behindBars) }
                BackHandler(current != Screen.Home || entryBack != null) { entryBack?.invoke() ?: run { current = Screen.Home } }
                UiPreview(screen = current, navigate = { current = it }, television = tv, handheld = !tv,
                    tvDetailVariant = intent.getStringExtra("ui_variant") ?: "Movie", entryBackChanged = { entryBack = it },
                    previewMediaUri = intent.getStringExtra("ui_media_uri"))
            }
            return
        }
        UpdateRelaunchReceiver.opened(this)
        val model = ViewModelProvider(this)[ApplicationModel::class.java]
        applicationModel = model
        model.start(filesDir.resolve("local.sqlite").absolutePath, applicationContext)
        if (savedInstanceState == null) AndroidSystemSearch.open(model.controller, intent)
        AndroidPictureInPicture.attach(this, model.controller, tv)
        if (!tv) AndroidCredentials.attach(this)
        // ON_START runs after onStart's resumePlayback, ON_STOP after onPause's suspendPlayback; App.kt skips this hook.
        lifecycle.addObserver(model.controller.foregroundObserver(onReturn = model::foregroundReturned))
        model.updater?.let { updater -> lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { updater.checkHourlyWhileOpen() } } }
        // A recreated Activity gets the launching intent again: only the first creation may act on it.
        if (savedInstanceState == null) {
            offerDeviceCode(intent)
            AndroidWatchNext.open(model.controller, intent)
            model.updater?.announceUpdated(intent.getStringExtra(UpdateRelaunchReceiver.EXTRA_UPDATED_TO))
        }
        setContent {
            val controller = model.controller
            val state by controller.state.collectAsState()
            var entryBack by remember { mutableStateOf<(() -> Unit)?>(null) }
            LaunchedEffect(state.screen) { configurePlayerWindow(state.screen == Screen.Player, tv, behindBars) }
            val updater = model.updater
            if (updater != null) {
                LaunchedEffect(state.screen == Screen.Player) { updater.playingChanged(state.screen == Screen.Player) }
                // Not while starting: the restored session is unknown and About would flash "Sign in to a server".
                LaunchedEffect(state.starting, state.localMode, controller.updateServerOrigin()) { if (!state.starting) updater.connectionChanged() }
            }
            val updates = updater?.state?.collectAsState()?.value
            val updateBack = updates?.let { updatingBack(it.status) } ?: UpdatingBack.Page
            BackHandler(enabled = updateBack != UpdatingBack.Page || entryBack != null || state.systemBackStaysInApp()) {
                if (!pageTakesBackKey()) when (updateBack) {
                    UpdatingBack.Ignored -> Unit
                    UpdatingBack.Later -> updater?.dismissPendingInstall()
                    UpdatingBack.Page -> entryBack?.invoke() ?: controller.navigateSystemBack()
                }
            }
            AppWithUpdates(updater, tv, promptAllowed = controller.updatePromptAllowed(updates?.asked == true)) {
                App(television = tv, localDatabase = filesDir.resolve("local.sqlite").absolutePath, providedController = controller,
                    manageControllerLifecycle = false, entryBackChanged = { entryBack = it }, defaultServer = BuildConfig.DEFAULT_SERVER)
            }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        AndroidSystemSearch.open(applicationModel?.controller, intent)
        setIntent(intent)
        offerDeviceCode(intent)
        applicationModel?.controller?.let { AndroidWatchNext.open(it, intent) }
    }

    private fun offerDeviceCode(intent: Intent) {
        val link = intent.data ?: return
        if (television || intent.action != Intent.ACTION_VIEW) return
        applicationModel?.controller?.offerDeviceCodeLink(link.toString())
    }

    override fun onPause() {
        // ON_STOP observers can pause the renderer before onStop runs: capture the resume intent first.
        suspendUnlessTheWindowKeepsPlaying()
        applicationModel?.updater?.leftFront()
        super.onPause()
    }
    override fun onStop() {
        suspendUnlessTheWindowKeepsPlaying()
        super.onStop()
    }
    // A picture-in-picture window plays on while this activity is paused, so only a stop that already left picture-in-picture saves.
    private fun suspendUnlessTheWindowKeepsPlaying() {
        if (isInPictureInPictureMode && !isFinishing) return
        applicationModel?.controller?.suspendPlayback()
    }
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        AndroidPictureInPicture.onUserLeaveHint()
    }
    // A closed window leaves picture-in-picture without resuming; an expanded one resumes a moment later.
    private val leavePictureInPicture = Runnable {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) applicationModel?.controller?.suspendPlayback()
    }
    private fun stayInPictureInPicture() = window.decorView.removeCallbacks(leavePictureInPicture)
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        AndroidPictureInPicture.modeChanged(isInPictureInPictureMode)
        if (isInPictureInPictureMode) stayInPictureInPicture()
        else window.decorView.postDelayed(leavePictureInPicture, 1_000)
    }
    override fun onDestroy() {
        AndroidPictureInPicture.detach()
        AndroidCredentials.detach(this)
        super.onDestroy()
    }
    override fun onResume() {
        stayInPictureInPicture()
        super.onResume()
        // A translucent Activity pauses without stopping us and onStart is not called: only a lifecycle-owned pause may resume.
        applicationModel?.controller?.resumePlayback()
        if (hasWindowFocus()) applicationModel?.updater?.returnedToFront()
    }
    // Android also starts and resumes an Activity it recreates under a settings panel: only the focused window is a return.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applicationModel?.updater?.returnedToFront()
    }
    // From API 33 Back arrives as a callback only, so a page or panel that takes the Back key is offered it here first.
    private fun pageTakesBackKey(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map { window.superDispatchKeyEvent(KeyEvent(it, KeyEvent.KEYCODE_BACK)) }.any { it }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        drawPhoneBehindBars()
    }
    private fun drawPhoneBehindBars() {
        if (behindBars || isInMultiWindowMode || isInPictureInPictureMode ||
            !isPhoneWindow(television, resources.configuration.smallestScreenWidthDp)) return
        behindBars = true
        drawBehindSystemBars()
    }
    override fun onStart() {
        stayInPictureInPicture()
        super.onStart()
        applicationModel?.controller?.resumePlayback()
    }
}
