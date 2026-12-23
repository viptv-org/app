package org.viptv.app

/** The Swift shell hides the system bars while the player is open. */
object PlayerWindow {
    private var shell: (Boolean) -> Unit = {}

    internal var fullScreen = false
        set(value) {
            if (field == value) return
            field = value
            shell(value)
        }

    fun follow(changed: (Boolean) -> Unit) {
        shell = changed
        changed(fullScreen)
    }
}
