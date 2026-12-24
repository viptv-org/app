package org.viptv.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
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
}
