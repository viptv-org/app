package org.viptv.app.player

import com.sun.jna.Function
import com.sun.jna.Platform
import com.sun.jna.Pointer
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

private const val SmokePosterUrl = "https://media.example/smoke-poster.png"
private const val SmokePngBase64 =
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4z8DwHwAFAAH/iZk9HQAAAABJRU5ErkJggg=="
private const val StatusSuccess = 0L
private const val StatusCommandFailed = 200L
private const val StatusNoActionable = 110L

private data class SmokeNowPlayingInfo(
    val present: Boolean,
    val title: String?,
    val artist: String?,
    val album: String?,
    val duration: Double?,
    val elapsed: Double?,
    val rate: Double?,
    val artworkPresent: Boolean,
    val artworkKind: Boolean,
    val artworkImage: Boolean,
    val playbackState: Long?,
)

internal fun verifyPackagedMacNowPlaying() {
    val result = Path.of(requireNotNull(System.getenv("VIPTV_MAC_NOW_PLAYING_SMOKE_TEST")))
    check(Platform.isMac()) { "The Now Playing smoke test requires macOS" }
    if (!macMediaSessionAvailable()) {
        Files.writeString(result, "mac-now-playing-disabled")
        return
    }
    MacObjectiveC.onMainSync { runSmoke() }
    Files.writeString(result, "verified-mac-now-playing")
}

private fun runSmoke() {
    check(MacObjectiveC.isMainThread()) { "The Now Playing smoke test must run on the main thread" }
    val calls = mutableListOf<String>()
    val callbacks = DesktopMediaCallbacks(
        play = { calls += "play" },
        pause = { calls += "pause" },
        seekTo = { position -> calls += "seek:$position" },
        next = { calls += "next" },
        previous = { calls += "previous" },
    )
    val artwork = MediaSessionArtwork(SmokePosterUrl, "512x768")
    val metadata = MediaSessionMetadata("Smoke Title", "Smoke Series", "S1 E2", MediaSessionKind.Episode, artwork = listOf(artwork))
    val playing = MediaSessionState(
        metadata = metadata,
        playing = true,
        position = MediaSessionPosition(positionMillis = 30_000, durationMillis = 120_000, playbackRate = 1.5),
        actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.SeekTo,
            MediaSessionAction.NextTrack, MediaSessionAction.PreviousTrack),
    )
    val paused = playing.copy(playing = false)
    val live = MediaSessionState(
        metadata = metadata,
        playing = true,
        position = null,
        actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause),
    )
    val session = MacMediaSession()
    try {
        session.update(playing, callbacks)
        session.setArtwork(artwork, Base64.getDecoder().decode(SmokePngBase64))
        val published = readNowPlaying()
        check(published.present) { "nowPlayingInfo was nil after update" }
        check(published.title == "Smoke Title") { "title was ${published.title}" }
        check(published.artist == "Smoke Series") { "artist was ${published.artist}" }
        check(published.album == "S1 E2") { "album was ${published.album}" }
        check(published.duration == 120.0) { "duration was ${published.duration}" }
        check(published.elapsed == 30.0) { "elapsed was ${published.elapsed}" }
        check(published.rate == 1.5) { "rate was ${published.rate}" }
        check(published.artworkPresent) { "artwork was missing" }
        check(published.artworkKind) { "artwork was not an MPMediaItemArtwork" }
        check(published.artworkImage) { "artwork request handler did not return an NSImage" }
        check(published.playbackState == 1L) { "playbackState was ${published.playbackState}" }
        checkArtworkBlock(session)
        checkArtworkOutlivesReplacement(session)

        check(commandEnabled("playCommand")) { "playCommand was disabled" }
        check(commandEnabled("pauseCommand")) { "pauseCommand was disabled" }
        check(commandEnabled("togglePlayPauseCommand")) { "togglePlayPauseCommand was disabled" }
        check(commandEnabled("changePlaybackPositionCommand")) { "changePlaybackPositionCommand was disabled" }
        check(commandEnabled("seekForwardCommand")) { "seekForwardCommand was disabled" }
        check(commandEnabled("seekBackwardCommand")) { "seekBackwardCommand was disabled" }
        check(commandEnabled("nextTrackCommand")) { "nextTrackCommand was disabled" }
        check(commandEnabled("previousTrackCommand")) { "previousTrackCommand was disabled" }

        check(session.dispatchRemoteCommand(DesktopMediaCommand.TogglePlayPause, null) == StatusSuccess)
        check(session.dispatchRemoteCommand(DesktopMediaCommand.ChangePosition, 45_000) == StatusSuccess)
        check(session.dispatchRemoteCommand(DesktopMediaCommand.NextTrack, null) == StatusSuccess)
        check(session.dispatchRemoteCommand(DesktopMediaCommand.PreviousTrack, null) == StatusSuccess)
        check(session.dispatchRemoteCommand(DesktopMediaCommand.Play, null) == StatusSuccess)
        check(session.dispatchRemoteCommand(DesktopMediaCommand.Pause, null) == StatusSuccess)
        check(session.dispatchRemoteCommand(DesktopMediaCommand.ChangePosition, 500_000) == StatusSuccess)
        check(calls == listOf("pause", "seek:45000", "next", "previous", "play", "pause", "seek:120000")) {
            "calls were $calls"
        }
        calls.clear()
        for (command in listOf(DesktopMediaCommand.SeekForward, DesktopMediaCommand.SeekBackward)) {
            for (phase in MediaSeekPhase.entries) {
                check(session.dispatchRemoteCommand(command, null, phase) == StatusSuccess) { "$command $phase failed" }
            }
        }
        check(calls == listOf("seek:40000", "seek:20000")) { "held seek calls were $calls" }

        session.update(paused, callbacks)
        val pausedInfo = readNowPlaying()
        check(pausedInfo.rate == 0.0) { "paused rate was ${pausedInfo.rate}" }
        check(pausedInfo.playbackState == 2L) { "paused playbackState was ${pausedInfo.playbackState}" }
        calls.clear()
        check(session.dispatchRemoteCommand(DesktopMediaCommand.TogglePlayPause, null) == StatusSuccess)
        check(calls == listOf("play")) { "paused toggle calls were $calls" }

        session.update(live, callbacks)
        check(commandEnabled("playCommand")) { "live playCommand was disabled" }
        check(!commandEnabled("changePlaybackPositionCommand")) { "live changePlaybackPositionCommand was enabled" }
        check(!commandEnabled("seekForwardCommand")) { "live seekForwardCommand was enabled" }
        check(!commandEnabled("nextTrackCommand")) { "live nextTrackCommand was enabled" }
        check(!commandEnabled("previousTrackCommand")) { "live previousTrackCommand was enabled" }
        check(session.dispatchRemoteCommand(DesktopMediaCommand.NextTrack, null) == StatusCommandFailed)

        session.update(null, callbacks)
        val cleared = readNowPlaying()
        check(!cleared.present) { "nowPlayingInfo survived update(null)" }
        check(cleared.playbackState == 3L) { "cleared playbackState was ${cleared.playbackState}" }
        check(!commandEnabled("playCommand")) { "playCommand stayed enabled after clear" }

        session.release()
        session.release()
        val released = readNowPlaying()
        check(!released.present) { "nowPlayingInfo survived release" }
        check(!commandEnabled("playCommand")) { "playCommand stayed enabled after release" }
        check(session.dispatchRemoteCommand(DesktopMediaCommand.Play, null) == StatusNoActionable)
    } finally {
        session.release()
    }
}

private fun checkArtworkBlock(session: MacMediaSession) = MacObjectiveC.autorelease {
    checkIsImage(requestArtwork(session))
}

private fun checkArtworkOutlivesReplacement(session: MacMediaSession) = MacObjectiveC.autorelease {
    val png = Base64.getDecoder().decode(SmokePngBase64)
    // An unpublished URL keeps MediaPlayer from holding its own reference to the image.
    session.setArtwork(MediaSessionArtwork("https://media.example/first.png"), png)
    val first = checkNotNull(requestArtwork(session)) { "artwork block returned no image" }
    val alive = MacObjectiveC.survives(first) {
        session.setArtwork(MediaSessionArtwork("https://media.example/second.png"), png)
    }
    check(alive) { "replacing the artwork freed an image the handler had returned" }
    checkIsImage(first)
    val second = requestArtwork(session)
    checkIsImage(second)
    check(second != first) { "artwork block kept returning the replaced image" }
}

private fun requestArtwork(session: MacMediaSession): Pointer? {
    val block = session.artworkHandlerBlock()
    val size = MediaPlayerSize.ByValue().apply {
        width = 64.0
        height = 96.0
    }
    return Function.getFunction(block.getPointer(16)).invoke(Pointer::class.java, arrayOf(block, size)) as? Pointer
}

private fun checkIsImage(image: Pointer?) {
    check(image != null) { "artwork block returned no image" }
    check(MacObjectiveC.messageBool(image, "isKindOfClass:", MacObjectiveC.classNamed("NSImage"))) {
        "artwork block did not return an NSImage"
    }
}

private fun commandEnabled(selector: String): Boolean = MacObjectiveC.autorelease {
    val center = MacObjectiveC.message(MacObjectiveC.classNamed("MPRemoteCommandCenter"), "sharedCommandCenter")
        ?: return@autorelease false
    val command = MacObjectiveC.message(center, selector) ?: return@autorelease false
    MacObjectiveC.messageBool(command, "isEnabled")
}

private fun readNowPlaying(): SmokeNowPlayingInfo = MacObjectiveC.autorelease {
    val center = MacObjectiveC.message(MacObjectiveC.classNamed("MPNowPlayingInfoCenter"), "defaultCenter")
    val info = center?.let { MacObjectiveC.message(it, "nowPlayingInfo") }
    fun objectFor(symbol: String): Pointer? {
        if (info == null) return null
        val key = MacObjectiveC.constant(symbol) ?: return null
        return MacObjectiveC.message(info, "objectForKey:", key)
    }
    fun text(symbol: String): String? =
        objectFor(symbol)?.let { value -> MacObjectiveC.message(value, "UTF8String")?.getString(0, "UTF-8") }
    fun number(symbol: String): Double? =
        objectFor(symbol)?.let { value -> MacObjectiveC.messageDouble(value, "doubleValue") }
    val artworkItem = objectFor("MPMediaItemPropertyArtwork")
    val artworkImage = artworkItem?.let { item ->
        MacObjectiveC.messageWithSize(item, "imageWithSize:", 64.0, 96.0)?.let { image ->
            MacObjectiveC.messageBool(image, "isKindOfClass:", MacObjectiveC.classNamed("NSImage"))
        } == true
    } == true
    SmokeNowPlayingInfo(
        present = info != null,
        title = text("MPMediaItemPropertyTitle"),
        artist = text("MPMediaItemPropertyArtist"),
        album = text("MPMediaItemPropertyAlbumTitle"),
        duration = number("MPMediaItemPropertyPlaybackDuration"),
        elapsed = number("MPNowPlayingInfoPropertyElapsedPlaybackTime"),
        rate = number("MPNowPlayingInfoPropertyPlaybackRate"),
        artworkPresent = artworkItem != null,
        artworkKind = artworkItem != null &&
            MacObjectiveC.messageBool(artworkItem, "isKindOfClass:", MacObjectiveC.classNamed("MPMediaItemArtwork")),
        artworkImage = artworkImage,
        playbackState = center?.let { MacObjectiveC.messageLong(it, "playbackState") },
    )
}
