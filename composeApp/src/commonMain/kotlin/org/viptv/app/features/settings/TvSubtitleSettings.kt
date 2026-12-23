package org.viptv.app.features.settings

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.composables.icons.lucide.*
import org.viptv.app.components.TvAction
import org.viptv.app.player.CaptionText
import org.viptv.app.player.captionBacking
import org.viptv.app.resources.Res
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.state.preferenceTarget
import org.viptv.app.theme.Palette

private val tvSubtitleColours = listOf("White" to 0xFFFFFFFF, "Yellow" to 0xFFFFE16B, "Blue" to 0xFF7AE0EC, "Green" to 0xFFB5EF98)

internal val tvSubtitleRows = listOf("Audio language", "Subtitles", "Subtitle language", "Size", "Background", "Text colour")

internal fun tvSubtitleColourLabel(value: Long): String = tvSubtitleColours.firstOrNull { it.second == value }?.first ?: "Custom"

@Composable
internal fun TvSubtitleSettings(prefs: TvSettingsPreferences, scale: Float, initial: FocusRequester, sidebar: FocusRequester,
    change: (TvSettingsPreferences, String) -> Unit, choose: (String, List<String>, String?, (String) -> Unit) -> Unit) {
    val mutations = LocalPendingMutation.current
    Column(verticalArrangement = Arrangement.spacedBy(40.dp * scale)) {
        TvSettingsHeading("Subtitles & audio", scale)
        Row(horizontalArrangement = Arrangement.spacedBy(48.dp * scale)) {
            Column(Modifier.width(560.dp * scale), verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
                tvSubtitleRows.forEachIndexed { index, row ->
                    val requester = if (index == 0) initial else null
                    fun pick(values: List<String>, current: String?, apply: (TvSettingsPreferences, String) -> TvSettingsPreferences) {
                        choose(row, values, current) { change(apply(prefs, it), row) }
                    }
                    when (row) {
                        "Audio language" -> TvSettingsRow(row, scale = scale, pending = mutations.isPending(preferenceTarget(row)), value = prefs.audioLanguage, requester = requester, left = sidebar) {
                            pick(audioLanguageChoices.map { it.second }, prefs.audioLanguage) { p, v -> p.copy(audioLanguage = v) } }
                        "Subtitles" -> TvSettingsRow(row, scale = scale, pending = mutations.isPending(preferenceTarget(row)), value = subtitleModeLabel(prefs.subtitleMode, prefs.audioLanguageTag()),
                            requester = requester, left = sidebar) {
                            pick(subtitleModeChoices(prefs.audioLanguageTag()).map { it.second }, subtitleModeLabel(prefs.subtitleMode, prefs.audioLanguageTag())) { p, v -> p.copy(subtitleMode = subtitleModeValue(v)) } }
                        "Subtitle language" -> TvSettingsRow(row, scale = scale, pending = mutations.isPending(preferenceTarget(row)), value = prefs.subtitleLanguage, requester = requester, left = sidebar) {
                            pick(subtitleLanguageChoices.map { it.second }, prefs.subtitleLanguage) { p, v -> p.copy(subtitleLanguage = v) } }
                        "Size" -> TvSettingsRow(row, scale = scale, pending = mutations.isPending(preferenceTarget(row)), value = prefs.subtitleSize, requester = requester, left = sidebar) {
                            pick(subtitleSizeChoices.map { it.second }, prefs.subtitleSize) { p, v -> p.copy(subtitleSize = v) } }
                        "Background" -> TvSettingsRow(row, scale = scale, pending = mutations.isPending(preferenceTarget(row)), value = prefs.subtitleBackground, requester = requester, left = sidebar) {
                            pick(listOf("None", "Box"), prefs.subtitleBackground) { p, v -> p.copy(subtitleBackground = v) } }
                        "Text colour" -> TvSettingsRow(row, scale = scale, pending = mutations.isPending(preferenceTarget(row)), value = tvSubtitleColourLabel(prefs.subtitleColor),
                            requester = requester, left = sidebar) {
                            pick(tvSubtitleColours.map { it.first }, tvSubtitleColourLabel(prefs.subtitleColor)) { p, v -> p.copy(subtitleColor = tvSubtitleColours.first { it.first == v }.second) } }
                    }
                }
            }
            TvSubtitlePreview(prefs, scale)
        }
    }
}

@Composable
private fun TvSubtitlePreview(prefs: TvSettingsPreferences, scale: Float) {
    val ratio = 576f / 720f
    Box(Modifier.width(576.dp * scale).height(324.dp * scale).clip(RoundedCornerShape(14.dp * scale)).focusProperties { canFocus = false }) {
        AsyncImage(Res.getUri("files/entry/subtitle-preview.jpg"), "Subtitle style preview", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        val font = when (prefs.subtitleSize) { "Small" -> 26; "Medium" -> 32; "Large" -> 40; "Extra large" -> 48;
            else -> ((prefs.subtitleSize.removeSuffix("×").toDoubleOrNull() ?: 1.0) * 32).toInt().coerceIn(16, 64) } * ratio
        CaptionText("I didn’t hear you come in.", captionBacking(prefs.profilePreferences().subtitle_background_color),
            Color(prefs.subtitleColor), (font * scale).sp, Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp * scale),
            PaddingValues(horizontal = 10.dp * scale), ((font + 8 * ratio) * scale).sp, FontWeight.SemiBold)
    }
}
