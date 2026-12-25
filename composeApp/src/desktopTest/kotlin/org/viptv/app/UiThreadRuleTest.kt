package org.viptv.app

import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import org.junit.Rule
import org.junit.runner.Description
import org.junit.runners.model.Statement

class UiThreadRuleTest {
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun aSceneThatDiesFailsATestThatWouldHavePassed() {
        val failure = assertFailsWith<AssertionError> { underTheRule { renderACrashingScene() } }
        assertEquals("the page crashed", failure.cause?.message)
    }

    @Test fun aSceneThatDiesIsTheCauseOfTheFailureItLedTo() {
        val later = AssertionError("the page did not change")
        val failure = assertFailsWith<AssertionError> { underTheRule { renderACrashingScene(); throw later } }
        assertEquals("the page crashed", failure.cause?.message)
        assertSame(later, failure.suppressed.single())
    }

    @Test fun aFailureWithoutACrashIsReportedAsItIs() {
        val own = AssertionError("the page did not change")
        assertSame(own, assertFailsWith<AssertionError> { underTheRule { throw own } })
    }

    @Test fun aCrashTheRuleConsumesDoesNotFailTheNextRunTest() {
        runTest { }
        assertFailsWith<AssertionError> { underTheRule { renderACrashingScene() } }
        runTest { }
    }

    private fun renderACrashingScene() {
        requireUiThread()
        val scene = uiScene(10, 10) { LaunchedEffect(Unit) { throw IllegalStateException("the page crashed") } }
        try { repeat(2) { scene.renderFrame(it * FRAME_NANOS) } } finally { scene.close() }
    }

    private fun underTheRule(body: () -> Unit) {
        val statement = object : Statement() { override fun evaluate() = body() }
        UiThreadRule().apply(statement, Description.EMPTY).evaluate()
    }
}
