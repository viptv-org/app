package org.viptv.app.images

import coil3.Extras
import coil3.ImageLoader
import coil3.Uri
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.getExtra
import coil3.request.ImageRequest
import coil3.request.Options
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal enum class ImagePriority { Hero, Visible, Prefetch }

private val priorityKey = Extras.Key(default = ImagePriority.Visible)

internal fun ImageRequest.Builder.priority(priority: ImagePriority): ImageRequest.Builder =
    apply { extras[priorityKey] = priority }

internal val Options.imagePriority: ImagePriority get() = getExtra(priorityKey)

internal class ImageFetchGate(
    private val slots: Int = 6,
    private val heroReserve: Int = 1,
    private val heroHeadStart: Duration = 400.milliseconds,
) {
    private class Waiter {
        val turn = CompletableDeferred<Unit>()
        var heroWaived = false
    }

    private val lock = Mutex()
    private val waiting = Array(ImagePriority.entries.size) { ArrayDeque<Waiter>() }
    private var running = 0
    private var heroes = 0

    suspend fun <T> withSlot(priority: ImagePriority, block: suspend () -> T): T {
        val waiter = lock.withLock {
            if (running < limit(priority) && (priority == ImagePriority.Hero || heroes == 0)) {
                start(priority)
                null
            } else Waiter().also { waiting[priority.ordinal].addLast(it) }
        }
        if (waiter != null) awaitSlot(priority, waiter)
        try {
            currentCoroutineContext().ensureActive()
            return block()
        } finally {
            withContext(NonCancellable) { lock.withLock { finish(priority) } }
        }
    }

    private suspend fun awaitSlot(priority: ImagePriority, waiter: Waiter) {
        try {
            if (priority != ImagePriority.Hero && withTimeoutOrNull(heroHeadStart) { waiter.turn.await() } == null) {
                lock.withLock { waiter.heroWaived = true; dispatch() }
            }
            waiter.turn.await()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                lock.withLock {
                    if (waiting[priority.ordinal].remove(waiter)) dispatch() else finish(priority)
                }
            }
            throw cancelled
        }
    }

    private fun limit(priority: ImagePriority) = if (priority == ImagePriority.Hero) slots else slots - heroReserve

    private fun start(priority: ImagePriority) {
        running++
        if (priority == ImagePriority.Hero) heroes++
    }

    private fun finish(priority: ImagePriority) {
        running--
        if (priority == ImagePriority.Hero) heroes--
        dispatch()
    }

    private fun dispatch() {
        for (priority in ImagePriority.entries) {
            val queue = waiting[priority.ordinal]
            while (queue.isNotEmpty()) {
                if (running >= limit(priority)) return
                val index = if (priority == ImagePriority.Hero || heroes == 0) 0 else queue.indexOfFirst { it.heroWaived }
                if (index < 0) return
                val waiter = queue.removeAt(index)
                start(priority)
                waiter.turn.complete(Unit)
            }
        }
    }
}

internal class GatedFetcherFactory(
    private val gate: ImageFetchGate,
    private val network: (ImagePriority) -> Fetcher.Factory<Uri>,
) : Fetcher.Factory<Uri> {
    override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
        val priority = options.imagePriority
        val fetcher = network(priority).create(data, options, imageLoader) ?: return null
        return object : Fetcher {
            override suspend fun fetch(): FetchResult? = gate.withSlot(priority) { fetcher.fetch() }
        }
    }
}
