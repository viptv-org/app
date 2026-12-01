package org.viptv.experiment

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.player.*
import org.viptv.engine.wire.SubtitleCandidate
import java.net.URL

class AssSubtitleQaActivity : ComponentActivity() {
    private val commands = MutableSharedFlow<PlayerCommand>(extraBufferCapacity = 4)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = requireNotNull(intent.getStringExtra("qa_media_uri"))
        val sidecar = intent.getStringExtra("qa_sidecar_uri")
        val pauseAt = intent.getLongExtra("qa_pause_ms", -1)
        val controls = intent.getBooleanExtra("qa_controls", false)
        listOfNotNull(uri, sidecar).forEach { require(android.net.Uri.parse(it).scheme == "https") }
        val input = PlaybackInput("ass-qa", uri, preferences = ProfilePreferences(preferred_subtitle_language = "en", subtitle_mode = "always"),
            providerSubtitles = listOfNotNull(sidecar?.let { SubtitleCandidate("ass", "qa", "en", "ASS sidecar") }),
            subtitleContent = { withContext(Dispatchers.IO) { URL(requireNotNull(sidecar)).readBytes() } },
            diagnostics = { line -> if (line.contains("subtitle_ass") || line.contains("sidecar_active")) Log.i("VIPTV_ASS_QA", line) })
        setContent {
            var paused by remember { mutableStateOf(false) }
            CompositionLocalProvider(LocalSubtitleClearance provides remember { SubtitleClearance() }) {
                Layout({
                    PlayerSurface(input, paused, false, Modifier, { fact ->
                        if (fact is PlayerFact.Progress && pauseAt >= 0 && fact.positionMillis >= pauseAt && !paused) {
                            paused = true
                            Log.i("VIPTV_ASS_QA", "paused_ms=${fact.positionMillis}")
                        }
                    }, commands)
                    if (controls) Layout({}, Modifier.drawBehind { drawRect(Color(0xCC2A2A2A)) }.subtitleObstacle()) { _, limits ->
                        layout(limits.maxWidth, limits.maxHeight) { }
                    }
                }, Modifier.drawBehind { drawRect(Color.Black) }) { children, limits ->
                    val bar = (limits.maxHeight * .22f).toInt()
                    val placed = children.mapIndexed { index, child ->
                        child.measure(if (index == 0) Constraints.fixed(limits.maxWidth, limits.maxHeight) else Constraints.fixed(limits.maxWidth, bar))
                    }
                    layout(limits.maxWidth, limits.maxHeight) { placed.forEachIndexed { index, child -> child.place(0, if (index == 0) 0 else limits.maxHeight - bar) } }
                }
            }
        }
    }
}
