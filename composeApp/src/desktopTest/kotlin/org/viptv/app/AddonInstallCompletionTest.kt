package org.viptv.app

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.IntegrationConnection
import kotlin.test.*

class AddonInstallCompletionTest {
    private fun installTarget() = MutationTarget(MutationKind.Addon, ADDON_INSTALL_TARGET)

    @Test fun failureReleasesForRetryAndSuccessPrecedesAncillaryRefreshFailure() = runBlocking {
        val fixture = LocalSetupFixture()
        var attempts = 0
        var committed = false
        val results = RecordedList<Boolean>()
        val local = object : LocalConnection by fixture.local {
            override suspend fun commitAddonInstallation(profile: String, manifestUrl: String) {
                assertEquals("default", profile); assertEquals("https://fixture.invalid/manifest.json", manifestUrl)
                attempts++
                if (attempts == 1) throw LocalFailure("Install failed. Try again.")
                committed = true
                return
            }
            override suspend fun addons(): List<IntegrationConnection> {
                assertTrue(committed)
                assertEquals(listOf(false, true), results, "Install must complete before ancillary inventory/Home/schema refresh")
                throw LocalFailure("Installed, but inventory could not refresh.")
            }
        }
        val controller = ApplicationController(this, fixture.store); controller.local = local
        controller.mutable.value = ApplicationState(screen = Screen.Settings, localMode = true, selectedProfile = "default")
        try {
            controller.installAddon("https://fixture.invalid/manifest.json", results::add); controller.finishWork()
            assertEquals(listOf(false), results); assertFalse(controller.state.value.busy)
            assertEquals("Could not install this add-on. Install failed. Try again.", controller.state.value.mutations.failure(installTarget()))
            controller.installAddon("https://fixture.invalid/manifest.json", results::add); controller.finishWork()
            assertEquals(2, attempts); assertEquals(listOf(false, true), results)
            assertNull(controller.state.value.mutations.failure(installTarget()))
            assertEquals("Installed, but inventory could not refresh.", controller.state.value.error)
            assertFalse(controller.state.value.busy)
        } finally { fixture.close(controller) }
    }

    @Test fun immediateDuplicateDoesNotCancelTheAcceptedInstallOrSubmitAgain() = runBlocking {
        val fixture = LocalSetupFixture()
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        var installs = 0; val results = RecordedList<Boolean>(); val duplicateResults = RecordedList<Boolean>()
        val local = object : LocalConnection by fixture.local {
            override suspend fun commitAddonInstallation(profile: String, manifestUrl: String) {
                installs++; entered.complete(Unit); release.await(); return
            }
            override suspend fun addons(): List<IntegrationConnection> = throw LocalFailure("Refresh unavailable")
        }
        val controller = ApplicationController(this, fixture.store); controller.local = local
        controller.mutable.value = ApplicationState(screen = Screen.Settings, localMode = true, selectedProfile = "default")
        try {
            controller.installAddon("https://fixture.invalid/manifest.json", results::add)
            val accepted = controller.writes.jobs { true }.single()
            controller.installAddon("https://fixture.invalid/manifest.json", duplicateResults::add)
            assertEquals(listOf(accepted), controller.writes.jobs { true })
            entered.await(); assertEquals(1, installs)
            release.complete(Unit); controller.finishWork()
            assertEquals(listOf(true), results); assertEquals(listOf(false), duplicateResults)
        } finally { release.complete(Unit); fixture.close(controller) }
    }

    @Test fun cancelledInstallCannotPublishLateSuccessOrFailure() = runBlocking {
        for (fails in listOf(false, true)) {
            val fixture = LocalSetupFixture()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val results = RecordedList<Boolean>(); var refreshes = 0
            val local = object : LocalConnection by fixture.local {
                override suspend fun commitAddonInstallation(profile: String, manifestUrl: String) {
                    entered.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                    if (fails) throw LocalFailure("Retired install failure")
                    return
                }
                override suspend fun addons(): List<IntegrationConnection> { refreshes++; return emptyList() }
            }
            val controller = ApplicationController(this, fixture.store); controller.local = local
            controller.mutable.value = ApplicationState(screen = Screen.Settings, localMode = true, selectedProfile = "default")
            try {
                controller.installAddon("https://fixture.invalid/manifest.json", results::add)
                entered.await(); val installing = controller.writes.jobs { true }.single()
                installing.cancel()
                release.complete(Unit); installing.join(); controller.finishWork()
                assertTrue(installing.isCancelled); assertTrue(results.isEmpty()); assertEquals(0, refreshes)
                assertNull(controller.state.value.error)
            } finally { release.complete(Unit); fixture.close(controller) }
        }
    }

    @Test fun changedProfileOrConnectionSuppressesLateCompletionAndRefresh() = runBlocking {
        for (changeProfile in listOf(false, true)) {
            val fixture = LocalSetupFixture()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val results = RecordedList<Boolean>(); var refreshes = 0
            val local = object : LocalConnection by fixture.local {
                override suspend fun commitAddonInstallation(profile: String, manifestUrl: String) {
                    entered.complete(Unit); release.await(); return
                }
                override suspend fun addons(): List<IntegrationConnection> { refreshes++; return emptyList() }
            }
            val controller = ApplicationController(this, fixture.store); controller.local = local
            controller.mutable.value = ApplicationState(screen = Screen.Settings, localMode = true, selectedProfile = "default")
            try {
                controller.installAddon("https://fixture.invalid/manifest.json", results::add); entered.await()
                if (changeProfile) controller.mutable.value = controller.mutable.value.copy(selectedProfile = "other")
                else controller.local = fixture.local
                release.complete(Unit); controller.finishWork()
                assertTrue(results.isEmpty()); assertEquals(0, refreshes); assertNull(controller.state.value.error)
            } finally { release.complete(Unit); fixture.close(controller) }
        }
    }
}
