package org.viptv.app.features.settings

import androidx.compose.runtime.*
import coil3.PlatformContext
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class WatchOnTvPreferences(
    val devices: List<VizioTv> = emptyList(),
    val selectedOrigin: String? = null,
    val remoteSwipe: Boolean = false,
    val tipDismissed: Boolean = false,
    // The single-TV record older builds wrote; read for migration and kept in sync so a downgrade still has a TV.
    val optedIn: Boolean = false,
    val tvName: String? = null,
    val tvOrigin: String? = null,
) {
    fun normalized(): WatchOnTvPreferences {
        val list = when {
            devices.isNotEmpty() -> devices
            optedIn && tvName != null && tvOrigin != null -> listOf(VizioTv(tvName, tvOrigin))
            else -> emptyList()
        }
        val selected = selectedOrigin?.takeIf { origin -> list.any { it.origin == origin } } ?: list.firstOrNull()?.origin
        val chosen = list.firstOrNull { it.origin == selected }
        return copy(devices = list, selectedOrigin = selected, optedIn = chosen != null,
            tvName = chosen?.name, tvOrigin = chosen?.origin)
    }
}

// A newer build may add remote preferences; an older build must not throw the record away.
private val watchOnTvJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

internal fun decodeWatchOnTv(raw: String?): WatchOnTvPreferences = raw
    ?.let { runCatching { watchOnTvJson.decodeFromString(WatchOnTvPreferences.serializer(), it) }.getOrNull() }
    ?: WatchOnTvPreferences()

@Stable
internal class WatchOnTvState(
    private val store: DeviceRecordStore,
    private val unpair: (VizioTv) -> Unit = {},
) {
    var value by mutableStateOf(decodeWatchOnTv(runCatching { store.read() }.getOrNull()).normalized())
        private set
    var repairTv by mutableStateOf<VizioTv?>(null)
        private set
    var adding by mutableStateOf(false)
        private set

    val devices: List<VizioTv> get() = value.devices
    val selected: VizioTv? get() = value.devices.firstOrNull { it.origin == value.selectedOrigin } ?: value.devices.firstOrNull()

    fun optIn(tvName: String, tvOrigin: String) = addOrSelect(VizioTv(tvName, tvOrigin))

    fun addOrSelect(tv: VizioTv) = change(value.copy(
        devices = value.devices.filterNot { it.origin == tv.origin } + tv,
        selectedOrigin = tv.origin,
    ))

    fun select(origin: String) {
        if (value.devices.any { it.origin == origin }) change(value.copy(selectedOrigin = origin))
    }

    fun update(tv: VizioTv) { move(tv.origin, tv) }

    fun move(from: String, tv: VizioTv): Boolean {
        if (value.devices.none { it.origin == from }) return false
        change(value.copy(
            devices = value.devices.mapNotNull {
                when (it.origin) {
                    from -> tv
                    tv.origin -> null
                    else -> it
                }
            },
            selectedOrigin = if (value.selectedOrigin == from) tv.origin else value.selectedOrigin,
        ))
        return true
    }

    fun remove(origin: String) {
        val tv = value.devices.firstOrNull { it.origin == origin } ?: return
        val rest = value.devices.filterNot { it.origin == origin }
        change(value.copy(devices = rest, optedIn = false,
            selectedOrigin = if (value.selectedOrigin == origin) rest.firstOrNull()?.origin else value.selectedOrigin))
        unpair(tv)
    }

    fun optOut() = change(WatchOnTvPreferences(tipDismissed = value.tipDismissed))

    fun beginAdd() { adding = true }
    fun clearAdd() { adding = false }

    fun beginRepair(tv: VizioTv) { repairTv = tv }
    fun clearRepair() { repairTv = null }

    fun pairedTv(): VizioTv? = selected

    fun dismissRemoteTip() = change(value.copy(tipDismissed = true))

    fun setRemoteSwipe(swipe: Boolean) = change(value.copy(remoteSwipe = swipe))

    fun change(next: WatchOnTvPreferences) {
        value = next.normalized()
        runCatching { store.write(watchOnTvJson.encodeToString(WatchOnTvPreferences.serializer(), value)) }
    }
}

private val unpairScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

private fun unpairInBackground(context: PlatformContext, tv: VizioTv) {
    unpairScope.launch {
        try {
            vizioSetupEngine(context)?.unpair(tv)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }
}

@Composable
internal fun rememberWatchOnTvState(): WatchOnTvState {
    val context = LocalPlatformContext.current
    return remember(context) {
        WatchOnTvState(deviceRecordStore(context, DeviceRecord.WatchOnTv)) { tv -> unpairInBackground(context, tv) }
    }
}

internal expect fun watchOnTvAvailable(context: PlatformContext): Boolean

@Composable
internal fun rememberWatchOnTvAvailable(): Boolean {
    val context = LocalPlatformContext.current
    return remember(context) { watchOnTvAvailable(context) }
}

internal const val watchOnTvOff = "Off"
internal const val watchOnTvSubtitle = "Use this phone as a Vizio TV remote"

internal fun watchOnTvValue(preferences: WatchOnTvPreferences): String =
    preferences.devices.firstOrNull { it.origin == preferences.selectedOrigin }?.name
        ?: preferences.devices.firstOrNull()?.name
        ?: watchOnTvOff

// One instance for the whole app: the Settings row and the header remote button observe the same record.
internal val LocalWatchOnTv = staticCompositionLocalOf<WatchOnTvState?> { null }
