package org.viptv.app.features.settings

import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.storesSubtitleEdgeAndLift
import org.viptv.app.player.CAPTION_NO_BOX
import org.viptv.app.player.CaptionEdge
import org.viptv.app.player.captionArgb
import org.viptv.app.player.captionBox
import org.viptv.app.player.captionLook
import kotlin.math.abs

/** The five settings of a subtitle's look, for the player's panel, the settings page and TV alike. */
internal enum class SubtitleStyleSetting(val row: String, val choices: List<String>) {
    Size("Size", subtitleSizeChoices.map { it.second }),
    Background("Background", listOf(NO_BOX) + backgroundSteps.map { it.second }),
    TextColour("Text colour", subtitleColourChoices.map { it.second }),
    EdgeStyle("Edge style", edgeChoices.map { it.second }),
    Position("Position", liftChoices.map { it.second });

    /** The choice that is drawn, or null when the stored value is none of them. */
    fun selected(preferences: ProfilePreferences): String? = when (this) {
        Size -> subtitleSizeChoices.minBy { abs(it.first - preferences.subtitle_font_scale) }.second
        Background -> captionBox(preferences.subtitle_background_color)?.let { box ->
            backgroundSteps.minBy { abs(it.first - (box ushr 24)) }.second } ?: NO_BOX
        TextColour -> subtitleColourChoices.firstOrNull { captionArgb(it.first) == captionArgb(preferences.subtitle_text_color) }?.second
        EdgeStyle -> captionLook(preferences).edge.let { drawn -> edgeChoices.first { it.first == drawn }.second }
        Position -> liftChoices.minBy { abs(it.first - (preferences.subtitle_lift ?: 0)) }.second
    }

    fun label(preferences: ProfilePreferences): String = selected(preferences) ?: "Custom"

    fun choose(preferences: ProfilePreferences, choice: String): ProfilePreferences = when (this) {
        Size -> preferences.copy(subtitle_font_scale = subtitleSizeChoices.first { it.second == choice }.first)
        Background -> preferences.copy(subtitle_background_color = backgroundSteps.firstOrNull { it.second == choice }
            ?.let { subtitleBox(preferences.subtitle_background_color, it.first) } ?: CAPTION_NO_BOX)
        TextColour -> preferences.copy(subtitle_text_color = subtitleColourChoices.first { it.second == choice }.first)
        EdgeStyle -> preferences.copy(subtitle_edge_style = edgeChoices.first { it.second == choice }.first.name.lowercase())
        Position -> preferences.copy(subtitle_lift = liftChoices.first { it.second == choice }.first)
    }
}

internal fun subtitleStyleSettings(preferences: ProfilePreferences): List<SubtitleStyleSetting> = SubtitleStyleSetting.entries.filter {
    preferences.storesSubtitleEdgeAndLift || it != SubtitleStyleSetting.EdgeStyle && it != SubtitleStyleSetting.Position
}

// The player's panel is the short form: no Extra large, and a box is on or off.
internal val SubtitleStyleSetting.panelChoices: List<String> get() = when (this) {
    SubtitleStyleSetting.Size -> choices.dropLast(1)
    SubtitleStyleSetting.Background -> listOf(NO_BOX, BOX)
    else -> choices
}

internal fun SubtitleStyleSetting.panelSelected(preferences: ProfilePreferences): String = when {
    this == SubtitleStyleSetting.Background && captionBox(preferences.subtitle_background_color) != null -> BOX
    else -> selected(preferences).orEmpty()
}

/** [shownBox] is the box the player last drew, which None doesn't store. */
internal fun SubtitleStyleSetting.choosePanel(preferences: ProfilePreferences, choice: String, shownBox: String): ProfilePreferences =
    if (choice == BOX) preferences.copy(subtitle_background_color = shownBox) else choose(preferences, choice)

internal const val NO_BOX = "None"
internal const val BOX = "Box"

internal val subtitleColourChoices: List<Pair<String, String>> =
    listOf("#FFFFFF" to "White", "#FFE16B" to "Yellow", "#7AE0EC" to "Blue", "#B5EF98" to "Green")

private val backgroundSteps = listOf(0x40 to "25%", 0x80 to "50%", 0xBF to "75%", 0xFF to "100%")
private val edgeChoices = listOf(CaptionEdge.Outline to "Outline", CaptionEdge.Shadow to "Shadow", CaptionEdge.None to "None")
private val liftChoices = listOf(0 to "Bottom", 10 to "Raised", 20 to "High")

private fun subtitleBox(background: String, alpha: Int): String =
    "#" + (alpha shl 24 or ((captionBox(background) ?: 0) and 0xFFFFFF)).toUInt().toString(16).uppercase().padStart(8, '0')
