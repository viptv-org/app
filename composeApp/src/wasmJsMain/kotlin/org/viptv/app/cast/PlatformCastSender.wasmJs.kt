@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.cast

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private var webSender: WebCastSender? = null

internal actual fun platformCastSender(appId: String): CastSender =
    webSender?.also { castCall("configure", appId) } ?: WebCastSender(appId).also { webSender = it }

private class WebCastSender(appId: String) : CastSender {
    private val linkState = MutableStateFlow<CastLink>(CastLink.None)
    private val eventFlow = MutableSharedFlow<CastEvent>(extraBufferCapacity = 64)
    override val link: StateFlow<CastLink> = linkState
    override val events = eventFlow
    private var idleReason: String? = null

    init { installCastSender(appId, CAST_NAMESPACE, ::received) }

    private fun received(kind: String, payload: String) {
        when (kind) {
            "link" -> {
                val value = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return
                val device = castReceiver(value["device"]?.jsonPrimitive?.contentOrNull)
                linkState.value = when (value["state"]?.jsonPrimitive?.contentOrNull) {
                    "CONNECTED" -> CastLink.Connected(device)
                    "CONNECTING" -> CastLink.Connecting(device)
                    "NOT_CONNECTED" -> CastLink.Available
                    else -> CastLink.None
                }
            }
            "message" -> castMessage(payload)?.let(eventFlow::tryEmit)
            "status" -> status(payload)
            "ended" -> eventFlow.tryEmit(CastEvent.Ended)
            "lost" -> eventFlow.tryEmit(CastEvent.Lost(otherSender = false))
        }
    }

    private fun status(payload: String) {
        val value = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return
        val idle = value["idle"]?.jsonPrimitive?.contentOrNull
        if (idle != idleReason) {
            idleReason = idle
            when (idle) {
                "FINISHED" -> { eventFlow.tryEmit(CastEvent.Finished); return }
                "ERROR" -> { eventFlow.tryEmit(CastEvent.LoadFailed(null)); return }
                "INTERRUPTED" -> { eventFlow.tryEmit(CastEvent.Lost(otherSender = true)); return }
            }
        }
        val tracks = value["tracks"]?.jsonArray?.mapNotNull { element ->
            val track = element as? JsonObject ?: return@mapNotNull null
            val id = track["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            CastTrack(id, track["label"]?.jsonPrimitive?.contentOrNull ?: "Track $id", text = track["text"]?.jsonPrimitive?.booleanOrNull == true,
                image = track["image"]?.jsonPrimitive?.booleanOrNull == true, active = track["active"]?.jsonPrimitive?.booleanOrNull == true)
        }
        eventFlow.tryEmit(CastEvent.Status(
            positionMillis = value["position"]?.jsonPrimitive?.longOrNull,
            durationMillis = value["duration"]?.jsonPrimitive?.longOrNull,
            playing = value["playing"]?.jsonPrimitive?.booleanOrNull,
            volume = value["volume"]?.jsonPrimitive?.floatOrNull,
            muted = value["muted"]?.jsonPrimitive?.booleanOrNull,
            tracks = tracks))
    }

    override fun choose() = castCall("choose", "")

    override suspend fun load(load: CastLoad) {
        val request = buildJsonObject {
            put("url", load.url); put("mimeType", load.mimeType); put("live", load.live); put("title", load.title)
            load.subtitle?.let { put("subtitle", it) }
            load.art?.let { put("art", it) }
            load.positionMillis?.let { put("position", it) }
            load.durationMillis?.let { put("duration", it) }
            if (load.customData.isNotEmpty()) put("customData", load.customData)
            put("fmp4", load.forceFmp4())
        }
        suspendCancellableCoroutine { continuation ->
            castLoad(request.toString()) { error ->
                if (error.isEmpty()) continuation.resume(Unit)
                else continuation.resumeWithException(IllegalStateException("Cast load failed: $error"))
            }
        }
    }

    override fun send(message: JsonObject) = castCall("send", message.toString())
    override fun play() = castCall("play", "")
    override fun pause() = castCall("pause", "")
    override fun seek(positionMillis: Long) = castCall("seek", positionMillis.toString())
    override fun volume(level: Float) = castCall("volume", level.toString())
    override fun mute(muted: Boolean) = castCall("mute", muted.toString())
    override fun tracks(active: List<Long>) = castCall("tracks", active.joinToString(",", "[", "]"))
    override fun unload() = castCall("unload", "")
    override fun end() = castCall("end", "")
    override fun leave() = castCall("leave", "")
    override fun reconnect() = castCall("choose", "")
}

// The default Chromecast receiver has to be told the HLS segment format, but forcing
// FMP4 on every mpegurl load makes MPEG-TS manifests (live channels and provider
// passthrough) fail. Honour an explicit customData hint and otherwise assume the
// gateway's fMP4 packaging only for buffered titles.
private fun CastLoad.forceFmp4(): Boolean {
    if (!defaultReceiver || !mimeType.contains("mpegurl", ignoreCase = true)) return false
    val hint = (customData["hls_segment_format"] as? JsonPrimitive)?.contentOrNull
        ?: (customData["segment_format"] as? JsonPrimitive)?.contentOrNull
    when (hint?.lowercase()) {
        "fmp4" -> return true
        "ts", "mpegts", "mpeg-ts" -> return false
    }
    if ((customData["fmp4"] as? JsonPrimitive)?.booleanOrNull == true) return true
    return !live
}

@JsFun("""(appId, namespace, emit) => {
  if (globalThis.__viptvCast) return;
  const api = { context: null, player: null, controller: null, ending: false, appId };
  globalThis.__viptvCast = api;
  const session = () => api.context && api.context.getCurrentSession();
  const device = () => { const s = session(); return s && s.getCastDevice() ? s.getCastDevice().friendlyName || '' : ''; };
  const link = () => emit('link', JSON.stringify({ state: api.context ? api.context.getCastState() : 'NO_DEVICES_AVAILABLE', device: device() }));
  const listen = () => {
    const s = session();
    if (!s || s.__viptvListening) return;
    s.__viptvListening = true;
    try { s.addMessageListener(namespace, (ns, message) => emit('message', typeof message === 'string' ? message : JSON.stringify(message))); } catch (_) {}
  };
  const status = () => {
    const p = api.player;
    if (!p) return;
    const s = session();
    const media = s && s.getMediaSession ? s.getMediaSession() : null;
    const active = media && media.activeTrackIds ? media.activeTrackIds : [];
    const tracks = media && media.media && media.media.tracks ? media.media.tracks
      .filter(t => t.type === 'AUDIO' || t.type === 'TEXT')
      .map(t => ({ id: t.trackId, label: t.name || t.language || ('Track ' + t.trackId), text: t.type === 'TEXT',
        image: !!(t.customData && t.customData.image), active: active.includes(t.trackId) })) : [];
    const placed = p.playerState === 'PLAYING' || p.playerState === 'PAUSED' || p.playerState === 'BUFFERING';
    emit('status', JSON.stringify({ position: placed ? Math.round((p.currentTime || 0) * 1000) : null, duration: p.duration > 0 ? Math.round(p.duration * 1000) : null,
      playing: p.playerState === 'PLAYING' || p.playerState === 'BUFFERING', volume: p.volumeLevel, muted: p.isMuted, tracks,
      idle: media && media.playerState === 'IDLE' ? (media.idleReason || null) : null }));
  };
  const start = () => {
    if (api.context) return;
    const framework = cast.framework;
    const context = framework.CastContext.getInstance();
    context.setOptions({ receiverApplicationId: api.appId, autoJoinPolicy: chrome.cast.AutoJoinPolicy.ORIGIN_SCOPED });
    api.context = context;
    api.player = new framework.RemotePlayer();
    api.controller = new framework.RemotePlayerController(api.player);
    api.controller.addEventListener(framework.RemotePlayerEventType.ANY_CHANGE, status);
    context.addEventListener(framework.CastContextEventType.CAST_STATE_CHANGED, link);
    context.addEventListener(framework.CastContextEventType.SESSION_STATE_CHANGED, (event) => {
      const states = framework.SessionState;
      if (event.sessionState === states.SESSION_STARTED || event.sessionState === states.SESSION_RESUMED) listen();
      if (event.sessionState === states.SESSION_ENDED) { emit(api.ending || !event.errorCode ? 'ended' : 'lost', ''); api.ending = false; }
      link();
    });
    listen();
    link();
  };
  api.call = (name, value) => {
    if (name === 'configure') {
      if (value === api.appId) return;
      api.appId = value;
      if (api.context) try { api.context.setOptions({ receiverApplicationId: value, autoJoinPolicy: chrome.cast.AutoJoinPolicy.ORIGIN_SCOPED }); } catch (_) {}
      return;
    }
    const context = api.context, player = api.player, controller = api.controller, s = session();
    if (!context) return;
    try {
      if (name === 'choose') context.requestSession().catch(() => {});
      else if (name === 'send' && s) s.sendMessage(namespace, JSON.parse(value)).catch(() => {});
      else if (name === 'play' && player.isPaused) controller.playOrPause();
      else if (name === 'pause' && !player.isPaused) controller.playOrPause();
      else if (name === 'seek') { player.currentTime = Number(value) / 1000; controller.seek(); }
      else if (name === 'volume') { player.volumeLevel = Number(value); controller.setVolumeLevel(); }
      else if (name === 'mute' && player.isMuted !== (value === 'true')) controller.muteOrUnmute();
      else if (name === 'tracks' && s && s.getMediaSession()) s.getMediaSession().editTracksInfo(new chrome.cast.media.EditTracksInfoRequest(JSON.parse(value)), () => {}, () => {});
      else if (name === 'unload') controller.stop();
      else if (name === 'end') { api.ending = true; context.endCurrentSession(true); }
      else if (name === 'leave') { api.ending = true; context.endCurrentSession(false); }
    } catch (_) {}
  };
  api.load = (value, done) => {
    const s = session();
    if (!s) { done('no session'); return; }
    try {
      const data = JSON.parse(value);
      const media = chrome.cast.media;
      const info = new media.MediaInfo(data.url, data.mimeType);
      info.contentUrl = data.url;
      info.streamType = data.live ? media.StreamType.LIVE : media.StreamType.BUFFERED;
      const metadata = new media.GenericMediaMetadata();
      metadata.title = data.title;
      if (data.subtitle) metadata.subtitle = data.subtitle;
      if (data.art) metadata.images = [new chrome.cast.Image(data.art)];
      info.metadata = metadata;
      if (data.duration) info.duration = data.duration / 1000;
      if (data.customData) info.customData = data.customData;
      if (data.fmp4) { info.hlsSegmentFormat = media.HlsSegmentFormat.FMP4; info.hlsVideoSegmentFormat = media.HlsVideoSegmentFormat.FMP4; }
      const request = new media.LoadRequest(info);
      request.autoplay = true;
      request.currentTime = (data.position || 0) / 1000;
      if (data.customData) request.customData = data.customData;
      s.loadMedia(request).then(() => done(''), (error) => done(String(error || 'failed')));
    } catch (error) { done(String(error || 'failed')); }
  };
  globalThis.__onGCastApiAvailable = (available) => { if (available) { try { start(); } catch (_) {} } };
  if (globalThis.cast && globalThis.cast.framework) { try { start(); } catch (_) {} return; }
  if (!globalThis.chrome) return;
  const script = document.createElement('script');
  script.src = 'https://www.gstatic.com/cv/js/sender/v1/cast_sender.js?loadCastFramework=1';
  script.async = true;
  document.head.appendChild(script);
}""")
private external fun installCastSender(appId: String, namespace: String, emit: (String, String) -> Unit)

@JsFun("""(name, value) => { const api = globalThis.__viptvCast; if (api && api.call) api.call(name, value); }""")
private external fun castCall(name: String, value: String)

@JsFun("""(value, done) => { const api = globalThis.__viptvCast; if (api && api.load) api.load(value, done); else done('no session'); }""")
private external fun castLoad(value: String, done: (String) -> Unit)
