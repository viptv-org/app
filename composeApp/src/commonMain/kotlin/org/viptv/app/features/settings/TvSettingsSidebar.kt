package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.onFocusLook
import org.viptv.app.theme.Palette
import org.viptv.app.components.PageRestoreState
import org.viptv.app.components.TvFocusScroll
import org.viptv.app.components.pageAnchor
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.tvVerticalScroll

@Composable
internal fun TvSettingsSidebar(selected: TvSettingsSection, scale: Float, requester: FocusRequester,
    content: FocusRequester, local: Boolean = false, signOut: FocusRequester? = null, modal: Boolean = false, changeServer: Boolean = false,
    restore: PageRestoreState, reached: () -> Unit, select: (TvSettingsSection) -> Unit) {
    val groups = tvSettingsGroups(changeServer, local)
    val remembered = restore.lastKey?.takeIf { key -> groups.any { (_, sections) -> sections.any { it.name == key } } } ?: selected.name
    Column(Modifier.width(560.dp * scale).fillMaxHeight().background(Color(0xFF161618))) {
        Column(Modifier.fillMaxWidth().heightIn(min = 149.dp * scale).padding(start = 96.dp * scale, top = 93.dp * scale)
            .padding(bottom = 3.dp * scale)) {
            Text("Settings", fontSize = (44 * scale).sp,
                lineHeight = (53 * scale).sp, letterSpacing = (-0.88f * scale).sp, fontWeight = FontWeight.Bold)
        }
        TvFocusScroll(horizontal = false) {
            Column(Modifier.fillMaxWidth().tvVerticalScroll()) {
                groups.forEach { (group, sections) ->
                    Spacer(Modifier.height(8.dp * scale))
                    Text(group.label.uppercase(), Modifier.padding(start = 96.dp * scale).semantics(mergeDescendants = true) { heading() },
                        color = Palette.tertiary, fontSize = (18 * scale).sp, lineHeight = (25 * scale).sp,
                        letterSpacing = (1.44f * scale).sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(24.dp * scale))
                    sections.forEach { section ->
                        var focused by remember { mutableStateOf(false) }
                        val highlighted = focused && !modal
                        Row(Modifier.padding(start = 72.dp * scale, end = 48.dp * scale, bottom = 8.dp * scale).fillMaxWidth().heightIn(min = 72.dp * scale)
                            .then(if (section == selected) Modifier.focusRequester(requester)
                                else if (section == TvSettingsSection.SignOut && signOut != null) Modifier.focusRequester(signOut) else Modifier)
                            .pageAnchor(restore, section.name, section.ordinal, target = remembered == section.name, reached = reached)
                            .focusProperties { right = content }.onFocusLook { focused = it }
                            .background(if (highlighted) Palette.text else if (section == selected) Color(0xFF333333) else Color.Transparent, RoundedCornerShape(12.dp * scale))
                            .pointerClickable(interactionSource = remember { MutableInteractionSource() }, indication = null, shape = RoundedCornerShape(12.dp * scale)) { select(section) }
                            .padding(horizontal = 24.dp * scale, vertical = 10.dp * scale), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(18.dp * scale)) {
                            val tint = if (highlighted) Palette.background else if (section.dangerous) Palette.danger else if (section == selected) Palette.text else Palette.secondary
                            Icon(section.icon, null, Modifier.size(28.dp * scale), tint)
                            Text(section.label(local), color = tint, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp,
                                fontWeight = if (section == selected) FontWeight.Bold else FontWeight.Medium)
                        }
                    }
                }
                Spacer(Modifier.height(24.dp * scale))
            }
        }
    }
}
