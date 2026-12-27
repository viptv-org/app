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
import org.viptv.app.state.retryMutation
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
            var saved = false
            controller.configureSourceIntegration("vsources", buildJsonObject { put("tmdb_api_key", "fixture-key") }) { saved = true }
            assertTrue(controller.state.value.mutations.isPending(target), "the press frame shows the Save button busy")
            controller.configureSourceIntegration("vsources", buildJsonObject { put("tmdb_api_key", "fixture-key") }) { saved = true }
            started.await()
            release.complete(Unit)
            controller.finishWork()
            assertEquals(1, calls, "a repeat press while saving is dropped")
            assertTrue(saved)
            assertNull(controller.state.value.mutations.failure(target))
            assertFalse(controller.state.value.mutations.isPending(target))
        } finally { fixture.close(controller) }
    }

    @Test fun aRefusedSaveKeepsItsReasonForTheFormAndSavingAgainClearsIt() = runBlocking {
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
        var saved = 0
        try {
            controller.configureSourceIntegration("vsources", buildJsonObject { put("tmdb_api_key", "fixture-key") }) { saved++ }
            controller.finishWork()
            assertEquals("TMDB rejected this API key. Check the key and try again.", controller.state.value.mutations.failure(target))
            assertFalse(controller.state.value.mutations.isPending(target))
            assertNull(controller.state.value.sourceIntegrationError)
            assertEquals(0, saved)
            fail = false
            controller.retryMutation(target)
            assertEquals(1, calls, "a refused save is not sent again as it was")
            controller.configureSourceIntegration("vsources", buildJsonObject { put("tmdb_api_key", "corrected-key") }) { saved++ }
            assertNull(controller.state.value.mutations.failure(target))
            awaitState(what = "the corrected save to settle") { calls == 2 && !controller.state.value.mutations.isPending(target) }
            assertEquals(2, calls)
            assertEquals(1, saved)
            assertNull(controller.state.value.mutations.failure(target))
        } finally { fixture.close(controller) }
    }

    @Test fun aCancelledSaveNeverCallsItsSavedCallback() = runBlocking {
        val fixture = LocalSetupFixture()
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val local = object : LocalConnection by fixture.local {
            override suspend fun sourceIntegrationSchemas(profile: String) = SourceIntegrationSnapshot(revision = 2)
            override suspend fun configureSourceIntegration(profile: String, revision: Long, plugin: String, configuration: JsonObject) {
                started.complete(Unit)
                never.await()
            }
        }
        val controller = fixture.controller { local }
        controller.local = local
        controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "default", localMode = true,
            sourceIntegrations = SourceIntegrationSnapshot(revision = 1))
        val target = sourceIntegrationConfigureTarget("vsources")
        var saved = false
        try {
            controller.configureSourceIntegration("vsources", buildJsonObject { put("tmdb_api_key", "fixture-key") }) { saved = true }
            started.await()
            controller.writes.jobs { true }.forEach { it.cancel() }
            controller.finishWork()
            assertFalse(saved)
            assertFalse(controller.state.value.mutations.isPending(target))
            assertNull(controller.state.value.mutations.failure(target))
        } finally { never.complete(Unit); fixture.close(controller) }
    }

    @Test fun aSavedCallbackDoesNotRunAfterTheProfileChanges() = runBlocking {
        val fixture = LocalSetupFixture()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val local = object : LocalConnection by fixture.local {
            override suspend fun sourceIntegrationSchemas(profile: String) = SourceIntegrationSnapshot(revision = 2)
            override suspend fun configureSourceIntegration(profile: String, revision: Long, plugin: String, configuration: JsonObject) {
                started.complete(Unit)
                release.await()
            }
        }
        val controller = fixture.controller { local }
        controller.local = local
        controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "default", localMode = true,
            sourceIntegrations = SourceIntegrationSnapshot(revision = 1))
        val target = sourceIntegrationConfigureTarget("vsources")
        var saved = false
        try {
            controller.configureSourceIntegration("vsources", buildJsonObject { put("tmdb_api_key", "fixture-key") }) { saved = true }
            started.await()
            controller.mutable.value = controller.state.value.copy(selectedProfile = "other")
            release.complete(Unit)
            controller.finishWork()
            assertFalse(saved)
            assertNull(controller.state.value.mutations.failure(target))
        } finally { release.complete(Unit); fixture.close(controller) }
    }
}
