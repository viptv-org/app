package org.viptv.app.state

import org.viptv.app.connection.cardLookupKey

// The opening screen's stages, in the order a start passes through them.
enum class StartupStage { Discovery, Opening, Buffering }

// fill is the share of the title art drawn at full strength, measured from its left edge.
data class StartupProgress(val stage: StartupStage, val fill: Float, val status: String)

// Every value here is a signal the app already has; nothing is estimated.
internal data class StartupSignals(
    val resolvingDetails: Boolean = false,
    val discovering: Boolean = false,
    val sourcesArrived: Boolean = false,
    val sourceCount: Int = 0,
    val live: Boolean = false,
    val opening: Boolean = false,
    val openingStage: String? = null,
    val sourceLabel: String? = null,
    val buffering: Boolean = false,
    val bufferedFraction: Float? = null,
    val presented: Boolean = false,
) {
    val inFlight: Boolean get() = !presented && (resolvingDetails || discovering || opening || buffering)
}

// Where discovery hands over to the source opening, and the source opening to buffering. Discovery
// and ranking report no share of their own, so the fill holds until the source opens.
private const val OPENING_START = 1f / 3f
private const val BUFFERING_START = 2f / 3f

internal fun ApplicationState.startupSignals(bufferedFraction: Float?, presented: PresentedPlayback?): StartupSignals = StartupSignals(
    resolvingDetails = findingSources && error == null && detailFailure == null &&
        playTapTitle != null && (detail == null || detailShell) && sources.isEmpty() && sourceProducers.isEmpty() &&
        !(sourceTitle?.identity?.episode != null && sourceTitle.metadata_origin != null),
    discovering = findingSources,
    sourcesArrived = sources.isNotEmpty(),
    sourceCount = sources.size,
    live = sourceTitle?.isLiveCard() == true,
    opening = openingSource != null && !(playback != null && presentation == null),
    openingStage = openingStage,
    sourceLabel = openingSource?.label ?: playingSource?.label,
    buffering = playback != null && presentation == null,
    bufferedFraction = bufferedFraction,
    presented = presented != null && presented == presentedPlayback(),
)

internal data class PresentedPlayback(val title: String?, val source: String?)

internal fun ApplicationState.presentedPlayback(): PresentedPlayback = PresentedPlayback(sourceTitle?.let(::cardLookupKey), playingSource?.id)

internal fun startupProgress(previous: StartupProgress?, signals: StartupSignals): StartupProgress? {
    if (!signals.inFlight) return null
    val current = when {
        signals.buffering -> StartupStage.Buffering
        signals.opening -> StartupStage.Opening
        else -> StartupStage.Discovery
    }
    val stage = if (previous != null && previous.stage.ordinal > current.ordinal) previous.stage else current
    val measured = when (stage) {
        StartupStage.Discovery -> 0f
        StartupStage.Opening -> OPENING_START
        StartupStage.Buffering -> signals.bufferedFraction?.let { BUFFERING_START + (1f - BUFFERING_START) * it.coerceIn(0f, 1f) }
            ?: BUFFERING_START
    }
    // A hundred steps keep a jittery renderer measure from republishing the app state on every tick.
    val fill = (maxOf(previous?.fill ?: 0f, measured) * 100).toInt() / 100f
    return StartupProgress(
        stage = stage,
        fill = fill,
        status = when (stage) {
            StartupStage.Discovery -> when {
                signals.resolvingDetails -> "Loading title details…"
                signals.live -> "Tuning channel…"
                signals.sourceCount > 0 -> "Checking sources (${signals.sourceCount} found)…"
                signals.sourcesArrived -> "Still checking sources"
                else -> "Finding sources"
            }
            StartupStage.Opening -> signals.openingStage?.takeIf { it.isNotBlank() }
                ?: signals.sourceLabel?.takeIf { it.isNotBlank() }?.let { "Opening $it…" }
                ?: "Opening stream…"
            StartupStage.Buffering -> "Buffering…"
        },
    )
}