package org.viptv.app.flow

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FlowSkinScanTest {
    private val skins = File("src/commonMain/kotlin/org/viptv/app/features/player")

    private val frameTimer = Regex("""(?<![A-Za-z0-9_.])(frameDelay|withFrameMillis)\b""")
    private val launchedEffect = Regex("""(?<![A-Za-z0-9_.])LaunchedEffect\b""")
    private val decision = Regex("""\bcontroller\s*\.|\.(send|observe)\(""")

    private fun findings(name: String, source: String): List<String> {
        val code = SourceScan.masked(source)
        val timers = frameTimer.findAll(code).map { "$name: ${call(source, code, it)}" }
        val effects = launchedEffect.findAll(code).mapNotNull { match ->
            val keys = SourceScan.nextBracket(code, match.range.last + 1)?.takeIf { code[it] == '(' } ?: return@mapNotNull null
            val keysEnd = SourceScan.matching(code, keys)
            val body = SourceScan.nextBracket(code, keysEnd + 1)?.takeIf { code[it] == '{' } ?: return@mapNotNull null
            if (decision.containsMatchIn(code.substring(body, SourceScan.matching(code, body) + 1)))
                "$name: ${source.substring(match.range.first, keysEnd + 1)}" else null
        }
        return (timers + effects).toList()
    }

    private fun call(source: String, code: String, match: MatchResult): String {
        val open = SourceScan.nextBracket(code, match.range.last + 1) ?: return match.value
        return source.substring(match.range.first, SourceScan.matching(code, open) + 1).replace(Regex("""\s+"""), " ")
    }

    private fun found(): Set<String> = SourceScan.kotlinFiles(skins).flatMap { findings(it.name, it.readText()) }.toSet()

    @Test fun aPlayerSkinLeavesTimersAndDecisionsToItsFlow() {
        assertTrue(skins.isDirectory, "run from the composeApp module: ${skins.absolutePath}")
        assertEquals(emptyList(), (found() - skinDecisions).sorted(),
            "a skin draws flow state and sends intents; a timer or controller call it needs belongs in a flow, or in skinDecisions until that flow lands")
    }

    @Test fun everySkinExemptionIsStillNeeded() {
        assertEquals(emptyList(), (skinDecisions - found()).sorted(), "drop the exemptions whose code is gone")
    }

    @Test fun theScanCatchesTimersAndDecidingEffects() {
        val source = """
            @Composable fun Skin(controller: Any) {
                LaunchedEffect(Unit) { frameDelay(5_000); controller.closePlayer() }
                LaunchedEffect(shown) { focus.requestFocus() }
                LaunchedEffect(key) { flow.send(Intent.Next) }
                val start = withFrameMillis { it }
            }
        """.trimIndent()
        assertEquals(listOf(
            "Skin.kt: frameDelay(5_000)",
            "Skin.kt: withFrameMillis { it }",
            "Skin.kt: LaunchedEffect(Unit)",
            "Skin.kt: LaunchedEffect(key)",
        ), findings("Skin.kt", source))
    }

    private val skinDecisions = setOf(
        "IdlePlayerClose.kt: frameDelay(IdlePlayerCloseMillis)",
        "NextEpisodeCountdown.kt: withFrameMillis { it }",
        "PlaybackSyncOverlay.kt: frameDelay(syncOverlayIdleMillis)",
        "PlaybackSyncOverlay.kt: frameDelay(syncRepeatDelayMillis)",
        "PlaybackSyncOverlay.kt: frameDelay(syncRepeatMillis)",
        "PlayerFallbackNotice.kt: frameDelay(audioNoticeMillis)",
        "PlayerRoute.kt: LaunchedEffect(state.playback, state.selectedProfile, state.sourceTitle?.identity, state.sourceTitle?.provider_id, state.sourceTitle?.parent_identity)",
        "PlayerRoute.kt: LaunchedEffect(state.sourceTitle)",
        "PlayerScreen.kt: frameDelay(playbackControlErrorVisibleMillis)",
        "PlayerScreen.kt: frameDelay(skippedNoticeMillis)",
        "PlayerScreen.kt: frameDelay(slateNoticeVisibleMillis)",
        "PlayerScreen.kt: frameDelay(timeout)",
        "TvPlayerBuffer.kt: frameDelay(200)",
        "TvPlayerScreen.kt: LaunchedEffect(externalFacts, state)",
        "TvPlayerScreen.kt: frameDelay(controlsAutoHideMillis)",
        "TvPlayerScreen.kt: frameDelay(playbackControlErrorVisibleMillis)",
        "TvPlayerScreen.kt: frameDelay(skippedNoticeMillis)",
        "TvPlayerScreen.kt: frameDelay(slateNoticeVisibleMillis)",
    )
}
