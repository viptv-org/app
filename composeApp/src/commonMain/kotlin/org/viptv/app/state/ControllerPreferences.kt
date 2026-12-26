package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackTrackKind
import org.viptv.app.player.languageTag

internal class PreferenceWrite(
    val target: MutationTarget,
    val edit: (ProfilePreferences) -> ProfilePreferences,
    val what: String,
    val ownsControllerJob: Boolean,
    val profile: String?,
    val remote: RemoteConnection?,
    val device: LocalConnection?,
)

internal class PreferenceRetry(
    val edit: (ProfilePreferences) -> ProfilePreferences,
    val what: String,
    val ownsControllerJob: Boolean,
)

internal suspend fun ApplicationController.loadPreferences(owner: AddonOperationOwner? = null) {
    owner?.requireCurrent(this)
    val profile = requireNotNull(mutable.value.selectedProfile)
    val remote = connection
    val device = local
    try {
        val snapshot = device?.profilePreferences(profile) ?: requireNotNull(remote).profilePreferences(profile)
        owner?.requireCurrent(this)
        if (!ownsProfile(profile, remote, device)) return
        preferenceConfirmed = snapshot
        val pending = preferencePending.toList()
        val shown = if (pending.isEmpty()) snapshot else snapshot.copy(preferences = pending.fold(snapshot.preferences) { p, w -> w.edit(p) })
        updateState { it.copy(preferences = shown, preferencesError = null) }
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        owner?.requireCurrent(this)
        if (error is RemoteFailure && error.sessionExpired) expireSession(remote, device)
        else if (ownsProfile(profile, remote, device))
            updateState { it.copy(preferencesError = if (error is RemoteFailure && error.status == 403) error.message
                else "Could not load profile preferences. Try again.") }
    }
}

internal fun ApplicationController.ownsProfile(profile: String, remote: RemoteConnection?, device: LocalConnection?): Boolean =
    mutable.value.selectedProfile == profile && connection === remote && local === device

fun ApplicationController.refreshPreferences() = runOnce("Preferences") { loadPreferences() }

internal const val SETTING_NOT_SAVED = "Could not save this setting."
private const val SUBTITLE_SETTING_NOT_SAVED = "Couldn't save this setting."
private val subtitleSettingsRows = setOf("Preferred audio", "Subtitle language", "Show subtitles", "Size", "Background", "Text colour", "Edge style", "Position")
internal const val SETTINGS_CHANGED = "Settings were changed on another device. Retry to save your choice."

// The row that was changed names the write, so only it draws the pending state and only it drops a repeat press.
// The subtitle look is stepped through while it is watched, so every press of it counts.
fun ApplicationController.updatePreferences(preferences: ProfilePreferences, target: String) {
    val current = mutable.value.preferences ?: return
    val base = (preferenceConfirmed ?: current).preferences.styledAs(current.preferences)
    enqueuePreferenceWrite(preferenceTarget(target), preferenceChanges(preferences, base),
        if (target in subtitleSettingsRows) SUBTITLE_SETTING_NOT_SAVED else SETTING_NOT_SAVED, ownsControllerJob = true,
        follows = preferences.styledAs(current.preferences) != preferences)
}

private fun ProfilePreferences.styledAs(other: ProfilePreferences) = copy(subtitle_font_scale = other.subtitle_font_scale,
    subtitle_text_color = other.subtitle_text_color, subtitle_background_color = other.subtitle_background_color,
    subtitle_edge_style = other.subtitle_edge_style, subtitle_lift = other.subtitle_lift)

private fun preferenceChanges(target: ProfilePreferences, base: ProfilePreferences): (ProfilePreferences) -> ProfilePreferences {
    val audio = target.preferred_audio_language != base.preferred_audio_language
    val subtitle = target.preferred_subtitle_language != base.preferred_subtitle_language
    val enabled = target.subtitles_enabled != base.subtitles_enabled
    val source = target.source_selection != base.source_selection
    val quality = target.max_quality_height != base.max_quality_height
    val font = target.subtitle_font_scale != base.subtitle_font_scale
    val text = target.subtitle_text_color != base.subtitle_text_color
    val background = target.subtitle_background_color != base.subtitle_background_color
    val edge = target.subtitle_edge_style != base.subtitle_edge_style
    val lift = target.subtitle_lift != base.subtitle_lift
    val hdr = target.hdr_preference != base.hdr_preference
    val mode = target.subtitle_mode != base.subtitle_mode
    val next = target.next_episode_button != base.next_episode_button
    val intros = target.skip_intros != base.skip_intros
    val credits = target.skip_credits != base.skip_credits
    val remembered = target.remembered_source_reuse != base.remembered_source_reuse
    val frame = target.match_frame_rate != base.match_frame_rate
    return { current ->
        current.copy(
            preferred_audio_language = if (audio) target.preferred_audio_language else current.preferred_audio_language,
            preferred_subtitle_language = if (subtitle) target.preferred_subtitle_language else current.preferred_subtitle_language,
            subtitles_enabled = if (enabled) target.subtitles_enabled else current.subtitles_enabled,
            source_selection = if (source) target.source_selection else current.source_selection,
            max_quality_height = if (quality) target.max_quality_height else current.max_quality_height,
            subtitle_font_scale = if (font) target.subtitle_font_scale else current.subtitle_font_scale,
            subtitle_text_color = if (text) target.subtitle_text_color else current.subtitle_text_color,
            subtitle_background_color = if (background) target.subtitle_background_color else current.subtitle_background_color,
            subtitle_edge_style = if (edge && current.subtitle_edge_style != null) target.subtitle_edge_style else current.subtitle_edge_style,
            subtitle_lift = if (lift && current.subtitle_lift != null) target.subtitle_lift else current.subtitle_lift,
            hdr_preference = if (hdr) target.hdr_preference else current.hdr_preference,
            subtitle_mode = if (mode) target.subtitle_mode else current.subtitle_mode,
            next_episode_button = if (next) target.next_episode_button else current.next_episode_button,
            skip_intros = if (intros) target.skip_intros else current.skip_intros,
            skip_credits = if (credits) target.skip_credits else current.skip_credits,
            remembered_source_reuse = if (remembered) target.remembered_source_reuse else current.remembered_source_reuse,
            match_frame_rate = if (frame) target.match_frame_rate else current.match_frame_rate,
        )
    }
}

internal fun ApplicationController.retryPreferenceMutation(target: MutationTarget): Boolean {
    val retry = preferenceRetries[target] ?: return false
    enqueuePreferenceWrite(target, retry.edit, retry.what, retry.ownsControllerJob)
    return true
}

private fun ApplicationController.enqueuePreferenceWrite(target: MutationTarget, edit: (ProfilePreferences) -> ProfilePreferences,
    what: String, ownsControllerJob: Boolean, follows: Boolean = false): Boolean {
    if (!follows && mutable.value.mutations.isPending(target)) return false
    val current = mutable.value.preferences ?: return false
    val profile = mutable.value.selectedProfile ?: return false
    val confirmed = preferenceConfirmed ?: current
    if (preferenceConfirmed == null) preferenceConfirmed = confirmed
    val remote = connection
    val device = local
    val optimistic = edit(current.preferences)
    preferencePending.add(PreferenceWrite(target, edit, what, ownsControllerJob, profile, remote, device))
    updateState {
        it.copy(preferences = it.preferences?.copy(preferences = optimistic), preferencesError = null,
            mutations = it.mutations.starting(target))
    }
    ensurePreferenceWorker()
    return true
}

private fun ApplicationController.ensurePreferenceWorker() {
    if (preferenceWorker?.isActive == true) return
    val task = scope.launch(start = CoroutineStart.LAZY) { runPreferenceWorker() }
    preferenceWorker = task
    task.start()
}

private suspend fun ApplicationController.runPreferenceWorker() {
    val task = currentCoroutineContext()[Job] ?: return
    var claimed = false
    try {
        while (currentCoroutineContext().isActive && preferencePending.isNotEmpty()) {
            val first = preferencePending.first()
            val batch = mutableListOf<PreferenceWrite>()
            for (write in preferencePending) {
                if (write.profile != first.profile || write.remote !== first.remote || write.device !== first.device) break
                batch.add(write)
            }
            preferencePending.subList(0, batch.size).clear()
            batch.forEach { mutationJobs[it.target] = task }
            if (!claimed && batch.any { it.ownsControllerJob }) { claimed = true; claimOperation(task) }
            val base = preferenceConfirmed ?: mutable.value.preferences
            val profile = first.profile
            if (base == null || profile == null) {
                batch.forEach { w ->
                    if (mutationJobs[w.target] === task) mutationJobs.remove(w.target)
                    updateState { it.copy(mutations = it.mutations.settled(w.target)) }
                }
                continue
            }
            val desired = batch.fold(base.preferences) { p, w -> w.edit(p) }
            try {
                val updated = try {
                    first.device?.updateProfilePreferences(profile, base.revision, desired)
                        ?: requireNotNull(first.remote).updateProfilePreferences(profile, base.revision, desired)
                } catch (error: RemoteFailure) {
                    if (!error.changedElsewhere) throw error
                    null
                }
                if (updated == null) {
                    val current = readCurrent { first.device?.profilePreferences(profile) ?: requireNotNull(first.remote).profilePreferences(profile) }
                    if (ownsProfile(profile, first.remote, first.device)) showPreferencesChangedElsewhere(batch, current)
                } else if (ownsProfile(profile, first.remote, first.device)) {
                    preferenceConfirmed = updated
                    cancelNextEpisodePreparation()
                    batch.forEach { preferenceRetries.remove(it.target); mutationRetries.remove(it.target) }
                    val remaining = preferencePending.toList()
                    val display = if (remaining.isEmpty()) updated else
                        updated.copy(preferences = remaining.fold(updated.preferences) { p, w -> w.edit(p) })
                    updateState { state ->
                        var next = state.copy(preferences = display, preferencesError = null)
                        batch.filterNot { w -> remaining.any { it.target == w.target } }
                            .forEach { w -> next = next.copy(mutations = next.mutations.settled(w.target)) }
                        next
                    }
                }
            } catch (cancelled: CancellationException) {
                if (ownsProfile(profile, first.remote, first.device)) {
                    val confirmed = preferenceConfirmed ?: base
                    val pending = preferencePending.toList()
                    val display = pending.fold(confirmed.preferences) { p, w -> w.edit(p) }
                    updateState { state ->
                        var next = state.copy(preferences = confirmed.copy(preferences = display))
                        (batch + pending).forEach { w -> next = next.copy(mutations = next.mutations.settled(w.target)) }
                        next
                    }
                    preferencePending.clear()
                    mutationJobs.values.remove(task)
                }
                throw cancelled
            } catch (error: Exception) {
                if (ownsProfile(profile, first.remote, first.device)) {
                    if (error is RemoteFailure && error.sessionExpired && first.device == null) {
                        preferencePending.clear()
                        expireSession(first.remote, null)
                    } else {
                        val confirmed = preferenceConfirmed ?: base
                        val retries = keepPreferenceRetries(batch)
                        val remaining = preferencePending.toList()
                        val display = remaining.fold(confirmed.preferences) { p, w -> w.edit(p) }
                        updateState { state ->
                            var next = state.copy(preferences = confirmed.copy(preferences = display))
                            retries.filterKeys { target -> remaining.none { it.target == target } }.forEach { (target, retry) ->
                                next = next.copy(mutations = next.mutations.failed(target,
                                    WriteFailure(couldNot(retry.what, error), failureKind(error))))
                            }
                            next
                        }
                        sayWhyInPlayer(retries)
                    }
                }
            } finally {
                batch.forEach { if (mutationJobs[it.target] === task) mutationJobs.remove(it.target) }
            }
        }
    } finally {
        if (preferenceWorker === task) preferenceWorker = null
        if (currentCoroutineContext().isActive && preferencePending.isNotEmpty()) ensurePreferenceWorker()
    }
}

private fun ApplicationController.keepPreferenceRetries(writes: List<PreferenceWrite>): Map<MutationTarget, PreferenceRetry> {
    val retries = writes.groupBy { it.target }.mapValues { (_, same) ->
        PreferenceRetry({ start -> same.fold(start) { p, w -> w.edit(p) } }, same.last().what, same.any { it.ownsControllerJob })
    }
    preferenceRetries.putAll(retries)
    return retries
}

private fun ApplicationController.showPreferencesChangedElsewhere(batch: List<PreferenceWrite>, current: PreferencesSnapshot) {
    val open = keepPreferenceRetries(batch + preferencePending)
    preferencePending.clear()
    preferenceConfirmed = current
    updateState { state ->
        open.entries.fold(state.withPreferences(current)) { next, (target, retry) ->
            val chosen = retry.edit(current.preferences) == current.preferences
            next.copy(mutations = if (chosen) next.mutations.settled(target)
                else next.mutations.failed(target, WriteFailure(SETTINGS_CHANGED, FailureKind.ChangedElsewhere)))
        }
    }
    sayWhyInPlayer(open)
}

private fun ApplicationController.sayWhyInPlayer(retries: Map<MutationTarget, PreferenceRetry>) =
    retries.filterValues { !it.ownsControllerJob }.keys.forEach(::showPlayerFailure)

internal fun preferenceTarget(target: String) = MutationTarget(MutationKind.Preference, target)

// The last good snapshot is what a refused write puts back, so no rejected value stays pinned in the row.
internal fun ApplicationState.withPreferences(snapshot: PreferencesSnapshot): ApplicationState =
    copy(preferences = snapshot.copy(preferences = snapshot.preferences.copy()))

// Not `run {}`: it cancels the controller job and sets `busy`, which must not happen while a player is open.
fun ApplicationController.rememberTrackChoice(kind: PlaybackTrackKind, language: String?) {
    val snapshot = mutable.value.preferences ?: return
    val current = snapshot.preferences
    val target = trackChoiceTarget(kind)
    dismissMutationFailure(target)
    val tag = language?.takeIf(String::isNotBlank)?.let { languageTag(it) ?: return }
    val updated = when (kind) {
        PlaybackTrackKind.Audio -> current.copy(preferred_audio_language = tag)
        PlaybackTrackKind.Subtitle -> when {
            current.subtitleMode == "foreign" -> if (tag == null) current else current.copy(preferred_subtitle_language = tag)
            tag == null -> if (current.subtitle_mode == null) current.copy(subtitles_enabled = false) else current.withSubtitleMode("never")
            else -> current.copy(preferred_subtitle_language = tag).let {
                if (it.subtitle_mode == null) it.copy(subtitles_enabled = true) else it.withSubtitleMode("always") }
        }
    }
    if (updated == current) return
    val failed = "Could not save this track choice to the profile."
    enqueuePreferenceWrite(target, preferenceChanges(updated, current), failed, ownsControllerJob = false)
}

internal const val AUDIO_LANGUAGE_TARGET = "Audio language"
internal const val SUBTITLE_LANGUAGE_TARGET = "Subtitle language"
internal const val PLAYER_SETTINGS_TARGET = "Player settings"

internal fun trackChoiceTarget(kind: PlaybackTrackKind) =
    preferenceTarget(if (kind == PlaybackTrackKind.Audio) AUDIO_LANGUAGE_TARGET else SUBTITLE_LANGUAGE_TARGET)

// Inline player settings save to the profile without closing or reopening the player, like a track choice.
fun ApplicationController.savePlaybackPreferences(preferences: ProfilePreferences) {
    val snapshot = mutable.value.preferences ?: return
    val target = preferenceTarget(PLAYER_SETTINGS_TARGET)
    dismissMutationFailure(target)
    if (preferences == snapshot.preferences) return
    enqueuePreferenceWrite(target, preferenceChanges(preferences, snapshot.preferences), SUBTITLE_SETTING_NOT_SAVED,
        ownsControllerJob = false, follows = true)
}
