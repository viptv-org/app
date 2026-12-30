package org.viptv.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.test.*

class ControllerClockCrashTest {
    @Test fun aCoroutineThatCrashesFailsTheTestThatStartedIt() {
        val clock = ControllerClock()
        clock.act { clock.scope.launch { error("nobody caught this") } }
        assertTrue("nobody caught this" in assertFailsWith<AssertionError> { clock.close() }.message.orEmpty())
    }

    @Test fun aCancelledCoroutineIsNotACrash() {
        val clock = ControllerClock()
        clock.act { clock.scope.launch { throw CancellationException("left the page") } }
        clock.close()
    }

    @Test fun workOnAnotherThreadMayEndAfterTheClockRanOut() {
        val clock = ControllerClock()
        clock.act { clock.scope.launch { withContext(NonCancellable + Dispatchers.Default) {
            while (clock.now < WAIT_TIMEOUT) Thread.sleep(1)
            Thread.sleep(100)
        } } }
        clock.close()
    }
}
