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
    private class Waiter(val priority: ImagePriority, val order: Long) {
        val turn = CompletableDeferred<Unit>()
        var heroWaived = false
    }

    private val lock = Mutex()
    private val waiting = mutableListOf<Waiter>()
    private val running = IntArray(ImagePriority.entries.size)
    private var nextOrder = 0L

    suspend fun <T> withSlot(priority: ImagePriority, block: suspend () -> T): T {
        val waiter = lock.withLock { Waiter(priority, nextOrder++).also { waiting += it; dispatch() } }
        try {
            if (priority != ImagePriority.Hero && withTimeoutOrNull(heroHeadStart) { waiter.turn.await() } == null) {
                lock.withLock { waiter.heroWaived = true; dispatch() }
            }
            waiter.turn.await()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { lock.withLock { if (!waiting.remove(waiter)) finish(priority) } }
            throw cancelled
        }
        try {
            return block()
        } finally {
            withContext(NonCancellable) { lock.withLock { finish(priority) } }
        }
    }

    private fun finish(priority: ImagePriority) {
        running[priority.ordinal]--
        dispatch()
    }

    private fun dispatch() {
        var visibleBlocked = false
        for (waiter in waiting.sortedWith(compareBy({ it.priority }, { it.order }))) {
            val busy = running.sum()
            val heroes = running[ImagePriority.Hero.ordinal] + waiting.count { it.priority == ImagePriority.Hero }
            val clearOfHero = waiter.heroWaived || heroes == 0
            val allowed = when (waiter.priority) {
                ImagePriority.Hero -> busy < slots
                ImagePriority.Visible -> busy < slots - heroReserve && clearOfHero
                ImagePriority.Prefetch -> !visibleBlocked && busy < slots - heroReserve && clearOfHero
            }
            if (allowed) {
                waiting.remove(waiter)
                running[waiter.priority.ordinal]++
                waiter.turn.complete(Unit)
            } else if (waiter.priority == ImagePriority.Visible) {
                visibleBlocked = true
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
