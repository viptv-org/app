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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import org.viptv.app.components.OutlinedButton
import org.viptv.app.components.OwnFocusTreatment
import org.viptv.app.components.dashedOutline
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.components.isKeyboardFocusVisible
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerHovered
import org.viptv.app.components.responseSpec
import org.viptv.app.connection.Profile
import org.viptv.app.theme.Palette

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DesktopProfiles(
    profiles: List<Profile>, busy: Boolean, error: String?, local: Boolean, managing: Boolean,
    select: (String) -> Unit, edit: (String) -> Unit, manage: () -> Unit, done: () -> Unit,
    add: () -> Unit, unavailable: Set<String> = emptySet(), note: String? = null, noteColor: Color = Palette.secondary,
    changeServer: (() -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val horizontalPad = if (maxWidth < 680.dp) 24.dp else 48.dp
        val verticalPad = if (maxHeight < 640.dp) 28.dp else 48.dp
        val minContentHeight = (maxHeight - verticalPad * 2).coerceAtLeast(0.dp)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = horizontalPad, vertical = verticalPad),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.fillMaxWidth().heightIn(min = minContentHeight), contentAlignment = Alignment.Center) {
                Column(
                    Modifier.widthIn(max = 880.dp).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (managing) "Manage profiles" else "Who's watching?",
                        fontSize = 32.sp,
                        lineHeight = 38.sp,
                        letterSpacing = (-0.5).sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    val subtitle = note ?: if (managing) "Select a profile to edit its details." else null
                    subtitle?.let {
                        Text(
                            it,
                            Modifier.padding(top = 10.dp),
                            color = if (note != null) noteColor else Palette.secondary,
                            fontSize = 15.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Spacer(Modifier.height(36.dp))
                    val entry = profiles.firstOrNull { it.id !in unavailable }?.id
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(28.dp),
                    ) {
                        profiles.forEach { profile ->
                            key(profile.id) {
                                DesktopProfileTile(
                                    profile = profile,
                                    busy = busy,
                                    available = profile.id !in unavailable,
                                    initialFocus = profile.id == entry,
                                    managing = managing,
                                ) {
                                    if (managing) edit(profile.id) else select(profile.id)
                                }
                            }
                        }
                        if (local) {
                            DesktopAddProfileTile(busy, canAdd = profiles.size < ProfileLimit, add)
                        }
                    }
                    Spacer(Modifier.height(40.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (local) {
                            var manageFocused by remember { mutableStateOf(false) }
                            OutlinedButton(
                                onClick = if (managing) done else manage,
                                modifier = Modifier.heightIn(min = 44.dp)
                                    .onFocusChanged { manageFocused = it.isFocused }
                                    .insetFocusOutline(manageFocused, 12.dp, width = 2.dp),
                                enabled = !busy,
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                if (!managing) {
                                    Icon(Lucide.Pencil, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(
                                    if (managing) "Done" else "Manage profiles",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        changeServer?.let { ChangeServerButton(it) }
                    }
                    error?.let {
                        Text(
                            it,
                            Modifier.padding(top = 16.dp),
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopProfileTile(
    profile: Profile, busy: Boolean, available: Boolean, initialFocus: Boolean, managing: Boolean, open: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered = interaction.pointerHovered()
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(profile.id, initialFocus) { if (initialFocus) focusRequester.requestFocus() }
    val keyboardFocus = isKeyboardFocusVisible()
    val focusVisible = focused && keyboardFocus
    val ringColor by animateColorAsState(
        when {
            focusVisible -> Palette.text
            hovered && !busy -> Color.White.copy(alpha = .45f)
            else -> Color.Transparent
        },
        responseSpec(),
        label = "Profile tile ring",
    )
    val labelColor by animateColorAsState(
        if (focusVisible || hovered) Palette.text else Palette.secondary,
        responseSpec(),
        label = "Profile tile label",
    )
    // The avatar border is the tile's focus treatment; Material's focus layer would paint a second, rectangular one around the column.
    OwnFocusTreatment {
        Column(
            Modifier.width(148.dp)
                .alpha(if (available) 1f else UnavailableProfileAlpha)
                .hoverable(interaction)
                .focusRequester(focusRequester)
                .onFocusChanged { focused = it.isFocused }
                .pointerClickable(interactionSource = interaction, indication = null, enabled = !busy, role = Role.Button, onClick = open),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(148.dp).border(2.dp, ringColor, RoundedCornerShape(26.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(140.dp).clip(RoundedCornerShape(22.dp)), contentAlignment = Alignment.Center) {
                    ProfileAvatar(profile, 140.dp, 22.dp)
                    if (managing && available) {
                        Box(
                            Modifier.matchParentSize().background(Color.Black.copy(alpha = .48f)),
                            contentAlignment = Alignment.Center,
                        ) {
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
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (profile.locked) LockMark(tint = labelColor)
                Text(
                    profile.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = labelColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun DesktopAddProfileTile(busy: Boolean, canAdd: Boolean, add: () -> Unit) {
    val enabled = !busy && canAdd
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered = interaction.pointerHovered() && enabled
    val keyboardFocus = isKeyboardFocusVisible()
    val focusVisible = focused && keyboardFocus
    val ringColor by animateColorAsState(
        if (focusVisible) Palette.text else Color.Transparent,
        responseSpec(),
        label = "Add profile ring",
    )
    val dashColor by animateColorAsState(
        when {
            !enabled -> Color.White.copy(alpha = .10f)
            hovered || focusVisible -> Color.White.copy(alpha = .48f)
            else -> Color.White.copy(alpha = .22f)
        },
        responseSpec(),
        label = "Add profile outline",
    )
    val labelColor by animateColorAsState(
        when {
            !enabled -> Palette.tertiary
            hovered || focusVisible -> Palette.text
            else -> Palette.secondary
        },
        responseSpec(),
        label = "Add profile label",
    )
    OwnFocusTreatment {
        Column(
            Modifier.width(148.dp)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .pointerClickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = add),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(148.dp).border(2.dp, ringColor, RoundedCornerShape(26.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(140.dp).dashedOutline(dashColor, 2.dp, 22.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Lucide.Plus, "Add a profile", Modifier.size(40.dp), tint = labelColor)
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Add a profile",
                color = labelColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}
