package org.viptv.app.connection

import io.ktor.client.request.*
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.sse.SSECapability
import io.ktor.client.plugins.sse.SSEClientException
import io.ktor.client.plugins.sse.sse
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.*
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.CatalogPage
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.Card
import org.viptv.app.components.ServerMessages
import org.viptv.app.components.ShowBackgroundMemory
import org.viptv.app.crash.CrashReport

@kotlinx.serialization.Serializable
data class Profile(val id: String, val name: String, val avatar: String?, val locked: Boolean = false, val avatarId: String? = null, val canDelete: Boolean = true, val lockKind: String? = null,
    val avatarStyle: String? = null, val avatarChoice: Int? = null, val avatarUrl: String? = null, val kids: Boolean? = null)
data class Bootstrap(val profiles: List<Profile>, val selected: String?, val home: HomeSnapshot?, val addons: List<org.viptv.engine.wire.IntegrationConnection> = emptyList(), val enabledAddonIds: Set<String> = emptySet(), val profileManagement: ProfileManagement? = null, val plugins: List<org.viptv.engine.wire.PluginDescriptor> = emptyList(), val library: List<Card>? = null, val preferences: PreferencesSnapshot? = null, val libraryMembership: org.viptv.engine.wire.LibraryMembershipSnapshot? = null, val libraryImport: org.viptv.engine.wire.LibraryImportStatus? = null,
    val continuation: org.viptv.engine.wire.ContinuationPage? = null,
    val revisions: org.viptv.app.state.Revisions? = null, val profileSetup: ProfileSetupNeed? = null,
    val rowsBelow: Int? = null) {
    val homeWhole: Boolean get() = rowsBelow == null
}
data class ProfileSetupNeed(val name: String, val profileId: String? = null)
open class RemoteFailure(val status: Int, message: String, val code: String? = null, val body: String? = null,
    val sessionExpired: Boolean = false, val detail: String? = null) : Exception(message)
internal val RemoteFailure.metadataNotFound: Boolean get() = status == 404 && code == "metadata_not_found"
internal val RemoteFailure.updateRequired: Boolean get() = isClientUpdateRequired(status, code)

internal fun isClientUpdateRequired(status: Int, code: String?): Boolean = status == 409 && code == "client_update_required"
internal fun isFinalRefusal(status: Int): Boolean = status in 400..499 && status != 408 && status != 429

// Only the credential refresh says the session is gone: any other 401 is a failed request the viewer can retry.
internal fun sessionExpired() = RemoteFailure(401, "Sign in to continue.", sessionExpired = true)

internal class SearchStreamUnavailable : Exception()

internal fun Throwable.searchStreamTimeout(): Throwable? {
    var current: Throwable? = this
    while (current != null) {
        if (current is HttpRequestTimeoutException || current is SocketTimeoutException) return current
        current = current.cause
    }
    return null
}

internal fun Throwable.isResponseTimeout(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current is ConnectTimeoutException) return false
        if (current is HttpRequestTimeoutException || current is SocketTimeoutException) return true
        current = current.cause.takeIf { it !== current }
    }
    return false
}

private val nativeSessionGate = Mutex()
internal const val SESSION_NOT_SAVED = "Secure storage is unavailable. This device will need to sign in again after the app closes."

internal suspend fun <T> withNativeSessionStoreLock(store: RemoteSessionStore, block: suspend () -> T): T =
    if (store is SignInStore && store.waiting) block() else nativeSessionGate.withLock { store.withSessionLock(block) }

val offMainRemoteFactory: (String, RemoteSessionStore) -> RemoteConnection = { origin, store ->
    RemoteConnection(origin, sessionStore = store, workerDispatcher = Dispatchers.Default)
}

open class RemoteConnection(
    rawOrigin: String,
    private val sessionStore: RemoteSessionStore = remoteSessionStore(),
    client: HttpClient? = null,
    browserMode: Boolean = browserOrigin() != null,
    internal open val workerDispatcher: CoroutineDispatcher? = null,
    private val clientDeviceId: () -> String? = { ClientDeviceId.value },
    private val preferV4: Boolean = client == null,
) {
    private val codec = Json { ignoreUnknownKeys = true }
    private val browser = browserMode
    internal val browserSession: Boolean get() = browser
    internal var accountManagementEnabled: Boolean = browser
        private set
    internal var accountOwner = false
        private set
    internal var accountRole = "member"
        private set
    internal var accountAccess: AccountAccess? = null
        private set
    internal var integrationManagementEnabled: Boolean? = null
        private set
    private var ownAccountManagement: Boolean? = null
    internal val ownAccountManagementReported: Boolean? get() = ownAccountManagement
    internal var accountAccessEpoch = 0L
        private set
    internal val accountDashboardUrl: String get() = origin + "/"

    internal fun recordAccountAccess(manageAccount: Boolean?, role: String, manageIntegrations: Boolean? = null,
        manageOwnAccount: Boolean? = null) {
        manageAccount?.let { accountManagementEnabled = it }
        integrationManagementEnabled = manageIntegrations
        ownAccountManagement = manageOwnAccount
        accountRole = role
        accountOwner = role == "owner"
        accountAccess = AccountAccess(role, manageAccount ?: true, manageIntegrations, manageOwnAccount)
    }
    internal val origin = validatedRemoteOrigin(rawOrigin).also(ViptvClientIdentity::registerServer)
    internal val backgrounds = ShowBackgroundMemory()
    internal var server = ServerIdentity.of(origin)
        private set
    private val client = client ?: platformClient()
    private var csrf: String? = null
    private var accessToken: String? = null
    private var refreshToken: String? = null
    private var sessionId: String? = null
    private var storedRefreshToken: String? = null
    private val refreshGate = Mutex()
    private var retired = false
    private var refreshVersion = 0L
    var persistenceWarning: String? = null
        private set
    internal val persistedSession: Boolean get() = storedRefreshToken != null
    internal var requiredAudioIndexSupported = false
        private set
    internal var heartbeatStatsRejected = false
    // Raised from checkStatus, not a call site: a background call that swallows the failure must still say so.
    internal var onClientUpdateRequired: (() -> Unit)? = null
    internal var onBackendReachability: ((Boolean) -> Unit)? = null
    private val backendAnswers = atomic(0L)

    internal fun devicePairing(active: () -> Boolean = { true }) = RemoteDevicePairing(
        send = { path, body -> send(path, HttpMethod.Post, body, null, null) },
        clientDeviceId = clientDeviceId,
        adopt = { value ->
            if (!active()) throw CancellationException("Pairing cancelled")
            authSession { installDeviceTokens(value, persist = false, replaceOwnership = true) }
            val result = bootstrap()
            if (!active()) throw CancellationException("Pairing cancelled")
            authSession { persistDeviceToken(requireNotNull(refreshToken)) }
            result
        },
    )

    suspend fun login(username: String, password: String): Bootstrap {
        ensureOpen()
        val result = try {
            requestJson(if (browser) "/api/auth/login" else "/api/auth/device/login", HttpMethod.Post,
                buildJsonObject { put("username", username.trim()); put("password", password); putDeviceIdentity(clientDeviceId()) })
        } catch (failure: RemoteFailure) {
            if (failure.status != 401) throw failure
            signInChallenge(failure)?.let { throw it }
            throw RemoteFailure(401, "The username or password is not correct.", failure.code, failure.body)
        }
        return finishSignIn(result)
    }

    internal suspend fun completeSignIn(challengeToken: String, code: String): Bootstrap {
        ensureOpen()
        return finishSignIn(requestJson("/api/auth/login/totp", HttpMethod.Post,
            buildJsonObject { put("challenge_token", challengeToken); put("code", code) }))
    }

    private suspend fun finishSignIn(result: JsonElement): Bootstrap {
        if (!browser) authSession { installDeviceTokens(result.jsonObject, replaceOwnership = true) }
        csrf = result.jsonObject["csrf_token"]?.jsonPrimitive?.contentOrNull
        return bootstrap()
    }

    internal suspend fun signInWithPasskey(authenticator: PasskeyAuthenticator, conditional: Boolean = false) {
        ensureOpen()
        val start = try {
            requestJson("/api/auth/passkeys/login/start", HttpMethod.Post, buildJsonObject { putPasskeySession() }).jsonObject
        } catch (failure: RemoteFailure) {
            if (failure.passkeyUnsupported) throw RemoteFailure(failure.status, passkeyUnsupportedMessage, failure.code, failure.body)
            throw failure
        }
        val credential = authenticator.get(start.getValue("publicKey").jsonObject, conditional)
        val result = try {
            requestJson("/api/auth/passkeys/login/finish", HttpMethod.Post, buildJsonObject {
                put("challenge_id", start.getValue("challenge_id"))
                put("credential", credential)
                putPasskeySession()
                putDeviceIdentity(clientDeviceId())
            }).jsonObject
        } catch (failure: RemoteFailure) {
            val message = when {
                failure.code == passkeyNotFoundCode -> passkeyUnknownMessage
                failure.passkeyUnsupported -> passkeyUnsupportedMessage
                else -> passkeySignInFailedMessage
            }
            throw RemoteFailure(failure.status, message, failure.code, failure.body)
        }
        if (!browser) authSession { installDeviceTokens(result, replaceOwnership = true) }
        csrf = result["csrf_token"]?.jsonPrimitive?.contentOrNull ?: csrf
    }

    private fun JsonObjectBuilder.putPasskeySession() { if (!browser) put("session_kind", "device") }

    suspend fun loginWithPasskey(authenticator: PasskeyAuthenticator, conditional: Boolean = false): Bootstrap {
        signInWithPasskey(authenticator, conditional)
        return bootstrap()
    }

    internal suspend fun registerAccount(username: String, name: String, password: String): RecoveryKit {
        ensureOpen()
        if (!browser) {
            val response = requestJson("/api/auth/device/register", HttpMethod.Post, buildJsonObject {
                put("username", username.trim()); put("display_name", name.trim()); put("password", password)
                putDeviceIdentity(clientDeviceId())
            }).jsonObject
            val kit = recoveryKit(response, recovered = false)
            authSession { installDeviceTokens(response, replaceOwnership = true) }
            return kit
        }
        val response = requestJson("/api/auth/register", HttpMethod.Post, buildJsonObject {
            put("username", username.trim()); put("name", name.trim()); put("password", password)
            putDeviceIdentity(clientDeviceId())
        }).jsonObject
        csrf = response["csrf_token"]?.jsonPrimitive?.contentOrNull ?: csrf
        return recoveryKit(response, recovered = false)
    }

    internal suspend fun recoverAccount(username: String, recoveryCode: String, password: String): RecoveryKit {
        check(browser) { "Recover accounts in a browser" }
        ensureOpen()
        val response = requestJson("/api/auth/recover", HttpMethod.Post, buildJsonObject {
            put("username", username.trim()); put("recovery_code", recoveryCode.trim()); put("password", password)
            putDeviceIdentity(clientDeviceId())
        }).jsonObject
        csrf = response["csrf_token"]?.jsonPrimitive?.contentOrNull ?: csrf
        return recoveryKit(response, recovered = true)
    }

    suspend fun restore(saved: SavedRemoteSession): Bootstrap {
        require(!browser && validatedRemoteOrigin(saved.origin) == origin)
        return restoreSession { saved }
    }

    internal suspend fun restoreFromStore(): Bootstrap = restoreSession {
        val saved = try { (sessionStore.savedConnection() as? SavedConnection.Remote)?.session }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { throw LocalFailure("Secure storage is unavailable. Try again.") }
        if (saved == null || validatedRemoteOrigin(saved.origin) != origin)
            throw LocalFailure("The saved connection changed. Choose your connection again.")
        saved
    }

    private suspend fun restoreSession(currentSession: suspend () -> SavedRemoteSession): Bootstrap {
        check(!browser)
        val v4Result = authSession {
            val saved = currentSession()
            currentCoroutineContext().ensureActive()
            ensureOpen()
            if (refreshToken == null || refreshToken == saved.refreshToken) {
                refreshToken = saved.refreshToken
                sessionId = saved.sessionId
                storedRefreshToken = saved.refreshToken
            }
            // Try 1-RTT POST /api/v4/boot (inline token rotation + home shell) first!
            val booted = tryBootV4(inlineRefreshToken = refreshToken)
            if (booted != null) {
                refreshVersion++
                return@authSession booted
            }
            refreshDevice()
            refreshVersion++
            null
        }
        currentCoroutineContext().ensureActive()
        return v4Result ?: bootstrap()
    }

    suspend fun restoreBrowser(): Bootstrap? {
        if (!browser) return null
        // Try 1-RTT POST /api/v4/boot using browser cookies first (kills 4-RTT status -> status -> refresh -> bootstrap)!
        val booted = try { tryBootV4(inlineRefreshToken = null) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }
        if (booted != null) return booted
        val status = requestJson("/api/auth/status").jsonObject
        registrationEnabled = status["registration_enabled"]?.jsonPrimitive?.booleanOrNull != false
        if (status["authenticated"]?.jsonPrimitive?.booleanOrNull != true) return null
        csrf = status["csrf_token"]?.jsonPrimitive?.contentOrNull
        try { refreshBrowser() } catch (error: CancellationException) { throw error } catch (_: Exception) { }
        return bootstrap()
    }

    internal var registrationEnabled = true
        private set
    internal var preferredSourceDiscoverySupported = false
    internal var castAppId: String? = null
    internal var sourceReuseSupported = false
    internal var providerAffinitySupported = true
    internal var originalLanguageSupported = true
    internal val reuseAudioLanguages = mutableMapOf<String, String?>()
    private val playbackRoutes = mutableMapOf<String, PlaybackRoute>()
    internal fun playbackRoute(sourceId: String): PlaybackRoute? = playbackRoutes[sourceId]
    internal fun rememberPlaybackRoute(sourceId: String, route: PlaybackRoute) { playbackRoutes[sourceId] = route }
    internal var v4Supported = false
    private var v4Capability: Boolean? = null
    internal var v4DiscoverySummary: V4DiscoverySummary? = null
    internal val v4ContinueHasMore = mutableMapOf<String, Boolean>()
    internal val v4ControlsCache = mutableMapOf<String, Pair<String, DiscoveryControls>>()

    internal suspend fun <T> runWorker(block: suspend () -> T): T = withWorker(block)

    private suspend fun tryBootV4(inlineRefreshToken: String?): Bootstrap? {
        if (!preferV4 || v4Capability == false) return null
        val accessEpoch = accountAccessEpoch
        val body = buildJsonObject {
            put("client", if (browser) "web" else "desktop")
            put("initial_rows", 4)
            put("cards_per_row", 12)
            if (!browser && inlineRefreshToken != null) {
                put("refresh_token", inlineRefreshToken)
            }
        }
        val response = send("/api/v4/boot", HttpMethod.Post, body, accessToken, csrf)
        if (response.status == HttpStatusCode.NotFound || response.status == HttpStatusCode.MethodNotAllowed) {
            v4Capability = false
            return null
        }
        if (response.status == HttpStatusCode.Unauthorized && inlineRefreshToken != null && !browser) {
            accessToken = null; refreshToken = null
            try { clearStoredSession(inlineRefreshToken) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { }
            throw sessionExpired()
        }
        if (response.status == HttpStatusCode.Unauthorized) {
            // Let standard auth/refresh flow handle expired access token when no inline refresh was sent.
            return null
        }
        val value = decode(response).jsonObject
        if (value["contract_version"]?.jsonPrimitive?.intOrNull != 4) {
            v4Capability = false
            return null
        }
        v4Capability = true
        v4Supported = true
        (value["tokens"] as? JsonObject)?.let { tokensObj ->
            if (!browser && (tokensObj["access_token"] != null || tokensObj["refresh_token"] != null)) {
                installDeviceTokens(tokensObj, persist = storedRefreshToken != null || persistenceWarning == null)
            } else {
                csrf = tokensObj["csrf_token"]?.jsonPrimitive?.contentOrNull ?: csrf
            }
        }
        return withWorker {
            preferredSourceDiscoverySupported = value["preferred_source_discovery_supported"]?.jsonPrimitive?.booleanOrNull == true
            sourceReuseSupported = preferredSourceDiscoverySupported
            castAppId = castReceiverAppId(value["cast"])
            reuseAudioLanguages.clear()
            providerAffinitySupported = true
            originalLanguageSupported = true
            requiredAudioIndexSupported = value["playback_capabilities"]?.jsonObject
                ?.get("required_audio_index")?.jsonPrimitive?.booleanOrNull == true
            server = ServerIdentity.of(origin, value["server_id"]?.jsonPrimitive?.contentOrNull)
            val identity = value.getValue("identity").jsonObject
            csrf = identity["csrf_token"]?.jsonPrimitive?.contentOrNull ?: csrf
            val capabilities = (identity["account_capabilities"] as? JsonObject)
                ?: (value["capabilities"] as? JsonObject)
                ?: (identity["capabilities"] as? JsonObject)
            if (accessEpoch == accountAccessEpoch && capabilities != null) recordAccountAccess(
                capabilities["manage_account"]?.jsonPrimitive?.booleanOrNull,
                identity["role"]?.jsonPrimitive?.contentOrNull ?: "unknown",
                capabilities["manage_integrations"]?.jsonPrimitive?.booleanOrNull,
                capabilities["manage_own_account"]?.jsonPrimitive?.booleanOrNull,
            )
            val profiles = identity["profiles"]?.jsonArray.orEmpty().map {
                val p = it.jsonObject
                Profile(p.getValue("id").jsonPrimitive.content, p.getValue("name").jsonPrimitive.content, p["avatar"]?.jsonPrimitive?.contentOrNull,
                    p["locked"]?.jsonPrimitive?.booleanOrNull ?: false, p["avatar_id"]?.jsonPrimitive?.contentOrNull,
                    avatarStyle = p["avatar_style"]?.jsonPrimitive?.contentOrNull, avatarChoice = p["avatar_choice"]?.jsonPrimitive?.intOrNull,
                    avatarUrl = serverPath(p["avatar_url"]?.jsonPrimitive?.contentOrNull, origin))
            }
            val management = value["profile_management"]?.takeUnless { it is JsonNull }?.let { codec.decodeFromJsonElement<ProfileManagement>(it).servedFrom(origin) }
            val resolvedProfiles = management?.cards() ?: profiles
            val origins = (value["origins"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val shell = (value["home_shell"] as? JsonObject)?.let { hydrateV4HomeShell(it, origins, backgrounds) }
            val home = shell?.home
            v4DiscoverySummary = parseV4DiscoverySummary(value["discovery_summary"])
            identity["profile_id"]?.jsonPrimitive?.contentOrNull?.let { profileId ->
                val hasMore = value["continue_has_more"]?.jsonPrimitive?.booleanOrNull
                if (hasMore == null) v4ContinueHasMore.remove(profileId) else v4ContinueHasMore[profileId] = hasMore
            }
            val savedIdentities = parseSavedIdsToIdentities(value["saved_ids"])
            val favCards = home?.rows?.find { it.id == "favorites" }?.cards
            val revLong = home?.revision ?: 0L
            val membership = if ("saved_ids" in value) {
                org.viptv.engine.wire.LibraryMembershipSnapshot(
                    identities = savedIdentities,
                    revision = revLong,
                    complete = true,
                )
            } else null
            Bootstrap(
                profiles = resolvedProfiles,
                selected = identity["profile_id"]?.jsonPrimitive?.contentOrNull,
                home = home,
                profileManagement = management,
                plugins = value["integrations"]?.let { codec.decodeFromJsonElement(it) } ?: emptyList(),
                library = favCards,
                preferences = value["preferences"]?.takeUnless { it is JsonNull }?.let { codec.decodeFromJsonElement<PreferencesSnapshot>(it) },
                libraryMembership = membership,
                libraryImport = value["library_import"]?.takeUnless { it is JsonNull }?.let { codec.decodeFromJsonElement(it) },
                continuation = null,
                revisions = parseRevisions(value["revisions"]),
                profileSetup = profileSetupNeed(identity, resolvedProfiles, management),
                rowsBelow = shell?.rowsBelow,
            )
        }
    }

    suspend fun bootstrap(): Bootstrap {
        tryBootV4(inlineRefreshToken = null)?.let { return it }
        v4Supported = false
        v4DiscoverySummary = null
        v4ContinueHasMore.clear()
        val accessEpoch = accountAccessEpoch
        val value = call("/api/bootstrap").jsonObject
        return withWorker {
            preferredSourceDiscoverySupported = value["preferred_source_discovery_supported"]?.jsonPrimitive?.booleanOrNull == true
            sourceReuseSupported = preferredSourceDiscoverySupported
            castAppId = castReceiverAppId(value["cast"])
            reuseAudioLanguages.clear()
            providerAffinitySupported = true
            originalLanguageSupported = true
            requiredAudioIndexSupported = value["playback_capabilities"]?.jsonObject
                ?.get("required_audio_index")?.jsonPrimitive?.booleanOrNull == true
            server = ServerIdentity.of(origin, value["server_id"]?.jsonPrimitive?.contentOrNull)
            val identity = value.getValue("identity").jsonObject
            csrf = identity["csrf_token"]?.jsonPrimitive?.contentOrNull ?: csrf
            val capabilities = value["capabilities"] as? JsonObject ?: identity["capabilities"] as? JsonObject
            if (accessEpoch == accountAccessEpoch && capabilities != null) recordAccountAccess(
                capabilities["manage_account"]?.jsonPrimitive?.booleanOrNull,
                identity["role"]?.jsonPrimitive?.contentOrNull ?: "unknown",
                capabilities["manage_integrations"]?.jsonPrimitive?.booleanOrNull,
                capabilities["manage_own_account"]?.jsonPrimitive?.booleanOrNull,
            )
            val profiles = identity["profiles"]?.jsonArray.orEmpty().map {
                val p = it.jsonObject
                Profile(p.getValue("id").jsonPrimitive.content, p.getValue("name").jsonPrimitive.content, p["avatar"]?.jsonPrimitive?.contentOrNull,
                    p["locked"]?.jsonPrimitive?.booleanOrNull ?: false, p["avatar_id"]?.jsonPrimitive?.contentOrNull,
                    avatarStyle = p["avatar_style"]?.jsonPrimitive?.contentOrNull, avatarChoice = p["avatar_choice"]?.jsonPrimitive?.intOrNull,
                    avatarUrl = serverPath(p["avatar_url"]?.jsonPrimitive?.contentOrNull, origin))
            }
            val management = value["profile_management"]?.takeUnless { it is JsonNull }?.let { codec.decodeFromJsonElement<ProfileManagement>(it).servedFrom(origin) }
            val resolvedProfiles = management?.cards() ?: profiles
            Bootstrap(resolvedProfiles, identity["profile_id"]?.jsonPrimitive?.contentOrNull,
                value["home"]?.takeUnless { it is JsonNull }?.let { codec.decodeFromJsonElement<HomeSnapshot>(it) }, profileManagement = management, plugins = value["integrations"]?.let { codec.decodeFromJsonElement(it) } ?: emptyList(),
                library = value["library"]?.takeUnless { it is JsonNull }?.let { codec.decodeFromJsonElement<CatalogPage>(it).cards },
                preferences = value["preferences"]?.takeUnless { it is JsonNull }?.let { codec.decodeFromJsonElement(it) },
                libraryMembership = value["library_membership"]?.takeUnless { it is JsonNull }?.let { codec.decodeFromJsonElement(it) },
                libraryImport = value["library_import"]?.takeUnless { it is JsonNull }?.let { codec.decodeFromJsonElement(it) },
                continuation = value["continuation"]?.takeUnless { it is JsonNull }?.let { codec.decodeFromJsonElement(it) },
                revisions = parseRevisions(value["revisions"]), profileSetup = profileSetupNeed(identity, resolvedProfiles, management))
        }
    }

    suspend fun selectProfile(id: String, pin: String? = null): Bootstrap {
        switchProfile(id, pin)
        return bootstrap()
    }

    suspend fun switchProfile(id: String, pin: String? = null) {
        accountAccessEpoch++
        integrationManagementEnabled = false
        ownAccountManagement = null
        accountAccess = null
        call("/api/auth/profile", HttpMethod.Post, buildJsonObject {
            put("profile_id", id)
            pin?.let { put("pin", it) }
        })
    }

    suspend fun search(term: String): CatalogPage = withWorker {
        codec.decodeFromJsonElement(call("/api/discover?type=all&search=${term.encodeURLParameter()}"))
    }
    suspend fun detail(card: Card, offset: Int = 0, limit: Int = 24): DetailSnapshot = detailRead(card, offset, limit).detail
    suspend fun detailRead(card: Card, offset: Int = 0, limit: Int = 24): DetailRead = (card.parent_identity ?: card.identity).let {
        detailRead(it.kind, it.id, offset, limit, card.provider_id, if (card.parent_identity == null) card else card.copy(identity = it, parent_identity = null))
    }
    suspend fun detail(kind: String, id: String, offset: Int = 0, limit: Int = 24, provider: String? = null, expected: Card? = null): DetailSnapshot =
        detailRead(kind, id, offset, limit, provider, expected).detail
    suspend fun detailRead(kind: String, id: String, offset: Int = 0, limit: Int = 24, provider: String? = null, expected: Card? = null): DetailRead {
        require(offset in 0..10_000)
        require(limit in 1..128)
        val parameters = mutableListOf<String>()
        if (offset != 0 || limit != 24) parameters += "offset=$offset&limit=$limit"
        if (provider == "simkl" || provider == "stremio" || provider == "iptv") parameters += "provider_id=$provider"
        else provider?.removePrefix("addon:")?.takeIf { provider.startsWith("addon:") }?.toLongOrNull()?.takeIf { it > 0 }?.let {
            parameters += "provider_id=stremio&addon_id=$it"
        } ?: provider?.removePrefix("iptv:")?.takeIf { provider.startsWith("iptv:") }?.let { raw ->
            raw.toLongOrNull()?.takeIf { it > 0 && it.toString() == raw }?.let {
                parameters += "provider_id=iptv"
            }
        }
        expected?.metadata_origin?.let { origin ->
            parameters += "metadata_origin=${Json.encodeToString(origin).encodeURLParameter()}"
            parameters += "card=${Json.encodeToString(expected.lookupSelector()).encodeURLParameter()}"
        }
        val page = parameters.takeIf { it.isNotEmpty() }?.joinToString("&", prefix = "?") ?: ""
        return withWorker {
            val value = call("/api/meta/${kind.encodeURLPathPart()}/${id.encodeURLPathPart()}$page")
            DetailRead(codec.decodeFromJsonElement<DetailSnapshot>(value), (value as? JsonObject)?.let(::detailFocus))
        }
    }

    suspend fun subtitles(card: Card): org.viptv.engine.wire.SubtitleSnapshot = subtitlesFor(card)

    suspend fun subtitleContent(id: String): String = authenticatedResponse(
        "/api/subtitle-content/${id.encodeURLPathPart()}").let { response ->
        checkStatus(response)
        response.bodyAsText()
    }

    internal suspend fun bytes(path: String): ByteArray = authenticatedResponse(path).let { response ->
        checkStatus(response)
        response.readRawBytes()
    }

    // A 404 means the server predates this endpoint: the caller keeps the report locally rather than throwing.
    suspend fun submitCrashReport(report: CrashReport): Boolean {
        ensureOpen()
        val response = authenticatedResponse("/api/crash-reports", HttpMethod.Post, codec.encodeToJsonElement(CrashReport.serializer(), report))
        return response.status.value in 200..299
    }

    suspend fun call(path: String, method: HttpMethod = HttpMethod.Get, body: JsonElement? = null): JsonElement {
        return decode(authenticatedResponse(path, method, body))
    }

    internal suspend fun postOnce(path: String, body: JsonObject): JsonElement =
        decode(authenticatedResponse(path, HttpMethod.Post, body, retryAfterRefresh = false))

    internal suspend fun homeScreenRow(question: JsonObject): JsonElement = requestJson("/api/v4/home-screen", HttpMethod.Post, question)

    internal suspend fun identityCall(): JsonObject {
        val accessEpoch = accountAccessEpoch
        val value = call("/api/auth/me").jsonObject
        if (accessEpoch == accountAccessEpoch) csrf = value["csrf_token"]?.jsonPrimitive?.contentOrNull ?: csrf
        return value
    }

    internal suspend fun accountCall(path: String, method: HttpMethod = HttpMethod.Get, body: JsonElement? = null): JsonObject {
        check(accountManagementEnabled && path.startsWith("/api/auth/"))
        val value = call(path, method, body).jsonObject
        if (path in setOf("/api/auth/status", "/api/auth/me", "/api/auth/login", "/api/auth/login/totp", "/api/auth/refresh"))
            csrf = value["csrf_token"]?.jsonPrimitive?.contentOrNull ?: csrf
        return value
    }

    // Self-service credential routes answer to a native sign-in too, and a browser write still needs the fresh CSRF they return.
    internal suspend fun credentialCall(path: String, body: JsonElement, method: HttpMethod = HttpMethod.Post): JsonObject {
        val value = call(path, method, body).jsonObject
        csrf = value["csrf_token"]?.jsonPrimitive?.contentOrNull ?: csrf
        return value
    }

    internal suspend fun exchange(path: String, method: HttpMethod, body: JsonElement? = null, timeoutMillis: Long? = null): Pair<Int, String> =
        authenticatedResponse(path, method, body, timeoutMillis).let { it.status.value to it.bodyAsText() }

    internal open suspend fun searchEventStream(path: String, onEvent: suspend (String?, String?) -> Unit) {
        if (!client.isSupported(SSECapability)) throw SearchStreamUnavailable()
        streamWithRetry { streamSearchOnce(path, onEvent) }
    }

    // An attempt answers true when the server refused it with a 401 before any event arrived.
    internal suspend fun streamWithRetry(attempt: suspend () -> Boolean) {
        val version = refreshVersion
        if (!attempt()) return
        refreshAfterUnauthorized(version)
        currentCoroutineContext().ensureActive()
        ensureOpen()
        if (attempt()) throw RemoteFailure(401, "Sign in to continue.")
    }

    private suspend fun refreshAfterUnauthorized(version: Long) = authSession {
        if (refreshVersion == version) {
            if (browser) refreshBrowser() else refreshDevice()
            refreshVersion++
        }
    }

    // true when the handshake was refused with a 401 and the stream never started.
    private suspend fun streamSearchOnce(path: String, onEvent: suspend (String?, String?) -> Unit): Boolean {
        try {
            client.sse(urlString = origin + path, request = {
                header("x-viptv-image-delivery", if (browser) "proxy" else "direct")
                if (!browser) header(HttpHeaders.Origin, origin)
                accessToken?.let { bearerAuth(it) }
                csrf?.let { header("x-csrf-token", it) }
            }) {
                incoming.collect { event -> onEvent(event.event, event.data) }
            }
        } catch (error: SSEClientException) {
            val response = error.response
            if (response?.status?.value == 404) throw SearchStreamUnavailable()
            if (response?.status == HttpStatusCode.Unauthorized) {
                response.bodyAsText()
                return true
            }
            response?.let { checkStatus(it) }
            error.searchStreamTimeout()?.let { throw it }
            throw error
        }
        return false
    }

    private suspend fun authenticatedResponse(path: String, method: HttpMethod = HttpMethod.Get, body: JsonElement? = null,
        timeoutMillis: Long? = null, retryAfterRefresh: Boolean = true): HttpResponse {
        require(path.startsWith("/api/") && !path.contains('\\'))
        ensureOpen()
        val version = refreshVersion
        var response = send(path, method, body, accessToken, csrf, timeoutMillis)
        if (response.status == HttpStatusCode.Unauthorized && path !in setOf("/api/auth/login", "/api/auth/device/login", "/api/auth/login/totp", "/api/auth/logout")) {
            response.bodyAsText()
            refreshAfterUnauthorized(version)
            currentCoroutineContext().ensureActive()
            ensureOpen()
            if (!retryAfterRefresh) throw RemoteFailure(401, "Request refused. Try again.")
            response = send(path, method, body, accessToken, csrf, timeoutMillis)
        }
        return response
    }

    private suspend fun send(path: String, method: HttpMethod, body: JsonElement?, access: String?, csrfValue: String?,
        timeoutMillis: Long? = null, unreachableOnTimeout: Boolean = false): HttpResponse {
        val sentAfter = backendAnswers.value
        val response = try {
            client.request(origin + path) {
                this.method = method
                contentType(ContentType.Application.Json)
                header("x-viptv-image-delivery", if (browser) "proxy" else "direct")
                if (!browser) header(HttpHeaders.Origin, origin)
                access?.let { bearerAuth(it) }
                csrfValue?.let { header("x-csrf-token", it) }
                body?.let { setBody(it.toString()) }
                timeoutMillis?.let { limit -> timeout { requestTimeoutMillis = limit; socketTimeoutMillis = limit } }
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            if (sentAfter == backendAnswers.value && (unreachableOnTimeout || !error.isResponseTimeout()))
                onBackendReachability?.invoke(false)
            throw error
        }
        val previous = backendAnswers.getAndIncrement()
        if (!response.gatewayUnreachable()) onBackendReachability?.invoke(true)
        else if (sentAfter == previous) onBackendReachability?.invoke(false)
        return response
    }

    private fun HttpResponse.gatewayUnreachable(): Boolean {
        val code = status.value
        return code in 520..530 || ((code == 502 || code == 504) && contentType()?.match(ContentType.Application.Json) != true)
    }

    internal suspend fun probeHealth(timeoutMillis: Long): Boolean = try {
        ensureOpen()
        val response = send("/api/health", HttpMethod.Get, null, null, null, timeoutMillis, unreachableOnTimeout = true)
        response.bodyAsText()
        response.status.isSuccess() && !response.gatewayUnreachable()
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) { false }

    private suspend fun requestJson(path: String, method: HttpMethod = HttpMethod.Get, body: JsonElement? = null): JsonElement =
        decode(send(path, method, body, accessToken, csrf))

    private suspend fun <T> withWorker(block: suspend () -> T): T =
        workerDispatcher?.let { dispatcher -> withContext(dispatcher) { block() } } ?: block()

    private suspend fun decode(response: HttpResponse): JsonElement = withWorker {
        val body = response.bodyAsText()
        checkStatus(response, body)
        codec.parseToJsonElement(body).resolveRemoteImages(origin).decodeProviderText()
    }

    private suspend fun checkStatus(response: HttpResponse, body: String? = null) {
        val status = response.status.value
        if (status in 200..299) return
        val text = body ?: run {
            try { response.bodyAsText() }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { null }
        }
        val code = errorCode(text)
        val clientUpdateRequired = isClientUpdateRequired(status, code)
        if (clientUpdateRequired) onClientUpdateRequired?.invoke()
        throw RemoteFailure(status, when {
            status == 404 && code == "metadata_not_found" -> "This title is no longer available."
            status == 404 && code == "title_needs_search" -> "Search for this title to open it."
            status == 401 -> "Sign in to continue."
            status == 403 -> forbiddenMessage(code)
            status == 429 -> tooManyRequestsMessage(response, code)
            clientUpdateRequired -> ServerMessages.UPDATE_APP
            else -> sourceIntegrationErrorText(code, serverError(text))
                ?: ServerMessages.human(serverError(text), ServerMessages.REQUEST_FAILED)
        }, code, text)
    }

    private fun forbiddenMessage(code: String?): String = when (code) {
        "parent_required" -> "Enter the household PIN to change this profile."
        "parent_pin_invalid" -> "Incorrect PIN. Try again."
        "owner_required" -> "Only the account owner can change household settings."
        "stremio_restricted_profile" -> "Switch to an unrestricted profile to import."
        passkeyOnlyCode -> passkeyOnlyMessage
        stepUpRequiredCode -> "Confirm it's you to continue."
        else -> ServerMessages.REQUEST_REFUSED
    }

    private fun errorCode(body: String?): String? = body?.let {
        try {
            val fields = codec.parseToJsonElement(it).jsonObject
            (fields["error_code"] ?: fields["code"])?.jsonPrimitive?.contentOrNull
        }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }
    }

    private fun serverError(body: String?): String? = body?.let {
        try { codec.parseToJsonElement(it).jsonObject["error"]?.jsonPrimitive?.contentOrNull }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }
    }

    private fun tooManyRequestsMessage(response: HttpResponse, code: String?): String {
        val generic = "Too many requests. Please wait and try again."
        val seconds = response.headers[HttpHeaders.RetryAfter]?.trim()?.toLongOrNull()?.takeIf { it > 0 }
            ?: return generic
        return if (code == "rate_limited") "Too many attempts. Try again in $seconds s." else generic
    }

    private suspend fun installDeviceTokens(value: JsonObject, persist: Boolean = true, replaceOwnership: Boolean = false) {
        val nextAccess = value["access_token"]?.jsonPrimitive?.contentOrNull ?: throw RemoteFailure(502, "The server did not provide a device session.")
        val nextRefresh = value["refresh_token"]?.jsonPrimitive?.contentOrNull ?: throw RemoteFailure(502, "The server did not provide a refresh token.")
        val nextSessionId = value["session_id"]?.jsonPrimitive?.contentOrNull
        if (replaceOwnership) storedRefreshToken = null
        if (persist) persistDeviceToken(nextRefresh, nextSessionId)
        accessToken = nextAccess
        refreshToken = nextRefresh
        sessionId = nextSessionId
    }

    private suspend fun persistDeviceToken(token: String, family: String? = sessionId) {
        try {
            sessionStore.save(SavedRemoteSession(origin, token, family))
            storedRefreshToken = token
            persistenceWarning = null
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) {
            persistenceWarning = SESSION_NOT_SAVED
        }
    }

    private suspend fun clearStoredSession(token: String?, priorToken: String? = null) {
        if (storedRefreshToken == null) return
        val saved = (sessionStore.savedConnection() as? SavedConnection.Remote)?.session ?: return
        if (remoteOriginOrNull(saved.origin) == origin &&
            (saved.refreshToken == token || saved.refreshToken == priorToken ||
                (sessionId != null && saved.sessionId == sessionId))) sessionStore.clear()
    }

    private suspend fun adoptStoredRotation() {
        if (storedRefreshToken == null) return
        if (refreshToken == null) throw sessionExpired()
        val stored = try { sessionStore.savedConnection() }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) {
            throw LocalFailure("Secure storage is unavailable. Try again.")
        }
        if (stored == SavedConnection.None) throw LocalFailure("The saved connection changed. Choose your connection again.")
        val saved = (stored as? SavedConnection.Remote)?.session
            ?: throw LocalFailure("The saved connection changed. Choose your connection again.")
        if (remoteOriginOrNull(saved.origin) != origin) throw LocalFailure("The saved connection changed. Choose your connection again.")
        if (saved.refreshToken == refreshToken || saved.refreshToken == storedRefreshToken) return
        if (sessionId == null || saved.sessionId != sessionId)
            throw LocalFailure("The saved connection changed. Choose your connection again.")
        refreshToken = saved.refreshToken
        storedRefreshToken = saved.refreshToken
    }

    // A sent rotation may already have consumed its one-use token: wait until its replacement is installed and persisted.
    private suspend fun refreshDevice(timeoutMillis: Long? = null, persist: Boolean = true) = withContext(NonCancellable) {
        try {
            withTimeout(timeoutMillis ?: 20_000) {
                adoptStoredRotation()
                val token = refreshToken ?: throw sessionExpired()
                val response = send("/api/auth/device/refresh", HttpMethod.Post,
                    buildJsonObject { put("refresh_token", token) }, null, null, timeoutMillis)
                if (response.status == HttpStatusCode.Unauthorized) {
                    accessToken = null; refreshToken = null
                    try { clearStoredSession(token) }
                    catch (error: CancellationException) { throw error }
                    catch (_: Exception) { }
                    throw sessionExpired()
                }
                installDeviceTokens(decode(response).jsonObject, persist = persist && (storedRefreshToken != null || persistenceWarning == null))
            }
        } catch (error: TimeoutCancellationException) {
            // A timeout is not navigation cancellation: the one-use token may already be consumed, so report it.
            throw RemoteFailure(504, "Your server took too long to refresh this session. Try again.")
        }
    }

    private suspend fun refreshBrowser(timeoutMillis: Long? = null) = withContext(NonCancellable) {
        try {
            withTimeout(timeoutMillis ?: 35_000) {
                val status = decode(send("/api/auth/status", HttpMethod.Get, null, accessToken, csrf, timeoutMillis)).jsonObject
                if (status["authenticated"]?.jsonPrimitive?.booleanOrNull != true) throw sessionExpired()
                csrf = status["csrf_token"]?.jsonPrimitive?.contentOrNull
                val result = try { decode(send("/api/auth/refresh", HttpMethod.Post, buildJsonObject {}, accessToken, csrf, timeoutMillis)) }
                catch (failure: RemoteFailure) { if (failure.status == 401) throw sessionExpired() else throw failure }
                csrf = result.jsonObject["csrf_token"]?.jsonPrimitive?.contentOrNull ?: csrf
            }
        } catch (error: TimeoutCancellationException) {
            throw RemoteFailure(504, "Your server took too long to refresh this session. Try again.")
        }
    }

    suspend fun signOut(timeoutMillis: Long = 5_000) {
        authSession {
            withContext(NonCancellable) {
                val priorToken = refreshToken
                try {
                    withTimeout(timeoutMillis) {
                        if (browser) refreshBrowser(timeoutMillis) else if (refreshToken != null) refreshDevice(timeoutMillis, persist = storedRefreshToken != null)
                        refreshVersion++
                        decode(send("/api/auth/logout", HttpMethod.Post, buildJsonObject {}, accessToken, csrf, timeoutMillis))
                    }
                } catch (_: TimeoutCancellationException) {
                } catch (error: RemoteFailure) {
                    if (error.status == 403) throw error
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                }
                try { if (browser) sessionStore.clear() else clearStoredSession(refreshToken, priorToken) }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { }
                accessToken = null; refreshToken = null; csrf = null; sessionId = null; storedRefreshToken = null
            }
        }
    }

    internal suspend fun deleteAccount(username: String, password: String, pin: String?) {
        val response = authenticatedResponse("/api/auth/account", HttpMethod.Delete, buildJsonObject {
            put("username", username)
            put("password", password)
            if (!pin.isNullOrEmpty()) put("pin", pin)
        })
        checkStatus(response, response.bodyAsText())
    }

    internal suspend fun forgetDeletedAccount() {
        authSession {
            try { if (browser) sessionStore.clear() else clearStoredSession(refreshToken) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { }
            accessToken = null; refreshToken = null; csrf = null; sessionId = null; storedRefreshToken = null
        }
    }

    private suspend fun <T> authSession(block: suspend () -> T): T = refreshGate.withLock {
        ensureOpen()
        if (browser) block() else withNativeSessionStoreLock(sessionStore) { ensureOpen(); block() }
    }

    private fun ensureOpen() {
        if (retired) throw CancellationException("Connection retired")
    }

    // Mark retirement first, then let an already-started rotation finish before closing: new connections serialize credential installation with it.
    fun close() {
        if (retired) return
        retired = true
        if (refreshGate.tryLock()) {
            try { finishClose() } finally { refreshGate.unlock() }
        } else CoroutineScope(Dispatchers.Default).launch {
            refreshGate.withLock { finishClose() }
        }
    }

    suspend fun retire() {
        close()
        refreshGate.withLock { finishClose() }
    }

    private fun finishClose() { client.close(); accessToken = null; refreshToken = null; csrf = null; sessionId = null; storedRefreshToken = null }
}
