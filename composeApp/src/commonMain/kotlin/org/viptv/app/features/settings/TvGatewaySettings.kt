package org.viptv.app.features.settings

import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.ListRowSkeleton
import org.viptv.app.components.ListSkeletonTile
import org.viptv.app.components.SkeletonCard
import org.viptv.app.components.cutOffBelow
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvFocusAfterAnswer
import org.viptv.app.components.readsInFull
import org.viptv.app.connection.*
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.TvRetryAction
import org.viptv.app.components.revealedOnFailure
import org.viptv.app.state.GATEWAY_CHECK_ACTION
import org.viptv.app.state.GATEWAY_ENABLE_ACTION
import org.viptv.app.state.gatewayTarget
import org.viptv.app.theme.Palette

@Composable
internal fun TvGatewaySettings(snapshot: GatewaySnapshot?, checks: Map<String, GatewayCheck>, busy: Boolean,
    error: String?, errorCode: String?, loadError: String?, refresh: () -> Unit, check: (String) -> Unit,
    setEnabled: (String, Boolean) -> Unit, scale: Float,
    first: FocusRequester?, left: FocusRequester?, readOnlyNote: String? = null) {
    val items = snapshot?.items.orEmpty()
    val secretStorageConfigured = snapshot?.secret_storage_configured != false
    val failure = loadError ?: error.takeIf { snapshot == null }?.let { gatewayCodeMessage(errorCode) ?: it }
    val loading = snapshot == null && failure == null
    var onRetry by remember { mutableStateOf(false) }
    TvFocusAfterAnswer(listOf(loading, failure != null, items.isEmpty()), waiting = loading, first = first, section = left, replaced = onRetry)
    Column(Modifier.fillMaxSize()) {
        TvSettingsHeading("Playback gateways", scale,
            subtitle = if (!secretStorageConfigured) "Secret storage is unavailable, so no gateway can be registered." else "Gateways transcode and deliver streams this device cannot play directly.",
            reserveSubtitle = true)
        if (failure != null) {
            Text(if (busy) "Loading gateways…" else failure, color = if (busy) Palette.secondary else Palette.danger, fontSize = (22 * scale).sp)
            Spacer(Modifier.height(12.dp * scale))
            DisposableEffect(Unit) { onDispose { onRetry = false } }
            TvAction(Modifier.heightIn(min = 60.dp * scale).widthIn(min = 200.dp * scale), scale, requester = first, left = left,
                onFocusedChanged = { onRetry = it }, activate = { if (!busy) refresh() }) { tint ->
                Text(if (busy) "Loading…" else "Retry", color = tint, fontSize = (22 * scale).sp, fontWeight = FontWeight.Bold)
            }
        } else if (error != null) {
            Text(gatewayCodeMessage(errorCode) ?: error, color = Palette.danger, fontSize = (22 * scale).sp)
        } else if (loading) {
            Column(Modifier.cutOffBelow().padding(top = 12.dp * scale), verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                repeat(2) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                        ListRowSkeleton(rows = 1, artwork = 28.dp * scale, artworkRatio = 1f, scale = scale, artworkGap = 24.dp * scale,
                            card = SkeletonCard(14.dp * scale, PaddingValues(horizontal = 28.dp * scale), height = 96.dp * scale, color = Color(0xFF191919)))
                        ListSkeletonTile(Modifier.fillMaxWidth().height(72.dp * scale), radius = 14.dp * scale)
                    }
                }
            }
        } else if (items.isEmpty()) {
            Text("No gateways are configured for your account.", color = Palette.secondary, fontSize = (22 * scale).sp)
        } else if (readOnlyNote != null) {
            Text(readOnlyNote, color = Palette.secondary, fontSize = (22 * scale).sp)
        }
        LazyColumn(Modifier.fillMaxSize(), tvScale = scale, verticalArrangement = Arrangement.spacedBy(16.dp * scale),
            contentPadding = PaddingValues(top = 12.dp * scale, bottom = 80.dp * scale)) {
            itemsIndexed(items, key = { _, gateway -> gateway.id }) { index, gateway ->
                val checked = checks[gateway.id]
                val mutations = LocalPendingMutation.current
                val enabling = mutations.isPending(gatewayTarget(gateway.id, GATEWAY_ENABLE_ACTION))
                val checkTarget = gatewayTarget(gateway.id, GATEWAY_CHECK_ACTION)
                val checking = mutations.isPending(checkTarget)
                val checkRow = remember { FocusRequester() }
                var checkFocused by remember { mutableStateOf(false) }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                    TvSettingsWriteRow(gatewayTarget(gateway.id, GATEWAY_ENABLE_ACTION), gateway.name,
                        subtitle = listOfNotNull(
                            gateway.accessLine(),
                            gateway.namespace,
                            if (gateway.enabled) "Enabled" else "Disabled").joinToString(" · "),
                        scale = scale, checked = if (gateway.can_manage) gateway.enabled else null,
                        requester = if (index == 0 && failure == null) first else null, left = left,
                        leading = Lucide.Network,
                        activate = { if (gateway.can_manage && !enabling) setEnabled(gateway.id, !gateway.enabled) })
                    Column(Modifier.revealedOnFailure(checkTarget), verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                    TvAction(Modifier.fillMaxWidth().heightIn(min = 72.dp * scale), scale, requester = checkRow, ring = false,
                        enabled = !busy && !checking, keepFocus = true, onFocusedChanged = { checkFocused = it }, activate = { check(gateway.id) },
                        background = androidx.compose.ui.graphics.Color(0xFF191919),
                        arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 24.dp * scale)) { tint ->
                        if (checking) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp * scale)) {
                                MutationSpinner(28.dp, scale = scale, strokeWidth = 3.dp, color = tint)
                                Text("Checking…", color = tint, fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp,
                                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        } else Text(checked?.let(::capacityLabel) ?: "Check capacity", Modifier.readsInFull(checkFocused), color = tint,
                            fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    MutationFailure(checkTarget, Modifier.padding(horizontal = 24.dp * scale), scale = scale * 1.7f, retry = false)
                    TvRetryAction(checkTarget, scale, Modifier.fillMaxWidth(), left = left) { checkRow.requestFocus(); mutations.retry(checkTarget) }
                    }
                }
            }
        }
    }
}