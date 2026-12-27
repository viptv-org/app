package org.viptv.app.features.entry

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import coil3.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import org.viptv.app.components.Brand
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvPlacedPage
import org.viptv.app.components.readsInFull
import org.viptv.app.resources.Res
import org.viptv.app.theme.Palette
import com.composables.icons.lucide.*

@Composable
internal fun TvSignInChoice(scale: Float, local: (() -> Unit)?, canCreateAccount: Boolean = true, kept: ServerReturn? = null, error: String? = null,
    select: (TvSignInStep) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    TvPlacedPage(scale) {
        Text(if (kept != null) ANOTHER_SERVER_HEADING else "Sign in to VIPTV", Modifier.at(96), fontSize = (56 * scale).sp, lineHeight = (64 * scale).sp,
            letterSpacing = (-1.12f * scale).sp, fontWeight = FontWeight.Bold)
        Column(Modifier.at(250).width(900.dp * scale), verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
            val options = buildList {
                add(Triple(TvSignInStep.Phone, "Use your phone", "Scan a QR code — quickest"))
                add(Triple(TvSignInStep.Browser, "Use a browser", "Go to a web address and type a code"))
                add(Triple(TvSignInStep.Password, "Use a password", null))
                if (canCreateAccount) add(Triple(TvSignInStep.CreateChoice, "Create account", null))
            }
            options.forEachIndexed { index, (step, title, subtitle) ->
                TvEntryOption(scale, title, subtitle, if (index == 0) first else null,
                    { select(step) }) { tint ->
                    Icon(when (step) {
                        TvSignInStep.Phone -> Lucide.Smartphone
                        TvSignInStep.Browser -> Lucide.ExternalLink
                        TvSignInStep.CreateChoice -> Lucide.UserPlus
                        else -> Lucide.KeyRound
                    }, null, Modifier.size(32.dp * scale), tint)
                }
            }
            if (local != null) TvEntryOption(scale, "Use without an account", "Everything stays on this TV", null, local) {
                Icon(Lucide.UserRound, null, Modifier.size(32.dp * scale), it)
            }
            if (kept != null) TvEntryOption(scale, kept.label, null, null, kept.back) {
                Icon(Lucide.Undo2, null, Modifier.size(32.dp * scale), it)
            }
        }
        Column(Modifier.at(250, x = 1120).width(704.dp * scale), verticalArrangement = Arrangement.spacedBy(22.dp * scale)) {
            Box(Modifier.fillMaxWidth().height(396.dp * scale).clip(RoundedCornerShape(18.dp * scale))) {
                AsyncImage(Res.getUri("files/entry/feature.jpg"), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.6f)
                Box(Modifier.align(Alignment.BottomStart).padding(32.dp * scale)) { Brand(64.dp * scale, (72 * scale).sp, 18.dp * scale, (-2.88f * scale).sp, (72 * scale).sp) }
            }
            error?.let { Text(it, color = Palette.danger, fontSize = (26 * scale).sp, lineHeight = (38 * scale).sp) }
            Text(kept?.message ?: "All of these reach the same VIPTV account. You can add more ways to sign in later from your phone or computer.",
                color = Palette.secondary, fontSize = (26 * scale).sp, lineHeight = (38 * scale).sp)
            if (kept != null) TvEntryActions(scale, centred = false)
        }
    }
}

@Composable
internal fun TvEntryOption(scale: Float, title: String, subtitle: String?, requester: FocusRequester?, activate: () -> Unit,
    icon: @Composable (androidx.compose.ui.graphics.Color) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    TvAction(Modifier.fillMaxWidth().heightIn(min = 100.dp * scale), scale, requester = requester, onFocusedChanged = { focused = it }, activate = activate,
        contentPadding = PaddingValues(horizontal = 32.dp * scale), arrangement = Arrangement.Start,
        cornerRadius = 16.dp * scale, background = Color.White.copy(alpha = .07f)) { tint ->
        icon(tint)
        Spacer(Modifier.width(26.dp * scale))
        Column {
            Text(title, Modifier.readsInFull(focused), color = tint, fontSize = (30 * scale).sp, lineHeight = (36 * scale).sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, Modifier.readsInFull(focused), color = if (tint == Palette.background) Color(0xFF4A4945) else Palette.secondary,
                fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}
