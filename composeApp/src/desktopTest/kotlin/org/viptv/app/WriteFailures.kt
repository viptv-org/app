package org.viptv.app

import org.viptv.app.state.FailureKind
import org.viptv.app.state.MutationTarget
import org.viptv.app.state.PendingMutations
import org.viptv.app.state.WriteFailure

internal const val UNREACHABLE = "Could not reach your server. Check the connection and try again."

internal fun PendingMutations.refused(target: MutationTarget, reason: String) = failed(target, WriteFailure(reason, FailureKind.Refused))

internal fun PendingMutations.unanswered(target: MutationTarget, reason: String) = failed(target, WriteFailure(reason, FailureKind.NoAnswer))
