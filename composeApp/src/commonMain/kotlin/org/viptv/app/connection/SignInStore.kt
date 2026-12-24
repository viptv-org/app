package org.viptv.app.connection

internal class SignInStore(private val vault: RemoteSessionStore) : RemoteSessionStore by vault {
    private var session: SavedRemoteSession? = null
    internal var waiting = true
        private set

    override suspend fun <T> withSessionLock(block: suspend () -> T): T = if (waiting) block() else vault.withSessionLock(block)

    override suspend fun read(): SavedRemoteSession? = if (waiting) session else vault.read()

    override suspend fun savedConnection(): SavedConnection =
        if (waiting) session?.let { SavedConnection.Remote(it) } ?: SavedConnection.None else vault.savedConnection()

    override suspend fun save(session: SavedRemoteSession) { if (waiting) this.session = session else vault.save(session) }

    override suspend fun clear() { if (waiting) session = null else vault.clear() }

    suspend fun commit() {
        do {
            val saved = session
            if (saved == null) vault.clear() else vault.save(saved)
        } while (session !== saved)
        waiting = false
    }
}
