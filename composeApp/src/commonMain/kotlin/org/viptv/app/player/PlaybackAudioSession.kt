package org.viptv.app.player

internal interface PlaybackAudioSessionBackend {
    fun activate()
    fun deactivate()
}

internal class PlaybackAudioSessionOwner(private val backend: PlaybackAudioSessionBackend) {
    private val holders = mutableSetOf<Any>()

    val active: Boolean get() = holders.isNotEmpty()

    fun hold(holder: Any) {
        if (!holders.add(holder)) return
        if (holders.size == 1) runCatching { backend.activate() }
    }

    fun release(holder: Any) {
        if (!holders.remove(holder)) return
        if (holders.isEmpty()) runCatching { backend.deactivate() }
    }

    fun reactivate() {
        if (holders.isNotEmpty()) runCatching { backend.activate() }
    }
}
