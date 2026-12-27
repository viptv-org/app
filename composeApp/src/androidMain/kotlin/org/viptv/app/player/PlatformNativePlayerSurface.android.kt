package org.viptv.app.player

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

@UnstableApi
@Composable
internal actual fun PlatformNativePlayerSurface(input: PlaybackInput, paused: Boolean, fill: Boolean, modifier: Modifier,
    observe: (PlayerFact) -> Unit, commands: Flow<PlayerCommand>) {
    MediaNotificationPermission()
    key(input) {
        val context = LocalContext.current
        val activity = remember(context) { context.activity() }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val owner = requireNotNull(LocalViewModelStoreOwner.current)
        val model = remember(owner) { ViewModelProvider(owner)[AndroidPlaybackModel::class.java] }
        val latestObserve by rememberUpdatedState(observe)
        var starts by remember(lifecycle) { mutableIntStateOf(0) }
        val session = remember(model, input) { model.acquire(context, input) { latestObserve(it) } }
        SideEffect { session.observe = { latestObserve(it) } }
        val sessionMetadata = LocalPlaybackSessionMetadata.current
        SideEffect { session.sessionMetadata(sessionMetadata) }
        val look = LocalCaptionLook.current ?: captionLook(input.preferences)
        SideEffect { session.restyle(look) }
        val clearance = LocalSubtitleClearance.current
        var surfaceTop by remember { mutableFloatStateOf(0f) }
        AndroidView(factory = { viewContext -> PlayerView(viewContext).apply {
            useController = false
            isFocusable = false
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
            keepScreenOn = true
            applyFill(fill)
        } }, modifier = modifier.onGloballyPositioned { surfaceTop = it.positionInRoot().y }, update = { view ->
            view.player = session.player
            session.view = view
            session.activity = activity
            view.applyFill(fill)
        }, onRelease = {
            // Taking the view from a player whose decoder hangs blocks for 2 s and ends in an error: close the player first.
            if (activity?.isChangingConfigurations != true) model.release(session)
            if (session.view === it) session.view = null
            it.player = null
        })
        DisposableEffect(session, lifecycle) {
            AndroidPictureInPicture.bind(session)
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) { session.progress(); session.pause(); session.restoreFrameRate() }
                // onStart can run before the pause is recomposed: apply the intent on the next composition, never feed a stale pause back.
                if (event == Lifecycle.Event.ON_START) starts++
            }
            lifecycle.addObserver(observer)
            onDispose {
                AndroidPictureInPicture.unbind(session)
                lifecycle.removeObserver(observer)
                if (activity?.isChangingConfigurations != true) model.release(session)
            }
        }
        LaunchedEffect(session) { session.open(paused || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
        LaunchedEffect(session, paused, starts) {
            if (paused) session.pause()
            else if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) session.play()
        }
        LaunchedEffect(session, commands) { commands.collect(session::command) }
        LaunchedEffect(session, clearance) {
            snapshotFlow { clearance?.top?.let { (it - surfaceTop).roundToInt() } }.collect(session::subtitleClearance)
        }
        LaunchedEffect(session) { combine(input.providerSubtitles, input.automaticSubtitles) { values, _ -> values }.collect { session.sourcesChanged(it) } }
        LaunchedEffect(session) { while (true) { delay(200); session.progress() } }
        LaunchedEffect(session) { while (true) { delay(2000); session.diagnostics() } }
    }
}

private tailrec fun android.content.Context.activity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.activity()
    else -> null
}

// The media notification needs POST_NOTIFICATIONS on API 33+; a television has no notification shade to show it in.
@Composable
private fun MediaNotificationPermission() {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    if (context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION) return
    if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(context) { request.launch(Manifest.permission.POST_NOTIFICATIONS) }
}
