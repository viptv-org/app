package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.LocalFailure
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.configureSourceIntegration
import org.viptv.app.state.sourceIntegrationConfigureTarget
import kotlin.test.*

class SourceIntegrationSaveTest {
    @Test fun saveIsPendingInThePressFrameAndARepeatPressIsDropped() = runBlocking {
        val fixture = LocalSetupFixture()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val local = object : LocalConnection by fixture.local {
            override suspend fun sourceIntegrationSchemas(profile: String) = SourceIntegrationSnapshot(revision = 2)
            override suspend fun configureSourceIntegration(profile: String, revision: Long, plugin: String, configuration: JsonObject) {
                calls++
                started.complete(Unit)
                release.await()
            }
        }
        val controller = fixture.controller { local }
        controller.local = local
        controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "default", localMode = true,
            sourceIntegrations = SourceIntegrationSnapshot(revision = 1))
        val target = sourceIntegrationConfigureTarget("vsources")
        try {
            controller.configureSourceIntegration("vsources", buildJsonObject { put("tmdb_api_key", "fixture-key") })
            assertTrue(controller.state.value.mutations.isPending(target), "the press frame shows the Save button busy")
            controller.configureSourceIntegration("vsources", buildJsonObject { put("tmdb_api_key", "fixture-key") })
            started.await()
            release.complete(Unit)
            controller.job!!.join()
            assertEquals(1, calls, "a repeat press while saving is dropped")
            assertNull(controller.state.value.mutations.failure(target))
            assertFalse(controller.state.value.mutations.isPending(target))
        } finally { fixture.close(controller) }
    }

    @Test fun aFailedSaveKeepsItsErrorForTheFormAndRetryClearsIt() = runBlocking {
        val fixture = LocalSetupFixture()
        var calls = 0
        var fail = true
        val local = object : LocalConnection by fixture.local {
            override suspend fun sourceIntegrationSchemas(profile: String) = SourceIntegrationSnapshot(revision = 2)
            override suspend fun configureSourceIntegration(profile: String, revision: Long, plugin: String, configuration: JsonObject) {
                calls++
                if (fail) throw LocalFailure("TMDB rejected this API key. Check the key and try again.")
            }
        }
        val controller = fixture.controller { local }
        controller.local = local
        controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "default", localMode = true,
            sourceIntegrations = SourceIntegrationSnapshot(revision = 1))
        val target = sourceIntegrationConfigureTarget("vsources")
        try {
            controller.configureSourceIntegration("vsources", buildJsonObject { put("tmdb_api_key", "fixture-key") })
            controller.job!!.join()
            assertEquals("TMDB rejected this API key. Check the key and try again.", controller.state.value.mutations.failure(target))
            assertFalse(controller.state.value.mutations.isPending(target))
            assertNull(controller.state.value.sourceIntegrationError)
            fail = false
            controller.configureSourceIntegration("vsources", buildJsonObject { put("tmdb_api_key", "fixture-key") })
            assertTrue(controller.state.value.mutations.isPending(target))
            assertNull(controller.state.value.mutations.failure(target))
            controller.job!!.join()
            assertEquals(2, calls)
            assertNull(controller.state.value.mutations.failure(target))
            assertFalse(controller.state.value.mutations.isPending(target))
        } finally { fixture.close(controller) }
    }
}
