package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.state.*
import kotlin.test.*

class AccountSetupFlowTest {
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
    private val store = object : RemoteSessionStore {
        var saved: SavedRemoteSession? = null
        override suspend fun read() = saved
        override suspend fun save(session: SavedRemoteSession) { saved = session }
        override suspend fun clear() { saved = null }
    }

    private class Server {
        val requests = mutableListOf<String>()
        val bodies = mutableMapOf<String, JsonObject>()
        var registerStatus = HttpStatusCode.OK
        var registerBody = """{"access_token":"a0","refresh_token":"r0","session_id":"fam","recovery_code":"fixture-recovery","profiles":[],"profile_id":null}"""
        var profiles = "[]"
        var setupRequired = true
        var omitSetupFlag = false
        var selected: String? = null
    }

    private fun controller(scope: CoroutineScope, server: Server) = ApplicationController(scope, store, remoteFactory = { origin, storage ->
        RemoteConnection(origin, storage, HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            server.requests += "${request.method.value} $path"
            (request.body as? TextContent)?.let { server.bodies["${request.method.value} $path"] = Json.parseToJsonElement(it.text).jsonObject }
            val (body, status) = when {
                path == "/api/auth/device/register" -> server.registerBody to server.registerStatus
                path == "/api/auth/device/login" -> """{"access_token":"a0","refresh_token":"r0","session_id":"fam"}""" to HttpStatusCode.OK
                path == "/api/auth/device/code" -> """{"device_code":"dev-secret","user_code":"12345678","verification_uri":"https://watch.example/device","verification_uri_complete":"https://watch.example/device?code=12345678","expires_in":600,"interval":1}""" to HttpStatusCode.OK
                path == "/api/auth/device/token" -> """{"access_token":"a0","refresh_token":"r0","session_id":"fam"}""" to HttpStatusCode.OK
                path == "/api/bootstrap" -> """{"identity":{${if (server.omitSetupFlag) "" else "\"profile_setup_required\":${server.setupRequired && server.selected == null},"}
                    "account":{"name":"Member"},"profiles":${server.profiles},"profile_id":${server.selected?.let { "\"$it\"" }}},"home":null}""" to HttpStatusCode.OK
                path == "/api/profiles" && request.method == HttpMethod.Post -> {
                    server.profiles = """[{"id":"p1","name":"Ann","avatar_style":"critters","avatar_choice":1,"setup_complete":true}]"""
                    """{"id":"p1"}""" to HttpStatusCode.OK
                }
                path.startsWith("/api/profiles/") && request.method == HttpMethod.Patch -> "{}" to HttpStatusCode.OK
                path == "/api/auth/profile" -> { server.selected = server.bodies["POST $path"]?.get("profile_id")?.jsonPrimitive?.content ?: "p1"; "{}" to HttpStatusCode.OK }
                else -> "{}" to HttpStatusCode.OK
            }
            respond(body, status, jsonHeaders)
        }) { configureTransport() }, browserMode = false, clientDeviceId = { "phone-install-1" })
    })

    @Test fun nativeRegisterRunsRecoveryNameAndDefaultAvatarThenOpensTheProfile() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val server = Server()
        val controller = controller(scope, server)
        try {
            controller.registerAccount("https://watch.example", " member ", "Member", "a long test password"); controller.job!!.join()
            val register = server.bodies.getValue("POST /api/auth/device/register")
            assertEquals("member", register["username"]?.jsonPrimitive?.content)
            assertEquals("Member", register["display_name"]?.jsonPrimitive?.content)
            assertNotNull(register["device_name"]?.jsonPrimitive?.contentOrNull)
            assertEquals("phone-install-1", register["client_device_id"]?.jsonPrimitive?.content)
            assertEquals(Screen.RecoveryCodes, controller.state.value.screen)
            assertEquals("fixture-recovery", controller.state.value.recoveryKit?.codes?.single())
            assertEquals("r0", store.saved?.refreshToken)

            controller.finishAccountEntry(); controller.job!!.join()
            assertEquals(Screen.Profiles, controller.state.value.screen)
            val setup = assertNotNull(controller.state.value.profileSetup)
            assertEquals(ProfileSetupPurpose.FirstProfile, setup.purpose)
            assertEquals("Member", setup.name)
            assertFalse(setup.canGoBack)

            controller.nameProfileSetup(" ")
            assertEquals(ProfileSetupStep.Name, controller.state.value.profileSetup?.step)
            controller.nameProfileSetup(" Ann ")
            assertEquals(ProfileSetupStep.Avatar, controller.state.value.profileSetup?.step)
            controller.finishProfileSetup(skip = true); controller.job!!.join()

            val created = server.bodies.getValue("POST /api/profiles")
            assertEquals("Ann", created["name"]?.jsonPrimitive?.content)
            assertEquals("critters", created["avatar_style"]?.jsonPrimitive?.content)
            assertEquals(1, created["avatar_choice"]?.jsonPrimitive?.int)
            assertTrue("POST /api/auth/profile" in server.requests)
            assertNull(controller.state.value.profileSetup)
            assertNotEquals(Screen.Profiles, controller.state.value.screen)
        } finally { scope.cancel(); controller.connection?.close() }
    }

    @Test fun incompleteProfileIsCompletedInPlaceWithThePickedAvatar() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val server = Server().apply { profiles = """[{"id":"p9","name":"Kid","setup_complete":false}]""" }
        val controller = controller(scope, server)
        try {
            controller.registerAccount("https://watch.example", "member", "Member", "a long test password"); controller.job!!.join()
            controller.finishAccountEntry(); controller.job!!.join()
            val setup = assertNotNull(controller.state.value.profileSetup)
            assertEquals("Kid", setup.name)
            assertEquals("p9", setup.profileId)
            controller.nameProfileSetup("Kid")
            controller.pickProfileSetupAvatar("clay", 4)
            controller.finishProfileSetup(); controller.job!!.join()
            val patch = server.bodies.getValue("PATCH /api/profiles/p9")
            assertEquals("clay", patch["avatar_style"]?.jsonPrimitive?.content)
            assertEquals(4, patch["avatar_choice"]?.jsonPrimitive?.int)
            assertFalse("POST /api/profiles" in server.requests)
        } finally { scope.cancel(); controller.connection?.close() }
    }

    @Test fun takenUsernameKeepsTheFormAndLeavesNoConnection() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val server = Server().apply { registerStatus = HttpStatusCode.Conflict; registerBody = """{"code":"username_taken","error_code":"username_taken"}""" }
        val controller = controller(scope, server)
        try {
            controller.registerAccount("https://watch.example", "member", "Member", "a long test password"); controller.job!!.join()
            assertEquals(USERNAME_TAKEN, controller.state.value.error)
            assertEquals(Screen.Connect, controller.state.value.screen)
            assertNull(controller.connection)
            assertNull(controller.state.value.profileSetup)
        } finally { scope.cancel(); controller.connection?.close() }
    }

    @Test fun relativeAvatarPathsResolveAgainstTheServer() {
        val management = ProfileManagement(listOf(ServerProfile("1", "Ann", avatar_url = "/api/avatars/1/critters-1.png"),
            ServerProfile("2", "Bo", avatar_url = "https://watch.example/api/avatars/1/clay-4.png")),
            FeatureAvailability("Available").let { ProfileCapabilities(it, it, it, it, it, it) },
            ParentAccess(false, false, false))
        val served = management.servedFrom("https://watch.example").profiles.map { it.avatar_url }
        assertEquals(listOf("https://watch.example/api/avatars/1/critters-1.png", "https://watch.example/api/avatars/1/clay-4.png"), served)
    }

    @Test fun pairedTvSigningInToEmptyAccountTriggersProfileSetup() = runBlocking {
        for (omitFlag in listOf(false, true)) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val server = Server().apply { omitSetupFlag = omitFlag }
            val controller = controller(scope, server)
            try {
                controller.startDevicePairing("https://watch.example")
                withTimeout(5_000) { while (controller.state.value.screen != Screen.Profiles) delay(25) }
                val setup = assertNotNull(controller.state.value.profileSetup, "omitFlag=$omitFlag should enter profile setup")
                assertEquals(ProfileSetupPurpose.FirstProfile, setup.purpose)
                assertEquals("Member", setup.name)
            } finally { controller.cancelDevicePairing(); scope.cancel(); controller.connection?.close() }
        }
    }

    @Test fun addProfileCompletesThroughSetupStepsAndReturnsToWhosWatching() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val server = Server().apply {
            profiles = """[{"id":"p0","name":"Owner","avatar_style":"critters","avatar_choice":1,"setup_complete":true}]"""
            setupRequired = false
        }
        val controller = controller(scope, server)
        try {
            controller.connect("https://watch.example", "owner", "a long test password"); controller.job!!.join()
            assertEquals(Screen.Profiles, controller.state.value.screen)
            assertNull(controller.state.value.profileSetup)
            controller.beginAddProfile()
            val setup = assertNotNull(controller.state.value.profileSetup)
            assertEquals(ProfileSetupPurpose.AddProfile, setup.purpose)
            assertTrue(setup.canGoBack)
            controller.nameProfileSetup("Kid")
            controller.pickProfileSetupAvatar("clay", 4)
            controller.finishProfileSetup(); controller.job!!.join()
            val created = server.bodies.getValue("POST /api/profiles")
            assertEquals("Kid", created["name"]?.jsonPrimitive?.content)
            assertEquals("clay", created["avatar_style"]?.jsonPrimitive?.content)
            assertEquals(4, created["avatar_choice"]?.jsonPrimitive?.int)
            assertEquals(Screen.Profiles, controller.state.value.screen)
            assertNull(controller.state.value.profileSetup)
        } finally { scope.cancel(); controller.connection?.close() }
    }
}
