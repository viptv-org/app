package org.viptv.app

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import io.ktor.http.isSuccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.connection.ApprovedTitle
import org.viptv.app.connection.BlockedTitle
import org.viptv.app.connection.HistoryCorrection
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.ParentTitleItem
import org.viptv.app.connection.ParentTitleRow
import org.viptv.app.connection.ParentTitlesState
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.state.*
import org.viptv.engine.wire.HistoryEntry
import kotlin.test.assertEquals

private const val CHILD = "/api/profiles/2"

internal class LeftWrite(val by: String, val ask: String, val answers: Map<String, String> = emptyMap(),
    val saved: Map<String, String> = emptyMap(), val open: ApplicationController.() -> Unit = { navigate(Screen.Settings) }, val press: ApplicationController.() -> Unit)

private fun xtream(id: Int) = """{"id":$id,"name":"Harbor TV","enabled":true,"enable_live":true,"enable_movies":true,"enable_series":true,""" +
    """"credentials_encrypted":true,"refresh":{"state":"succeeded","error":null}}"""

private fun titleWrite(by: String, ask: String, answers: Map<String, String> = emptyMap(), open: ApplicationController.() -> Unit, press: ApplicationController.() -> Unit) =
    LeftWrite(by, ask, mapOf("GET /api/profiles/1/library/membership" to """{"identities":[],"revision":1,"complete":true}""") + answers, open = open, press = press)

private val twoAddons = listOf("Quiet Orbit", "Paper Lantern")

private fun addonWrite(by: String, ask: String, saved: Map<String, String> = emptyMap(), open: ApplicationController.() -> Unit = {}, press: ApplicationController.() -> Unit) =
    LeftWrite(by, ask, addonAnswers(twoAddons) + ("PUT $SOURCES" to "{}") + ("DELETE $SOURCES/source0" to "{}"), saved,
        open = { navigate(Screen.Settings); refreshAddons(); open() }, press = press)

private fun xtreamWrite(by: String, ask: String, answer: String = xtream(1), press: ApplicationController.() -> Unit) =
    LeftWrite(by, ask, mapOf("GET /api/iptv/live-default" to "{}", ask to answer), open = { navigate(Screen.Settings); refreshServerSources() }, press = press)

private fun gatewayWrite(by: String, ask: String, saved: Map<String, String> = emptyMap(), press: ApplicationController.() -> Unit) =
    LeftWrite(by, ask, gatewayAnswers + ("DELETE $GATEWAYS/g0" to "{}") + ("POST $GATEWAYS/g0/check" to """{"ok":true}"""), saved, open = { navigate(Screen.Settings); refreshGateways() }, press = press)

private val devices = accountFixture.replace(""""can_sign_out_all":true""", """"can_sign_out_all":true,"can_sign_out_others":true""")

private fun deviceWrite(by: String, ask: String, answer: String = "{}", press: ApplicationController.() -> Unit) =
    LeftWrite(by, ask, mapOf("GET /api/account/devices" to devices, ask to answer), open = { navigate(Screen.Settings); refreshAccountDevices() }, press = press)

private fun profileWrite(by: String, ask: String, answer: String = "{}", open: ApplicationController.() -> Unit = { navigate(Screen.Settings) }, press: ApplicationController.() -> Unit) =
    LeftWrite(by, ask, mapOf(ask to answer), open = open, press = press)

private fun householdWrite(by: String, ask: String, answer: String = "{}", saved: Map<String, String> = emptyMap(), press: ApplicationController.() -> Unit) =
    LeftWrite(by, ask, mapOf(ask to answer), saved, open = { navigate(Screen.Settings); refreshParentControls() }, press = press)

private fun parentTitleWrite(by: String, ask: String, answer: String, press: ApplicationController.() -> Unit) =
    LeftWrite(by, ask, mapOf(ask to answer), open = {
        navigate(Screen.Settings)
        mutable.value = state.value.copy(parentTitles = ParentTitlesState("2", "Child", loaded = true, blockedLoaded = true,
            approved = listOf(ApprovedTitle("movie-1", "movie")), blocked = listOf(BlockedTitle("movie-2", "movie")),
            rows = listOf(ParentTitleRow("addon-7", "Harbor", "stremio", 7, items = listOf(ParentTitleItem(firstCard, approval_supported = true))))))
    }, press = press)

private fun gateways(change: (String) -> String) = mapOf("GET $GATEWAYS" to change(gatewayAnswers.getValue("GET $GATEWAYS")))

private val firstAddonOff = addonAnswers(twoAddons).let { listed -> mapOf(
    "GET $INTEGRATIONS" to listed.getValue("GET $INTEGRATIONS").replace(""""addon:1","enabled":["Discovery"]""", """"addon:1","enabled":[]"""),
    "GET $ADDONS" to listed.getValue("GET $ADDONS").replace("not_sharing", "profile_disabled").replace(""""profile_enabled":true""", """"profile_enabled":false""")) }

private val removedFromContinueWatching = mapOf(VISIBILITY to hiddenFromContinue)
private val watched = mapOf(CORRECTION to """{"watched":true}""")
private val preferences = mapOf("PUT $PREFERENCES" to PLAYER_PREFERENCES)
private const val LIVE_FAVORITE = "PUT /api/profiles/1/live/channel-0/favorite"

internal val leftWrites: List<LeftWrite> = listOf(
    titleWrite("toggleFavorite", "PUT /api/profiles/1/library", open = { open(firstCard) }) { toggleFavorite(firstCard) },
    titleWrite("removeFromMyList", "DELETE /api/profiles/1/library", mapOf("DELETE /api/profiles/1/library/movie/movie-0" to "{}"),
        open = { navigate(Screen.Library) }) { removeFromMyList(firstCard) },
    titleWrite("undoMyListRemoval", "PUT /api/profiles/1/library", open = { navigate(Screen.Library) }) { undoMyListRemoval(MyListUndo("1", firstCard, 0)) },
    titleWrite("removeFromContinueWatching", VISIBILITY, removedFromContinueWatching, open = { navigate(Screen.ContinueWatching) }) { removeFromContinueWatching(firstCard) },
    titleWrite("undoRemoveFromContinueWatching", VISIBILITY, removedFromContinueWatching, open = {
        navigate(Screen.ContinueWatching)
        mutable.value = state.value.copy(continueUndo = ContinueUndo("1", firstCard, 0).also { it.hidden = true })
    }) { undoRemoveFromContinueWatching() },
    titleWrite("toggleWatched", CORRECTION, watched, open = { open(firstCard) }) { toggleWatched(firstCard) },
    titleWrite("clearHistory", "DELETE /api/profiles/1/history", mapOf("DELETE /api/profiles/1/history" to "{}"), open = { navigate(Screen.History) }) { clearHistory() },
    titleWrite("correctHistory", CORRECTION, watched, open = { navigate(Screen.History) }) {
        correctHistory(HistoryDisplay(HistoryEntry(firstCard, 0L), "Today"), HistoryCorrection.Watched) },
    LeftWrite("toggleLiveFavorite", LIVE_FAVORITE, mapOf(LIVE_FAVORITE to """{"channel_ids":["channel-0"]}"""), open = { navigate(Screen.Live) }) { toggleLiveFavorite("channel-0") },
    LeftWrite("updatePreferences", "PUT $PREFERENCES", preferences, open = { navigate(Screen.Settings); refreshPreferences() }) {
        updatePreferences(ProfilePreferences(preferred_audio_language = "fr"), "Preferred audio") },
    LeftWrite("rememberAudioLanguage", "PUT $PREFERENCES", preferences, open = { navigate(Screen.Settings); refreshPreferences() }) { rememberAudioLanguage("es") },
    LeftWrite("savePlaybackPreferences", "PUT $PREFERENCES", preferences, open = { navigate(Screen.Settings); refreshPreferences() }) {
        savePlaybackPreferences(ProfilePreferences(subtitle_font_scale = 1.5)) },
    addonWrite("installAddon", "POST $ADDONS?", addonAnswers(twoAddons + "Harbor")) { installAddon("https://addons.example/manifest.json") },
    addonWrite("toggleAddon", "PUT $INTEGRATIONS", firstAddonOff) { toggleAddon("addon:1", false) },
    addonWrite("removeAddon", "DELETE $ADDONS/1", addonAnswers(twoAddons, listed = listOf(1))) { removeAddon("addon:1") },
    addonWrite("reorderAddons", "PUT $ADDONS/order", addonAnswers(twoAddons, listed = listOf(1, 0))) { reorderAddons(listOf("addon:2", "addon:1")) },
    addonWrite("setAddonTrackingConsent", "PUT /api/profiles/1/addons/1/tracking-consent", addonAnswers(twoAddons, shared = true)) { setAddonTrackingConsent("addon:1", consented = true) },
    addonWrite("configureSourceIntegration", "PUT $SOURCES", open = { refreshSourceIntegrations() }) { configureSourceIntegration("source0", JsonObject(emptyMap())) },
    addonWrite("removeSourceIntegration", "DELETE $SOURCES/source0", open = { refreshSourceIntegrations() }) { removeSourceIntegration("source0") },
    xtreamWrite("createXtreamConnection", "POST /api/iptv/connections", xtream(2)) {
        createXtreamConnection("Garage", "https://garage.example", "viewer", "fixture-password", XtreamScopes()) },
    xtreamWrite("updateXtreamConnection", "PATCH /api/iptv/connections/1") { updateXtreamConnection(1, "Den", XtreamScopes()) },
    xtreamWrite("replaceXtreamPassword", "PUT /api/iptv/connections/1/credentials") { replaceXtreamPassword(1, "fixture-password") },
    xtreamWrite("checkXtreamConnection", "POST /api/iptv/connections/1/check") { checkXtreamConnection(1) },
    xtreamWrite("syncXtreamConnection", "POST /api/iptv/connections/1/refresh", """{"state":"queued","error":null}""") { syncXtreamConnection(1) },
    xtreamWrite("setXtreamDefaultLive", "PUT /api/iptv/live-default", """{"catalog_id":1}""") { setXtreamDefaultLive(1) },
    xtreamWrite("deleteXtreamConnection", "DELETE /api/iptv/connections/1", """{"ok":true}""") { deleteXtreamConnection(1) },
    gatewayWrite("setGatewayEnabled", "PATCH $GATEWAYS/g0", gateways { it.replace(""""enabled":true""", """"enabled":false""") }) { setGatewayEnabled("g0", false) },
    gatewayWrite("setGatewaySharing", "PATCH $GATEWAYS/g0", gateways { it.replace(""""can_manage":true""", """"can_manage":true,"share_with_all_accounts":true""") }) { setGatewaySharing("g0", true) },
    gatewayWrite("deleteGateway", "DELETE $GATEWAYS/g0", mapOf("GET $GATEWAYS" to """{"items":[],"secret_storage_configured":true}""")) { deleteGateway("g0") },
    gatewayWrite("checkGateway", "POST $GATEWAYS/g0/check") { checkGateway("g0") },
    gatewayWrite("grantGatewayAccess", "PUT $GATEWAYS/g0/grants") { grantGatewayAccess("g0", 2) },
    gatewayWrite("revokeGatewayAccess", "PUT $GATEWAYS/g0/grants", mapOf("GET $GATEWAYS/g0/grants" to """{"items":[]}""")) { revokeGatewayAccess("g0", 2) },
    deviceWrite("renameDevice", "PATCH /api/account/devices/other-family", """{"device":{"id":"other-family","name":"Den","kind":"device","created_at":1791896400,"current":false,"can_sign_out":true}}""") { renameDevice("other-family", "Den") },
    deviceWrite("signOutDevice", "DELETE /api/account/devices/other-family") { signOutDevice("other-family") },
    deviceWrite("signOutOtherDevices", "POST /api/account/devices/sign-out-others") { signOutOtherDevices() },
    LeftWrite("setAllowNewAccounts", "PATCH /api/auth/admin/settings", mapOf("PATCH /api/auth/admin/settings" to """{"registration_enabled":false}"""),
        open = { navigate(Screen.Settings); refreshAdminServerSettings() }) { setAllowNewAccounts(false) },
    profileWrite("createProfile", "POST /api/profiles", """{"id":"3"}""", open = { manageProfiles(); navigate(Screen.Profiles) }) { createProfile("Robin") },
    profileWrite("finishProfileSetup", "POST /api/profiles", """{"id":"3"}""", open = {
        navigate(Screen.Profiles); beginAddProfile(); nameProfileSetup("Robin")
    }) { finishProfileSetup(skip = true) },
    profileWrite("renameProfile", "PATCH $CHILD", open = { editProfile("2") }) { renameProfile("Robin", "") },
    profileWrite("setProfileAvatar", "PATCH $CHILD", open = { editProfile("2") }) { setProfileAvatar("clay", 2, "") },
    profileWrite("deleteProfile", "DELETE $CHILD", open = { editProfile("2") }) { deleteProfile("") },
    profileWrite("saveProfileName", "PATCH /api/profiles/1") { saveProfileName("Robin", "") },
    profileWrite("setSelectedProfileAvatar", "PATCH /api/profiles/1") { setSelectedProfileAvatar("clay", 2, "") },
    profileWrite("saveProfileKids", "PUT /api/profiles/1/kids", Json.encodeToString(parentKids(true))) { saveProfileKids(parentKids(true), "") },
    householdWrite("changeParentPin", "PUT /api/parent/pin") { changeParentPin("4826", "1357") },
    householdWrite("changeKidsPolicy", "PUT $CHILD/kids", Json.encodeToString(parentKids(true))) { changeKidsPolicy("2", parentKids(true)) },
    householdWrite("changeProfileLeavePin", "PUT $CHILD/pin", saved = mapOf("GET $CHILD/pin" to """{"availability":"Available","configured":true}""")) { changeProfileLeavePin("2", "4826", "1357") },
    parentTitleWrite("blockParentTitle", "POST $CHILD/blocked", """{"blocked":true}""") { blockParentTitle(firstCard) },
    parentTitleWrite("unblockParentTitle", "POST $CHILD/blocked", """{"blocked":false}""") { unblockParentTitle(state.value.parentTitles!!.blocked.single()) },
    parentTitleWrite("approveParentTitle", "POST $CHILD/approvals", """{"approved":true}""") { approveParentTitle("addon-7", firstCard) },
    parentTitleWrite("revokeParentTitle", "POST $CHILD/approvals", """{"approved":false}""") { revokeParentTitle(state.value.parentTitles!!.approved.single()) },
)

internal class WriteViewer(private val write: LeftWrite) : AutoCloseable {
    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    val clock = ControllerClock()
    val server = RetryServer().also { it.answers += addonAnswers(emptyList()) + write.answers; it.household = parentFixture(leavePin = true) }
    val controller = ApplicationController(clock.scope, NoSession)
    val state get() = controller.state.value
    val release = CompletableDeferred<Unit>()
    var holding = false
    var opening: CompletableDeferred<Unit>? = null
    var refused = false
    var sent = 0
    var landed = 0
    val bodies = mutableListOf<String>()
    val saidBesideTheControl get() = state.mutations.entries.values.any { it.phase == MutationPhase.Failed }
    private val remote = RemoteConnection("https://watch.example", NoSession, clock.server { reply(it) }, browserMode = false)

    private suspend fun MockRequestHandleScope.reply(request: HttpRequestData): HttpResponseData {
        if (request.url.encodedPath == "/api/auth/profile") server.selected = "2"
        if (request.url.encodedPath.startsWith("/api/meta/")) opening?.await()
        val asks = holding && "${request.method.value} ${request.url.encodedPath}?".startsWith(write.ask)
        if (asks) { sent++; bodies += (request.body as? TextContent)?.text.orEmpty(); release.await() }
        if (asks && refused) return respond("""{"error":"The server did not answer."}""", HttpStatusCode.BadGateway, headersOf(HttpHeaders.ContentType, "application/json"))
        return server.answer(this, request).also { if (asks && it.statusCode.isSuccess()) { landed++; server.answers += write.saved } }
    }

    init {
        val boot = clock.act { remote.bootstrap() }
        remote.v4Supported = false
        controller.connection = remote
        controller.accept(boot)
        clock.settle()
        controller.mutable.value = state.copy(accountIdentity = AccountIdentity("1", "viewer", "Viewer", "owner"), accountRole = "owner",
            manageAccount = true, manageIntegrations = true, profiles = server.household.cards(), profileManagement = server.household,
            parentSettings = server.household, managingProfiles = false)
        controller.navigate(Screen.Movies); clock.settle()
        write.open(controller); clock.settle()
        assertEquals(null, state.error, "the page before the press")
    }

    fun press() {
        holding = true
        write.press(controller); clock.settle()
        assertEquals(1, sent, "the write left for the server")
    }

    fun answer() { release.complete(Unit); clock.settle() }

    fun problems(expected: Int): List<String> = listOfNotNull(
        "the server never got it".takeIf { landed != expected },
        "a write is still pending".takeIf { MutationKind.entries.any(state.mutations::running) },
        "a star keeps its guess".takeIf { state.savedOverrides.isNotEmpty() },
        "the page says ${state.error}".takeIf { state.error != null },
        "the page is busy".takeIf { state.busy })

    override fun close() { controller.job?.cancel(); clock.close(); remote.close() }
}
