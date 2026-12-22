package org.viptv.app

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPlacement.Floating
import androidx.compose.ui.window.WindowPlacement.Fullscreen
import androidx.compose.ui.window.WindowPlacement.Maximized
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class FullscreenTransitionsTest {
    private val floating = DpSize(720.dp, 450.dp)
    private val screen = DpSize(1024.dp, 768.dp)

    private inner class MacWindow(private val scope: CoroutineScope, private val compose: WindowState) : NativeFullscreen {
        lateinit var transitions: FullscreenTransitions
        override var fullscreen = false
        override var maximized = false
        var refuses = false
        var abandons = false
        var animating = false
        var animation = 600L
        val accepted = mutableListOf<Boolean>()

        override fun set(fullscreen: Boolean) {
            assertFalse(animating, "macOS drops a request, or breaks off the transition, while it animates")
            if (fullscreen != this.fullscreen) toggle()
        }

        fun toggle() {
            if (animating || refuses) return
            animating = true
            val target = !fullscreen
            accepted += target
            scope.launch {
                delay(50)
                transitions.started(target)
                fullscreen = target
                delay(100)
                compose.size = if (target) screen else floating
                compose.placement = if (target) Fullscreen else Floating
                delay(animation - 100)
                animating = false
                if (abandons) {
                    fullscreen = !target
                    compose.size = if (target) floating else screen
                } else transitions.ended(target)
            }
        }
    }

    private inner class Harness(private val test: TestScope, placement: WindowPlacement = Floating) {
        val state = WindowState(placement, position = WindowPosition(80.dp, 80.dp), size = floating)
        val transitions = FullscreenTransitions(state)
        val model = DesktopWindowPlacement(state)
        val window = MacWindow(test.backgroundScope, transitions).also { it.transitions = transitions }

        init { test.backgroundScope.launch { transitions.follow(window) }; test.runCurrent() }

        fun request(placement: WindowPlacement) { state.placement = placement; deliver() }
        fun deliver() { Snapshot.sendApplyNotifications(); test.runCurrent() }
        fun pass(millis: Long) { test.advanceTimeBy(millis); deliver() }
        fun assertRests(expected: WindowPlacement, message: String) {
            pass(5_000)
            assertFalse(window.animating, message)
            assertEquals(expected == Fullscreen, window.fullscreen, "$message: the window")
            assertEquals(expected, state.placement, "$message: the window state")
            assertEquals(expected == Fullscreen, model.fullscreen, "$message: the menu label and the player button")
            assertEquals(if (expected == Fullscreen) screen else floating, state.size, "$message: the size")
        }
    }

    private fun window(placement: WindowPlacement = Floating, body: Harness.() -> Unit) = runTest { Harness(this, placement).body() }

    @Test fun oneRequestIsOneTransition() = window {
        request(Fullscreen)
        assertRests(Fullscreen, "entered")
        request(Floating)
        assertRests(Floating, "left")
        assertEquals(listOf(true, false), window.accepted)
    }

    @Test fun leavingWhileTheWindowEntersIsAppliedWhenItHasEntered() {
        for (wait in listOf(0L, 40, 60, 140, 160, 640)) window {
            request(Fullscreen)
            pass(wait)
            assertTrue(window.animating)
            request(Floating)
            assertFalse(model.fullscreen, "the button answers at once")
            assertRests(Floating, "left ${wait}ms into the enter transition")
            assertEquals(listOf(true, false), window.accepted)
        }
    }

    @Test fun enteringWhileTheWindowLeavesIsAppliedWhenItHasLeft() {
        for (wait in listOf(0L, 40, 60, 140, 160, 640)) window {
            request(Fullscreen)
            assertRests(Fullscreen, "entered")
            request(Floating)
            pass(wait)
            assertTrue(window.animating)
            request(Fullscreen)
            assertRests(Fullscreen, "entered ${wait}ms into the exit transition")
            assertEquals(listOf(true, false, true), window.accepted)
        }
    }

    @Test fun aSlowTransitionKeepsTheRequest() = window {
        window.animation = 9_000
        request(Fullscreen)
        pass(5_000)
        request(Floating)
        pass(14_000)
        assertRests(Floating, "left after a slow enter")
        assertEquals(listOf(true, false), window.accepted)
    }

    @Test fun theGreenButtonJoinsTheSameQueue() = window {
        fun click() { transitions.toggled(); deliver() }
        click()
        assertRests(Fullscreen, "clicked at rest")
        click()
        pass(200)
        click()
        assertRests(Fullscreen, "clicked again while leaving")
        assertEquals(listOf(true, false, true), window.accepted)
    }

    @Test fun twoOppositeRequestsDuringATransitionLeaveOnlyTheLast() = window {
        request(Fullscreen)
        pass(200)
        request(Floating)
        pass(50)
        request(Fullscreen)
        assertRests(Fullscreen, "the last request was fullscreen")
        assertEquals(listOf(true), window.accepted, "the window never leaves")
        request(Floating)
        pass(200)
        request(Fullscreen)
        pass(50)
        request(Floating)
        assertRests(Floating, "the last request was floating")
        assertEquals(listOf(true, false), window.accepted)
    }

    @Test fun togglesDuringATransitionAlternateFromTheLastRequest() = window {
        val bounds = state.size to DpOffset(80.dp, 80.dp)
        repeat(3) { model.toggleFullscreen(bounds); deliver(); pass(30) }
        assertRests(Fullscreen, "three presses")
        repeat(3) { model.toggleFullscreen(bounds); deliver(); pass(100) }
        assertRests(Floating, "three more presses")
    }

    @Test fun theStateFollowsFullscreenEnteredAndLeftNatively() = window {
        window.toggle()
        pass(100)
        assertEquals(Fullscreen, state.placement, "the state changes when macOS starts")
        assertRests(Fullscreen, "entered natively")
        window.toggle()
        assertRests(Floating, "left natively")
        window.toggle()
        pass(100)
        request(Floating)
        assertRests(Floating, "a request during a native enter")
    }

    @Test fun aRefusedRequestReturnsTheStateToTheWindow() = window {
        window.refuses = true
        request(Fullscreen)
        assertTrue(model.fullscreen)
        assertRests(Floating, "macOS refused")
        window.refuses = false
        request(Fullscreen)
        assertRests(Fullscreen, "the next request works")
        window.refuses = true
        request(Floating)
        assertRests(Fullscreen, "macOS refused to leave")
    }

    @Test fun anAbandonedTransitionReturnsTheStateToTheWindow() = window {
        window.abandons = true
        request(Fullscreen)
        pass(10_000)
        window.abandons = false
        assertRests(Floating, "macOS gave up")
        request(Fullscreen)
        assertRests(Fullscreen, "the next request works")
    }

    @Test fun fullscreenReturnsToMaximized() = window(Maximized) {
        window.maximized = true
        request(Fullscreen)
        pass(5_000)
        assertEquals(Fullscreen, state.placement)
        assertEquals(Maximized, transitions.placement, "Compose is never told about fullscreen")
        request(Maximized)
        assertRests(Maximized, "left to maximized")
    }

    @Test fun zoomingAndResizingOutsideFullscreenPassThrough() = window {
        request(Maximized)
        assertEquals(Maximized, transitions.placement, "Compose applies the request")
        transitions.placement = Floating
        assertEquals(Floating, state.placement, "the window was restored natively")
        state.size = DpSize(900.dp, 560.dp)
        assertEquals(DpSize(900.dp, 560.dp), transitions.size)
        assertTrue(window.accepted.isEmpty())
    }
}
