package org.viptv.app.features.details

import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.theme.Palette
import org.viptv.app.components.InputMenu
import org.viptv.app.components.pointerSelectable
import org.viptv.app.components.LocalPointerHover
import org.viptv.app.components.PhoneSheet
import org.viptv.app.components.TextButton
import org.viptv.app.components.IconButton
import org.viptv.app.components.DropdownMenuItem

@Composable
internal fun DetailSeasonPicker(seasons: List<DetailSeason>, selected: DetailSeason, phone: Boolean,
    choose: (Long?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!phone) Text("Episodes", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Box {
            TextButton(onClick = { open = true }, shape = RoundedCornerShape(if (phone) 10.dp else 8.dp),
                colors = ButtonDefaults.textButtonColors(containerColor = Color.White.copy(alpha = .08f), contentColor = Palette.text),
                contentPadding = PaddingValues(horizontal = if (phone) 14.dp else 12.dp),
                modifier = Modifier.heightIn(min = if (phone) 38.dp else 34.dp)) {
                Text(if (selected.number == null && seasons.size == 1) "Episodes" else selected.label,
                    fontSize = if (phone) 15.sp else 14.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(6.dp))
                Icon(Lucide.ChevronDown, "Choose season", Modifier.size(if (phone) 18.dp else 16.dp))
            }
            if (!phone) InputMenu(expanded = open, onDismissRequest = { open = false },
                modifier = Modifier.widthIn(min = 240.dp), containerColor = Color(0xFF242428), shape = RoundedCornerShape(10.dp)) {
                seasons.forEach { season ->
                    DropdownMenuItem(text = { Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(season.label, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(12.dp))
                        Text(season.countLabel, color = Palette.secondary, fontSize = 12.sp)
                    } }, leadingIcon = { Icon(if (season.number == selected.number) Lucide.Check else Lucide.List,
                        null, Modifier.size(16.dp)) }, onClick = { choose(season.number); open = false })
                }
            }
        }
        if (!phone) Text(selected.countLabel, Modifier.weight(1f), color = Palette.secondary, fontSize = 13.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
    }
    PhoneSheet(visible = phone && open, title = "Seasons", dismiss = { open = false },
        touch = !LocalPointerHover.current, closeLabel = "Close seasons", scrollContent = false) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 430.dp), contentPadding = PaddingValues(bottom = 24.dp), topEdgeFade = false) {
            items(seasons, key = { it.number?.toString() ?: "unknown" }) { season ->
                val active = season.number == selected.number
                Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).pointerSelectable(active, role = Role.RadioButton,
                    onClick = { choose(season.number); open = false }).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(season.label, Modifier.weight(1f), fontSize = 17.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) Palette.text else Palette.body)
                    Text(season.countLabel, fontSize = 13.sp, color = Palette.secondary)
                }
            }
        }
    }
}
