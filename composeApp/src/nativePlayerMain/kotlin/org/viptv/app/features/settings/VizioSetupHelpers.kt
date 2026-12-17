package org.viptv.app.features.settings

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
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

internal fun vizioFinishResult(kind: VizioControllerOutputKind, failure: VizioFailureKind?): VizioPairResult = when (kind) {
    VizioControllerOutputKind.COMPLETE -> VizioPairResult.Paired
    VizioControllerOutputKind.ERROR -> when (failure) {
        VizioFailureKind.AUTHENTICATION, VizioFailureKind.INVALIDPARAMETER -> VizioPairResult.Rejected
        else -> VizioPairResult.Failed
    }
    else -> VizioPairResult.Failed
}
