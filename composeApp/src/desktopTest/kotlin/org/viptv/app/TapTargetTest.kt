package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.app.RecordedList
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, DelicateCoilApi::class)
@TestTimeout(180)
@RunWith(CaseRunner::class)
class TapTargetTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val pages = a11yPages.keys
    private val surfaces = a11ySurfaces.filter { !it.television }.map { it.name }

    @Test @Each("pages") fun everyClickableTargetOnAPhoneIsAtLeast44dp(page: String) = largeEnough(Surfaces.phone, page)
    @Test @Each("pages") fun everyClickableTargetOnDesktopIsAtLeast44dp(page: String) = largeEnough(Surfaces.desktop1280, page)

    @Test @Each("surfaces") fun everyClickableTargetOnASurfaceIsAtLeast44dp(name: String) = noViolations {
        val surface = a11ySurfaces.single { it.name == name }
        val scene = surface.surface.scene(deterministicImages) {
            ViptvTheme(surface.television) {
                Box(Modifier.fillMaxSize().background(Palette.background)) { surface.content() }
            }
        }
        try {
            scene.renderFrames(count = 80)
            scene.semanticsNodes().tapTargetViolations(surface.width, surface.height, surface.surface.density)
        } finally { scene.close() }
    }

    private fun largeEnough(surface: TestSurface, page: String) = noViolations {
        AppShell(surface, deterministicImages).use { shell ->
            shell.show(a11yPages.getValue(page))
            shell.violations()
        }
    }

    private fun noViolations(find: () -> List<String>) {
        val uncaught = RecordedList<Throwable>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught += error }
        val violations = try { find() } finally { Thread.setDefaultUncaughtExceptionHandler(previous) }
        assertTrue(uncaught.isEmpty(), "the page crashed while it was rendered:\n${uncaught.joinToString("\n")}")
        assertTrue(violations.isEmpty(), "clickable targets under ${TapTargetPixels.toInt()}dp:\n${violations.joinToString("\n")}")
    }

    private class AppShell(private val surface: TestSurface, images: DeterministicImageLoaderRule) : AutoCloseable {
        private val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val controller = ApplicationController(scope, store)
        private var previousLoader: ImageLoader? = null
        private var appLoader: ImageLoader? = null
        private var frame = 0L
        private val scene = surface.scene(images) {
            val context = LocalPlatformContext.current
            remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
            App(providedController = controller, manageControllerLifecycle = false)
            appLoader = SingletonImageLoader.get(context)
        }

        fun show(state: ApplicationState) { controller.mutable.value = state }

        fun violations(): List<String> {
            frame = scene.renderFrames(frame, count = 80)
            return scene.semanticsNodes().tapTargetViolations(surface.width, surface.height, surface.density)
        }

        override fun close() {
            scene.close(); scope.cancel()
            appLoader?.shutdown(); previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
        }
    }
}
