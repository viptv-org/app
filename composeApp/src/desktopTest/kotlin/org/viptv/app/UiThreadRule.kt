package org.viptv.app

import java.awt.EventQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

internal fun requireUiThread() = check(EventQueue.isDispatchThread()) { "render scenes from a test with UiThreadRule" }

// A scene's own coroutines must resume on the Swing event thread; on the default Unconfined context a scroll timeout resumes on the timer thread.
internal object UiSceneDispatcher : CoroutineDispatcher() {
    override fun isDispatchNeeded(context: CoroutineContext) = !EventQueue.isDispatchThread()
    override fun dispatch(context: CoroutineContext, block: Runnable) { EventQueue.invokeLater(block) }
}

// Compose posts layout callbacks to the Swing event thread ~16 ms later; a worker thread driving the same scene corrupts its RectList.
class UiThreadRule : TestRule {
    override fun apply(base: Statement, description: Description) = object : Statement() {
        override fun evaluate() {
            // Compose stops a scene whose coroutine throws and keeps drawing its last frame, so the test would fail on something else or not at all.
            val uncaught = CopyOnWriteArrayList<Throwable>()
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                uncaught += throwable
                previous?.uncaughtException(thread, throwable)
            }
            val failure = try {
                evaluateOnEventThread(base)
                null
            } catch (t: Throwable) {
                t
            } finally {
                Thread.setDefaultUncaughtExceptionHandler(previous)
            }
            val crash = uncaught.firstOrNull()
            if (crash == null) failure?.let { throw it } else throw AssertionError("A coroutine crashed during this test: $crash", crash).apply {
                (uncaught.drop(1) + listOfNotNull(failure)).forEach(::addSuppressed)
            }
        }

        private fun evaluateOnEventThread(base: Statement) {
            if (EventQueue.isDispatchThread()) {
                base.evaluate()
                return
            }
            var failure: Throwable? = null
            EventQueue.invokeAndWait { try { base.evaluate() } catch (t: Throwable) { failure = t } }
            EventQueue.invokeAndWait {}
            failure?.let { throw it }
        }
    }
}
