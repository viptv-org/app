package org.viptv.app.features.entry

import org.viptv.app.components.FocusLazyVerticalGrid as LazyVerticalGrid
import com.composables.icons.lucide.*

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.connection.Profile
import org.viptv.app.theme.Palette
import com.composables.icons.lucide.Lock
import com.composables.icons.lucide.ChevronLeft
import androidx.compose.material3.Icon
import org.viptv.app.components.dashedOutline
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.BackControl
import org.viptv.app.components.TextButton
import org.viptv.app.components.IconButton

@Composable
internal fun MobileProfiles(
    profiles: List<Profile>, busy: Boolean, error: String?, local: Boolean, managing: Boolean,
    select: (String) -> Unit, edit: (String) -> Unit, manage: () -> Unit, done: () -> Unit,
    back: (() -> Unit)? = null, add: () -> Unit, unavailable: Set<String> = emptySet(), note: String? = null, noteColor: Color = Palette.secondary,
    changeServer: (() -> Unit)? = null,
) {
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp)) {
            back?.let { goBack -> BackControl(goBack, Modifier.align(Alignment.CenterStart)) }
            if (local) TextButton(onClick = if (managing) done else manage, modifier = Modifier.align(Alignment.CenterEnd), enabled = !busy) {
                Text(if (managing) "Done" else "Manage profiles", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(28.dp))
        Text(if (managing) "Manage profiles" else "Who's watching?", Modifier.fillMaxWidth(),
            fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        val subtitle = note ?: if (managing) "Tap a profile to edit its details." else null
        subtitle?.let { Text(it, Modifier.fillMaxWidth().padding(top = 10.dp, start = 24.dp, end = 24.dp),
            color = if (note != null) noteColor else Palette.secondary, fontSize = 15.sp, lineHeight = 20.sp, textAlign = TextAlign.Center) }
        error?.let { Text(it, Modifier.fillMaxWidth().padding(top = 8.dp, start = 24.dp, end = 24.dp),
            color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
        Spacer(Modifier.height(36.dp))
        LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp), horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            items(profiles, key = { it.id }) { profile ->
                MobileProfileTile(profile, busy, profile.id !in unavailable, managing) { if (managing) edit(profile.id) else select(profile.id) }
            }
            if (local) item(key = "add") { AddProfileTile(busy, canAdd = profiles.size < ProfileLimit, add) }
        }
        changeServer?.let { ChangeServerButton(it, Modifier.align(Alignment.CenterHorizontally).pageBottomClearance().padding(vertical = 12.dp)) }
    }
}

@Composable
private fun MobileProfileTile(profile: Profile, busy: Boolean, available: Boolean, managing: Boolean, open: () -> Unit) {
    Column(Modifier.fillMaxWidth().alpha(if (available) 1f else UnavailableProfileAlpha)
        .pointerClickable(enabled = !busy, onClick = open), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(120.dp).clip(RoundedCornerShape(22.dp)), contentAlignment = Alignment.Center) {
            ProfileAvatar(profile, 120.dp, 22.dp)
            if (managing && available) {
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .48f)), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(40.dp).clip(CircleShape)
                            .background(Color.Black.copy(alpha = .62f))
                            .border(1.5.dp, Color.White.copy(alpha = .78f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Lucide.Pencil, null, Modifier.size(17.dp), tint = Palette.text)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
            if (profile.locked) LockMark()
            Text(profile.name, fontSize = 15.sp, lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun LockMark(tint: Color = Palette.text, size: Dp = 14.dp) {
    androidx.compose.material3.Icon(com.composables.icons.lucide.Lucide.Lock, "Locked", Modifier.size(size), tint = tint)
}

@Composable
private fun AddProfileTile(busy: Boolean, canAdd: Boolean, add: () -> Unit) {
    val enabled = !busy && canAdd
    Column(Modifier.fillMaxWidth().pointerClickable(enabled = enabled, onClick = add), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(120.dp).clip(RoundedCornerShape(22.dp)).dashedOutline(Color.White.copy(alpha = if (enabled) .22f else .10f), 2.dp, 22.dp),
            contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(Lucide.Plus, "Add a profile", Modifier.size(40.dp), tint = if (enabled) Palette.secondary else Palette.tertiary)
        }
        Spacer(Modifier.height(10.dp))
        Text("Add a profile", color = if (enabled) Palette.secondary else Palette.tertiary, fontSize = 15.sp, lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold)
    }
}
