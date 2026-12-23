package org.viptv.app.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette

internal val BottomBarHeight = 80.dp
private val TabIcon = 22.dp
private val TabLabelInset = 5.dp

@Composable
private fun tabLabelStyle(tabWidth: Dp, tabHeight: Dp): TextStyle {
    val fit = rememberTextFit(TextStyle(fontSize = 10.sp, lineHeight = 14.sp), maxLines = 1)
    val room = with(LocalDensity.current) {
        Constraints(maxWidth = (tabWidth - TabLabelInset * 2).roundToPx().coerceAtLeast(0), maxHeight = (tabHeight - TabIcon).roundToPx())
    }
    return remember(fit, room) { fit.styleFor(phoneTabDestinations.map { it.label }, room) }
}

@Composable
fun BottomNavigation(selected: Screen, navigate: (Screen) -> Unit) {
    Row(Modifier.fillMaxWidth().height(BottomBarHeight).semantics { overlaysContent = Unit }.padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        BoxWithConstraints(Modifier.weight(1f).height(64.dp).clip(RoundedCornerShape(32.dp))
            .background(Color(0xFF292827).copy(alpha = .94f)).border(1.dp, Color.White.copy(alpha = .1f), RoundedCornerShape(32.dp))
            .padding(4.dp)) {
            val labelStyle = tabLabelStyle(maxWidth / phoneTabDestinations.size, maxHeight)
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                phoneTabDestinations.forEach { destination ->
                    val pillFill = animateColorAsState(
                        if (selected == destination.screen) Color.White.copy(alpha = .09f) else Color.Transparent,
                        responseSpec(), label = "Bottom nav pill fill").value
                    Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(28.dp))
                        .background(pillFill)
                        .pointerClickable(shape = RoundedCornerShape(28.dp)) { navigate(destination.screen) }, horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        Icon(destination.icon, destination.label, Modifier.size(TabIcon), tint = if (selected == destination.screen) Palette.text else Palette.secondary)
                        Text(destination.label, color = Palette.text, style = labelStyle,
                            maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
                    }
                }
            }
        }
        Box(Modifier.size(64.dp).clip(CircleShape).background(Color(0xFF343333))
            .border(1.dp, Color.White.copy(alpha = .1f), CircleShape).pointerClickable(role = Role.Button, shape = CircleShape) { navigate(phoneSearch.screen) },
            contentAlignment = Alignment.Center) {
            val fill = animateColorAsState(if (selected == phoneSearch.screen) Color.White.copy(alpha = .14f) else Color.Transparent,
                responseSpec(), label = "Search nav fill").value
            Box(Modifier.size(52.dp).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
                Icon(phoneSearch.icon, phoneSearch.label, Modifier.size(25.dp), tint = Palette.text)
            }
        }
    }
}
