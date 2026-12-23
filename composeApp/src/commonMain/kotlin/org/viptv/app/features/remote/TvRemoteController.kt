package org.viptv.app.features.remote

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import org.viptv.engine.wire.VizioControllerOutput
import org.viptv.engine.wire.VizioControllerOutputKind
import org.viptv.engine.wire.VizioFailure
import org.viptv.engine.wire.VizioFailureKind
import org.viptv.engine.wire.VizioInputInfo
import org.viptv.engine.wire.VizioRemoteAction
import org.viptv.engine.wire.VizioRemoteKey

internal const val remoteQueueLimit = 8
internal const val remoteNoServerMessage = "Sign in to your server to open VIPTV on the TV."
internal const val remoteLaunchFailedMessage = "The TV didn't open VIPTV. Try again."

// VIZIO OS (firmware 86 and later) loads a URL in its system modal webview; older SmartCast only
// knows the Conjure web app.
internal val remoteLauncherIds = listOf("3001", "17")

private const val remoteLaunchNameSpace = 4

private val VizioFailureKind.offlining: Boolean
    get() = this == VizioFailureKind.TRANSPORT || this == VizioFailureKind.HTTPSTATUS || this == VizioFailureKind.AUTHENTICATION

@Stable
internal class TvRemoteController(
    private val engineFactory: () -> VizioRemoteEngine?,
    private val scope: CoroutineScope,
    private val receiverUrl: String,
    private val launcherIds: List<String> = remoteLauncherIds,
    private val relocate: (suspend () -> Boolean)? = null,
) {
    var online by mutableStateOf(false); private set
    var checking by mutableStateOf(true); private set
    var looking by mutableStateOf(false); private set
    var launching by mutableStateOf(false); private set
    var launchError by mutableStateOf<String?>(null); private set
    var appNotice by mutableStateOf<String?>(null); private set
    var pendingKeys by mutableIntStateOf(0); private set
    var inputsOpen by mutableStateOf(false); private set
    var inputList by mutableStateOf<List<VizioInputInfo>?>(null); private set
    var inputBusy by mutableStateOf(false); private set
    var inputError by mutableStateOf<String?>(null); private set

    val canLaunch: Boolean get() = receiverUrl.isNotBlank()

    private val commands = Mutex()
    private var engine: VizioRemoteEngine? = null
    private var epoch = 0
    private var lookJob: Job? = null

    fun open() {
        releaseSession()
        stopLooking()
        epoch++
        pendingKeys = 0
        online = false
        checking = false
        launching = false
        launchError = null
        appNotice = null
        inputsOpen = false
        inputList = null
        inputBusy = false
        inputError = null
        engine = engineFactory()
        reachable()
    }

    fun close() {
        epoch++
        stopLooking()
        pendingKeys = 0
        online = false
        checking = false
        launching = false
        launchError = null
        appNotice = null
        inputsOpen = false
        inputList = null
        inputBusy = false
        inputError = null
        releaseSession()
    }

    fun retry() = reachable()

    fun key(key: VizioRemoteKey, action: VizioRemoteAction = VizioRemoteAction.KEYPRESS): Boolean {
        if (!online || checking) return false
        if (action != VizioRemoteAction.KEYUP && pendingKeys >= remoteQueueLimit) return false
        pendingKeys++
        val ticket = epoch
        scope.launch {
            try {
                val output = run(ticket, "key", buildJsonObject {
                    put("key", key.name)
                    if (action != VizioRemoteAction.KEYPRESS) put("action", action.name)
                }) ?: return@launch
                when (output.kind) {
                    VizioControllerOutputKind.COMPLETE -> Unit
                    VizioControllerOutputKind.ERROR -> handleFailure(output.error)
                    VizioControllerOutputKind.REQUEST -> Unit
                }
            } finally {
                if (ticket == epoch) pendingKeys--
            }
        }
        return true
    }

    fun powerOff() { key(VizioRemoteKey.POW_OFF) }
    fun mute() { key(VizioRemoteKey.MUTE_TOGGLE) }
    fun volumeUp() { key(VizioRemoteKey.VOL_UP) }
    fun volumeDown() { key(VizioRemoteKey.VOL_DOWN) }

    fun launchOnTv() {
        if (!online || checking || launching) return
        if (!canLaunch) {
            launchError = remoteNoServerMessage
            return
        }
        launching = true
        launchError = null
        val ticket = epoch
        scope.launch {
            try {
                var accepted = false
                for (launcher in launcherIds) {
                    val output = run(ticket, "launchApp", buildJsonObject {
                        put("appId", launcher)
                        put("nameSpace", remoteLaunchNameSpace)
                        put("message", receiverUrl)
                    }) ?: return@launch
                    when (output.kind) {
                        VizioControllerOutputKind.COMPLETE -> {
                            accepted = true
                            break
                        }
                        VizioControllerOutputKind.ERROR -> {
                            if (output.error?.kind == VizioFailureKind.TRANSPORT) {
                                online = false
                                break
                            }
                        }
                        VizioControllerOutputKind.REQUEST -> Unit
                    }
                }
                if (!accepted && ticket == epoch && online) launchError = remoteLaunchFailedMessage
            } finally {
                if (ticket == epoch) launching = false
            }
        }
    }

    fun launchApp(app: RemoteApp, chipset: String? = null) {
        if (!online || checking) return
        appNotice = null
        val payload = app.payloadFor(chipset)
        val ticket = epoch
        scope.launch {
            val output = run(ticket, "launchApp", buildJsonObject {
                put("appId", payload.appId)
                put("nameSpace", payload.nameSpace)
            }) ?: return@launch
            if (ticket != epoch) return@launch
            when (output.kind) {
                VizioControllerOutputKind.COMPLETE -> appNotice = "${app.label} is opening on the TV."
                VizioControllerOutputKind.ERROR -> {
                    appNotice = "The TV didn't open ${app.label}."
                    if (output.error?.kind == VizioFailureKind.TRANSPORT) online = false
                }
                VizioControllerOutputKind.REQUEST -> Unit
            }
        }
    }

    fun dismissAppNotice() { appNotice = null }

    fun openInputs() {
        if (!online || checking) return
        inputsOpen = true
        inputList = null
        inputError = null
        loadInputs()
    }

    fun closeInputs() { inputsOpen = false }

    fun loadInputs() {
        if (inputBusy || !online) return
        inputBusy = true
        inputError = null
        val ticket = epoch
        scope.launch {
            try {
                val output = run(ticket, "getInputs") ?: return@launch
                if (ticket != epoch) return@launch
                when (output.kind) {
                    VizioControllerOutputKind.COMPLETE -> {
                        inputList = output.result?.get("inputs")
                            ?.let { element -> runCatching { remoteJson.decodeFromJsonElement<List<VizioInputInfo>>(element) }.getOrNull() }
                            ?: emptyList()
                    }
                    VizioControllerOutputKind.ERROR -> {
                        inputError = "The TV didn't list its inputs."
                        if (output.error?.kind == VizioFailureKind.TRANSPORT) online = false
                    }
                    VizioControllerOutputKind.REQUEST -> Unit
                }
            } finally {
                if (ticket == epoch) inputBusy = false
            }
        }
    }

    fun selectInput(cname: String) {
        if (!online || inputBusy) return
        inputBusy = true
        inputError = null
        val ticket = epoch
        scope.launch {
            try {
                val output = run(ticket, "setInput", buildJsonObject { put("input", cname) }) ?: return@launch
                if (ticket != epoch) return@launch
                when (output.kind) {
                    VizioControllerOutputKind.COMPLETE -> {
                        inputsOpen = false
                        inputList = null
                    }
                    VizioControllerOutputKind.ERROR -> {
                        inputError = "The TV didn't switch input."
                        if (output.error?.kind == VizioFailureKind.TRANSPORT) online = false
                    }
                    VizioControllerOutputKind.REQUEST -> Unit
                }
            } finally {
                if (ticket == epoch) inputBusy = false
            }
        }
    }

    private fun reachable(search: Boolean = true) {
        if (checking || looking) return
        checking = true
        val ticket = epoch
        scope.launch {
            val output = run(ticket, "pingAuth") ?: return@launch
            if (ticket != epoch) return@launch
            when (output.kind) {
                VizioControllerOutputKind.COMPLETE -> {
                    checking = false
                    online = true
                }
                else -> {
                    checking = false
                    online = false
                    if (search && output.error?.kind == VizioFailureKind.TRANSPORT) look()
                }
            }
        }
    }

    private fun look() {
        val relocate = relocate ?: return
        looking = true
        val ticket = epoch
        lookJob = scope.launch {
            val found = try {
                relocate()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (ticket != epoch) return@launch
            looking = false
            if (found) reachable(search = false)
        }
    }

    private fun stopLooking() {
        lookJob?.cancel()
        lookJob = null
        looking = false
    }

    private fun handleFailure(failure: VizioFailure?) {
        if (failure?.kind?.offlining == true) online = false
    }

    private suspend fun run(ticket: Int, operation: String, input: JsonObject = JsonObject(emptyMap())): VizioControllerOutput? =
        commands.withLock {
            if (ticket != epoch) return@withLock null
            val active = engine ?: return@withLock null
            try {
                active.run(operation, input)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                VizioControllerOutput(
                    VizioControllerOutputKind.ERROR, null, null, null,
                    VizioFailure(VizioFailureKind.TRANSPORT, "TV is unreachable", true, null), false,
                )
            }
        }

    private fun releaseSession() {
        val active = engine ?: return
        engine = null
        scope.launch { commands.withLock { runCatching { active.close() } } }
    }
}
