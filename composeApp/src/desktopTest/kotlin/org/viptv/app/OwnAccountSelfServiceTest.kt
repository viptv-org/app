package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.viptv.app.connection.*
import org.viptv.app.features.live.LiveLockedWho
import org.viptv.app.features.live.LiveMemberWho
import org.viptv.app.features.live.LiveNoSourcePage
import org.viptv.app.features.settings.GatewaySettings
import org.viptv.app.state.*
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class OwnAccountSelfServiceTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private object NoSavedSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun state(role: String, account: Boolean = role == "owner", own: Boolean? = null,
        management: ProfileManagement? = parentFixture(), selected: String = "1") =
        ApplicationState(selectedProfile = selected, accountRole = role, manageAccount = account,
            manageOwnAccount = own, profileManagement = management)

    @Test fun ownAccountWritesFollowTheServerCapabilityAndOnlyTheOwnerShares() {
        assertEquals(OwnAccountGate.Allowed, state("member", own = true).ownAccountGate)
        assertEquals(OwnAccountGate.Allowed, state("owner", own = true).ownAccountGate)
        assertEquals(OwnAccountGate.Allowed, state("device", own = true).ownAccountGate, "a paired session is never re-gated")
        assertEquals(OwnAccountGate.ParentLocked, state("device", own = false).ownAccountGate)
        assertTrue(state("owner", own = true).sharesGatewaysWithAllAccounts)
        assertFalse(state("member", own = true).sharesGatewaysWithAllAccounts, "a member never shares with all accounts")
        assertFalse(state("member", account = true, own = true).sharesGatewaysWithAllAccounts)
    }

    @Test fun anOlderServerKeepsOwnAccountWritesForTheOwnerOnly() {
        assertEquals(OwnAccountGate.Allowed, state("owner").ownAccountGate)
        assertEquals(OwnAccountGate.OwnerOnly, state("member").ownAccountGate, "a missing field never promotes a member")
        assertEquals(OwnAccountGate.ParentLocked, state("owner", own = false).ownAccountGate, "an explicit false wins over the fallback")
    }

    @Test fun aLockedKidsProfileIsGatedUntilTheHouseholdPinUnlocksIt() {
        val locked = parentFixture(kids = true, unlocked = false, restricted = true)
        assertEquals(OwnAccountGate.ParentLocked, state("member", own = true, management = locked, selected = "2").ownAccountGate,
            "a stale capability cannot bypass a known lock")
        assertEquals(OwnAccountGate.ParentLocked, state("owner", own = true, management = locked, selected = "2").ownAccountGate)
        assertFalse(state("owner", own = true, management = locked, selected = "2").sharesGatewaysWithAllAccounts)
        val unlocked = parentFixture(kids = true, unlocked = true, restricted = true)
        assertEquals(OwnAccountGate.Allowed, state("member", own = true, management = unlocked, selected = "2").ownAccountGate)
    }

    @Test fun theCapabilityIsReadFromTheIdentityAndTheBootstrap(): Unit = runBlocking {
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        var capabilities = """{"manage_account":false,"manage_own_account":true,"manage_integrations":true}"""
        val client = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/auth/me" -> respond("""{"account":{"id":"2","username":"kid","name":"Kid","role":"member"},"role":"member","capabilities":$capabilities}""", headers = json)
                else -> respond("{}", headers = json)
            }
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", NoSavedSession, client, browserMode = false)
        try {
            remote.accountIdentity()
            assertEquals(true, remote.ownAccountManagementReported)
            assertTrue(remote.accountAccess!!.managesOwnAccount)
            capabilities = """{"manage_account":false}"""
            remote.accountIdentity()
            assertNull(remote.ownAccountManagementReported, "an older server leaves the capability unknown")
            assertFalse(remote.accountAccess!!.managesOwnAccount)
        } finally { remote.close() }
    }

    @Test fun unlockingTheHouseholdRereadsTheAccountCapability(): Unit = runBlocking {
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        var unlocked = false
        val client = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/parent/unlock" -> { unlocked = true; respond("{}", headers = json) }
                "/api/profiles" -> respond(Json.encodeToString(parentFixture(kids = true, unlocked = unlocked, restricted = true)), headers = json)
                "/api/auth/me" -> respond("""{"account":{"id":"2","username":"viewer","name":"Viewer","role":"member"},"role":"member",""" +
                    """"capabilities":{"manage_account":false,"manage_own_account":$unlocked,"manage_integrations":$unlocked}}""", headers = json)
                else -> respond("{}", headers = json)
            }
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", NoSavedSession, client, browserMode = false)
        val controller = ApplicationController(this, NoSavedSession)
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "2", accountRole = "member",
            manageOwnAccount = false, parentSettings = parentFixture(kids = true, unlocked = false, restricted = true))
        try {
            assertEquals(OwnAccountGate.ParentLocked, controller.state.value.ownAccountGate)
            controller.unlockParentControls("1234"); controller.job?.join()
            val deadline = System.currentTimeMillis() + 5_000
            while (controller.state.value.manageOwnAccount != true && System.currentTimeMillis() < deadline) kotlinx.coroutines.delay(10)
            assertEquals(OwnAccountGate.Allowed, controller.state.value.ownAccountGate, "the unlocked session reads its writes")
        } finally { remote.close() }
    }

    private val mine = Gateway("g1", "Home transcoder", "https://home.example/", "home", 10, true, 1, can_manage = true)
    private val ownerShared = Gateway("g2", "Server transcoder", "https://server.example/", "server", 20, true, 1,
        can_manage = true, share_with_all_accounts = true)
    private val foreignShared = Gateway("g3", "Owner transcoder", "https://owner.example/", "owner", 30, true, 1,
        can_manage = false, share_with_all_accounts = true)
    private val granted = Gateway("g4", "Friend transcoder", "https://friend.example/", "friend", 40, true, 1, can_manage = false)

    private inner class GatewayPage(items: List<Gateway>, canManage: Boolean = true, canShare: Boolean = false,
        note: String? = null) : AutoCloseable {
        val shares = mutableListOf<Pair<String, Boolean>>()
        private var clock = 0L
        private val scene = ImageComposeScene(900, 2200, Density(1f)) {
            ViptvTheme(false) {
                GatewaySettings(GatewaySnapshot(items), emptyMap(), emptyMap(), false, null, null, null, null,
                    {}, {}, { _, _ -> }, {}, { _, _, _ -> }, { _, _ -> }, {},
                    canManage = canManage, readOnlyNote = note, canShare = canShare, share = { id, on -> shares += id to on })
            }
        }
        fun render() = repeat(8) { scene.render(clock++ * 16_666_667L).close() }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        fun texts() = nodes().map(::text).filter { it.isNotEmpty() }
        fun count(value: String) = texts().count { it == value }
        fun toggles() = nodes().filter { it.config.getOrNull(SemanticsProperties.ToggleableState) != null }
        fun click(value: String) {
            clock = scene.clickWhenReady(what = "a clickable '$value'", from = clock / FRAME_NANOS) {
                nodes().firstOrNull { text(it) == value && it.config.contains(SemanticsActions.OnClick) }
                    ?: nodes().firstOrNull { node -> text(node) == value }?.let { label -> nodes().firstOrNull { it.config.contains(SemanticsActions.OnClick) && it.boundsInRoot.contains(label.boundsInRoot.center) } }
            } * FRAME_NANOS
            render()
        }
        override fun close() = scene.close()
    }

    @Test fun eachGatewayReadsWhoCanUseIt() {
        GatewayPage(listOf(mine, ownerShared, foreignShared, granted)).use { page ->
            page.render()
            assertEquals(1, page.count("Yours"))
            assertEquals(1, page.count("Yours · Shared with all server accounts"))
            assertEquals(1, page.count("Shared with all server accounts"))
            assertEquals(1, page.count("Shared with your account"))
        }
    }

    @Test fun aMemberManagesItsOwnGatewaysAndReadsSharedOnesWithoutWrites() {
        GatewayPage(listOf(mine, foreignShared, granted), canManage = true, canShare = false).use { page ->
            page.render()
            assertEquals(1, page.count("Register gateway"), "a member registers its own gateways")
            assertEquals(3, page.count("Check capacity"), "every usable gateway can be checked")
            assertEquals(1, page.count("Replace"), "only the member's own gateway can be replaced")
            assertEquals(1, page.count("Delete"))
            assertEquals(1, page.count("Access"))
            assertEquals(1, page.toggles().size, "only the member's own gateway has its enable switch")
            assertEquals(0, page.count("Share with all server accounts"), "a member has no sharing switch")
            assertFalse(page.texts().any { it.startsWith("Only the account owner") })
        }
    }

    @Test fun theServerOwnerSharesItsOwnGatewaysAndConfirmsBeforeStopping() {
        GatewayPage(listOf(mine, ownerShared, foreignShared), canShare = true).use { page ->
            page.render()
            assertEquals(2, page.count("Share with all server accounts"), "the switch sits only on gateways the owner registered")
            val switches = page.toggles()
            assertEquals(4, switches.size, "two enable switches and two sharing switches")
            val shareOn = switches.filter { it.config.getOrNull(SemanticsProperties.ToggleableState) == androidx.compose.ui.state.ToggleableState.Off }
            shareOn.last().config[SemanticsActions.OnClick].action!!.invoke(); page.render()
            assertEquals(listOf("g1" to true), page.shares, "turning sharing on saves at once")
            val sharing = page.toggles()[3]
            sharing.config[SemanticsActions.OnClick].action!!.invoke(); page.render()
            assertTrue("Stop sharing Server transcoder?" in page.texts(), "turning it off asks first: ${page.texts()}")
            assertTrue("Accounts without their own access lose this gateway at their next playback." in page.texts())
            page.click("Cancel")
            assertEquals(listOf("g1" to true), page.shares, "Cancel leaves the gateway shared")
            page.toggles()[3].config[SemanticsActions.OnClick].action!!.invoke(); page.render()
            page.click("Stop sharing")
            assertEquals(listOf("g1" to true, "g2" to false), page.shares)
        }
    }

    @Test fun aLockedKidsProfileReadsGatewaysWithTheUnlockNote() {
        GatewayPage(listOf(foreignShared), canManage = false, note = parentLockedNote).use { page ->
            page.render()
            assertTrue(parentLockedNote in page.texts())
            assertEquals(0, page.count("Register gateway"))
            assertEquals(1, page.count("Check capacity"))
        }
    }

    @Test fun sharingSavesOptimisticallyAndRevertsWithTheOwnerLine(): Unit = runBlocking {
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        val patches = EngineRequests<String>()
        var refuse = false
        val client = HttpClient(MockEngine { request ->
            when {
                request.method == HttpMethod.Patch -> {
                    patches += (request.body as TextContent).text
                    if (refuse) respond("""{"error":"owner","error_code":"owner_required"}""", HttpStatusCode.Forbidden, json)
                    else respond("{}", headers = json)
                }
                request.url.encodedPath == "/api/gateways" -> respond(
                    """{"items":[${Json.encodeToString(mine.copy(share_with_all_accounts = !refuse))}],"secret_storage_configured":true}""", headers = json)
                else -> respond("{}", headers = json)
            }
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", NoSavedSession, client, browserMode = false)
        val controller = ApplicationController(this, NoSavedSession)
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1", gateways = GatewaySnapshot(listOf(mine)))
        val target = gatewayTarget("g1", GATEWAY_SHARE_ACTION)
        try {
            controller.setGatewaySharing("g1", true)
            assertTrue(controller.state.value.gateways!!.items.single().share_with_all_accounts, "the switch moves in the same frame")
            assertTrue(controller.state.value.mutations.isPending(target))
            controller.mutationJobs[target]?.join()
            assertEquals("""{"share_with_all_accounts":true}""", patches.single())
            assertTrue(controller.state.value.gateways!!.items.single().share_with_all_accounts)

            refuse = true
            controller.setGatewaySharing("g1", false)
            assertFalse(controller.state.value.gateways!!.items.single().share_with_all_accounts)
            controller.mutationJobs[target]?.join()
            assertTrue(controller.state.value.gateways!!.items.single().share_with_all_accounts, "a refused save puts the switch back")
            assertEquals(gatewayShareOwnerOnly, controller.state.value.mutations.failure(target))
        } finally { remote.close() }
    }

    @Test fun theLiveWhoLineNamesALockedProfileAndKeepsTheMemberLineForOlderServers() {
        assertEquals(null, who(AccountAccess("member", false, manageIntegrations = true)))
        assertEquals(LiveLockedWho, who(AccountAccess("member", false, manageIntegrations = false)))
        assertEquals(LiveLockedWho, who(AccountAccess("owner", true, manageIntegrations = false)))
        assertEquals(LiveMemberWho, who(AccountAccess("member", false)))
        assertEquals(null, who(AccountAccess("owner", true)))
    }

    private fun who(access: AccountAccess): String? {
        var clock = 0L
        val scene = ImageComposeScene(1280, 800, Density(1f)) {
            ViptvTheme(false) { LiveNoSourcePage(false, access, false, false, {}, {}, {}, {}) }
        }
        try {
            repeat(8) { scene.render(clock++ * 16_666_667L).close() }
            val texts = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
                .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { text -> text.text } }
            val actions = "Set up live TV" in texts
            assertEquals(access.managesSources, actions, "setup actions follow manage_integrations: $texts")
            return listOf(LiveLockedWho, LiveMemberWho).firstOrNull { it in texts }
        } finally { scene.close() }
    }
}
