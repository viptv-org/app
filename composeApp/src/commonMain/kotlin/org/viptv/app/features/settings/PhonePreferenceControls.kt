package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.theme.Palette
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.revealedOnFailure
import org.viptv.app.state.preferenceTarget
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerSelectable
import org.viptv.app.components.pointerToggleable

@Composable
internal fun PhonePreferenceGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(14.dp), color = Color(0xFF191919)) { Column(content = content) }
}

@Composable
internal fun PhonePreferenceRow(label: String, value: String, enabled: Boolean, pending: Boolean = false, choose: () -> Unit) = PhonePreferenceWrite(label) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).pointerClickable(enabled = enabled, onClick = { if (!pending) choose() }).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
        SettingsValueRow(label, value, Modifier.weight(1f))
        if (pending) org.viptv.app.components.MutationSpinner(20.dp)
        else Icon(Lucide.ChevronRight, null, Modifier.size(17.dp), tint = Palette.tertiary)
    }
}

@Composable
internal fun PhonePreferenceSwitchRow(label: String, description: String, checked: Boolean, change: (Boolean) -> Unit) = PhonePreferenceWrite(label) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).pointerToggleable(checked, role = Role.Switch, shape = RoundedCornerShape(14.dp), onValueChange = change).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(description, color = Palette.secondary, fontSize = 13.sp)
        }
        PhoneSwitch(checked, enabled = true, change = null)
    }
}

@Composable
private fun PhonePreferenceWrite(row: String, control: @Composable () -> Unit) {
    val target = preferenceTarget(row)
    Column(Modifier.revealedOnFailure(target)) {
        control()
        MutationFailure(target, Modifier.padding(start = 16.dp, end = 8.dp, bottom = 8.dp))
    }
}

@Composable
internal fun PhonePreferenceDivider() = HorizontalDivider(color = Color.White.copy(alpha = .08f))

@Composable
internal fun PhoneSwitch(checked: Boolean, enabled: Boolean, change: ((Boolean) -> Unit)?) {
    val toggle = change?.let { report -> Modifier.pointerClickable(enabled = enabled, role = Role.Switch) { report(!checked) } } ?: Modifier
    Box(Modifier.size(45.dp, 26.dp).then(toggle)
        .background(if (checked) Palette.accent else Color.White.copy(alpha = .22f), RoundedCornerShape(13.dp)).padding(horizontal = 3.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart) {
        Box(Modifier.size(20.dp).background(if (checked) Color(0xFF15130F) else Palette.text, RoundedCornerShape(10.dp)))
    }
}

@Composable
internal fun PhonePreferenceSegments(values: List<Pair<String, String>>, selected: String, enabled: Boolean,
    modifier: Modifier = Modifier, choose: (String) -> Unit) {
    // Equal-weight segments squeeze longer labels until they touch the pill edge.
    // Measure the labels so each segment gets its text plus the minimum M3 padding.
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val labelStyle = LocalTextStyle.current.merge(TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold))
    val sizes = values.map { (_, label) -> measurer.measure(label, labelStyle, maxLines = 1, softWrap = false).size }
    val labels = sizes.map { it.width }
    val height = with(density) { maxOf(32.dp, sizes.maxOf { it.height }.toDp() + 4.dp) }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val room = constraints.maxWidth - with(density) { 8.dp.roundToPx() }
        val tightest = with(density) { 4.dp.roundToPx() } * 2
        val roomy = with(density) { 12.dp.roundToPx() } * 2
        val lines = (values.size downTo 1).map { values.indices.chunked(it) }
            .let { splits -> splits.firstOrNull { split -> split.all { line -> line.sumOf { labels[it] + tightest } <= room } } ?: splits.last() }
        Column(Modifier.fillMaxWidth().background(Color(0xFF272727), RoundedCornerShape(20.dp)).selectableGroup().padding(4.dp)) {
            lines.forEach { line -> Row(Modifier.fillMaxWidth().height(height)) {
                val padding = ((room - line.sumOf { labels[it] }) / line.size).coerceIn(1, roomy)
                line.forEach { index ->
                    val (value, label) = values[index]
                    val active = selected == value
                    Box(Modifier.weight((labels[index] + padding).toFloat()).fillMaxHeight()
                        .background(if (active) Palette.text else Color.Transparent, RoundedCornerShape(16.dp))
                        .pointerSelectable(active, enabled = enabled, role = Role.RadioButton, onClick = { choose(value) }, shape = RoundedCornerShape(16.dp)),
                        contentAlignment = Alignment.Center) {
                        Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            color = if (active) Palette.background else Palette.secondary, maxLines = 1, softWrap = false)
                    }
                }
            } }
        }
    }
}

internal fun phonePreferenceColor(value: String, fallback: Color = Color.White): Color = value.removePrefix("#").toLongOrNull(16)
    ?.let { Color(if (value.length == 7) it or 0xFF000000 else it) } ?: fallback

internal fun phonePreferenceLanguage(value: String?, audio: Boolean): String =
    preferenceLanguageLabel(value) ?: if (audio) "Original language" else "Default"
