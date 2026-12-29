package org.viptv.experiment

import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import org.viptv.app.App
import org.viptv.app.connection.*
import org.viptv.app.features.browse.CatalogCarousel
import org.viptv.app.features.browse.CatalogCarouselLayout
import org.viptv.app.state.*
import org.viptv.app.theme.ViptvTheme

class CatalogCarouselQaActivity : ComponentActivity() {
    private var layout by mutableStateOf(CatalogCarouselLayout.DoubleFeature)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AndroidSecrets.attach(applicationContext)
        AndroidDisplayCapability.attach(applicationContext)
        layout = when (intent.getStringExtra("layout")) {
            "lineup" -> CatalogCarouselLayout.Lineup
            "strip" -> CatalogCarouselLayout.Filmstrip
            else -> CatalogCarouselLayout.DoubleFeature
        }
        val session = if (intent.getStringExtra("qa_session") == "native") NativeQaSession() else remoteSessionStore()
        window.setBackgroundDrawable(ColorDrawable(0xFF0B0B0C.toInt()))
        val content = ComposeView(this)
        setContentView(FrameLayout(this).apply {
            addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        })
        content.setContent {
            val scope = rememberCoroutineScope()
            val controller = remember { ApplicationController(scope, session) }
            val state by controller.state.collectAsState()
            var selected by remember(state.selectedProfile) { mutableIntStateOf(intent.getIntExtra("index", 0)) }
            val home = state.home
            val cards = remember(home) {
                (home?.featured.orEmpty().asSequence() + listOfNotNull(home?.hero).asSequence() +
                    home?.rows.orEmpty().asSequence().flatMap { it.cards.asSequence() })
                    .distinctBy { it.identity }.take(5).toList()
            }
            LaunchedEffect(controller) { controller.restore() }
            DisposableEffect(controller) { onDispose { controller.disconnect() } }
            if (state.screen == Screen.Home && cards.isNotEmpty()) {
                val card = cards[selected.coerceIn(cards.indices)]
                LaunchedEffect(card.identity) { delay(200); controller.enrichSummary(card) }
                ViptvTheme(television = true) {
                    CatalogCarousel(layout, cards.map { state.summaryCards[it.identity.id] ?: it }, selected,
                        select = { selected = it }, play = controller::continueTitle, save = { controller.toggleFavorite(it) },
                        details = { controller.open(it) }, isSaved = { candidate ->
                            val id = candidate.parent_identity ?: candidate.identity
                            state.favoriteKeys?.contains(id.kind to id.id) ?: state.library.any { it.identity == id }
                        }, requestFocus = true)
                }
            } else {
                var entryBack by remember { mutableStateOf<(() -> Unit)?>(null) }
                BackHandler(state.screen != Screen.Connect) { entryBack?.invoke() ?: controller.navigateSystemBack() }
                App(television = true, providedController = controller, manageControllerLifecycle = false,
                    entryBackChanged = { entryBack = it }, defaultServer = BuildConfig.DEFAULT_SERVER)
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_MENU) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val choices = CatalogCarouselLayout.entries
            layout = choices[(layout.ordinal + 1) % choices.size]
        }
        return true
    }
}

private class NativeQaSession : RemoteSessionStore {
    private val vault = AndroidSecrets.vault()
    override suspend fun read() = vault.get("qa:remote-session")?.let { Json.decodeFromString<SavedRemoteSession>(it) }
    override suspend fun save(session: SavedRemoteSession) = vault.put("qa:remote-session", Json.encodeToString(session))
    override suspend fun clear() = vault.remove("qa:remote-session")
}
