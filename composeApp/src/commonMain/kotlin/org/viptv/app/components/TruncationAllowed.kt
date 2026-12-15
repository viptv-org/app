package org.viptv.app.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics

internal val TruncationReasonKey = SemanticsPropertyKey<String>("TruncationReason")
internal var SemanticsPropertyReceiver.truncationReason by TruncationReasonKey

internal fun Modifier.allowsTruncation(reason: String): Modifier {
    require(reason.isNotBlank())
    return semantics { truncationReason = reason }
}
