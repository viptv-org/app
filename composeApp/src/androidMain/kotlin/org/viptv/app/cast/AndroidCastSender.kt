package org.viptv.app.cast

import android.app.Activity
import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.appcompat.view.ContextThemeWrapper
import androidx.mediarouter.app.MediaRouteChooserDialog
import androidx.mediarouter.app.MediaRouteControllerDialog
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.CastState
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.MediaIntentReceiver
import com.google.android.gms.cast.framework.media.NotificationOptions
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.images.WebImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.json.JSONObject
import java.lang.ref.WeakReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object AndroidCast {
    internal var application: Application? = null
    internal var resumed: WeakReference<Activity>? = null
    internal var sender: AndroidCastSender? = null
    internal var targetActivity: String? = null

    fun attach(application: Application, targetActivity: String) {
        if (this.application != null) return
        this.application = application
        this.targetActivity = targetActivity
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { resumed = WeakReference(activity); sender?.foreground(true) }
            override fun onActivityPaused(activity: Activity) { if (resumed?.get() === activity) sender?.foreground(false) }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) { if (resumed?.get() === activity) resumed = null }
        })
    }

    internal fun castCapable(context: Context): Boolean {
        val television = context.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        return !television && GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    }
}

internal fun castDialog(activity: Activity, selector: MediaRouteSelector?, connected: Boolean): android.app.Dialog? {
    val themed = ContextThemeWrapper(activity, androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
    return if (connected) MediaRouteControllerDialog(themed)
    else selector?.let { MediaRouteChooserDialog(themed).apply { routeSelector = it } }
}

internal actual fun platformCastSender(appId: String): CastSender {
    val application = AndroidCast.application ?: return NoCastSender
    if (!runCatching { AndroidCast.castCapable(application) }.getOrDefault(false)) return NoCastSender
    return AndroidCast.sender?.also { it.configure(appId) } ?: AndroidCastSender(application, appId).also { AndroidCast.sender = it }
}

private class ViptvCastOptions(private val appId: String) : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        val notification = NotificationOptions.Builder()
            .setActions(listOf(MediaIntentReceiver.ACTION_SKIP_PREV, MediaIntentReceiver.ACTION_TOGGLE_PLAYBACK,
                MediaIntentReceiver.ACTION_SKIP_NEXT, MediaIntentReceiver.ACTION_STOP_CASTING), intArrayOf(0, 1, 2))
            .apply { AndroidCast.targetActivity?.let(::setTargetActivityClassName) }
            .build()
        val media = CastMediaOptions.Builder()
            .setNotificationOptions(notification)
            .setMediaIntentReceiverClassName(CastIntentReceiver::class.java.name)
            .setMediaSessionEnabled(true)
            .build()
        return CastOptions.Builder()
            .setReceiverApplicationId(appId)
            .setSupportedNamespaces(listOf(CAST_NAMESPACE))
            .setStopReceiverApplicationWhenEndingSession(true)
            .setResumeSavedSession(true)
            .setEnableReconnectionService(true)
            .setCastMediaOptions(media)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

class CastIntentReceiver : MediaIntentReceiver() {
    override fun onReceiveActionSkipNext(session: com.google.android.gms.cast.framework.Session) {
        AndroidCast.sender?.notificationStep(1)
    }

    override fun onReceiveActionSkipPrev(session: com.google.android.gms.cast.framework.Session) {
        AndroidCast.sender?.notificationStep(-1)
    }
}

private val placedStates = setOf(MediaStatus.PLAYER_STATE_PLAYING, MediaStatus.PLAYER_STATE_PAUSED, MediaStatus.PLAYER_STATE_BUFFERING)

internal fun playingPosition(playerState: Int?, positionMillis: Long): Long? = positionMillis.takeIf { playerState in placedStates }

internal class AndroidCastSender(private val context: Context, private var appId: String) : CastSender {
    private val main = Handler(Looper.getMainLooper())
    private val linkState = MutableStateFlow<CastLink>(CastLink.None)
    private val eventFlow = MutableSharedFlow<CastEvent>(extraBufferCapacity = 64)
    override val link: StateFlow<CastLink> = linkState
    override val events = eventFlow
    private var cast: CastContext? = null
    private var selector: MediaRouteSelector? = null
    private var lastRoute: String? = null
    private var ending = false
    private var watched: RemoteMediaClient? = null

    private val discovery = object : MediaRouter.Callback() {}

    private val media = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() { publishStatus() }
    }

    private val progress = RemoteMediaClient.ProgressListener { _, _ -> publishStatus() }

    private val sessions = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) { connecting(session) }
        override fun onSessionStarted(session: CastSession, id: String) { connected(session) }
        override fun onSessionStartFailed(session: CastSession, error: Int) { refreshLink() }
        override fun onSessionEnding(session: CastSession) { ending = true }
        override fun onSessionEnded(session: CastSession, error: Int) {
            unwatch()
            eventFlow.tryEmit(if (error == 0 || ending) CastEvent.Ended else CastEvent.Lost(otherSender = false))
            ending = false
            refreshLink()
        }
        override fun onSessionResuming(session: CastSession, id: String) { connecting(session) }
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) { connected(session) }
        override fun onSessionResumeFailed(session: CastSession, error: Int) { refreshLink() }
        override fun onSessionSuspended(session: CastSession, reason: Int) {
            unwatch()
            eventFlow.tryEmit(CastEvent.Lost(otherSender = false))
            refreshLink()
        }
    }

    init {
        main.post {
            runCatching {
                CastContext.getSharedInstance(context, { main.post(it) }, ViptvCastOptions(appId), CastOptions.Modifier.EMPTY)
                    .addOnSuccessListener { ready(it) }
            }
        }
    }

    fun configure(next: String) = onMain {
        if (next == appId) return@onMain
        appId = next
        cast?.setReceiverApplicationId(next)
    }

    private fun ready(context: CastContext) {
        cast = context
        context.setReceiverApplicationId(appId)
        selector = runCatching { context.mergedSelector }.getOrNull()
        context.addCastStateListener { refreshLink() }
        context.sessionManager.addSessionManagerListener(sessions, CastSession::class.java)
        context.sessionManager.currentCastSession?.takeIf { it.isConnected }?.let(::connected)
        if (AndroidCast.resumed?.get() != null) foreground(true)
        refreshLink()
    }

    fun foreground(visible: Boolean) = onMain {
        val selector = selector ?: return@onMain
        val router = MediaRouter.getInstance(context)
        if (visible) router.addCallback(selector, discovery, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
        else router.removeCallback(discovery)
    }

    private fun session(): CastSession? = cast?.sessionManager?.currentCastSession

    private fun device(session: CastSession) = castReceiver(session.castDevice?.friendlyName)

    private fun connecting(session: CastSession) { linkState.value = CastLink.Connecting(device(session)) }

    private fun connected(session: CastSession) {
        lastRoute = session.castDevice?.deviceId
        runCatching { session.setMessageReceivedCallbacks(CAST_NAMESPACE) { _, _, message -> castMessage(message)?.let(eventFlow::tryEmit) } }
        watch(session.remoteMediaClient)
        linkState.value = CastLink.Connected(device(session))
    }

    private fun refreshLink() {
        val context = cast ?: return
        val session = session()
        linkState.value = when (context.castState) {
            CastState.CONNECTED -> session?.let { CastLink.Connected(device(it)) } ?: CastLink.Available
            CastState.CONNECTING -> session?.let { CastLink.Connecting(device(it)) } ?: CastLink.Available
            CastState.NOT_CONNECTED -> CastLink.Available
            else -> CastLink.None
        }
    }

    private fun watch(client: RemoteMediaClient?) {
        if (client === watched) return
        unwatch()
        watched = client ?: return
        client.registerCallback(media)
        client.addProgressListener(progress, 1_000)
    }

    private fun unwatch() {
        watched?.unregisterCallback(media)
        watched?.removeProgressListener(progress)
        watched = null
    }

    private fun publishStatus() {
        val session = session() ?: return
        val client = session.remoteMediaClient ?: return
        val status = client.mediaStatus
        when (status?.playerState) {
            MediaStatus.PLAYER_STATE_IDLE -> when (status.idleReason) {
                MediaStatus.IDLE_REASON_FINISHED -> { eventFlow.tryEmit(CastEvent.Finished); return }
                MediaStatus.IDLE_REASON_ERROR -> { eventFlow.tryEmit(CastEvent.LoadFailed(null)); return }
                MediaStatus.IDLE_REASON_INTERRUPTED -> { eventFlow.tryEmit(CastEvent.Lost(otherSender = true)); return }
            }
        }
        val active = status?.activeTrackIds?.toSet().orEmpty()
        val tracks = client.mediaInfo?.mediaTracks.orEmpty().filter { it.type == MediaTrack.TYPE_AUDIO || it.type == MediaTrack.TYPE_TEXT }.map { track ->
            CastTrack(track.id, track.name ?: track.language ?: "Track ${track.id}", text = track.type == MediaTrack.TYPE_TEXT,
                image = track.customData?.optBoolean("image") == true, active = track.id in active)
        }
        eventFlow.tryEmit(CastEvent.Status(
            positionMillis = playingPosition(status?.playerState, client.approximateStreamPosition),
            durationMillis = client.streamDuration.takeIf { it > 0 },
            playing = status?.playerState?.let { it == MediaStatus.PLAYER_STATE_PLAYING || it == MediaStatus.PLAYER_STATE_BUFFERING },
            volume = runCatching { session.volume.toFloat() }.getOrNull(),
            muted = runCatching { session.isMute }.getOrNull(),
            tracks = tracks))
    }

    fun notificationStep(step: Int) { eventFlow.tryEmit(CastEvent.ChannelStep(step)) }

    override fun choose() = onMain {
        val activity = AndroidCast.resumed?.get() ?: return@onMain
        castDialog(activity, selector, session()?.isConnected == true)?.show()
    }

    override suspend fun load(load: CastLoad) = withContext(Dispatchers.Main) {
        val client = session()?.remoteMediaClient ?: throw IllegalStateException("No cast session")
        val metadata = MediaMetadata(if (load.live) MediaMetadata.MEDIA_TYPE_GENERIC else MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, load.title)
            load.subtitle?.let { putString(MediaMetadata.KEY_SUBTITLE, it) }
            load.art?.let { addImage(WebImage(android.net.Uri.parse(it))) }
        }
        val info = MediaInfo.Builder(load.url)
            .setStreamType(if (load.live) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(load.mimeType)
            .setMetadata(metadata)
            .apply { load.durationMillis?.let(::setStreamDuration) }
            .apply {
                if (load.defaultReceiver && load.mimeType.contains("mpegurl", ignoreCase = true)) {
                    setHlsSegmentFormat(com.google.android.gms.cast.HlsSegmentFormat.FMP4)
                    setHlsVideoSegmentFormat(com.google.android.gms.cast.HlsVideoSegmentFormat.FMP4)
                }
            }
            .build()
        val request = MediaLoadRequestData.Builder()
            .setMediaInfo(info)
            .setAutoplay(true)
            .setCurrentTime(load.positionMillis ?: 0)
            .apply { if (load.customData.isNotEmpty()) setCustomData(JSONObject(load.customData.toString())) }
            .build()
        suspendCancellableCoroutine { continuation ->
            client.load(request).setResultCallback { result ->
                if (result.status.isSuccess) continuation.resume(Unit)
                else continuation.resumeWithException(IllegalStateException("Cast load failed: ${result.status.statusCode}"))
            }
        }
    }

    override fun send(message: JsonObject) = onMain { runCatching { session()?.sendMessage(CAST_NAMESPACE, message.toString()) } }
    override fun play() = client { it.play() }
    override fun pause() = client { it.pause() }
    override fun seek(positionMillis: Long) = client { it.seek(com.google.android.gms.cast.MediaSeekOptions.Builder().setPosition(positionMillis).build()) }
    override fun volume(level: Float) = onMain { runCatching { session()?.volume = level.toDouble() } }
    override fun mute(muted: Boolean) = onMain { runCatching { session()?.isMute = muted } }
    override fun tracks(active: List<Long>) = client { it.setActiveMediaTracks(active.toLongArray()) }
    override fun unload() = client { it.stop() }
    override fun end() = onMain { ending = true; cast?.sessionManager?.endCurrentSession(true) }
    override fun leave() = onMain { ending = true; cast?.sessionManager?.endCurrentSession(false) }
    override fun reconnect() = onMain {
        val router = MediaRouter.getInstance(context)
        val route = router.routes.firstOrNull { route -> lastRoute != null && com.google.android.gms.cast.CastDevice.getFromBundle(route.extras)?.deviceId == lastRoute }
        route?.select() ?: refreshLink()
    }

    private fun client(action: (RemoteMediaClient) -> Unit) = onMain { session()?.remoteMediaClient?.let { runCatching { action(it) } } }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
    }
}
