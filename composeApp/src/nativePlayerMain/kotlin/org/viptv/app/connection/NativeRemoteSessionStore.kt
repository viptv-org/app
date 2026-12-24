package org.viptv.app.connection

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import uniffi.viptv_core.SecretStore

private const val SESSION_KEY = "remote-session-v1"
private const val LOCAL_CONNECTION = "local-mode-v1"
private const val NAVIGATION_KEY = "navigation-v1"
private const val RECENT_SEARCHES_KEY = "recent-searches-v1"
private const val LAST_PROFILE_KEY = "last-profile-v1"
private const val MEMORY_SERVER_KEY = "memory-server-v1"
private const val KIDS_LAST_KEY = "kids-profile-last-v1"
private val vaultCodec = Json { ignoreUnknownKeys = true; encodeDefaults = true }

internal interface SessionPreferenceStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
}

internal class NativeRemoteSessionStore(
    private val remembersNavigation: Boolean = false,
    private val preferencesFactory: (() -> SessionPreferenceStore)? = null,
    recordsFactory: (() -> SessionPreferenceStore)? = null,
    vaultFactory: () -> SecretStore = ::platformSecrets,
) : RemoteSessionStore {
    private val vault by lazy(vaultFactory)
    private val preferences by lazy {
        preferencesFactory?.invoke() ?: object : SessionPreferenceStore {
            override fun get(key: String): String? = vault.get(key)
            override fun put(key: String, value: String) = vault.put(key, value)
            override fun remove(key: String) = vault.remove(key)
        }
    }
    private val records by lazy { recordsFactory?.invoke() ?: preferences }
    private val navigationGate = Mutex()

    override suspend fun read(): SavedRemoteSession? = (savedConnection() as? SavedConnection.Remote)?.session

    override suspend fun savedConnection(): SavedConnection = withContext(Dispatchers.IO) {
        when (val value = vault.get(SESSION_KEY)) {
            null -> SavedConnection.None
            LOCAL_CONNECTION -> SavedConnection.Local
            else -> SavedConnection.Remote(Json.decodeFromString<SavedRemoteSession>(value))
        }
    }

    // One vault record selects the connection. Remote rotation/login atomically
    // replaces the marker; old remote JSON remains readable without migration.
    override suspend fun rememberLocalConnection() = withContext(Dispatchers.IO) { vault.put(SESSION_KEY, LOCAL_CONNECTION) }

    override suspend fun save(session: SavedRemoteSession) = withContext(Dispatchers.IO) {
        openDeviceMemory(ServerIdentity.of(session.origin).address)
        vault.put(SESSION_KEY, Json.encodeToString(session))
    }

    private suspend fun openDeviceMemory(server: String) {
        val owner = runCatching { preferences.get(MEMORY_SERVER_KEY) }.getOrNull()
        if (owner == server) return
        if (owner != null) clearDeviceMemory()
        runCatching { preferences.put(MEMORY_SERVER_KEY, server) }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        if (preferencesFactory != null) {
            if (remembersNavigation) runCatching { preferences.remove(NAVIGATION_KEY) }
            runCatching { preferences.remove(RECENT_SEARCHES_KEY) }
            runCatching { preferences.remove(LAST_PROFILE_KEY) }
            runCatching { preferences.remove(MEMORY_SERVER_KEY) }
            vault.remove(SESSION_KEY)
        } else {
            vault.remove(SESSION_KEY)
            if (remembersNavigation) vault.remove(NAVIGATION_KEY)
            vault.remove(RECENT_SEARCHES_KEY)
            vault.remove(LAST_PROFILE_KEY)
            vault.remove(MEMORY_SERVER_KEY)
        }
    }

    override suspend fun navigation(profile: String): SavedNavigation? {
        if (!remembersNavigation) return null
        return withContext(Dispatchers.IO) { navigationGate.withLock { readNavigationBook()[profile] } }
    }

    override suspend fun saveNavigation(profile: String, record: SavedNavigation) {
        if (!remembersNavigation) return
        withContext(Dispatchers.IO) {
            navigationGate.withLock {
                val profiles = readNavigationBook().toMutableMap()
                currentCoroutineContext().ensureActive()
                if (profiles[profile] == record) return@withLock
                profiles[profile] = record
                preferences.put(NAVIGATION_KEY, vaultCodec.encodeToString(SavedNavigationBook(profiles)))
            }
        }
    }

    override suspend fun lastProfile(): Profile? = withContext(Dispatchers.IO) { readLastProfile() }

    override suspend fun saveLastProfile(profile: Profile) = withContext(Dispatchers.IO) {
        preferences.put(LAST_PROFILE_KEY, vaultCodec.encodeToString(profile))
    }

    override suspend fun kidsProfileLast(): Boolean? = withContext(Dispatchers.IO) { records.get(KIDS_LAST_KEY)?.let { it != "false" } }

    // Outlives clear() and clearDeviceMemory(): the sign-in page after them is where it counts.
    override suspend fun saveKidsProfileLast(kids: Boolean) = withContext(Dispatchers.IO) { records.put(KIDS_LAST_KEY, kids.toString()) }

    override suspend fun recentSearches(profile: String): List<String> = withContext(Dispatchers.IO) {
        navigationGate.withLock { readRecentSearchesBook()[profile].orEmpty() }
    }

    override suspend fun saveRecentSearches(profile: String, recent: List<String>) = withContext(Dispatchers.IO) {
        navigationGate.withLock {
            val profiles = readRecentSearchesBook().toMutableMap()
            currentCoroutineContext().ensureActive()
            if (profiles[profile] == recent) return@withLock
            profiles[profile] = recent
            preferences.put(RECENT_SEARCHES_KEY, vaultCodec.encodeToString(SavedRecentSearchesBook(profiles)))
        }
    }

    override suspend fun forgetProfileMemory(profile: String) = withContext(Dispatchers.IO) {
        navigationGate.withLock {
            runCatching {
                if (remembersNavigation) {
                    val navigation = readNavigationBook()
                    if (profile in navigation) preferences.put(NAVIGATION_KEY, vaultCodec.encodeToString(SavedNavigationBook(navigation - profile)))
                }
                val searches = readRecentSearchesBook()
                if (profile in searches) preferences.put(RECENT_SEARCHES_KEY, vaultCodec.encodeToString(SavedRecentSearchesBook(searches - profile)))
                val last = readLastProfile()
                if (last?.id == profile) preferences.remove(LAST_PROFILE_KEY)
            }
            Unit
        }
    }

    override suspend fun clearDeviceMemory() = withContext(Dispatchers.IO) {
        navigationGate.withLock {
            if (remembersNavigation) runCatching { preferences.remove(NAVIGATION_KEY) }
            runCatching { preferences.remove(RECENT_SEARCHES_KEY) }
            runCatching { preferences.remove(LAST_PROFILE_KEY) }
            Unit
        }
    }

    // A newer build may add fields, and a damaged record must not block the next screen.
    private fun readNavigationBook(): Map<String, SavedNavigation> = try {
        preferences.get(NAVIGATION_KEY)
            ?.let { vaultCodec.decodeFromString<SavedNavigationBook>(it).profiles }
            .orEmpty()
    } catch (error: CancellationException) { throw error }
    catch (_: Exception) { emptyMap() }

    private fun readLastProfile(): Profile? = try {
        preferences.get(LAST_PROFILE_KEY)?.let { vaultCodec.decodeFromString<Profile>(it) }
    } catch (error: CancellationException) { throw error }
    catch (_: Exception) { null }

    private fun readRecentSearchesBook(): Map<String, List<String>> = try {
        preferences.get(RECENT_SEARCHES_KEY)
            ?.let { vaultCodec.decodeFromString<SavedRecentSearchesBook>(it).profiles }
            .orEmpty()
    } catch (error: CancellationException) { throw error }
    catch (_: Exception) { emptyMap() }
}
