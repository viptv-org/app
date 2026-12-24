package org.viptv.app.watchnext

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.validatedRemoteOrigin
import org.viptv.app.connection.withNativeSessionStoreLock
import org.viptv.app.state.HOME_CONTINUE_ROW_CAP
import org.viptv.app.state.HomeScreenOwner
import org.viptv.engine.wire.ContinuationPage

internal sealed interface RowAnswer {
    data object Unchanged : RowAnswer
    data class Titles(val titles: List<WatchNextTitle>, val revisions: Map<String, String>) : RowAnswer
    data object Clear : RowAnswer
    data object Unsupported : RowAnswer
    data object Missing : RowAnswer
}

internal class WatchNextCheck(private val shelf: WatchNextShelf, private val store: RemoteSessionStore, private val appInFront: () -> Boolean,
    private val connect: (String) -> RemoteConnection = { RemoteConnection(it, store) }) {
    private val codec = Json { ignoreUnknownKeys = true }

    suspend fun run(): Boolean {
        if (appInFront()) return false
        val row = shelf.memory()
        val owner = row.serverOwner ?: return true
        val answer = ask(owner, row.answer?.revisions.orEmpty())
        if (appInFront()) return false
        shelf.settle(row, answer)
        return true
    }

    private suspend fun ask(owner: HomeScreenOwner, known: Map<String, String>): RowAnswer = try {
        // The app may have renewed the sign-in since it was read: a refused token is read again once.
        askAsSignedIn(owner, known) ?: askAsSignedIn(owner, known) ?: RowAnswer.Clear
    } catch (error: CancellationException) { throw error }
    catch (_: Exception) { RowAnswer.Missing }

    private suspend fun askAsSignedIn(owner: HomeScreenOwner, known: Map<String, String>): RowAnswer? {
        val saved = withNativeSessionStoreLock(store) { store.read() }
        if (saved == null || validatedRemoteOrigin(saved.origin) != owner.server) return RowAnswer.Clear
        val server = connect(owner.server)
        return try { server.answer(owner, saved.refreshToken, known) }
        catch (failure: RemoteFailure) {
            when (failure.status) {
                401 -> null
                404, 405 -> RowAnswer.Unsupported
                else -> RowAnswer.Missing
            }
        } finally { server.close() }
    }

    private suspend fun RemoteConnection.answer(owner: HomeScreenOwner, token: String, known: Map<String, String>): RowAnswer {
        val answer = homeScreenRow(buildJsonObject {
            put("refresh_token", token)
            put("profile", owner.profile)
            put("known_revisions", codec.encodeToJsonElement(known))
        }).jsonObject
        return when (answer["row"]?.jsonPrimitive?.content) {
            "unchanged" -> RowAnswer.Unchanged
            "clear" -> RowAnswer.Clear
            "titles" -> RowAnswer.Titles(
                watchNextTitles(codec.decodeFromJsonElement<ContinuationPage>(answer.getValue("continuation")).entries).take(HOME_CONTINUE_ROW_CAP),
                codec.decodeFromJsonElement(answer.getValue("revisions")))
            else -> RowAnswer.Missing
        }
    }
}
