package org.viptv.app.components

import org.w3c.dom.events.Event
import org.w3c.dom.events.EventTarget

// Never assign the typed on… properties: they cast the event and throw when the browser or a password manager sends a plain Event.
internal class DomListeners {
    private val removals = mutableListOf<() -> Unit>()

    fun on(target: EventTarget, type: String, handle: (Event) -> Unit) {
        target.addEventListener(type, handle)
        removals += { target.removeEventListener(type, handle) }
    }

    fun clear() {
        removals.forEach { it() }
        removals.clear()
    }
}
