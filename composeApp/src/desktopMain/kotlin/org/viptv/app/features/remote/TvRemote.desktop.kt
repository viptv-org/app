package org.viptv.app.features.remote

import androidx.compose.runtime.Composable
import coil3.PlatformContext
import kotlinx.serialization.json.JsonObject
import org.viptv.app.features.settings.watchOnTvAvailable
import org.viptv.app.smartcast.DesktopSmartCastTokenStore
import org.viptv.app.smartcast.SmartCastClient
import org.viptv.app.smartcast.SmartCastCredentialStore
import org.viptv.app.smartcast.desktopSmartCastDeviceId
import org.viptv.app.smartcast.desktopSmartCastDeviceName
import org.viptv.engine.wire.VizioControllerOutput

internal actual fun vizioRemoteEngine(context: PlatformContext, tvOrigin: String): VizioRemoteEngine? {
    if (!watchOnTvAvailable(context)) return null
    return DesktopVizioRemoteEngine(tvOrigin)
}

internal class DesktopVizioRemoteEngine(
    private val client: SmartCastClient,
) : VizioRemoteEngine {
    constructor(
        tvOrigin: String,
        deviceId: String = desktopSmartCastDeviceId(),
        deviceName: String = desktopSmartCastDeviceName,
        tokenStore: SmartCastCredentialStore = DesktopSmartCastTokenStore(),
    ) : this(SmartCastClient.create(tvOrigin, deviceId, deviceName, tokenStore))

    override suspend fun run(operation: String, input: JsonObject): VizioControllerOutput = client.run(operation, input)

    override fun close() = client.close()
}

@Composable
internal actual fun RemoteKeepScreenOn(active: Boolean) = Unit

@Composable
internal actual fun RemoteHardwareVolume(enabled: Boolean, onUp: () -> Unit, onDown: () -> Unit) = Unit
