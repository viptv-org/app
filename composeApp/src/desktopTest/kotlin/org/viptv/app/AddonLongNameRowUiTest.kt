@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Rule
import org.viptv.app.connection.AddonTrackingConsent
import org.viptv.app.connection.AddonTrackingOverlap
import org.viptv.app.connection.AddonTrackingState
import org.viptv.app.connection.AddonTrackingStatus
import org.viptv.app.features.settings.AddonSettings
import org.viptv.app.guardrails.TestTimeout
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.IntegrationConnection
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

@TestTimeout(300)
class AddonLongNameRowUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val longName = "MDblist Stremio Catalog and Watch Activity Add-on"
    private val addon = IntegrationConnection("addon:1", "stremio", "1", null, longName, true, 1, listOf(Capability.SOURCES, Capability.TRACKING))
    private val tracking = AddonTrackingStatus(
        tracking = true,
        events = listOf("player", "library"),
        scopeFingerprint = "fp",
        state = AddonTrackingState.Active,
        dispatch = true,
        profileId = "1",
        kids = false,
        profileEnabled = true,
        consented = true,
        nativeOverlapOptIn = false,
        consent = AddonTrackingConsent(granted = true, stored = true, needsReconsent = false, coversCurrentScope = true, scopeFingerprint = "fp", nativeOverlapOptIn = false),
        overlap = AddonTrackingOverlap(provider = null, providerName = null, linked = false, optIn = false, dispatchAllowed = true),
        provider = null,
        providerName = null,
    )

    @Test fun longAddonNameWrapsWithoutTruncationOnEverySurface() {
        val surfaces = listOf(
            Surfaces.phone,
            TestSurface("phone-360", 360, 844, 3f, FormFactor.Touch),
            Surfaces.phoneLargeFont,
            Surfaces.tablet,
            Surfaces.desktop1280,
            Surfaces.web,
        )
        for (surface in surfaces) {
            val scene = surface.scene(deterministicImages, heightDp = 1200) {
                surface.Themed {
                    AddonSettings(
                        local = false,
                        addons = listOf(addon),
                        enabledAddonIds = setOf("addon:1"),
                        busy = false,
                        error = null,
                        sessionNotice = null,
                        install = {},
                        toggle = { _, _ -> },
                        remove = {},
                        configurableAddons = setOf("addon:1"),
                        configure = {},
                        addonTracking = mapOf("addon:1" to tracking),
                        setTrackingConsent = { _, _, _ -> },
                    )
                }
            }
            try {
                frames(scene)
                capture(scene, surface)
                val problems = textNodes(scene).flatMap { (node, _) ->
                    if (!node.config.contains(SemanticsProperties.Text) || !node.config.contains(SemanticsActions.GetTextLayoutResult)) emptyList()
                    else {
                        val label = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
                        val layout = node.layout() ?: return@flatMap emptyList()
                        val bounds = node.boundsInRoot
                        buildList {
                            if (layout.overflowsWidth()) add("$surface \"$label\": overflows width")
                            if (layout.size.height < layout.multiParagraph.height - 1f) add("$surface \"$label\": cut vertically (${layout.size.height} of ${layout.multiParagraph.height})")
                            if (bounds.height < node.size.height - 1f) add("$surface \"$label\": clipped by container (${bounds.height} of ${node.size.height})")
                            if ((0 until layout.lineCount).any { layout.isLineEllipsized(it) } || layout.multiParagraph.didExceedMaxLines) add("$surface \"$label\": ellipsized")
                        }
                    }
                }
                assertTrue(problems.isEmpty(), problems.joinToString("\n"))
                val name = nodeWithText(scene, longName)
                val reconfigure = nodeWithText(scene, "Reconfigure")
                if (surface.compact) {
                    assertTrue(reconfigure.boundsInRoot.top >= name.boundsInRoot.bottom - 1f, "$surface Reconfigure should sit below the name row")
                }
            } finally {
                scene.close()
            }
        }
    }

    private var frameTime = 0L
    private fun frames(scene: ImageComposeScene) = repeat(20) {
        frameTime += 16_666_667L
        scene.render(frameTime).close()
    }

    private fun capture(scene: ImageComposeScene, surface: TestSurface) {
        val dir = System.getenv("VIPTV_ADDON_ROW_CAPTURE_DIR") ?: return
        val target = File(dir).apply { mkdirs() }
        scene.render(frameTime).use { image ->
            image.encodeToData()!!.use { File(target, "${surface.name}.png").writeBytes(it.bytes) }
        }
    }

    private fun textNodes(scene: ImageComposeScene): List<Pair<SemanticsNode, List<SemanticsNode>>> {
        fun flatten(node: SemanticsNode, ancestors: List<SemanticsNode>): List<Pair<SemanticsNode, List<SemanticsNode>>> =
            listOf(node to ancestors) + node.children.flatMap { flatten(it, ancestors + node) }
        return scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode, emptyList()) }
    }

    private fun SemanticsNode.layout(): TextLayoutResult? {
        val results = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.singleOrNull()
    }

    private fun nodeWithText(scene: ImageComposeScene, expected: String): SemanticsNode =
        textNodes(scene).map { it.first }.first { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } == expected
        }
}
