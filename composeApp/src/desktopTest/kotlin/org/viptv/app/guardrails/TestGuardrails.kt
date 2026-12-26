package org.viptv.app.guardrails

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.debug.CoroutineInfo
import kotlinx.coroutines.debug.DebugProbes
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.support.descriptor.MethodSource
import org.junit.platform.launcher.TestExecutionListener
import org.junit.platform.launcher.TestIdentifier
import org.junit.platform.launcher.TestPlan
import org.viptv.app.RuleHandledCrashes
import org.viptv.app.connection.leaveDeviceUnread
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class TestTimeout(val seconds: Long)

@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class RealPlayerTest

private const val LEAK_FRAME_PREFIX = "org.viptv.app.state."

@OptIn(ExperimentalCoroutinesApi::class)
class TestGuardrails : TestExecutionListener {
    private val defaultTimeoutSeconds = System.getProperty("viptv.testTimeoutSeconds")?.toLongOrNull() ?: 0L
    private val reportDirectory = System.getProperty("viptv.testGuardrailReports")?.let(::File)
    private val leakCheck = System.getProperty("viptv.testLeakCheck") == "true"
    private val graceSeconds = 20L
    private val watchdog = Executors.newSingleThreadScheduledExecutor { Thread(it, "viptv-test-watchdog").apply { isDaemon = true } }
    private val consecutiveTimeouts = AtomicInteger()
    private val reportedCoroutines = Collections.synchronizedMap(WeakHashMap<Any, Unit>())
    @Volatile private var pending: ScheduledFuture<*>? = null
    @Volatile private var running: TestIdentifier? = null
    @Volatile private var timedOut = false
    @Volatile private var currentTest: String? = null
    @Volatile private var lastFinishedTest: String? = null
    private val crashes = Collections.synchronizedMap(LinkedHashMap<String, MutableList<Crash>>())
    private var previousUncaughtHandler: Thread.UncaughtExceptionHandler? = null

    private class Crash(val thread: Thread, val throwable: Throwable)

    override fun testPlanExecutionStarted(testPlan: TestPlan) {
        leaveDeviceUnread()
        if (leakCheck && !DebugProbes.isInstalled) {
            DebugProbes.enableCreationStackTraces = false
            DebugProbes.sanitizeStackTraces = false
            DebugProbes.install()
        }
        // kotlinx-coroutines-test otherwise replays an earlier test's uncaught coroutine exception as the next runTest's failure.
        Class.forName("kotlinx.coroutines.test.TestScopeKt")
            .getMethod("setCatchNonTestRelatedExceptions", java.lang.Boolean.TYPE)
            .invoke(null, false)
        previousUncaughtHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            if (!RuleHandledCrashes.contains(throwable)) {
                (currentTest ?: lastFinishedTest)?.let { name ->
                    synchronized(crashes) { crashes.getOrPut(name) { mutableListOf() } += Crash(thread, throwable) }
                }
            }
            previousUncaughtHandler?.uncaughtException(thread, throwable)
        }
    }

    override fun testPlanExecutionFinished(testPlan: TestPlan) {
        Thread.setDefaultUncaughtExceptionHandler(previousUncaughtHandler)
        previousUncaughtHandler = null
        val names = synchronized(crashes) { crashes.keys.toList() }
        names.forEach(::reportCrashes)
    }

    override fun executionStarted(identifier: TestIdentifier) {
        val method = identifier.method() ?: return
        timedOut = false
        running = identifier
        currentTest = identifier.testName(method)
        val seconds = timeoutSeconds(method)
        if (seconds <= 0) return
        val testThread = Thread.currentThread()
        pending = watchdog.schedule({ timeOut(identifier, method, testThread, seconds) }, seconds, TimeUnit.SECONDS)
    }

    override fun executionFinished(identifier: TestIdentifier, result: TestExecutionResult) {
        val method = identifier.method() ?: return
        pending?.cancel(false)
        pending = null
        running = null
        if (!timedOut) consecutiveTimeouts.set(0)
        val name = identifier.testName(method)
        if (leakCheck) checkLeaks(name)
        reportCrashes(name)
        lastFinishedTest = name
        currentTest = null
    }

    private fun timeoutSeconds(method: MethodSource): Long {
        val owner = runCatching { method.javaClass }.getOrNull()
        val annotated = owner?.let { type -> type.methods.firstOrNull { it.name == method.methodName }?.getAnnotation(TestTimeout::class.java) }
            ?: owner?.getAnnotation(TestTimeout::class.java)
        return annotated?.seconds ?: defaultTimeoutSeconds
    }

    private fun timeOut(identifier: TestIdentifier, method: MethodSource, testThread: Thread, seconds: Long) {
        timedOut = true
        val name = identifier.testName(method)
        report("timeouts", name, buildString {
            appendLine("TEST TIMEOUT: $name ran longer than $seconds s (${identifier.displayName}); interrupting it.")
            appendLine()
            append(threadDump(testThread))
            if (DebugProbes.isInstalled) append(coroutineDump())
        })
        testThread.interrupt()
        Thread.getAllStackTraces().keys.filter { it.name.startsWith("AWT-EventQueue") }.forEach(Thread::interrupt)
        val repeated = consecutiveTimeouts.incrementAndGet() >= 3
        watchdog.schedule({
            if (running !== identifier && !repeated) return@schedule
            report("timeouts", "$name.halt", "TEST TIMEOUT: $name did not stop ${graceSeconds} s after its interrupt; halting the test JVM.\n\n${threadDump(testThread)}")
            System.err.flush()
            Runtime.getRuntime().halt(70)
        }, if (repeated) 0 else graceSeconds, TimeUnit.SECONDS)
    }

    private fun reportCrashes(name: String) {
        val found = synchronized(crashes) { crashes.remove(name) } ?: return
        report("crashes", name, buildString {
            appendLine("UNCAUGHT EXCEPTION: $name had ${found.size} uncaught exception(s) during its test.")
            found.forEach { crash ->
                appendLine()
                appendLine("on thread \"${crash.thread.name}\"")
                appendLine(crash.throwable.stackTraceToString())
            }
        })
    }

    private fun checkLeaks(name: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        var leaked = controllerChildren()
        while (leaked.isNotEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(50)
            leaked = controllerChildren()
        }
        leaked.forEach { reportedCoroutines[it.job ?: it.context] = Unit }
        if (leaked.isEmpty()) return
        report("leaks", name, buildString {
            appendLine("COROUTINE LEAK: $name left ${leaked.size} ApplicationController coroutine(s) active after it finished.")
            appendLine("Cancel the controller's scope (or use the test's own scope) before the test returns.")
            appendLine("A child launched later by an earlier test's leaked controller is reported here too: check the stack's launch site.")
            leaked.forEach { info ->
                appendLine()
                appendLine("${info.job ?: info.context} ${info.state}")
                info.lastObservedStackTrace().forEach { appendLine("\tat $it") }
            }
        })
    }

    private fun controllerChildren(): List<CoroutineInfo> = DebugProbes.dumpCoroutinesInfo().filter { info ->
        (info.job?.isActive ?: true) && (info.job ?: info.context) !in reportedCoroutines &&
            info.lastObservedStackTrace().any { it.className.startsWith(LEAK_FRAME_PREFIX) }
    }

    private fun report(kind: String, name: String, text: String) {
        System.err.println(text)
        val directory = reportDirectory?.resolve(kind) ?: return
        directory.mkdirs()
        directory.resolve("${name.replace('/', '_')}.txt").writeText(text)
    }

    private fun threadDump(first: Thread) = buildString {
        Thread.getAllStackTraces().entries.sortedWith(compareBy({ it.key != first }, { it.key.name })).forEach { (thread, frames) ->
            appendLine("\"${thread.name}\" ${if (thread.isDaemon) "daemon " else ""}${thread.state}")
            frames.forEach { appendLine("\tat $it") }
            appendLine()
        }
    }

    private fun coroutineDump(): String {
        val bytes = ByteArrayOutputStream()
        PrintStream(bytes).use { DebugProbes.dumpCoroutines(it) }
        return bytes.toString()
    }

    private fun TestIdentifier.testName(method: MethodSource) = "${method.className}.$legacyReportingName"

    private fun TestIdentifier.method(): MethodSource? = if (isTest) source.orElse(null) as? MethodSource else null
}

private val MethodSource.javaClass: Class<*> get() = Class.forName(className, false, TestGuardrails::class.java.classLoader)
