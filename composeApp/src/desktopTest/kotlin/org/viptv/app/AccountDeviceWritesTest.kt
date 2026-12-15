package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.state.*
import kotlin.test.*

class AccountDeviceWritesTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun device(id: String, current: Boolean = false, name: String = id) =
        AccountDevice(id, name, "device", 1, current = current, can_sign_out = !current, client = "android-tv/1.0", can_rename = true)

    private val snapshot = AccountDevices(AccountIdentity("a", "member", "Member", "member"),
        listOf(device("me", current = true), device("tv"), device("phone")), can_sign_out_all = true, can_sign_out_others = true)

    private fun list(vararg devices: AccountDevice) = Json.encodeToString(AccountDevices.serializer(), snapshot.copy(devices = devices.toList()))

    private inner class Fixture(scope: CoroutineScope, scheduler: TestCoroutineScheduler,
        reply: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) {
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val client = HttpClient(MockEngine) {
            engine { dispatcher = StandardTestDispatcher(scheduler); addHandler(reply) }
            configureTransport()
        }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = true)
        val controller = ApplicationController(scope, store).also {
            it.connection = remote
            it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1", accountDevices = snapshot)
        }
        val devices get() = controller.state.value.accountDevices?.devices.orEmpty()
        fun close() { controller.mutationJobs.values.toList().forEach { it.cancel() }; remote.close() }
    }

    @Test fun renamingSavesTheTrimmedNameAndKeepsTheRowInPlace() = runTest {
        var sent: JsonObject? = null
        val f = Fixture(this, testScheduler) { request ->
            assertEquals(HttpMethod.Patch, request.method)
            assertEquals("/api/account/devices/tv", request.url.encodedPath)
            sent = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            respond("""{"device":${Json.encodeToString(AccountDevice.serializer(), device("tv", name = "Den TV"))}}""", headers = json)
        }
        try {
            val target = MutationTarget(MutationKind.Account, renameDeviceTarget("tv"))
            f.controller.renameDevice("tv", "  Den\u0007 TV  ")
            assertTrue(f.controller.state.value.mutations.isPending(target), "Save reads Saving… in the frame of the press")
            advanceUntilIdle()
            assertEquals("Den TV", sent?.get("name")?.jsonPrimitive?.content)
            assertEquals(listOf("me", "tv", "phone"), f.devices.map { it.id })
            assertEquals("Den TV", f.devices[1].name)
            assertNull(f.controller.state.value.mutations.failure(target))
        } finally { f.close() }
    }

    @Test fun aRefusedRenameKeepsItsLineAndAGoneDeviceLeavesTheList() = runTest {
        var status = HttpStatusCode.BadRequest
        val f = Fixture(this, testScheduler) { request ->
            if (request.method == HttpMethod.Get) respond(list(device("me", current = true), device("phone")), headers = json)
            else respond("""{"error":"x","error_code":"${if (status == HttpStatusCode.NotFound) "device_not_found" else "device_name_invalid"}"}""", status, json)
        }
        try {
            val target = MutationTarget(MutationKind.Account, renameDeviceTarget("tv"))
            f.controller.renameDevice("tv", "x")
            advanceUntilIdle()
            assertEquals("Use 1 to 80 characters.", f.controller.state.value.mutations.failure(target))
            assertEquals("tv", f.devices[1].name, "a refused rename changes nothing")
            status = HttpStatusCode.NotFound
            f.controller.dismissMutationFailure(target)
            f.controller.renameDevice("tv", "Den TV")
            advanceUntilIdle()
            assertEquals("This device is no longer signed in.", f.controller.state.value.mutations.failure(target))
            assertEquals(listOf("me", "phone"), f.devices.map { it.id })
            status = HttpStatusCode.InternalServerError
            f.controller.dismissMutationFailure(target)
            f.controller.renameDevice("phone", "Pocket")
            advanceUntilIdle()
            assertEquals("Could not rename the device. Try again.",
                f.controller.state.value.mutations.failure(MutationTarget(MutationKind.Account, renameDeviceTarget("phone"))))
        } finally { f.close() }
    }

    @Test fun signingOutEveryOtherDeviceLeavesOnlyThisOneEvenWhenARefreshIsStale() = runTest {
        val calls = EngineRequests<Pair<HttpMethod, String>>()
        val f = Fixture(this, testScheduler) { request ->
            calls += request.method to request.url.encodedPath
            if (request.method == HttpMethod.Get) respond(list(*snapshot.devices.toTypedArray()), headers = json)
            else respond("""{"signed_out":true,"sessions":2}""", headers = json)
        }
        try {
            f.controller.signOutOtherDevices()
            assertTrue(f.controller.state.value.mutations.isPending(MutationTarget(MutationKind.Account, SIGN_OUT_OTHERS_TARGET)))
            advanceUntilIdle()
            assertEquals(HttpMethod.Post to "/api/account/devices/sign-out-others", calls.first())
            assertEquals(listOf("me"), f.devices.map { it.id }, "rows signed out here never come back from a stale reply")
            assertTrue(f.controller.state.value.accountDevices != null)
        } finally { f.close() }
    }

    @Test fun aKidsProfileRefusalReloadsTheListAndReadsTheRestrictedNote() = runTest {
        val f = Fixture(this, testScheduler) { request ->
            if (request.method == HttpMethod.Get) respond(Json.encodeToString(AccountDevices.serializer(), snapshot.copy(
                can_sign_out_all = false, can_sign_out_others = false,
                devices = snapshot.devices.map { it.copy(can_rename = false, can_sign_out = false) })), headers = json)
            else respond("""{"error":"Parent required","error_code":"parent_required"}""", HttpStatusCode.Forbidden, json)
        }
        try {
            f.controller.signOutDevice("tv")
            advanceUntilIdle()
            assertEquals("Unlock parental controls or switch to an adult profile to change this.",
                f.controller.state.value.mutations.failure(MutationTarget(MutationKind.Account, signOutDeviceTarget("tv"))))
            assertEquals(false, f.controller.state.value.accountDevices?.can_sign_out_others, "the list reloads without write actions")
            assertEquals(3, f.devices.size, "a refused sign-out keeps the list")
        } finally { f.close() }
    }

    @Test fun anOlderServersRefusalShowsTheServersAnswerNotTheParentNote() = runTest {
        val f = Fixture(this, testScheduler) { request ->
            if (request.method == HttpMethod.Get) respond(Json.encodeToString(AccountDevices.serializer(), snapshot.copy(can_sign_out_others = null)), headers = json)
            else respond("""{"error":"owner","error_code":"owner_required"}""", HttpStatusCode.Forbidden, json)
        }
        try {
            f.controller.signOutDevice("tv")
            advanceUntilIdle()
            assertEquals("Only the account owner can change household settings.",
                f.controller.state.value.mutations.failure(MutationTarget(MutationKind.Account, signOutDeviceTarget("tv"))))
        } finally { f.close() }
    }
}
