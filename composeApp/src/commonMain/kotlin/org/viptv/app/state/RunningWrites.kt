package org.viptv.app.state

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteFailure
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal data class SessionOwner(val remote: RemoteConnection?, val local: LocalConnection?, val profile: String?)

internal fun ApplicationController.sessionOwner() = SessionOwner(connection, local, mutable.value.selectedProfile)

internal fun ApplicationController.owns(session: SessionOwner) = sessionOwner() == session

/** A session left by changing servers is kept: its writes end in what the viewer comes back to. */
internal fun ApplicationController.updateSession(session: SessionOwner, change: (ApplicationState) -> ApplicationState) {
    if (owns(session)) updateState(change) else heldSession.value?.update(session, change)
}

internal fun ApplicationController.stateOf(session: SessionOwner): ApplicationState? =
    if (owns(session)) mutable.value else heldSession.value?.takeIf { it.holds(session) }?.state

internal data class ShownPage(val screen: Screen, private val navigation: Long)

internal fun ApplicationController.shownPage() = ShownPage(mutable.value.screen, navigationGeneration)

internal class RunningWrite(val kind: MutationKind, val target: MutationTarget? = null) : AbstractCoroutineContextElement(RunningWrite) {
    companion object Key : CoroutineContext.Key<RunningWrite>
}

/** The writes on their way to the host. A page change ends what its page reads, never one of these. */
internal class RunningWrites {
    private val gate = SynchronizedObject()
    private val running = mutableMapOf<RunningWrite, Job>()
    private val landed = mutableMapOf<MutationKind, Int>()

    fun begin(write: RunningWrite, job: Job) {
        synchronized(gate) { running[write] = job }
        job.invokeOnCompletion { synchronized(gate) { running -= write }; land(write.kind) }
    }

    fun land(kind: MutationKind) = synchronized(gate) { landed[kind] = (landed[kind] ?: 0) + 1 }
    fun landed(kind: MutationKind) = synchronized(gate) { landed[kind] ?: 0 }
    fun jobs(of: (RunningWrite) -> Boolean) = synchronized(gate) { running.filterKeys(of).values.toList() }
}

/** What the host answers, asked again when a write of this [kind] reached it meanwhile. */
internal suspend fun <T> ApplicationController.readBesideWrites(kind: MutationKind, read: suspend () -> T): T {
    if (currentCoroutineContext()[RunningWrite]?.kind == kind) writes.land(kind)
    while (true) {
        val known = writes.landed(kind)
        val result = read()
        if (writes.landed(kind) == known) return result
    }
}

/** What a read shows of a write still on its way: the result the viewer's press drew, except for the [own] write that reads. */
internal fun ApplicationController.withRunning(kind: MutationKind, own: RunningWrite?, state: ApplicationState): ApplicationState =
    state.mutations.entries.filter { (target, entry) -> target.kind == kind && target != own?.target && entry.phase == MutationPhase.Running }
        .keys.fold(state) { drawn, target -> mutationRetries[target]?.optimistic?.invoke(drawn) ?: drawn }

internal suspend fun ApplicationController.joinWrites(vararg kinds: MutationKind) {
    val own = currentCoroutineContext()[RunningWrite]
    writes.jobs { it !== own && it.kind in kinds }.joinAll()
}

/** Before the session or its profile changes: what the viewer pressed reaches the host first, unless that takes too long. */
internal suspend fun ApplicationController.finishWrites(limitMillis: Long) {
    val own = currentCoroutineContext()[RunningWrite]
    val others = writes.jobs { it !== own }
    withTimeoutOrNull(limitMillis) { others.joinAll() }
    others.forEach { it.cancel() }
}

/** Sends a [write] from a page's own operation: leaving the page gives up its answer, and a failure is then a notice that says [failed]. */
internal suspend fun <T> ApplicationController.send(kind: MutationKind, failed: String, write: suspend () -> T): T {
    val session = sessionOwner()
    val page = shownPage()
    val asking = currentCoroutineContext()[Job]
    val running = RunningWrite(kind)
    val task = scope.async(running, CoroutineStart.LAZY) {
        try { Result.success(write()) }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (!owns(session) || asking?.isActive != false && shownPage() == page) return@async Result.failure(error)
            if (error is RemoteFailure && error.sessionExpired && session.local == null) expireSession(session.remote, null)
            else showNotice(couldNot(failed, error))
            Result.failure(CancellationException("The page that asked was left."))
        }
    }
    writes.begin(running, task)
    return task.await().getOrThrow()
}
