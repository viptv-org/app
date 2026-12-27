package org.viptv.app.state

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import org.viptv.app.components.ServerMessages
import org.viptv.app.connection.LocalFailure
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.isFinalRefusal

/** Only [Refused] is final: the same request again gets the same answer. */
enum class FailureKind { Refused, ChangedElsewhere, NoAnswer }

@Immutable
data class WriteFailure(val reason: String, val kind: FailureKind) {
    val canRetry: Boolean get() = kind != FailureKind.Refused
}

/**
 * A write that carries what the viewer last saw. When that was changed on another device, [reread] puts the current
 * value on screen and says whether it already is what the viewer chose; if not, [words] leave the choice to Retry.
 */
internal class ChangedElsewhere(val words: String, val reread: suspend () -> Boolean)

/** The current value could not be read, whatever the server said about it: the choice was not answered yet. */
internal class CurrentValueUnread : Exception()

internal suspend fun <T> readCurrent(read: suspend () -> T): T = try { read() }
    catch (error: CancellationException) { throw error }
    catch (error: Exception) { throw if (error is RemoteFailure && error.sessionExpired) error else CurrentValueUnread() }

internal val RemoteFailure.changedElsewhere: Boolean
    get() = status == 409 && (code == null || code == "conflict" || code == "tracking_scope_changed")

internal fun failureKind(error: Exception): FailureKind = when (error) {
    is LocalFailure, is UnsupportedOperationException -> FailureKind.Refused
    is RemoteFailure -> when {
        error.changedElsewhere -> FailureKind.ChangedElsewhere
        error.status != 401 && isFinalRefusal(error.status) -> FailureKind.Refused
        else -> FailureKind.NoAnswer
    }
    else -> FailureKind.NoAnswer
}

/** [what] could not be done, then the reason of a refusal, or that it can be tried again. */
internal fun couldNot(what: String, error: Exception): String = when {
    failureKind(error) == FailureKind.Refused ->
        "$what ${error.message.takeIf { error is RemoteFailure || error is LocalFailure } ?: ServerMessages.REQUEST_REFUSED}"
    error is RemoteFailure && error.status == 429 -> "$what ${error.message}"
    else -> "$what Try again."
}

/** [couldNot], unless the failure already is a sentence of its own, such as a wrong PIN or what is wrong with a login. */
internal fun notDone(what: String, error: Exception): String =
    error.message.takeIf { error.ownSentence() } ?: couldNot(what, error)

private fun Exception.ownSentence(): Boolean =
    this is LocalFailure || this is RemoteFailure && (code != null || failureKind(this) == FailureKind.Refused) &&
        message != ServerMessages.REQUEST_REFUSED && message != ServerMessages.REQUEST_FAILED

private const val NOTICE_TITLE_LENGTH = 32

internal fun shortNoticeTitle(title: String): String {
    val clean = title.trim()
    return if (clean.length <= NOTICE_TITLE_LENGTH) clean else clean.take(NOTICE_TITLE_LENGTH - 1).trimEnd() + "…"
}

internal fun titledFailure(action: String, title: String, error: Exception): String {
    val what = "Could not ${action.replace("%s", shortNoticeTitle(title))}."
    return if (error.ownSentence()) "$what ${error.message}" else couldNot(what, error)
}

/** What is [missing] on the server was removed on another device: that is what was asked for. */
internal suspend fun removeUnlessGone(missing: String, remove: suspend () -> Unit) {
    try { remove() } catch (error: RemoteFailure) { if (error.code != missing) throw error }
}

internal const val COULD_NOT_SAVE = "Could not save this change."
