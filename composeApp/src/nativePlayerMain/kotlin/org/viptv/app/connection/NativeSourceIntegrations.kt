package org.viptv.app.connection

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate
import uniffi.viptv_core.CoreException

internal suspend fun NativeLocalConnection.readSourceIntegrationSchemas(profile: String): SourceIntegrationSnapshot =
    withContext(Dispatchers.IO) { json.decodeProviderModel(engine.sourceIntegrationSchemas(profile)) }

internal fun localSourceIntegrationFailure(error: Throwable): LocalFailure? {
    val code = when (error) {
        is CoreException.TmdbKeyRejected -> TMDB_KEY_REJECTED
        is CoreException.TmdbUnavailable -> TMDB_UNAVAILABLE
        is CoreException.VsourcesUnavailable -> VSOURCES_UNAVAILABLE
        else -> return null
    }
    return LocalFailure(sourceIntegrationErrorText(code, null) ?: "Could not complete the source integration request. Try again.")
}

internal suspend fun NativeLocalConnection.saveSourceIntegration(profile: String, revision: Long, plugin: String, configuration: JsonObject) {
    try { withContext(Dispatchers.IO) {
        engine.configureSourceIntegration(profile, revision.toULong(), plugin, configuration.toString())
    } } catch (error: CancellationException) { throw error }
    catch (error: Exception) { throw localSourceIntegrationFailure(error) ?: LocalFailure("Could not save source configuration. Refresh settings and check the credentials.") }
}

internal suspend fun NativeLocalConnection.deleteSourceIntegration(profile: String, revision: Long, connection: String) {
    try { withContext(Dispatchers.IO) { engine.removeSourceIntegration(profile, revision.toULong(), connection) } }
    catch (error: CancellationException) { throw error }
    catch (_: Exception) { throw LocalFailure("Could not remove source configuration. Refresh settings and try again.") }
}

internal fun applyIntegrationEventError(producers: MutableMap<String, SourceProducerOutcome>, integrationId: String?, event: IntegrationSourceEvent) {
    val message = sourceIntegrationErrorText(event.error_code, event.error)
        ?: event.error?.trim()?.takeIf { it.isNotEmpty() }
    if (event.error_code == null && message == null) return
    val id = integrationId ?: return
    val prior = producers[id] ?: return
    producers[id] = prior.copy(
        errorCode = event.error_code ?: prior.errorCode,
        errorMessage = message ?: prior.errorMessage,
    )
}

internal suspend fun NativeLocalConnection.fetchIntegrationSources(profile: String, card: Card,
    publish: suspend (SourcesOutcome) -> Unit, context: RankingContext = RankingContext(),
    fallback: () -> Unit = {}): List<SourceCandidate> {
    val snapshot = readSourceIntegrationSchemas(profile)
    val ready = snapshot.schemas.filter { it.runtime_enabled && it.state == "Ready" }
    if (ready.isEmpty()) { fallback(); return emptyList() }
    val names = snapshot.connections.associate { it.id to it.name }
    val producers = linkedMapOf<String, SourceProducerOutcome>()
    ready.forEach { schema ->
        val id = schema.connection_id ?: return@forEach
        producers[id] = SourceProducerOutcome(id, names[id] ?: schema.name)
    }
    val integrationId = ready.firstOrNull { it.plugin_id == "vsources" }?.connection_id
        ?: ready.firstOrNull()?.connection_id
        ?: producers.keys.firstOrNull()
    var jobId: String? = null
    val found = linkedMapOf<String, SourceCandidate>()
    var phase: String? = null
    fun published() = SourcesOutcome(found.values.toList(), producers = producers.values.toList(), discoveryPhase = phase)
    try {
        val completed = withTimeoutOrNull(45_000) {
            val started = withContext(Dispatchers.IO) {
                json.parseToJsonElement(engine.startIntegrationSources(profile, JsonObject(json.encodeToJsonElement(card).jsonObject + ("discovery" to buildJsonObject {
                    context.reuse.json(true).forEach { (key, value) -> put(key, value) }
                    if (context.excludePreferred) put("exclude_preferred_source", true)
                    context.preferredBudgetMillis?.let { put("preferred_budget_ms", it) }
                    put("ranking", rankingContextJson(context.copy(reuse = SourceReuseContext())))
                })).toString())).jsonObject
            }
            jobId = started.getValue("id").jsonPrimitive.content
            if (producers.isNotEmpty()) publish(published())
            var after = 0L
            while (true) {
                val page = withContext(Dispatchers.IO) {
                    json.decodeProviderModel<IntegrationSourcePage>(engine.pollIntegrationSources(profile, requireNotNull(jobId), after.toULong()))
                }
                val phaseChanged = phase != page.phase
                phase = page.phase
                if (page.phase == "fallback") fallback()
                page.events.forEach { event ->
                    event.sources.forEach { found[it.id] = it }
                    applyIntegrationEventError(producers, integrationId, event)
                    after = maxOf(after, event.seq)
                }
                if (page.events.isNotEmpty() || phaseChanged) publish(published())
                if (page.done) {
                    if (page.error_code != null && found.isEmpty()) {
                        val eventError = page.events.lastOrNull { it.error_code == page.error_code || it.error != null }?.error
                        throw LocalFailure(sourceIntegrationErrorText(page.error_code, eventError)
                            ?: eventError ?: "Source integration could not complete this title.")
                    }
                    break
                }
                delay(250)
            }
            true
        }
        if (completed == null && found.isEmpty()) throw LocalFailure("Source providers took too long. Try again.")
        return found.values.toList()
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        localSourceIntegrationFailure(error)?.let { throw it }
        if (error is LocalFailure) throw error
        throw LocalFailure("Source integration could not complete this title.")
    } finally {
        jobId?.let { id -> withContext(NonCancellable) {
            withContext(Dispatchers.IO) {
                withTimeoutOrNull(3_000) { try { engine.cancelIntegrationSources(profile, id) } catch (_: Exception) { } }
            }
        } }
    }
}
