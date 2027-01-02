package org.viptv.app.player

import kotlinx.coroutines.flow.StateFlow

internal class SharedMediaSession(private val create: () -> DesktopMediaSession) {
    private var session: DesktopMediaSession? = null
    private val users = mutableListOf<User>()

    @Synchronized fun join(): DesktopMediaSession = User(session ?: create().also { session = it }).also { users += it }

    private inner class User(private val shared: DesktopMediaSession) : DesktopMediaSession {
        private var spoken: Pair<MediaSessionState?, DesktopMediaCallbacks>? = null
        private var art: Pair<MediaSessionArtwork?, ByteArray?>? = null
        override val available: StateFlow<Boolean> get() = shared.available
        private val speaks get() = users.lastOrNull() === this

        override fun update(state: MediaSessionState?, callbacks: DesktopMediaCallbacks) = synchronized(this@SharedMediaSession) {
            spoken = state to callbacks
            if (speaks) shared.update(state, callbacks)
        }

        override fun setArtwork(artwork: MediaSessionArtwork?, bytes: ByteArray?) = synchronized(this@SharedMediaSession) {
            art = artwork to bytes
            if (speaks) shared.setArtwork(artwork, bytes)
        }

        override fun release() = synchronized(this@SharedMediaSession) {
            val spoke = speaks
            if (!users.remove(this)) return@synchronized
            val next = users.lastOrNull()
            if (next == null) { session = null; shared.release() } else if (spoke) next.repeat()
        }

        private fun repeat() {
            art?.let { (artwork, bytes) -> shared.setArtwork(artwork, bytes) }
            spoken?.let { (state, callbacks) -> shared.update(state, callbacks) }
        }
    }
}
