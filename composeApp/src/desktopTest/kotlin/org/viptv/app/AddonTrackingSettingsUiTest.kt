@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.connection.*
import org.viptv.app.features.settings.*
import org.viptv.app.state.*
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.IntegrationConnection
import kotlin.test.*

class AddonTrackingSettingsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)
    private var frameTime = 0L

    private fun trackingStatus(
        state: AddonTrackingState,
        consented: Boolean = state == AddonTrackingState.Active,
        kids: Boolean = state == AddonTrackingState.KidsBlocked,
        profileEnabled: Boolean = state != AddonTrackingState.ProfileDisabled,
        needsReconsent: Boolean = state == AddonTrackingState.NeedsReconsent,
        overlapLinked: Boolean = state == AddonTrackingState.NativeOverlapPaused,
        overlapOptIn: Boolean = false,
        storedFingerprint: String? = if (needsReconsent) "fp-old" else if (consented) "fp-cur" else null,
    ) = AddonTrackingStatus(
        tracking = true,
        events = listOf("player", "library"),
        scopeFingerprint = "fp-cur",
        state = state,
        dispatch = state == AddonTrackingState.Active,
        profileId = "1",
        kids = kids,
        profileEnabled = profileEnabled,
        consented = consented,
        nativeOverlapOptIn = overlapOptIn,
        consent = AddonTrackingConsent(
            granted = consented,
            stored = consented || needsReconsent,
            needsReconsent = needsReconsent,
            coversCurrentScope = consented && !needsReconsent,
            scopeFingerprint = storedFingerprint,
            nativeOverlapOptIn = overlapOptIn,
        ),
        overlap = AddonTrackingOverlap(
            provider = if (overlapLinked) "simkl" else null,
            providerName = if (overlapLinked) "Simkl" else null,
            linked = overlapLinked,
            optIn = overlapOptIn,
            dispatchAllowed = !overlapLinked || overlapOptIn,
        ),
        provider = if (overlapLinked) "simkl" else null,
        providerName = if (overlapLinked) "Simkl" else null,
    )

    @Test fun installConsentGatesInstallButtonUntilCheckedAndSupportsSimklOverlap() = onEdt {
        val installed = mutableListOf<Pair<String, AddonInstallConsent?>>()
        val trackingPreview = AddonInstallPreview(
            address = "https://scrobbler.example/manifest.json",
            name = "Simkl Scrobbler",
            id = "org.simkl.scrobbler",
            resources = listOf("player", "library"),
            tracking = true,
            events = listOf("player", "library"),
            scopeFingerprint = "fp-simkl",
            kids = false,
            consentRequired = true,
            canInstall = true,
            overlap = AddonTrackingOverlap("simkl", "Simkl", linked = true, optIn = false, dispatchAllowed = false),
        )
        val scene = Surfaces.desktop1280.scene(deterministicImages, heightDp = 1200) {
            Surfaces.desktop1280.Themed {
                AddonSettingsFixture(
                    local = false,
                    addons = emptyList(),
                    enabledAddonIds = emptySet(),
                    busy = false,
                    error = null,
                    sessionNotice = null,
                    install = { fail("should use installWithConsent") },
                    toggle = { _, _ -> },
                    remove = {},
                    previewAddon = { trackingPreview },
                    installWithConsent = { url, consent, done ->
                        installed += url to consent
                        done(true)
                    },
                )
            }
        }
        try {
            frames(scene)
            val field = nodes(scene).single { it.config.contains(SemanticsActions.SetText) }
            assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("https://scrobbler.example/manifest.json")))
            frames(scene)
            click(scene, "Install")
            frames(scene)

            assertTrue(hasText(scene, WATCH_ACTIVITY_HEADING))
            assertTrue(hasText(scene, WATCH_ACTIVITY_INSTALL_HINT))
            assertTrue(hasText(scene, "VIPTV sends this profile's playback and My List activity to Simkl Scrobbler. It is a third-party service."))
            assertTrue(hasText(scene, "Simkl is already linked for this profile."))
            assertTrue(hasText(scene, WATCH_ACTIVITY_OVERLAP_OPT_IN))
            assertTrue(action(scene, "Install").config.contains(SemanticsProperties.Disabled))
            assertTrue(installed.isEmpty())

            clickToggle(scene, WATCH_ACTIVITY_CHECKBOX_LABEL)
            frames(scene)
            assertFalse(hasText(scene, WATCH_ACTIVITY_INSTALL_HINT))
            assertFalse(action(scene, "Install").config.contains(SemanticsProperties.Disabled))

            clickToggle(scene, WATCH_ACTIVITY_OVERLAP_OPT_IN)
            frames(scene)
            click(scene, "Install")
            frames(scene)
            assertEquals(1, installed.size)
            assertEquals("https://scrobbler.example/manifest.json", installed[0].first)
            assertEquals(AddonInstallConsent(allowTracking = true, overlapOptIn = true, scopeFingerprint = "fp-simkl"), installed[0].second)
        } finally {
            scene.close()
        }
    }

    @Test fun kidsProfileInstallShowsKidsNoticeAndKeepsInstallDisabled() = onEdt {
        val kidsPreview = AddonInstallPreview(
            address = "https://tracker.example/manifest.json",
            name = "Tracker",
            tracking = true,
            events = listOf("player"),
            scopeFingerprint = "fp-kids",
            kids = true,
            consentRequired = true,
            canInstall = false,
        )
        val scene = Surfaces.phone.scene(deterministicImages) {
            Surfaces.phone.Themed {
                AddonSettingsFixture(
                    local = false,
                    addons = emptyList(),
                    enabledAddonIds = emptySet(),
                    busy = false,
                    error = null,
                    sessionNotice = null,
                    install = {},
                    toggle = { _, _ -> },
                    remove = {},
                    previewAddon = { kidsPreview },
                    installWithConsent = { _, _, _ -> fail("kids profile must not install tracking add-on") },
                )
            }
        }
        try {
            frames(scene)
            click(scene, "Add an add-on")
            frames(scene, 40)
            val field = nodes(scene).single { it.config.contains(SemanticsActions.SetText) }
            assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("https://tracker.example/manifest.json")))
            frames(scene)
            click(scene, "Install")
            frames(scene)
            assertTrue(hasText(scene, WATCH_ACTIVITY_KIDS_NOTE))
            assertFalse(hasText(scene, WATCH_ACTIVITY_CHECKBOX_LABEL))
            assertTrue(action(scene, "Install").config.contains(SemanticsProperties.Disabled))
        } finally {
            scene.close()
        }
    }

    @Test fun allSixStatusBadgesRenderWithoutEllipsisAcrossPhoneAndDesktopAndWeb() = onEdt {
        val addons = listOf(
            IntegrationConnection("addon:1", "stremio", "1", null, "Active Tracker", true, 1, listOf(Capability.TRACKING)),
            IntegrationConnection("addon:2", "stremio", "1", null, "Off Tracker", true, 1, listOf(Capability.TRACKING)),
            IntegrationConnection("addon:3", "stremio", "1", null, "Paused Tracker", true, 1, listOf(Capability.TRACKING)),
            IntegrationConnection("addon:4", "stremio", "1", null, "Disabled Tracker", true, 1, listOf(Capability.TRACKING)),
            IntegrationConnection("addon:5", "stremio", "1", null, "Kids Tracker", true, 1, listOf(Capability.TRACKING)),
            IntegrationConnection("addon:6", "stremio", "1", null, "Simkl Tracker", true, 1, listOf(Capability.TRACKING)),
        )
        val tracking = mapOf(
            "addon:1" to trackingStatus(AddonTrackingState.Active),
            "addon:2" to trackingStatus(AddonTrackingState.NotSharing),
            "addon:3" to trackingStatus(AddonTrackingState.NeedsReconsent),
            "addon:4" to trackingStatus(AddonTrackingState.ProfileDisabled),
            "addon:5" to trackingStatus(AddonTrackingState.KidsBlocked),
            "addon:6" to trackingStatus(AddonTrackingState.NativeOverlapPaused),
        )
        val expectedLabels = listOf(
            "Receives your watch activity",
            "Not sharing watch activity",
            "Watch activity paused",
            "Off for this profile",
            "Off for kids profiles",
            "Off \u2014 Simkl is linked",
        )
        for (surface in listOf(Surfaces.phone, Surfaces.phoneLargeFont, Surfaces.tablet, Surfaces.desktop1280, Surfaces.web)) {
            val scene = surface.scene(deterministicImages, heightDp = 1600) {
                surface.Themed {
                    AddonSettingsFixture(
                        local = false,
                        addons = addons,
                        enabledAddonIds = setOf("addon:1", "addon:2", "addon:3", "addon:5", "addon:6"),
                        busy = false,
                        error = null,
                        sessionNotice = null,
                        install = {},
                        toggle = { _, _ -> },
                        remove = {},
                        addonTracking = tracking,
                        setTrackingConsent = { _, _, _ -> },
                    )
                }
            }
            try {
                frames(scene)
                for (label in expectedLabels) {
                    assertTrue(hasText(scene, label), "missing badge '$label' on ${surface.name}")
                    val unmerged = unmergedNodes(scene).filter { text(it) == label }
                    assertTrue(unmerged.isNotEmpty(), "badge text node '$label' missing on ${surface.name}")
                    for (node in unmerged) {
                        val results = mutableListOf<TextLayoutResult>()
                        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
                        for (layout in results) {
                            assertFalse(layout.overflowsWidth(), "badge '$label' overflowed width on ${surface.name}")
                            assertTrue(layout.size.height >= layout.multiParagraph.height - 1f, "badge '$label' clipped vertically on ${surface.name}")
                            assertFalse((0 until layout.lineCount).any { layout.isLineEllipsized(it) } || layout.multiParagraph.didExceedMaxLines,
                                "badge '$label' ellipsized on ${surface.name}")
                        }
                    }
                }
                val activeRow = nodes(scene).firstOrNull {
                    it.config.contains(SemanticsActions.OnClick) &&
                        text(it).contains("Active Tracker") &&
                        text(it).contains("Receives your watch activity")
                }
                assertNotNull(activeRow, "row accessible name must include badge text on ${surface.name}")
            } finally {
                scene.close()
            }
        }
    }

    @Test fun detailsOverlaySupportsToggleRevocationReconsentRetryAndKidsReadOnly() = onEdt {
        val calls = mutableListOf<Triple<String, Boolean?, Boolean?>>()
        var retried = 0
        var tracking by mutableStateOf(
            mapOf(
                "addon:1" to trackingStatus(AddonTrackingState.Active),
                "addon:2" to trackingStatus(AddonTrackingState.NeedsReconsent, storedFingerprint = "fp-old"),
                "addon:3" to trackingStatus(AddonTrackingState.KidsBlocked),
                "addon:4" to trackingStatus(AddonTrackingState.NativeOverlapPaused),
            ),
        )
        var pending by mutableStateOf(PendingMutations())
        val addons = listOf(
            IntegrationConnection("addon:1", "stremio", "1", null, "Active Tracker", true, 1, listOf(Capability.TRACKING)),
            IntegrationConnection("addon:2", "stremio", "1", null, "Upgraded Tracker", true, 1, listOf(Capability.TRACKING)),
            IntegrationConnection("addon:3", "stremio", "1", null, "Kids Tracker", true, 1, listOf(Capability.TRACKING)),
            IntegrationConnection("addon:4", "stremio", "1", null, "Simkl Tracker", true, 1, listOf(Capability.TRACKING)),
        )
        val scene = Surfaces.desktop1280.scene(deterministicImages, heightDp = 1200) {
            Surfaces.desktop1280.Themed {
                CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(pending)) {
                    AddonSettingsFixture(
                        local = false,
                        addons = addons,
                        enabledAddonIds = setOf("addon:1", "addon:2", "addon:3", "addon:4"),
                        busy = false,
                        error = null,
                        sessionNotice = null,
                        install = {},
                        toggle = { _, _ -> },
                        remove = {},
                        addonTracking = tracking,
                        setTrackingConsent = { id, consented, overlap -> calls += Triple(id, consented, overlap) },
                        retryTrackingConsent = { retried++ },
                        useDetailsSheet = false,
                    )
                }
            }
        }
        try {
            frames(scene)
            clickRowContaining(scene, "Active Tracker")
            frames(scene)
            assertTrue(hasText(scene, WATCH_ACTIVITY_HEADING))
            assertTrue(hasText(scene, "Sends this profile's playback and My List activity to Active Tracker."))
            clickDescription(scene, WATCH_ACTIVITY_CHECKBOX_LABEL)
            frames(scene)
            assertEquals(listOf(Triple<String, Boolean?, Boolean?>("addon:1", false, null)), calls)

            pending = pending.unanswered(addonTrackingTarget("addon:1"), ADDON_TRACKING_FAILURE)
            frames(scene)
            assertTrue(hasText(scene, ADDON_TRACKING_FAILURE))
            click(scene, "Try again")
            frames(scene)
            assertEquals(1, retried)
            click(scene, "Close")
            frames(scene)

            clickRowContaining(scene, "Upgraded Tracker")
            frames(scene)
            assertTrue(hasText(scene, WATCH_ACTIVITY_UPGRADE_EXPANDED))
            assertTrue(action(scene, "Allow again").config.contains(SemanticsProperties.Disabled))
            clickToggle(scene, WATCH_ACTIVITY_CHECKBOX_LABEL)
            frames(scene)
            assertFalse(action(scene, "Allow again").config.contains(SemanticsProperties.Disabled))
            click(scene, "Allow again")
            frames(scene)
            assertEquals(Triple<String, Boolean?, Boolean?>("addon:2", true, null), calls.last())
            click(scene, "Close")
            frames(scene)

            clickRowContaining(scene, "Kids Tracker")
            frames(scene)
            assertTrue(hasText(scene, WATCH_ACTIVITY_KIDS_NOTE))
            assertFalse(nodes(scene).any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(WATCH_ACTIVITY_CHECKBOX_LABEL) == true })
            click(scene, "Close")
            frames(scene)

            clickRowContaining(scene, "Simkl Tracker")
            frames(scene)
            assertTrue(hasText(scene, "Simkl is already linked for this profile."))
            clickDescription(scene, WATCH_ACTIVITY_OVERLAP_OPT_IN)
            frames(scene)
            assertEquals(Triple<String, Boolean?, Boolean?>("addon:4", true, true), calls.last())
        } finally {
            scene.close()
        }
    }

    @Test fun stremioImportAddonReviewSurfacesTrackingCapabilityClearly() = onEdt {
        val transport = object : StremioImportTransport {
            override suspend fun preview(profile: String, email: String, password: String, library: Boolean, progress: Boolean) =
                StremioAddonPreview(
                    "abcdef1234567890",
                    profile,
                    epochMillis() / 1000 + 3600,
                    listOf(
                        StremioAddon(
                            id = "tracking_addon_1234567",
                            name = "Trakt Scrobbler",
                            resources = listOf("meta", "player", "library"),
                            status = "add",
                            tracking = true,
                            trackingEvents = listOf("player", "library"),
                        ),
                    ),
                )
            override suspend fun review(profile: String, preview: String, addons: List<String>, expectedRevision: Long) = error("unused")
            override suspend fun apply(profile: String, preview: String, excluded: List<String>, revision: Long) = error("unused")
            override suspend fun discard(profile: String, preview: String) = Unit
        }
        val session = StremioImportSession(this, transport, "12", "Main", restricted = false)
        session.connect("viewer@example.com", "secret")
        val scene = Surfaces.desktop1280.scene(deterministicImages, heightDp = 1200) {
            Surfaces.desktop1280.Themed {
                StremioImportScreen(session, "Main")
            }
        }
        try {
            frames(scene, 30)
            assertTrue(hasText(scene, "Trakt Scrobbler"))
            assertTrue(hasText(scene, "Not sharing watch activity"))
            assertTrue(hasText(scene, "Metadata available \u00b7 Watch activity"))
            assertTrue(hasText(scene, "Can receive watch activity. Imported with sharing off until you allow it per profile in Settings \u203a Add-ons."))
        } finally {
            session.dispose()
            scene.close()
        }
    }

    @Test fun phoneDetailsSheetOpensWithWatchActivityActionsAndClose() = onEdt {
        val addons = listOf(
            IntegrationConnection("addon:1", "stremio", "1", null, "Active Tracker", true, 1, listOf(Capability.TRACKING)),
        )
        val scene = Surfaces.phone.scene(deterministicImages) {
            Surfaces.phone.Themed {
                AddonSettingsFixture(
                    local = false,
                    addons = addons,
                    enabledAddonIds = setOf("addon:1"),
                    busy = false,
                    error = null,
                    sessionNotice = null,
                    install = {},
                    toggle = { _, _ -> },
                    remove = {},
                    addonTracking = mapOf("addon:1" to trackingStatus(AddonTrackingState.Active)),
                    setTrackingConsent = { _, _, _ -> },
                    configurableAddons = setOf("addon:1"),
                )
            }
        }
        try {
            frames(scene)
            clickRowContaining(scene, "Active Tracker")
            frames(scene, 40)
            assertTrue(hasText(scene, WATCH_ACTIVITY_HEADING))
            assertTrue(hasText(scene, "Reconfigure"))
            assertTrue(hasText(scene, "Remove"))
            assertTrue(nodes(scene).any {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Close Active Tracker") == true
            })
        } finally {
            scene.close()
        }
    }

    private suspend fun frames(scene: ImageComposeScene, count: Int = 18) = repeat(count) {
        frameTime += 16_666_667L
        scene.render(frameTime).close()
        delay(2)
    }

    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
    private fun unmergedNodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
    private fun text(node: SemanticsNode) = (
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        ).joinToString(" ").trim()
    private fun hasText(scene: ImageComposeScene, expected: String) =
        unmergedNodes(scene).any { text(it) == expected } || nodes(scene).any { text(it).contains(expected) }
    private fun action(scene: ImageComposeScene, label: String) =
        nodes(scene).last { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
    private fun click(scene: ImageComposeScene, label: String) {
        scene.clickWhenReady(what = "a clickable '$label'", click = { node ->
            assertFalse(node.config.contains(SemanticsProperties.Disabled), "$label is disabled")
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
        }) { nodes(scene).lastOrNull { text(it) == label && it.config.contains(SemanticsActions.OnClick) } }
    }
    private fun clickToggle(scene: ImageComposeScene, label: String) {
        scene.clickWhenReady(what = "a clickable '$label'", click = { node ->
            assertFalse(node.config.contains(SemanticsProperties.Disabled), "$label is disabled")
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
        }) { nodes(scene).firstOrNull { text(it).contains(label) && it.config.contains(SemanticsActions.OnClick) } }
    }
    private fun clickDescription(scene: ImageComposeScene, description: String) {
        scene.clickWhenReady(what = "a clickable description '$description'", click = { node ->
            assertFalse(node.config.contains(SemanticsProperties.Disabled), "$description is disabled")
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
        }) {
            nodes(scene).firstOrNull {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true &&
                    it.config.contains(SemanticsActions.OnClick)
            }
        }
    }
    private fun clickRowContaining(scene: ImageComposeScene, substring: String) {
        scene.clickWhenReady(what = "a clickable row containing '$substring'") {
            nodes(scene).firstOrNull { text(it).contains(substring) && it.config.contains(SemanticsActions.OnClick) }
        }
    }
}
