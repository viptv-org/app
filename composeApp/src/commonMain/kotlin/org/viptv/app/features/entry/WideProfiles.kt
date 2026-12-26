package org.viptv.app.features.entry

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Pencil
import com.composables.icons.lucide.Plus
import org.viptv.app.components.OwnFocusTreatment
import org.viptv.app.components.dashedOutline
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.components.isKeyboardFocusVisible
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerHovered
import org.viptv.app.components.responseSpec
import org.viptv.app.connection.Profile
import org.viptv.app.theme.Palette

private val TileSize = 150.dp
private val TileRadius = 12.dp
private val TileGap = 28.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WideProfiles(
    profiles: List<Profile>, busy: Boolean, error: String?, local: Boolean, managing: Boolean,
    select: (String) -> Unit, edit: (String) -> Unit, manage: () -> Unit, done: () -> Unit, add: () -> Unit,
    unavailable: Set<String> = emptySet(), note: String? = null, noteColor: Color = Palette.secondary,
    changeServer: (() -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val verticalPad = if (maxHeight < 640.dp) 28.dp else 48.dp
        val minContentHeight = (maxHeight - LocalBottomClearance.current - verticalPad * 2).coerceAtLeast(0.dp)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).pageBottomClearance()
                .padding(horizontal = 32.dp, vertical = verticalPad),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.fillMaxWidth().heightIn(min = minContentHeight), contentAlignment = Alignment.Center) {
                Column(
                    Modifier.widthIn(max = 920.dp).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (managing) "Manage profiles" else "Who's watching?",
                        fontSize = 44.sp,
                        lineHeight = 51.sp,
                        letterSpacing = (-0.88).sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    note?.let { Text(it, Modifier.padding(top = 12.dp), color = noteColor, fontSize = 17.sp, lineHeight = 22.sp, textAlign = TextAlign.Center) }
                    Spacer(Modifier.height(40.dp))
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(TileGap, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(28.dp),
                    ) {
                        profiles.forEach { profile ->
                            key(profile.id) {
                                ProfileTile(
                                    profile,
                                    busy = busy,
                                    available = profile.id !in unavailable,
                                    managing = managing,
                                    open = { if (managing) edit(profile.id) else select(profile.id) },
                                )
                            }
                        }
                        if (local) AddProfileTile(canAdd = !busy && profiles.size < ProfileLimit, add = add)
                    }
                    Spacer(Modifier.height(40.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (local) ManageProfilesButton(if (managing) "Done" else "Manage profiles", enabled = !busy,
                            run = if (managing) done else manage)
                        changeServer?.let { ChangeServerButton(it) }
                    }
                    error?.let { Text(it, Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
                }
            }
        }
    }
}

@Composable
private fun ProfileTile(profile: Profile, busy: Boolean, available: Boolean, managing: Boolean, open: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered = interaction.pointerHovered() && !busy
    val keyboardFocus = isKeyboardFocusVisible()
    val focusVisible = focused && keyboardFocus
    val labelColor by animateColorAsState(
        if (focusVisible || hovered) Palette.text else Palette.secondary,
        responseSpec(),
        label = "Wide profile label",
    )
    OwnFocusTreatment {
        Column(
            Modifier.width(TileSize)
                .alpha(if (available) 1f else UnavailableProfileAlpha)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .pointerClickable(interactionSource = interaction, indication = null, enabled = !busy, role = Role.Button, onClick = open),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(TileSize).clip(RoundedCornerShape(TileRadius))
                    .insetFocusOutline(focused, TileRadius, width = 2.dp)
                    .then(if (hovered && !focusVisible) Modifier.border(2.dp, Color.White.copy(alpha = .45f), RoundedCornerShape(TileRadius)) else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                ProfileAvatar(profile, TileSize, TileRadius)
                if (managing && available) {
                    Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .48f)), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.size(44.dp).clip(CircleShape)
                                .background(Color.Black.copy(alpha = .62f))
                                .border(1.5.dp, Color.White.copy(alpha = .78f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Lucide.Pencil, null, Modifier.size(18.dp), tint = Palette.text)
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.width(TileSize), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                if (profile.locked) {
                    LockMark(tint = labelColor, size = 15.dp)
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    profile.name,
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Medium,
                    color = labelColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AddProfileTile(canAdd: Boolean, add: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered = interaction.pointerHovered() && canAdd
    val keyboardFocus = isKeyboardFocusVisible()
    val focusVisible = focused && keyboardFocus
    val outline = when {
        !canAdd -> Color.White.copy(alpha = .10f)
        hovered || focusVisible -> Color.White.copy(alpha = .48f)
        else -> Color.White.copy(alpha = .22f)
    }
    val labelColor = when {
        !canAdd -> Palette.tertiary
        hovered || focusVisible -> Palette.text
        else -> Palette.secondary
    }
    OwnFocusTreatment {
        Column(
            Modifier.width(TileSize)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .pointerClickable(interactionSource = interaction, indication = null, enabled = canAdd, role = Role.Button, onClick = add),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(TileSize).clip(RoundedCornerShape(TileRadius))
                    .insetFocusOutline(focused, TileRadius, width = 2.dp)
                    .dashedOutline(outline, 2.dp, TileRadius),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Lucide.Plus, "Add a profile", Modifier.size(40.dp), tint = labelColor)
            }
            Spacer(Modifier.height(12.dp))
            Text("Add a profile", color = labelColor, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun ManageProfilesButton(label: String, enabled: Boolean, run: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier.heightIn(min = 44.dp)
            .onFocusChanged { focused = it.isFocused }
            .insetFocusOutline(focused, 12.dp, width = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, Color.White.copy(alpha = .14f), RoundedCornerShape(12.dp))
            .pointerClickable(enabled = enabled, role = Role.Button, shape = RoundedCornerShape(12.dp), onClick = run)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = if (enabled) Palette.text else Palette.tertiary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}
