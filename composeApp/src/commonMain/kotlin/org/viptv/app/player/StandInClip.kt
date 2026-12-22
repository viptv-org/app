package org.viptv.app.player

import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

internal const val StandInMaxMillis = 150_000L
internal const val StandInWeakMaxMillis = 35_000L
internal const val StandInTimesShorter = 4L
internal const val StandInFittingBitrate = 20_000_000L
internal const val StandInImpossibleBitrate = 200_000_000L

internal class ExpectedTitle(
    val savedMillis: Long? = null,
    val runtimeMillis: Long? = null,
    val seasonMillis: Long? = null,
    val special: Boolean = false,
    val notCached: Boolean = false,
    val declaredBytes: Long? = null,
)

internal val Card.runtimeMillis: Long? get() = metadata?.runtime_minutes?.takeIf { it > 0 }?.times(60_000)

internal val SourceCandidate.declaredBytes: Long? get() = size_bytes ?: presentation?.size_bytes

internal fun usualRuntimeMillis(episodes: List<Card>): Long? = episodes.mapNotNull { it.runtimeMillis }.sorted().let { it.getOrNull(it.size / 2) }

internal fun possibleStandIn(durationMillis: Long?): Boolean = durationMillis != null && durationMillis in 1..StandInMaxMillis

internal fun standInClip(durationMillis: Long?, title: ExpectedTitle): Boolean {
    if (durationMillis == null || !possibleStandIn(durationMillis)) return false
    fun farLonger(expected: Long?) = expected != null && expected >= durationMillis * StandInTimesShorter
    val runtime = title.runtimeMillis?.takeIf { it > 0 }
    if (runtime != null && !farLonger(runtime)) return false
    if (farLonger(title.savedMillis)) return true
    val bitrate = title.declaredBytes?.takeIf { it > 0 }?.let { it * 8_000 / durationMillis }
    if (title.notCached && (runtime != null || bitrate == null || bitrate >= StandInFittingBitrate)) return true
    if (title.special || durationMillis > StandInWeakMaxMillis) return false
    return farLonger(runtime) || farLonger(title.seasonMillis) || (bitrate ?: 0) >= StandInImpossibleBitrate
}
