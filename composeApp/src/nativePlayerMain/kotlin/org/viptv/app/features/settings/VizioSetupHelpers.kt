package org.viptv.app.features.settings

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.viptv.engine.wire.VizioControllerOutput
import org.viptv.engine.wire.VizioControllerOutputKind
import org.viptv.engine.wire.VizioFailureKind
import org.viptv.engine.wire.VizioPairingChallenge

internal fun vizioChallenge(result: Map<String, JsonElement>?): VizioPairingChallenge? {
    val challengeType = (result?.get("challengeType") as? JsonPrimitive)?.wholeNumber() ?: return null
    val token = (result?.get("token") as? JsonPrimitive)?.wholeNumber() ?: return null
    if (challengeType !in 0..65535L || token !in 0..4294967295L) return null
    return VizioPairingChallenge(challengeType.toInt(), token)
}

private fun JsonPrimitive.wholeNumber(): Long? {
    val value = doubleOrNull ?: return null
    val long = value.toLong()
    return if (long.toDouble() == value) long else null
}

internal fun vizioStartResult(output: VizioControllerOutput): VizioPairStart {
    val challenge = if (output.kind == VizioControllerOutputKind.COMPLETE) vizioChallenge(output.result) else null
    return challenge?.let(VizioPairStart::Ready) ?: VizioPairStart.Failed(vizioPairProblem(output.error?.kind))
}

internal fun vizioPairProblem(kind: VizioFailureKind?): VizioPairProblem = when (kind) {
    VizioFailureKind.TRANSPORT -> VizioPairProblem.Unreachable
    VizioFailureKind.BUSY -> VizioPairProblem.Busy
    VizioFailureKind.TOOMANYPAIREDDEVICES -> VizioPairProblem.TooManyDevices
    else -> VizioPairProblem.Refused
}

internal fun vizioFinishResult(kind: VizioControllerOutputKind, failure: VizioFailureKind?): VizioPairResult = when (kind) {
    VizioControllerOutputKind.COMPLETE -> VizioPairResult.Paired
    VizioControllerOutputKind.ERROR -> when (failure) {
        VizioFailureKind.AUTHENTICATION, VizioFailureKind.INVALIDPARAMETER -> VizioPairResult.Rejected
        else -> VizioPairResult.Failed(vizioPairProblem(failure))
    }
    else -> VizioPairResult.Failed(vizioPairProblem(failure))
}
