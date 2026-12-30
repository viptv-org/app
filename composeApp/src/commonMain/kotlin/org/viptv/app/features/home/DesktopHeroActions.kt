package org.viptv.app.features.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.composables.icons.lucide.*
import org.viptv.app.components.HoverFill
import org.viptv.app.components.pointerHovered
import org.viptv.app.components.responseSpec
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.saveActionName
import org.viptv.app.state.saveTarget
import org.viptv.engine.wire.Card
import org.viptv.app.theme.Palette
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.components.Button
import org.viptv.app.components.PendingActionSpinner

@Composable
internal fun DesktopHeroActions(card: Card, play: () -> Unit, info: () -> Unit, save: () -> Unit, saved: Boolean,
    pending: Boolean = false, premiere: Boolean = false) {
    val mutations = LocalPendingMutation.current
    val target = saveTarget(card)
    val playInteractions = remember { MutableInteractionSource() }
    val playFocused by playInteractions.collectIsFocusedAsState()
    val infoInteractions = remember { MutableInteractionSource() }
    val infoFocused by infoInteractions.collectIsFocusedAsState()
    val saveInteractions = remember { MutableInteractionSource() }
    val saveHovered = saveInteractions.pointerHovered()
    val saveFocused by saveInteractions.collectIsFocusedAsState()
    val saveFill by animateColorAsState(if (saveHovered) HoverFill.surface4 else Palette.raised, responseSpec(), label = "Save fill")
    val radius = if (premiere) 30.dp else 12.dp
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(play, Modifier.width(140.dp).heightIn(min = 44.dp)
                .insetFocusOutline(playFocused, radius, width = 2.dp, darkGap = 1.5.dp),
                interactionSource = playInteractions, shape = RoundedCornerShape(radius),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background)) {
                if (pending) PendingActionSpinner(Modifier.size(16.dp), size = 16.dp, strokeWidth = 2.dp, color = Palette.background)
                else Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text("Play", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            if (premiere) {
                Button(save, Modifier.heightIn(min = 44.dp).widthIn(min = 116.dp)
                    .insetFocusOutline(saveFocused, radius, width = 2.dp).saveActionName(saved),
                    interactionSource = saveInteractions, shape = RoundedCornerShape(radius),
                    colors = ButtonDefaults.buttonColors(containerColor = saveFill, contentColor = Palette.text)) {
                    if (mutations.isPending(target)) MutationSpinner(18.dp)
                    else Icon(if (saved) Lucide.Check else Lucide.Plus, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("My List", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                FilledIconButton(onClick = info, modifier = Modifier.size(44.dp)
                    .insetFocusOutline(infoFocused, radius, width = 2.dp),
                    interactionSource = infoInteractions, colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = Palette.raised, contentColor = Palette.text)) {
                    Icon(Lucide.Info, "More info", Modifier.size(20.dp))
                }
            } else {
                Button(info, Modifier.heightIn(min = 44.dp)
                    .insetFocusOutline(infoFocused, 12.dp, width = 2.dp),
                    interactionSource = infoInteractions, shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.raised, contentColor = Palette.text)) {
                    Icon(Lucide.Info, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                    Text("More info", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                FilledIconButton(onClick = save, modifier = Modifier.size(44.dp)
                    .insetFocusOutline(saveFocused, 22.dp, width = 2.dp).saveActionName(saved),
                    interactionSource = saveInteractions,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = saveFill, contentColor = Palette.text)) {
                    if (mutations.isPending(target)) MutationSpinner(22.dp)
                    else Icon(if (saved) Lucide.Check else Lucide.Plus, null, Modifier.size(22.dp))
                }
            }
        }
        MutationFailure(target)
    }
}
