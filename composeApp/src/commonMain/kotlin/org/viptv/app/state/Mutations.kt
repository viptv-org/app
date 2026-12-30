package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.viptv.app.components.ServerMessages
import org.viptv.app.connection.RemoteFailure

internal class MutationRetry(
    val optimistic: (ApplicationState) -> ApplicationState,
    val revert: (ApplicationState) -> ApplicationState,
    val message: (Exception) -> String?,
    val changed: ChangedElsewhere?,
    val announced: Boolean,
    val announcement: ((Exception) -> String)?,
    val title: ListedTitle?,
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
    changed: ChangedElsewhere? = null,
    announced: Boolean = false,
    announcement: ((Exception) -> String)? = null,
    title: ListedTitle? = null,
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
    val retry = MutationRetry(optimistic, revert, message, changed, announced, announcement, title, operation)
    mutationRetries[target] = retry
    val session = sessionOwner()
    val page = shownPage()
    val previous = mutationJobs[target]
    val listChange = title?.let { beginListChange(target, it) }
    fun listed(saved: Boolean) { listChange?.let { endListChange(target, it, saved) } }
    updateState { optimistic(it).copy(mutations = it.mutations.starting(target)) }
    val write = RunningWrite(target.kind, target)
    val task = scope.launch(write, CoroutineStart.LAZY) {
        try {
            previous?.join()
            val conflict = try { operation(); null }
                catch (error: RemoteFailure) { changed?.takeIf { error.changedElsewhere } ?: throw error }
            listed(saved = conflict == null)
            val open = conflict?.takeUnless { owns(session) && readCurrent(it.reread) }
            if (open == null) {
                if (mutationJobs[target] === currentCoroutineContext()[Job]) mutationRetries.remove(target)
                updateSession(session) { it.settled(target) }
            } else updateSession(session) { it.copy(mutations = it.mutations.failed(target, WriteFailure(open.words, FailureKind.ChangedElsewhere))) }
        } catch (error: Exception) {
            val cancelled = !currentCoroutineContext().isActive
            // A follow-up read that was replaced says nothing about the write before it.
            if (cancelled || error is CancellationException && error !is TimeoutCancellationException) {
                listed(saved = !cancelled)
                updateSession(session) { (if (cancelled) revert(it) else it).settled(target) }
                currentCoroutineContext().ensureActive()
                throw error
            }
            listed(saved = false)
            if (error is RemoteFailure && error.sessionExpired && session.local == null && owns(session)) expireSession(session.remote, null)
            else {
                updateSession(session) { revert(it).copy(mutations = it.mutations.failed(target, writeFailure(error, message))) }
                if (owns(session)) {
                    if (announced) showFailureNotice(target, announcement?.invoke(error))
                    else if (shownPage() != page) showPlayerFailure(target, announcement?.invoke(error))
                }
            }
        } finally {
            if (mutationJobs[target] === currentCoroutineContext()[Job]) mutationJobs.remove(target)
        }
    }
    mutationJobs[target] = task
    writes.begin(write, task)
    task.start()
}

fun ApplicationController.retryMutation(target: MutationTarget) {
    if (!mutable.value.mutations.canRetry(target)) return
    if (retryPreferenceMutation(target)) return
    val retry = mutationRetries[target] ?: return
    mutate(target, optimistic = retry.optimistic, revert = retry.revert, message = retry.message,
        changed = retry.changed, announced = retry.announced,
        announcement = retry.announcement, title = retry.title, operation = retry.operation)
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

private fun ApplicationState.settled(target: MutationTarget) =
    copy(mutations = mutations.settled(target), notice = notice?.takeUnless { it.target == target })
