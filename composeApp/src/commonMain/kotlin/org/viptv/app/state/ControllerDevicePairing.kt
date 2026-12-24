package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import kotlin.time.TimeSource

internal data class PairingCode(val origin: String, val secret: String) {
    override fun toString() = "PairingCode(deviceCode=<redacted>)"
}

fun ApplicationController.cancelDevicePairing() {
    pairingGeneration++; pairingJob?.cancel(); pairingJob = null
    if (mutable.value.screen == Screen.Connect)
        updateState { next -> next.copy(devicePairing = null, busy = false, error = null, errorCode = null) }
}

fun ApplicationController.startDevicePairing(origin: String) {
    cancelDevicePairing()
    this.generation++; job?.cancel()
    val generation = pairingGeneration
    updateState { next -> next.copy(busy = true, error = null, errorCode = null) }
    pairingJob = scope.launch {
        var candidate: RemoteConnection? = null
        var adopted = false
        fun active() = pairingGeneration == generation && mutable.value.screen == Screen.Connect
        try {
            candidate = remoteFactory(origin, signInStore())
            updateServer = candidate.origin
            val transport = candidate.devicePairing(::active)
            val challenge = transport.create(pairingCode?.takeIf { it.origin == candidate.origin }?.secret)
            pairingCode = PairingCode(candidate.origin, challenge.secret)
            val started = TimeSource.Monotonic.markNow()
            var nextPoll = challenge.intervalSeconds * 1000
            withTimeout(challenge.display.remainingSeconds * 1000) {
                while (active()) {
                    val elapsed = started.elapsedNow().inWholeMilliseconds
                    updateState { next -> next.copy(devicePairing = challenge.display.copy(
                        remainingSeconds = (challenge.display.remainingSeconds - elapsed / 1000).coerceAtLeast(0))) }
                    if (elapsed >= nextPoll) {
                        val result = transport.poll(challenge)
                        if (!active()) return@withTimeout
                        if (result != null) {
                            connection?.close(); connection = candidate; local?.close(); local = null
                            adopted = true
                            releaseHeldSession()
                            saveKidsLast(false)
                            pairingJob = null; pairingCode = null; accept(result)
                            return@withTimeout
                        }
                        nextPoll = started.elapsedNow().inWholeMilliseconds + challenge.intervalSeconds * 1000
                    }
                    delay(1000)
                }
            }
        } catch (_: TimeoutCancellationException) {
            if (active()) updateState { next -> next.copy(error = DEVICE_PAIRING_EXPIRED_MESSAGE, errorCode = null) }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            if (active()) updateState { next -> next.copy(error = when (error) {
                is RemoteFailure, is DevicePairingEnded -> error.message
                else -> "Could not reach your server. Check the address and try again."
            }, errorCode = (error as? RemoteFailure)?.code) }
        } finally {
            if (!adopted) candidate?.close()
            if (active()) updateState { next -> next.copy(devicePairing = null, busy = false) }
        }
    }
}
