@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.*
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

class TvAddonTrackingUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)
    private var frame = 0L

    private fun tvScene(content: @Composable (Float) -> Unit): ImageComposeScene {
        val scale = Surfaces.tv.widthDp / 1920f
        return Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed { content(scale) }
        }
    }

    private fun status(
        state: AddonTrackingState,
        consented: Boolean = state == AddonTrackingState.Active,
        kids: Boolean = state == AddonTrackingState.KidsBlocked,
        profileEnabled: Boolean = state != AddonTrackingState.ProfileDisabled,
        needsReconsent: Boolean = state == AddonTrackingState.NeedsReconsent,
        overlapLinked: Boolean = state == AddonTrackingState.NativeOverlapPaused,
        overlapOptIn: Boolean = false,
    ) = AddonTrackingStatus(
        tracking = true,
        events = listOf("player", "library"),
        scopeFingerprint = "fp-tv",
        state = state,
        dispatch = state == AddonTrackingState.Active,
        profileId = "1",
        kids = kids,
        profileEnabled = profileEnabled,
        consented = consented,
        nativeOverlapOptIn = overlapOptIn,
        consent = AddonTrackingConsent(granted = consented, stored = consented || needsReconsent, needsReconsent = needsReconsent, coversCurrentScope = consented && !needsReconsent, scopeFingerprint = "fp-old"),
        overlap = AddonTrackingOverlap(if (overlapLinked) "simkl" else null, if (overlapLinked) "Simkl" else null, overlapLinked, overlapOptIn, !overlapLinked || overlapOptIn),
        provider = if (overlapLinked) "simkl" else null,
        providerName = if (overlapLinked) "Simkl" else null,
    )

    @Test fun tvAddonRowsRenderAllTrackingBadgesWithoutTruncation() = onEdt {
        val addons = listOf(
            IntegrationConnection("addon:1", "stremio", "1", null, "Active TV", true, 1, listOf(Capability.TRACKING)),
            IntegrationConnection("addon:2", "stremio", "1", null, "Not Sharing TV", true, 1, listOf(Capability.TRACKING)),
            IntegrationConnection("addon:3", "stremio", "1", null, "Paused TV", true, 1, listOf(Capability.TRACKING)),
            IntegrationConnection("addon:4", "stremio", "1", null, "Simkl TV", true, 1, listOf(Capability.TRACKING)),
        )
        val tracking = mapOf(
            "addon:1" to status(AddonTrackingState.Active),
            "addon:2" to status(AddonTrackingState.NotSharing),
            "addon:3" to status(AddonTrackingState.NeedsReconsent),
            "addon:4" to status(AddonTrackingState.NativeOverlapPaused),
        )
        val scene = tvScene { scale ->
            TvAddonSettingsFixture(
                addons = addons,
                enabled = setOf("addon:1", "addon:2", "addon:3", "addon:4"),
                local = false,
                busy = false,
                scale = scale,
                initial = remember { FocusRequester() },
                sidebar = remember { FocusRequester() },
                info = emptyMap(),
                toggle = { _, _ -> },
                install = {},
                addonTracking = tracking,
                setTrackingConsent = { _, _, _ -> },
            )
        }
        try {
            frames(scene)
            for (expected in listOf("Receives your watch activity", "Not sharing watch activity", "Watch activity paused", "Off \u2014 Simkl is linked")) {
                val badgeNodes = unmerged(scene).filter { text(it) == expected }
                assertTrue(badgeNodes.isNotEmpty(), "TV row missing badge '$expected'")
                for (node in badgeNodes) {
                    val layouts = mutableListOf<TextLayoutResult>()
                    node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                    for (layout in layouts) {
                        assertFalse(layout.overflowsWidth(), "TV badge '$expected' overflowed width")
                        assertTrue(layout.size.height >= layout.multiParagraph.height - 1f, "TV badge '$expected' clipped vertically")
                        assertFalse((0 until layout.lineCount).any { layout.isLineEllipsized(it) } || layout.multiParagraph.didExceedMaxLines,
                            "TV badge '$expected' ellipsized")
                    }
                }
            }
            val activeRow = merged(scene).firstOrNull {
                it.config.contains(SemanticsActions.OnClick) &&
                    text(it).contains("Active TV") &&
                    text(it).contains("Receives your watch activity")
            }
            assertNotNull(activeRow, "TV row accessible name must include its watch-activity badge")
        } finally {
            scene.close()
        }
    }

    @Test fun tvInstallConfirmGatesTrackingInstallAndHandlesSimklOverlapAndKids() = onEdt {
        val submitted = mutableListOf<AddonInstallConsent?>()
        val simklPreview = AddonInstallPreview(
            address = "https://simkl-addon.example/manifest.json",
            name = "Simkl Scrobbler",
            tracking = true,
            events = listOf("player", "library"),
            scopeFingerprint = "fp-simkl",
            kids = false,
            consentRequired = true,
            canInstall = true,
            overlap = AddonTrackingOverlap("simkl", "Simkl", linked = true, optIn = false, dispatchAllowed = false),
        )
        val scene = tvScene { scale ->
            TvAddonInstallConfirm(
                address = simklPreview.address,
                profileName = "Main",
                local = false,
                busy = false,
                scale = scale,
                confirm = {},
                cancel = {},
                preview = simklPreview,
                confirmWithConsent = { submitted += it },
            )
        }
        try {
            frames(scene)
            assertTrue(hasText(scene, WATCH_ACTIVITY_HEADING))
            assertTrue(hasText(scene, WATCH_ACTIVITY_INSTALL_HINT))
            assertTrue(hasText(scene, "Simkl is already linked for this profile."))
            assertTrue(clickable(scene, "Install").config.contains(SemanticsProperties.Disabled))

            clickContaining(scene, WATCH_ACTIVITY_CHECKBOX_LABEL)
            frames(scene)
            assertFalse(clickable(scene, "Install").config.contains(SemanticsProperties.Disabled))
            clickContaining(scene, WATCH_ACTIVITY_OVERLAP_OPT_IN)
            frames(scene)
            click(scene, "Install")
            frames(scene)
            assertEquals(listOf<AddonInstallConsent?>(AddonInstallConsent(allowTracking = true, overlapOptIn = true, scopeFingerprint = "fp-simkl")), submitted)
        } finally {
            scene.close()
        }

        val kidsPreview = simklPreview.copy(kids = true, canInstall = false, overlap = AddonTrackingOverlap())
        val kidsScene = tvScene { scale ->
            TvAddonInstallConfirm(
                address = kidsPreview.address,
                profileName = "Kid",
                local = false,
                busy = false,
                scale = scale,
                confirm = {},
                cancel = {},
                preview = kidsPreview,
                confirmWithConsent = { fail("kids must not install") },
            )
        }
        try {
            frames(kidsScene)
            assertTrue(hasText(kidsScene, WATCH_ACTIVITY_KIDS_NOTE))
            assertFalse(hasText(kidsScene, WATCH_ACTIVITY_CHECKBOX_LABEL))
            assertTrue(clickable(kidsScene, "Install").config.contains(SemanticsProperties.Disabled))
        } finally {
            kidsScene.close()
        }
    }

    @Test fun tvManageDialogExposesExactTrackingActionsForEveryStateInsidePanelBounds() = onEdt {
        val addon = IntegrationConnection("addon:9", "stremio", "1", null, "Scrobbler", true, 1, listOf(Capability.TRACKING))
        val cases = listOf(
            Triple(status(AddonTrackingState.NotSharing), "Allow watch activity", Pair<Boolean?, Boolean?>(true, null)),
            Triple(status(AddonTrackingState.NeedsReconsent), "Allow again", Pair<Boolean?, Boolean?>(true, null)),
            Triple(status(AddonTrackingState.NativeOverlapPaused), "Allow watch activity anyway", Pair<Boolean?, Boolean?>(true, true)),
            Triple(status(AddonTrackingState.Active), "Turn off watch activity", Pair<Boolean?, Boolean?>(false, null)),
            Triple(status(AddonTrackingState.Active, overlapLinked = true, overlapOptIn = true), "Turn off watch activity", Pair<Boolean?, Boolean?>(null, false)),
        )
        for ((tracking, expectedAction, expectedCall) in cases) {
            val calls = mutableListOf<Pair<Boolean?, Boolean?>>()
            val scene = tvScene { scale ->
                TvAddonManageDialog(
                    addon = addon,
                    enabled = true,
                    configurable = false,
                    busy = false,
                    scale = scale,
                    toggle = {},
                    reconfigure = {},
                    remove = {},
                    dismiss = {},
                    tracking = tracking,
                    setTrackingConsent = { c, o -> calls += c to o },
                )
            }
            try {
                frames(scene)
                assertTrue(hasText(scene, requireNotNull(tracking.statusLabel())), "missing badge for ${tracking.state}")
                val panel = unmerged(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == TvDialogPanelTag }
                assertNotNull(panel, "TvDialogPanel missing")
                val actionNode = clickable(scene, expectedAction)
                assertTrue(
                    actionNode.boundsInRoot.left >= panel.boundsInRoot.left &&
                        actionNode.boundsInRoot.right <= panel.boundsInRoot.right &&
                        actionNode.boundsInRoot.bottom <= panel.boundsInRoot.bottom,
                    "'$expectedAction' must fit inside panel bounds: ${actionNode.boundsInRoot} vs ${panel.boundsInRoot}",
                )
                click(scene, expectedAction)
                assertEquals(listOf(expectedCall), calls, "wrong consent payload for $expectedAction")
            } finally {
                scene.close()
            }
        }

        val kidsScene = tvScene { scale ->
            TvAddonManageDialog(
                addon = addon,
                enabled = true,
                configurable = false,
                busy = false,
                scale = scale,
                toggle = {},
                reconfigure = {},
                remove = {},
                dismiss = {},
                tracking = status(AddonTrackingState.KidsBlocked),
                setTrackingConsent = { _, _ -> fail("kids cannot change consent") },
            )
        }
        try {
            frames(kidsScene)
            assertTrue(hasText(kidsScene, "Off for kids profiles"))
            assertTrue(hasText(kidsScene, WATCH_ACTIVITY_KIDS_NOTE))
            assertFalse(hasText(kidsScene, "Allow watch activity"))
            assertFalse(hasText(kidsScene, "Turn off watch activity"))
        } finally {
            kidsScene.close()
        }

        var retried = 0
        val failed = PendingMutations().unanswered(addonTrackingTarget(addon.id), ADDON_TRACKING_FAILURE)
        val failScene = tvScene { scale ->
            CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(failed)) {
                TvAddonManageDialog(
                    addon = addon,
                    enabled = true,
                    configurable = false,
                    busy = false,
                    scale = scale,
                    toggle = {},
                    reconfigure = {},
                    remove = {},
                    dismiss = {},
                    tracking = status(AddonTrackingState.NotSharing),
                    setTrackingConsent = { _, _ -> },
                    retryTrackingConsent = { retried++ },
                )
            }
        }
        try {
            frames(failScene)
            assertTrue(hasText(failScene, ADDON_TRACKING_FAILURE))
            click(failScene, "Try again")
            assertEquals(1, retried)
        } finally {
            failScene.close()
        }
    }

    private suspend fun frames(scene: ImageComposeScene, count: Int = 20) = repeat(count) {
        scene.render(frame++ * 16_666_667L).close()
        delay(2)
    }

    private fun merged(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
    private fun unmerged(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
    private fun text(node: SemanticsNode) = (
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        ).joinToString(" ").trim()
    private fun hasText(scene: ImageComposeScene, expected: String) =
        unmerged(scene).any { text(it) == expected } || merged(scene).any { text(it).contains(expected) }
    private fun clickable(scene: ImageComposeScene, label: String) =
        merged(scene).last { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
    private fun click(scene: ImageComposeScene, label: String) {
        frame = scene.clickWhenReady(what = "a clickable '$label'", from = frame, click = { node ->
            assertFalse(node.config.contains(SemanticsProperties.Disabled), "$label is disabled")
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
        }) { merged(scene).lastOrNull { text(it) == label && it.config.contains(SemanticsActions.OnClick) } }
    }
    private fun clickContaining(scene: ImageComposeScene, substring: String) {
        frame = scene.clickWhenReady(what = "a clickable containing '$substring'", from = frame, click = { node ->
            assertFalse(node.config.contains(SemanticsProperties.Disabled), "$substring is disabled")
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
        }) { merged(scene).firstOrNull { text(it).contains(substring) && it.config.contains(SemanticsActions.OnClick) } }
    }
}
