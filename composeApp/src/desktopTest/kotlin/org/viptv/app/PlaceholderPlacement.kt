package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.viptv.app.components.LOADING_PLACEHOLDER_TAG
import org.viptv.app.components.LOADING_ROW_TAG
import org.viptv.app.components.PAGE_ROW_TAG
import kotlin.math.abs

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
internal fun ImageComposeScene.everyNode(): List<SemanticsNode> =
    semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

internal fun List<SemanticsNode>.loadingStart(): Offset? =
    (tagged(LOADING_ROW_TAG).ifEmpty { tagged(LOADING_PLACEHOLDER_TAG) }).start()

internal fun List<SemanticsNode>.loadedStart(title: String): Offset? =
    (tagged(PAGE_ROW_TAG).filter { it.says(title) }.ifEmpty { filter { it.config.contains(SemanticsActions.OnClick) && it.says(title) } }).start()

internal fun misplaced(surface: TestSurface, loading: Offset, loaded: Offset): String? {
    val across = (loaded.x - loading.x) / surface.density
    val down = (loaded.y - loading.y) / surface.density
    if (abs(across) <= TOLERANCE && abs(down) <= TOLERANCE) return null
    return "$surface: the first placeholder row starts at ${loading.dp(surface)}, the first loaded row at ${loaded.dp(surface)}"
}

private const val TOLERANCE = 1f

private fun Offset.dp(surface: TestSurface) = "%.1f, %.1f dp".format(x / surface.density, y / surface.density)
private fun List<SemanticsNode>.tagged(tag: String) = filter { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
private fun List<SemanticsNode>.start() = filter { it.layoutInfo.isPlaced && it.size.height > 0 }.map { it.positionInRoot }
    .minWithOrNull(compareBy(Offset::y, Offset::x))
private fun SemanticsNode.says(title: String): Boolean =
    config.getOrNull(SemanticsProperties.Text).orEmpty().any { title in it.text } ||
        config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { title in it } || children.any { it.says(title) }
