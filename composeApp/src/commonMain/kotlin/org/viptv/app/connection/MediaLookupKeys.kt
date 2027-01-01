package org.viptv.app.connection

import kotlinx.serialization.json.Json
import org.viptv.engine.wire.*

private val externalIdOrder = compareBy<ExternalId> { it.namespace }.thenBy { it.value }

private fun MediaIdentity.ordered(): MediaIdentity {
    for (index in 1 until ids.size) {
        if (externalIdOrder.compare(ids[index - 1], ids[index]) >= 0)
            return copy(ids = ids.distinct().sortedWith(externalIdOrder))
    }
    return this
}

internal fun mediaLookupKey(identity: MediaIdentity, origin: MetadataOrigin?, provider: String? = null,
    parent: MediaIdentity? = null): String {
    val identityJson = Json.encodeToString(identity.ordered())
    val originJson = origin?.let { Json.encodeToString(it) }
    val providerJson = provider?.let { Json.encodeToString(it) }
    val parentJson = parent?.let { Json.encodeToString(it.ordered()) }
    return "[$identityJson,$originJson,$providerJson,$parentJson]"
}

internal fun cardLookupKey(card: Card): String = mediaLookupKey(card.identity, card.metadata_origin, card.provider_id, card.parent_identity)
internal fun libraryStatisticsKey(statistics: LibraryStatistics): String = mediaLookupKey(statistics.identity, statistics.metadata_origin)

internal fun sameLookupIdentity(first: MediaIdentity, second: MediaIdentity): Boolean = first.ordered() == second.ordered()

internal fun LibraryMembershipSnapshot.containsCard(card: Card): Boolean {
    val identity = card.parent_identity ?: card.identity
    val origin = card.metadata_origin
    if (origin != null && scoped_identities.any { it.metadata_origin == origin && sameLookupIdentity(it.identity, identity) }) return true
    if (card.hasSharedIdentity() && identities.any { it.kind == identity.kind && it.id == identity.id }) return true
    return origin == null && legacy_identities.any { it.kind == identity.kind && it.id == identity.id }
}

internal fun LibraryMembershipSnapshot.withCard(card: Card): LibraryMembershipSnapshot {
    if (containsCard(card)) return this
    val identity = card.parent_identity ?: card.identity
    val origin = card.metadata_origin
    return when {
        card.hasSharedIdentity() -> copy(identities = identities + identity)
        origin != null -> copy(scoped_identities = scoped_identities + ScopedMediaIdentity(identity, origin))
        else -> copy(legacy_identities = legacy_identities + identity)
    }
}

// Reserved Simkl names from legacy Stremio data are not a public Simkl identity.
private fun Card.hasSharedIdentity() = !(parent_identity ?: identity).id.startsWith("simkl:") || (metadata_origin?.provider_id ?: provider_id) == "simkl"

internal fun savedCardsContain(cards: List<Card>, candidate: Card): Boolean {
    val identity = candidate.parent_identity ?: candidate.identity
    return cards.any { it.metadata_origin == candidate.metadata_origin &&
        (it.metadata_origin != null || it.provider_id == candidate.provider_id) &&
        sameLookupIdentity(it.parent_identity ?: it.identity, identity) }
}

internal fun Card.lookupSelector(): Card = Card(identity = identity, provider_id = provider_id,
    title = title, badges = emptyList(), parent_identity = parent_identity, metadata_origin = metadata_origin)
