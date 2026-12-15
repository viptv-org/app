package org.viptv.app

import kotlinx.coroutines.*
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.SourceGroups
import org.viptv.app.state.BestMatchClock
import org.viptv.engine.wire.SourceCandidate
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.*

class BestMatchClockConcurrencyTest {
    private val row = SourceCandidate("a", "addon:a", "Source a", quality_height = 1080)
    private val ranked = RankedSources(listOf(row), SourceGroups.of(listOf(row.id), row.id), bestMatchFullyMatches = true)

    @Test
    fun cancellingWhileTimersAreScheduledFromAnotherThreadNeverThrows() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val clock = BestMatchClock()
            clock.observe(ranked)
            val timers = BestMatchClock.Timers(scope, graceMillis = 60_000, capMillis = 120_000) {}
            val failure = AtomicReference<Throwable?>()
            val scheduling = AtomicBoolean(true)
            val start = CyclicBarrier(2)
            val scheduler = thread {
                start.await()
                runCatching { repeat(30_000) { clock.arm(timers) } }.onFailure { failure.compareAndSet(null, it) }
                scheduling.set(false)
            }
            val canceller = thread {
                start.await()
                runCatching { while (scheduling.get() && failure.get() == null) { Thread.sleep(0, 200_000); clock.cancel() } }
                    .onFailure { failure.compareAndSet(null, it) }
            }
            scheduler.join()
            canceller.join()
            failure.get()?.let { throw AssertionError("BestMatchClock raced across threads", it) }
            clock.cancel()
            assertTrue(scope.coroutineContext[Job]!!.children.none { it.isActive })
        } finally {
            scope.cancel()
        }
    }
}
