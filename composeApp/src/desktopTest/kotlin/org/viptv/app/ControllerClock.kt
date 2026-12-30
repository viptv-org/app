package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import kotlinx.coroutines.*
import kotlinx.coroutines.test.StandardTestDispatcher
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.configureTransport
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.intrinsics.*
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

@OptIn(ExperimentalCoroutinesApi::class)
internal class ControllerClock : AutoCloseable {
    private val dispatcher = StandardTestDispatcher()
    private val scheduler = dispatcher.scheduler
    private val readsAway = AtomicInteger()
    private val crashes = RecordedList<Throwable>()
    val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, crash -> crashes += crash })
    val now: Duration get() = scheduler.currentTime.milliseconds
    val timeSource: TimeSource get() = scheduler.timeSource

    fun <T> act(action: suspend () -> T): T {
        val result = scope.async { action() }
        settle()
        return result.getCompleted()
    }

    fun settle() {
        val started = TimeSource.Monotonic.markNow()
        while (true) {
            scheduler.runCurrent()
            if (readsAway.get() == 0) return
            if (started.elapsedNow() > WAIT_TIMEOUT) fail("${readsAway.get()} reads off the clock did not answer within $WAIT_TIMEOUT")
            Thread.sleep(1)
        }
    }

    fun pass(time: Duration) = step(time) { false }

    fun until(what: String = "the expected state", timeout: Duration = WAIT_TIMEOUT, condition: () -> Boolean) {
        if (!step(timeout, condition)) fail("$what did not happen within $timeout")
    }

    fun holds(time: Duration, what: String, condition: () -> Boolean) {
        if (step(time) { !condition() }) fail("$what stopped holding within $time")
    }

    fun finish() {
        do {
            settle()
            val before = scheduler.currentTime
            scheduler.advanceUntilIdle()
        } while (scheduler.currentTime != before || readsAway.get() > 0)
    }

    override fun close() {
        scope.cancel()
        if (!ended()) fail("the end of the controller's work did not happen within $WAIT_TIMEOUT")
        crashes.firstOrNull()?.let { throw AssertionError("A controller coroutine crashed during this test: $it", it) }
    }

    // Work on another thread ends in real time, however far this clock has gone.
    private fun ended(): Boolean {
        val started = TimeSource.Monotonic.markNow()
        while (!step(WAIT_TIMEOUT) { scope.coroutineContext.job.isCompleted }) {
            if (started.elapsedNow() > WAIT_TIMEOUT) return false
            Thread.sleep(1)
        }
        return true
    }

    fun waitingFor(device: LocalConnection): LocalConnection = Proxy.newProxyInstance(
        LocalConnection::class.java.classLoader, arrayOf(LocalConnection::class.java)) { proxy, method, arguments ->
        if (method.name == "equals") return@newProxyInstance proxy === arguments[0]
        val passed = arguments.orEmpty().toList()
        val caller = passed.lastOrNull() as? Continuation<*>
        if (caller == null || caller.context[ContinuationInterceptor] !== dispatcher) call(method, device, passed)
        else answered { answer -> call(method, device, passed.dropLast(1) + answer) }.startCoroutineUninterceptedOrReturn(caller.erased())
    } as LocalConnection

    fun server(reply: MockRequestHandler) = HttpClient(MockEngine) {
        engine { dispatcher = this@ControllerClock.dispatcher; addHandler(reply) }
        configureTransport()
    }

    suspend fun <T> away(read: suspend () -> T): T {
        readsAway.incrementAndGet()
        try { return read() } finally { readsAway.decrementAndGet() }
    }

    // The answer must come back to this lambda: a caller resumed directly by the engine would go on running on the engine's thread.
    private fun answered(ask: (Continuation<Any?>) -> Any?): suspend () -> Any? = { away { suspendCoroutineUninterceptedOrReturn(ask) } }

    private fun call(method: Method, device: LocalConnection, arguments: List<Any?>): Any? =
        try { method.invoke(device, *arguments.toTypedArray()) } catch (failure: InvocationTargetException) { throw failure.targetException }

    @Suppress("UNCHECKED_CAST")
    private fun Continuation<*>.erased() = this as Continuation<Any?>

    private inline fun step(time: Duration, done: () -> Boolean): Boolean {
        val end = scheduler.currentTime + time.inWholeMilliseconds
        settle()
        while (!done()) {
            if (scheduler.currentTime >= end) return false
            scheduler.advanceTimeBy(1.milliseconds)
            settle()
        }
        return true
    }
}
