package org.viptv.app.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

private val CheckboxRowShape = RoundedCornerShape(10.dp)

@Composable
internal fun CheckboxRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    boxModifier: Modifier = Modifier,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    contentPadding: PaddingValues = PaddingValues(),
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier
            .heightIn(min = TapTargetMinimum)
            .pointerToggleable(checked, enabled = enabled, role = Role.Checkbox, shape = CheckboxRowShape, onValueChange = onCheckedChange)
            .padding(contentPadding),
        verticalAlignment = verticalAlignment,
    ) {
        Checkbox(checked, null, modifier = boxModifier, enabled = enabled)
        content()
    }
}
