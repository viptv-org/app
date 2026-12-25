package org.viptv.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.TitleActionRow
import org.viptv.app.theme.Palette

@Composable
internal fun SettingsValueRow(
    name: String,
    value: String?,
    modifier: Modifier = Modifier,
    note: String? = null,
    nameColor: Color = Palette.text,
) {
    val title: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = nameColor)
            note?.let { Text(it, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, color = Palette.secondary) }
        }
    }
    if (value != null) TitleActionRow(
        title = title,
        modifier = modifier,
        spacing = 13.dp,
        stackedSpacing = 4.dp,
        stackedAlignment = Alignment.Start,
        actionVerticalAlignment = Alignment.CenterVertically,
        actions = { Text(value, color = Palette.secondary, fontSize = 14.sp) },
    ) else Box(modifier) { title() }
}
