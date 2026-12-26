package org.viptv.app.features.player

import org.viptv.app.player.AudioTimingUiState
import org.viptv.app.player.SubtitleSyncAvailability
import org.viptv.app.player.SubtitleSyncUiState
import org.viptv.app.player.offsetLabel

internal const val EXPERIMENTAL_SUBTITLE_SYNC = "Experimental sync · not yet qualified"
internal const val TIMING_FAILURE = "Couldn't apply timing. Try again."

internal fun subtitleTimingStatus(ui: SubtitleSyncUiState): String = when {
    ui.failed -> TIMING_FAILURE
    ui.applying -> "Applying timing…"
    ui.manual -> "Manual ${offsetLabel(ui.appliedUs)}"
    ui.availability == SubtitleSyncAvailability.Failed -> "Automatic timing unavailable"
    ui.corrected -> if (ui.appliedUs == 0L) "Already in sync" else "Synced ${offsetLabel(ui.appliedUs)}"
    !ui.automatic -> "Original timing"
    ui.availability == SubtitleSyncAvailability.Ambiguous -> "Couldn’t find a reliable match"
    ui.availability == SubtitleSyncAvailability.Unavailable -> "Automatic timing unavailable"
    else -> "Checking sync…"
}

internal fun automaticTimingReason(ui: SubtitleSyncUiState): String? = when {
    ui.availability == SubtitleSyncAvailability.Failed -> "Sync worker unavailable. Try again."
    !ui.trackCanBeAnalysed -> "Automatic sync is unavailable for this subtitle track."
    !ui.localAudioAvailable -> "This audio path can’t be analysed locally."
    else -> null
}

internal fun audioTimingStatus(ui: AudioTimingUiState): String = when {
    ui.failed -> TIMING_FAILURE
    ui.applying -> "Applying timing…"
    else -> "Manual ${offsetLabel(ui.appliedUs)}"
}
