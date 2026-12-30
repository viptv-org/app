package org.viptv.app.state

import androidx.compose.runtime.Immutable

/** What a write changes; [MutationTarget.target] names the row, toggle, dialog or track it is keyed by. */
enum class MutationKind { MyList, LiveFavorite, Preference, Addon, SourceIntegration, Xtream, Gateway, AudioTrack, Profile, Account, LiveOrganize,
    ContinueWatching, Watched, Undo }

@Immutable
data class MutationTarget(val kind: MutationKind, val target: String)

enum class MutationPhase { Running, Failed }

@Immutable
data class PendingMutation(val phase: MutationPhase, val failure: WriteFailure? = null)

/** One entry per target, so a control draws its own pending state and a repeat press is dropped until it settles. */
@Immutable
data class PendingMutations(val entries: Map<MutationTarget, PendingMutation> = emptyMap()) {
    fun isPending(target: MutationTarget): Boolean = entries[target]?.phase == MutationPhase.Running
    fun failed(target: MutationTarget): WriteFailure? = entries[target]?.takeIf { it.phase == MutationPhase.Failed }?.failure
    fun failure(target: MutationTarget): String? = failed(target)?.reason
    fun canRetry(target: MutationTarget): Boolean = failed(target)?.canRetry == true
    fun running(kind: MutationKind): Boolean = entries.any { it.key.kind == kind && it.value.phase == MutationPhase.Running }
    internal fun keeping(running: (MutationTarget) -> Boolean) = copy(entries = entries.filterKeys(running))
    internal fun starting(target: MutationTarget) = copy(entries = entries + (target to PendingMutation(MutationPhase.Running)))
    internal fun failed(target: MutationTarget, failure: WriteFailure) = copy(entries = entries + (target to PendingMutation(MutationPhase.Failed, failure)))
    internal fun settled(target: MutationTarget) = copy(entries = entries - target)
}
