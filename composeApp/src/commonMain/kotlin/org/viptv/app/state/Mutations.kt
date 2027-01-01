package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import org.viptv.app.components.ServerMessages
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteFailure

internal class MutationRetry(
    val optimistic: (ApplicationState) -> ApplicationState,
    val revert: (ApplicationState) -> ApplicationState,
    val message: (Exception) -> String?,
    val ownsControllerJob: Boolean,
    val changed: ChangedElsewhere?,
    val announced: Boolean,
    val announcement: ((Exception) -> String)?,
    val title: ListedTitle?,
    val onFailure: (() -> Unit)?,
    val operation: suspend () -> Unit,
)

/**
 * Runs one write for one target: [optimistic] draws the predicted result in the frame of the press,
 * a press on a target already running is dropped, and a failure puts [revert] back and keeps its reason
 * beside the control. [retryMutation] runs the same write again where that can help; a [changed] value is shown
 * first and never written over without that press. A write with no control left on screen has its failure [announced].
 * A write that puts a [title] on a list or takes it off names it, so that no older read shows it the way it was.
 */
internal fun ApplicationController.mutate(
    target: MutationTarget,
    optimistic: (ApplicationState) -> ApplicationState = { it },
    revert: (ApplicationState) -> ApplicationState = { it },
    message: (Exception) -> String? = { notDone(COULD_NOT_SAVE, it) },
    prepare: (ApplicationState) -> Unit = {},
    ownsControllerJob: Boolean = false,
    changed: ChangedElsewhere? = null,
    announced: Boolean = false,
    announcement: ((Exception) -> String)? = null,
    title: ListedTitle? = null,
    onFailure: (() -> Unit)? = null,
    operation: suspend () -> Unit,
) {
    if (mutable.value.mutations.isPending(target)) return
    // A rejected press never flips the control: its message lands beside the control instead.
    try { prepare(mutable.value) }
    catch (error: Exception) {
        updateState { it.copy(mutations = it.mutations.failed(target,
            WriteFailure(message(error) ?: "$COULD_NOT_SAVE ${ServerMessages.REQUEST_REFUSED}", FailureKind.Refused))) }
        return
    }
    val retry = MutationRetry(optimistic, revert, message, ownsControllerJob, changed, announced, announcement, title, onFailure, operation)
    mutationRetries[target] = retry
    val profile = mutable.value.selectedProfile
    val remote = connection
    val device = local
    val listChange = title?.let { beginListChange(target, it) }
    fun listed(saved: Boolean) { listChange?.let { endListChange(target, it, saved) } }
    updateState { optimistic(it).copy(mutations = it.mutations.starting(target)) }
    val task = scope.launch(start = CoroutineStart.LAZY) {
        try {
            val conflict = try { operation(); null }
                catch (error: RemoteFailure) { changed?.takeIf { error.changedElsewhere } ?: throw error }
            listed(saved = conflict == null)
            val open = conflict?.takeUnless { ownsMutation(profile, remote, device) && readCurrent(it.reread) }
            if (ownsMutation(profile, remote, device)) {
                if (open == null) {
                    mutationRetries.remove(target)
                    updateState { it.copy(mutations = it.mutations.settled(target), notice = it.notice?.takeUnless { notice -> notice.target == target }) }
                } else updateState { it.copy(mutations = it.mutations.failed(target, WriteFailure(open.words, FailureKind.ChangedElsewhere))) }
            }
        } catch (error: CancellationException) {
            listed(saved = true)
            if (ownsMutation(profile, remote, device)) updateState { it.copy(mutations = it.mutations.settled(target),
                notice = it.notice?.takeUnless { notice -> notice.target == target }) }
            throw error
        } catch (error: Exception) {
            listed(saved = false)
            if (ownsMutation(profile, remote, device)) {
                if (error is RemoteFailure && error.sessionExpired && device == null) expireSession(remote, null)
                else {
                    updateState { revert(it).copy(mutations = it.mutations.failed(target, writeFailure(error, message))) }
                    if (announced) showFailureNotice(target, announcement?.invoke(error))
                    onFailure?.invoke()
                }
            }
        } finally {
            if (mutationJobs[target] === currentCoroutineContext()[Job]) mutationJobs.remove(target)
        }
    }
    mutationJobs[target] = task
    if (ownsControllerJob) claimOperation(task)
    task.start()
}

fun ApplicationController.retryMutation(target: MutationTarget) {
    if (!mutable.value.mutations.canRetry(target)) return
    if (retryPreferenceMutation(target)) return
    val retry = mutationRetries[target] ?: return
    mutate(target, optimistic = retry.optimistic, revert = retry.revert, message = retry.message,
        ownsControllerJob = retry.ownsControllerJob, changed = retry.changed, announced = retry.announced,
        announcement = retry.announcement, title = retry.title, onFailure = retry.onFailure, operation = retry.operation)
}

fun ApplicationController.dismissMutationFailure(target: MutationTarget) = updateState {
    if (it.mutations.failure(target) == null) it else it.copy(mutations = it.mutations.settled(target))
}

/** Puts the item a write [removed] back where [before] had it, unless it is there again already. */
internal fun <T> List<T>.withBack(before: List<T>, removed: (T) -> Boolean): List<T> {
    val place = before.indexOfFirst(removed)
    return if (place < 0 || any(removed)) this else toMutableList().apply { add(minOf(place, size), before[place]) }
}

private fun writeFailure(error: Exception, message: (Exception) -> String?) =
    WriteFailure(message(error) ?: couldNot(COULD_NOT_SAVE, error), failureKind(error))

private fun ApplicationController.ownsMutation(profile: String?, remote: RemoteConnection?, device: LocalConnection?): Boolean =
    mutable.value.selectedProfile == profile && connection === remote && local === device
