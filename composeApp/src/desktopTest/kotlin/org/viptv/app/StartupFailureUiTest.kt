package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.*
import org.viptv.app.features.entry.TvSignIn
import org.viptv.app.theme.ViptvTheme
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class StartupFailureUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    @Test fun expiredRestoreReasonIsVisibleOnTheActualWelcomeStepAndSignInRemainsEnabled() {
        val reason = "Session expired. Sign in again."
        val scene = uiScene(1920, 1080) {
            ViptvTheme(true) { TvSignIn("", false, reason, null, { _, _, _ -> }, {}) }
        }
        try {
            repeat(20) { scene.renderFrame(it * 16_666_667L) }
            val nodes = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            val message = nodes.single { text(it) == reason }
            assertTrue(message.boundsInRoot.top >= 656 && message.boundsInRoot.bottom < 960)
            val signIn = nodes.single { text(it) == "Sign in" && it.config.contains(SemanticsActions.OnClick) }
            assertFalse(signIn.config.contains(SemanticsProperties.Disabled))
        } finally { scene.close() }
    }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
}
