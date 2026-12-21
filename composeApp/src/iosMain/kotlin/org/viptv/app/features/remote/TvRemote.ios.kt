package org.viptv.app.features.remote

import androidx.compose.runtime.Composable
import coil3.PlatformContext
import org.viptv.app.player.IosKeepScreenAwake

internal actual fun vizioRemoteEngine(context: PlatformContext, tvOrigin: String): VizioRemoteEngine? = null

@Composable
internal actual fun RemoteKeepScreenOn(active: Boolean) {
    IosKeepScreenAwake(active)
}

@Composable
internal actual fun RemoteHardwareVolume(enabled: Boolean, onUp: () -> Unit, onDown: () -> Unit) = Unit
