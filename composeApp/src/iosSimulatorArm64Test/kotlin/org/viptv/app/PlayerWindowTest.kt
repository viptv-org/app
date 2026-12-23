package org.viptv.app

import kotlin.test.*

class PlayerWindowTest {
    @AfterTest fun reset() {
        PlayerWindow.fullScreen = false
        PlayerWindow.follow { }
    }

    @Test fun theShellHearsTheCurrentStateAndEveryChangeOnce() {
        val heard = mutableListOf<Boolean>()
        PlayerWindow.follow { heard += it }
        repeat(2) { PlayerWindow.fullScreen = true }
        PlayerWindow.fullScreen = false
        assertEquals(listOf(false, true, false), heard)
    }
}
