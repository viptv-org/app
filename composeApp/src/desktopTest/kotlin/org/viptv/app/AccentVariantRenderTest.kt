@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import org.viptv.app.features.live.TvLiveScreen
import org.viptv.app.preview.PreviewLive
import org.viptv.app.preview.PreviewTvLive
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import java.io.File
import kotlin.test.Test
import org.junit.Rule
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.UiPreview
import org.viptv.app.state.Screen
import org.viptv.app.theme.AccentVariant
import org.viptv.app.theme.LocalAccent
import org.viptv.app.theme.LocalAccentVariant

@TestTimeout(900)
class AccentVariantRenderTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Shot(val name: String, val surface: TestSurface, val screen: Screen, val variant: String, val keys: List<Key> = emptyList(),
        val content: (@Composable () -> Unit)? = null)

    private val guideChannels = PreviewTvLive.channels.map { channel ->
        channel.copy(programs = channel.programs.map { it.copy(start = it.start - PreviewLive.start, end = it.end - PreviewLive.start) })
    }

    private val shots = listOf(
        Shot("tv-home", Surfaces.tv, Screen.Home, "Home", listOf(Key.DirectionDown, Key.DirectionRight)),
        Shot("tv-live", Surfaces.tv, Screen.Live, "Live", listOf(Key.DirectionRight)) {
            ViptvTheme(true) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                TvLiveScreen(guideChannels, 12, {}, PreviewTvLive.categories)
            } }
        },
        Shot("tv-details", Surfaces.tv, Screen.Details, "Movie"),
        Shot("tv-topbar", Surfaces.tv, Screen.Home, "Home", listOf(Key.DirectionUp)),
        Shot("phone-live", Surfaces.phone, Screen.Live, "Live"),
        Shot("phone-details", Surfaces.phone, Screen.Details, "Series"),
        Shot("player-progress", Surfaces.tv, Screen.Player, "Scrub"),
        Shot("settings-toggle", Surfaces.tv, Screen.Settings, "Display"),
    )

    @Test fun renderEveryVariant() {
        val out = File(System.getenv("VIPTV_ACCENT_OUT") ?: return)
        val only = System.getenv("VIPTV_ACCENT_SHOTS")?.split(",")?.toSet()
        val variants = System.getenv("VIPTV_ACCENT_VARIANTS")?.split(",")?.map { AccentVariant.valueOf(it) } ?: AccentVariant.entries
        for (variant in variants) for (shot in shots.filter { only == null || it.name in only }) render(out, variant, shot)
    }

    private fun render(out: File, variant: AccentVariant, shot: Shot) {
        val surface = shot.surface
        val scene = surface.scene(deterministicImages) {
            CompositionLocalProvider(LocalAccent provides variant.accent, LocalAccentVariant provides variant) {
                focusManager = androidx.compose.ui.platform.LocalFocusManager.current
                shot.content?.invoke() ?: UiPreview(television = surface.television, browser = surface.browser, desktop = surface.desktop,
                    handheld = surface.formFactor == FormFactor.Touch && surface.compact, screen = shot.screen, tvDetailVariant = shot.variant)
            }
        }
        try {
            var t = 0L
            fun frames(n: Int) = repeat(n) { scene.render(t).close(); t += FRAME }
            frames(90)
            for (key in shot.keys) { press(scene, key); frames(30) }
            frames(60)
            val focused = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
                .firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
            println("ACCENT ${variant.name}/${shot.name} focused=${focused?.config?.getOrNull(SemanticsProperties.Text) ?: focused?.config?.getOrNull(SemanticsProperties.ContentDescription)} at ${focused?.boundsInRoot}")
            val dir = File(out, variant.dir).apply { mkdirs() }
            scene.render(t).use { image -> image.encodeToData()!!.use { File(dir, "${shot.name}.png").writeBytes(it.bytes) } }
        } finally { scene.close() }
    }

    private var focusManager: androidx.compose.ui.focus.FocusManager? = null

    private fun press(scene: ImageComposeScene, key: Key) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        if (!consumed) focusManager?.moveFocus(when (key) {
            Key.DirectionUp -> androidx.compose.ui.focus.FocusDirection.Up
            Key.DirectionDown -> androidx.compose.ui.focus.FocusDirection.Down
            Key.DirectionLeft -> androidx.compose.ui.focus.FocusDirection.Left
            else -> androidx.compose.ui.focus.FocusDirection.Right
        })
    }

    private companion object { const val FRAME = 16_666_667L }
}
