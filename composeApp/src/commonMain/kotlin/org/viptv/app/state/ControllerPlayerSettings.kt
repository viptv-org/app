package org.viptv.app.state

import org.viptv.app.connection.PlaybackEvent
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.subtitleMode

const val PLAYER_SETTINGS_SECTION = "Subtitles & audio"
const val PLAYER_ADDONS_SECTION = "Add-ons"

fun ApplicationController.openPlayerSettings() = visitSettingsFromPlayer(PLAYER_SETTINGS_SECTION)

// The error-slate notice's Configure source: the add-on that served this source is listed there, focused.
fun ApplicationController.openPlayerAddons() = visitSettingsFromPlayer(PLAYER_ADDONS_SECTION, addonTarget = mutable.value.playerAddonTarget())

internal fun ApplicationState.playerAddonTarget(): String? = playingSource?.provider_id?.takeIf { it.startsWith("addon:") }

internal fun ApplicationController.visitSettingsFromPlayer(section: String, addonTarget: String? = null) {
    val state = mutable.value
    if (state.screen != Screen.Player || state.playback == null) return
    backgroundPlayback = null
    resumeAfterRenewal = null
    if (!state.paused) {
        updateState { state -> state.copy(paused = true) }
        // The renderer unmounts with Settings and never reports this pause itself.
        if (firstFrameSeen) tracking?.transition(PlaybackEvent.Pause, trackedProgress())
        if (!completionSeen) saveProgress(false)
    }
    playerVisitPaused = state.paused
    playerVisitTracks = mutable.value.preferences?.preferences?.serverTracks()
    updateState { next -> next.copy(settingsReturnsToPlayer = true, settingsEntrySection = section, settingsAddonTarget = addonTarget) }
    navigate(Screen.Settings, record = false)
}

internal fun ApplicationState.inPlayerSettings() = screen == Screen.Settings && settingsReturnsToPlayer

internal fun ApplicationController.returnToPlayer() {
    val state = mutable.value
    val input = state.playback
    val preferences = state.preferences?.preferences ?: input?.preferences
    val source = state.playingSource
    val subtitleSettings = state.settingsEntrySection == PLAYER_SETTINGS_SECTION
    val newTracks = !subtitleSettings && input != null && preferences != null &&
        preferences.serverTracks() != (playerVisitTracks ?: input.preferences.serverTracks())
    val paused = if (subtitleSettings) playerVisitPaused ?: state.paused else true
    val held = paused && playerVisitPaused == false
    settingsPause = input?.viewing.takeIf { held }
    playerVisitTracks = null
    playerVisitPaused = null
    if (subtitleSettings && input != null) {
        input.viewing.returnToTrackSettings = true
        input.restoreCurrentTrackChoices()
    }
    val film = input?.takeIf { state.playbackFailure == null }?.let { gatewayFilmReopen(it, paused, if (newTracks) null else it.tracksPlaying()) }
    if (film != null) {
        if (!completionSeen) saveProgress(false)
        presentedPlayback = null
        updateState { state -> state.copy(playback = null, paused = paused) }
        navigate(Screen.Player, record = false)
        return film()
    }
    val reopen = newTracks && source != null && remotePlayback?.gateway == true
    if (!reopen && input != null && preferences != null) {
        val reopenedPreferences = if (subtitleSettings) preferences.withTracksOf(input.preferences) else preferences
        input.reopenAt(placeToReopen(), reopenedPreferences)
        settingsPause = input.viewing.takeIf { held }
    }
    updateState { state -> state.copy(paused = paused) }
    navigate(Screen.Player, record = false)
    if (reopen && input != null && source != null) {
        val position = if (input.live) null else placeToReopen() ?: input.titlePositionMillis
        if (!completionSeen) saveProgress(false)
        openSource(source, forceGateway = true, positionMillis = position, pausedAfterOpen = true)
    }
}

internal data class ServerTracks(val audioLanguage: String?, val subtitleLanguage: String?, val subtitleMode: String)

private fun ProfilePreferences.serverTracks() = ServerTracks(preferred_audio_language, preferred_subtitle_language, subtitleMode)

internal fun ProfilePreferences.withTracksOf(previous: ProfilePreferences) = copy(
    preferred_audio_language = previous.preferred_audio_language,
    preferred_subtitle_language = previous.preferred_subtitle_language,
    subtitles_enabled = previous.subtitles_enabled,
    subtitle_mode = previous.subtitle_mode,
)

internal fun ApplicationController.adjustTimingFromSettings(kind: org.viptv.app.features.player.SyncKind) {
    if (!mutable.value.inPlayerSettings()) return
    mutable.value.playback?.viewing?.returnToSync = kind
    returnToPlayer()
}
