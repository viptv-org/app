package org.viptv.app.features.settings

import androidx.compose.runtime.*
import coil3.compose.LocalPlatformContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class DevicePlaybackPreferences(
    val autoplayNext: Boolean = true,
    val stillWatchingEpisodes: Int = org.viptv.app.features.player.StillWatchingDefaultEpisodes,
    val volume: Float = 1f,
    val unmutedVolume: Float = 1f,
)

// A newer build may add fields; an older one must not throw the record away.
private val playbackJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

internal fun decodeDevicePlayback(raw: String?): DevicePlaybackPreferences = raw
    ?.let { runCatching { playbackJson.decodeFromString(DevicePlaybackPreferences.serializer(), it) }.getOrNull() }
    ?.let {
        it.copy(
            volume = it.volume.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 1f,
            unmutedVolume = it.unmutedVolume.takeIf(Float::isFinite)?.coerceIn(0.05f, 1f) ?: 1f,
        )
    }
    ?: DevicePlaybackPreferences()

@Stable
internal class DevicePlaybackState(private val store: DeviceRecordStore) {
    var value by mutableStateOf(decodeDevicePlayback(runCatching { store.read() }.getOrNull()))
        private set

    fun setAutoplayNext(enabled: Boolean) = change(value.copy(autoplayNext = enabled))
    fun setStillWatchingEpisodes(episodes: Int) = change(value.copy(stillWatchingEpisodes = episodes))
    fun setVolume(volume: Float, unmutedVolume: Float = value.unmutedVolume) {
        val clamped = volume.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 1f
        val restored = (if (clamped > 0f) clamped else unmutedVolume)
            .takeIf(Float::isFinite)?.coerceIn(0.05f, 1f) ?: 1f
        if (value.volume == clamped && value.unmutedVolume == restored) return
        change(value.copy(volume = clamped, unmutedVolume = restored))
    }

    fun change(next: DevicePlaybackPreferences) {
        value = next
        runCatching { store.write(playbackJson.encodeToString(DevicePlaybackPreferences.serializer(), next)) }
    }
}

@Composable
internal fun rememberDevicePlaybackState(): DevicePlaybackState {
    val context = LocalPlatformContext.current
    return remember(context) { DevicePlaybackState(deviceRecordStore(context, DeviceRecord.Playback)) }
}

