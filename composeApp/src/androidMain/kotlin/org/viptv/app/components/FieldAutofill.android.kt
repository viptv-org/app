package org.viptv.app.components

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.AutofillManager
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.autofill.FillableData
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.onFillData
import org.viptv.app.connection.AutofilledPassword

private val notCredential = ContentType("notApplicable")

@Composable
internal actual fun Modifier.fieldAutofill(autofill: FieldAutofill): Modifier {
    val television = LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
    return this then FieldAutofillElement(if (television) FieldAutofill.Off else autofill, LocalAutofillManager.current)
}

private data class FieldAutofillElement(val autofill: FieldAutofill, val manager: AutofillManager?) : ModifierNodeElement<FieldAutofillNode>() {
    override fun create() = FieldAutofillNode(autofill, manager)
    override fun update(node: FieldAutofillNode) {
        node.manager = manager
        if (node.autofill == autofill) return
        node.autofill = autofill
        node.invalidateSemantics()
    }
    override fun InspectorInfo.inspectableProperties() { name = "fieldAutofill" }
}

private class FieldAutofillNode(var autofill: FieldAutofill, var manager: AutofillManager?) : Modifier.Node(), SemanticsModifierNode {
    override fun SemanticsPropertyReceiver.applySemantics() = when (val field = autofill) {
        FieldAutofill.Off -> {
            if (inner?.getOrNull(SemanticsProperties.ContentType) != null) contentType = notCredential
            contentDataType = ContentDataType.None
            onFillData { false }
        }
        FieldAutofill.Username -> contentType = ContentType.Username
        FieldAutofill.NewPassword -> contentType = ContentType.NewPassword
        FieldAutofill.Password -> {
            contentType = ContentType.Password
            val fill = inner?.getOrNull(SemanticsActions.OnFillData)?.action
            onFillData { data -> (fill?.invoke(data) ?: false).also { if (it) AutofilledPassword.remember(data.text) } }
        }
        is FieldAutofill.Code -> {
            contentType = ContentType.SmsOtpCode
            onFillData { data -> data.text.isNotEmpty().also { if (it) field.fill(data.text) } }
        }
    }

    // Compose offers to save a form that leaves the screen, whatever the server answered.
    override fun onDetach() {
        if (autofill != FieldAutofill.Off) manager?.cancel()
    }
}

private val SemanticsPropertyReceiver.inner: SemanticsConfiguration? get() = this as? SemanticsConfiguration
private val FillableData.text: String get() = textValue?.toString().orEmpty()
