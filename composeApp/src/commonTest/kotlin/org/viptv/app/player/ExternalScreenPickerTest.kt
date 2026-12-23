package org.viptv.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal class FakeReceiverSearch(override var found: Boolean = false) : ReceiverSearch {
    private var changed: (() -> Unit)? = null
    var starts = 0
    val running get() = changed != null
    override fun start(changed: () -> Unit) { this.changed = changed; starts++ }
    override fun stop() { changed = null }
    fun find(found: Boolean) { this.found = found; changed?.invoke() }
}

class ExternalScreenPickerTest {
    private val search = FakeReceiverSearch()
    private val picker = ExternalScreenPicker(search) { _, _, _ -> }

    @Test fun itSearchesOnlyWhileTheControlsAreOnScreenInTheForeground() {
        assertFalse(search.running)
        picker.controls(true)
        assertTrue(search.running)
        picker.background(true)
        assertFalse(search.running)
        picker.controls(false)
        picker.background(false)
        assertFalse(search.running)
        picker.controls(true)
        assertTrue(search.running)
        picker.controls(false)
        assertFalse(search.running)
    }

    @Test fun repeatedReportsDoNotRestartTheSearch() {
        repeat(3) { picker.controls(true) }
        picker.background(false)
        assertEquals(1, search.starts)
    }

    @Test fun theButtonFollowsTheReceiversAndKeepsTheLastAnswerBetweenSearches() {
        picker.controls(true)
        assertFalse(picker.offered)
        search.find(true)
        assertTrue(picker.offered)
        picker.controls(false)
        assertTrue(picker.offered)
        picker.controls(true)
        assertTrue(picker.offered)
        search.find(false)
        assertFalse(picker.offered)
    }

    @Test fun aReceiverThatIsAlreadyKnownIsOfferedAtOnce() {
        search.found = true
        picker.controls(true)
        assertTrue(picker.offered)
    }

    @Test fun closingThePlayerForgetsTheReceiversAndTheOpenPicker() {
        picker.controls(true)
        search.find(true)
        picker.choosing = true
        picker.leave()
        assertFalse(search.running)
        assertFalse(picker.offered)
        assertFalse(picker.choosing)
    }

    @Test fun leavingTheAppEndsTheChoice() {
        picker.controls(true)
        picker.choosing = true
        picker.background(true)
        assertFalse(picker.choosing)
    }
}
