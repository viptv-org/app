package org.viptv.app.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

private val CheckboxRowShape = RoundedCornerShape(10.dp)
private val CheckboxRowInset = 12.dp
private val CheckboxRowGap = 12.dp
private val CheckboxRowHeight = 48.dp

internal const val CheckboxRowBoxTag = "checkbox-row-box"

@Composable
internal fun CheckboxRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    contentPadding: PaddingValues = PaddingValues(),
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier
            .offset(x = -CheckboxRowInset)
            .heightIn(min = CheckboxRowHeight)
            .pointerToggleable(checked, enabled = enabled, role = Role.Checkbox, shape = CheckboxRowShape, onValueChange = onCheckedChange)
            .padding(contentPadding)
            .padding(start = CheckboxRowInset),
        horizontalArrangement = Arrangement.spacedBy(CheckboxRowGap),
        verticalAlignment = verticalAlignment,
    ) {
        Checkbox(checked, null, modifier = Modifier.testTag(CheckboxRowBoxTag), enabled = enabled)
        content()
    }
}
