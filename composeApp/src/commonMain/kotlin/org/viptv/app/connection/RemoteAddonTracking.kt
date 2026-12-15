package org.viptv.app.connection

import io.ktor.http.*
import kotlinx.serialization.json.*

enum class AddonTrackingState(val wire: String) {
    Active("active"),
    NotSharing("not_sharing"),
    NeedsReconsent("needs_reconsent"),
    NativeOverlapPaused("native_overlap_paused"),
    ProfileDisabled("profile_disabled"),
    KidsBlocked("kids_blocked");

    fun statusLabel(providerName: String? = null): String = when (this) {
        Active -> "Receives your watch activity"
        NotSharing -> "Not sharing watch activity"
        NeedsReconsent -> "Watch activity paused"
        ProfileDisabled -> "Off for this profile"
        KidsBlocked -> "Off for kids profiles"
        NativeOverlapPaused -> "Off \u2014 ${providerName?.takeIf { it.isNotBlank() } ?: "Simkl"} is linked"
    }

    companion object {
        fun fromWire(value: String?): AddonTrackingState? = entries.firstOrNull { it.wire == value }
    }
}

data class AddonTrackingConsent(
    val granted: Boolean = false,
    val stored: Boolean = false,
    val needsReconsent: Boolean = false,
    val coversCurrentScope: Boolean = false,
    val scopeFingerprint: String? = null,
    val nativeOverlapOptIn: Boolean = false,
    val updatedAt: Long? = null,
)

data class AddonTrackingOverlap(
    val provider: String? = null,
    val providerName: String? = null,
    val linked: Boolean = false,
    val optIn: Boolean = false,
    val dispatchAllowed: Boolean = true,
)

data class AddonTrackingStatus(
    val tracking: Boolean = false,
    val events: List<String> = emptyList(),
    val scopeFingerprint: String? = null,
    val state: AddonTrackingState? = null,
    val dispatch: Boolean = false,
    val profileId: String? = null,
    val kids: Boolean = false,
    val profileEnabled: Boolean = false,
    val consented: Boolean = false,
    val nativeOverlapOptIn: Boolean = false,
    val consent: AddonTrackingConsent = AddonTrackingConsent(),
    val overlap: AddonTrackingOverlap = AddonTrackingOverlap(),
    val provider: String? = null,
    val providerName: String? = null,
) {
    val providerLabel: String get() = overlap.providerName?.takeIf { it.isNotBlank() }
        ?: providerName?.takeIf { it.isNotBlank() } ?: "Simkl"

    fun statusLabel(): String? = if (!tracking) null else state?.statusLabel(providerLabel)

    val newlyAddedTracking: Boolean
        get() = state == AddonTrackingState.NeedsReconsent && consent.scopeFingerprint.isNullOrBlank()
}

data class AddonInstallPreview(
    val address: String,
    val name: String,
    val id: String = "",
    val version: String? = null,
    val resources: List<String> = emptyList(),
    val tracking: Boolean = false,
    val events: List<String> = emptyList(),
    val scopeFingerprint: String? = null,
    val kids: Boolean = false,
    val consentRequired: Boolean = false,
    val canInstall: Boolean = true,
    val overlap: AddonTrackingOverlap = AddonTrackingOverlap(),
) {
    val providerLabel: String get() = overlap.providerName?.takeIf { it.isNotBlank() } ?: "Simkl"
}

data class AddonInstallConsent(
    val allowTracking: Boolean = false,
    val overlapOptIn: Boolean = false,
    val scopeFingerprint: String? = null,
)

data class AddonTrackingConsentUpdate(
    val addonId: String,
    val profileId: String,
    val tracking: AddonTrackingStatus,
)

internal fun parseAddonTrackingStatus(row: JsonObject): AddonTrackingStatus? {
    val trackingObj = row["tracking"] as? JsonObject ?: return null
    val isTracking = trackingObj["tracking"]?.jsonPrimitive?.booleanOrNull == true
    if (!isTracking) return null
    val stateWire = trackingObj["state"]?.jsonPrimitive?.contentOrNull
        ?: row["tracking_state"]?.jsonPrimitive?.contentOrNull
        ?: row["state"]?.jsonPrimitive?.contentOrNull
    val events = (trackingObj["events"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
    val consentObj = trackingObj["consent"] as? JsonObject
    val consent = AddonTrackingConsent(
        granted = consentObj?.get("granted")?.jsonPrimitive?.booleanOrNull
            ?: (trackingObj["consented"]?.jsonPrimitive?.booleanOrNull == true),
        stored = consentObj?.get("stored")?.jsonPrimitive?.booleanOrNull == true,
        needsReconsent = consentObj?.get("needs_reconsent")?.jsonPrimitive?.booleanOrNull == true,
        coversCurrentScope = consentObj?.get("covers_current_scope")?.jsonPrimitive?.booleanOrNull == true,
        scopeFingerprint = consentObj?.get("scope_fingerprint")?.jsonPrimitive?.contentOrNull,
        nativeOverlapOptIn = consentObj?.get("native_overlap_opt_in")?.jsonPrimitive?.booleanOrNull
            ?: (trackingObj["native_overlap_opt_in"]?.jsonPrimitive?.booleanOrNull == true),
        updatedAt = consentObj?.get("updated_at")?.jsonPrimitive?.longOrNull,
    )
    val overlapObj = trackingObj["overlap"] as? JsonObject
    val overlap = AddonTrackingOverlap(
        provider = overlapObj?.get("provider")?.jsonPrimitive?.contentOrNull
            ?: trackingObj["provider"]?.jsonPrimitive?.contentOrNull,
        providerName = overlapObj?.get("provider_name")?.jsonPrimitive?.contentOrNull
            ?: trackingObj["provider_name"]?.jsonPrimitive?.contentOrNull,
        linked = overlapObj?.get("linked")?.jsonPrimitive?.booleanOrNull == true,
        optIn = overlapObj?.get("opt_in")?.jsonPrimitive?.booleanOrNull
            ?: (trackingObj["native_overlap_opt_in"]?.jsonPrimitive?.booleanOrNull == true),
        dispatchAllowed = overlapObj?.get("dispatch_allowed")?.jsonPrimitive?.booleanOrNull ?: true,
    )
    return AddonTrackingStatus(
        tracking = true,
        events = events,
        scopeFingerprint = trackingObj["scope_fingerprint"]?.jsonPrimitive?.contentOrNull,
        state = AddonTrackingState.fromWire(stateWire),
        dispatch = trackingObj["dispatch"]?.jsonPrimitive?.booleanOrNull == true,
        profileId = trackingObj["profile_id"]?.jsonPrimitive?.contentOrNull
            ?: row["profile_id"]?.jsonPrimitive?.contentOrNull,
        kids = trackingObj["kids"]?.jsonPrimitive?.booleanOrNull == true,
        profileEnabled = trackingObj["profile_enabled"]?.jsonPrimitive?.booleanOrNull == true,
        consented = trackingObj["consented"]?.jsonPrimitive?.booleanOrNull == true,
        nativeOverlapOptIn = trackingObj["native_overlap_opt_in"]?.jsonPrimitive?.booleanOrNull == true,
        consent = consent,
        overlap = overlap,
        provider = trackingObj["provider"]?.jsonPrimitive?.contentOrNull,
        providerName = trackingObj["provider_name"]?.jsonPrimitive?.contentOrNull,
    )
}

internal fun parseAddonInstallPreview(address: String, response: JsonObject): AddonInstallPreview {
    val trackingObj = response["tracking"] as? JsonObject
    val isTracking = trackingObj?.get("tracking")?.jsonPrimitive?.booleanOrNull == true
    val overlapObj = trackingObj?.get("overlap") as? JsonObject
    val overlap = AddonTrackingOverlap(
        provider = overlapObj?.get("provider")?.jsonPrimitive?.contentOrNull
            ?: trackingObj?.get("provider")?.jsonPrimitive?.contentOrNull,
        providerName = overlapObj?.get("provider_name")?.jsonPrimitive?.contentOrNull
            ?: trackingObj?.get("provider_name")?.jsonPrimitive?.contentOrNull,
        linked = overlapObj?.get("linked")?.jsonPrimitive?.booleanOrNull == true,
        optIn = overlapObj?.get("opt_in")?.jsonPrimitive?.booleanOrNull == true,
        dispatchAllowed = overlapObj?.get("dispatch_allowed")?.jsonPrimitive?.booleanOrNull ?: true,
    )
    return AddonInstallPreview(
        address = address,
        name = response["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Unnamed add-on",
        id = response["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        version = response["version"]?.jsonPrimitive?.contentOrNull,
        resources = (response["resources"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
        tracking = isTracking,
        events = (trackingObj?.get("events") as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
        scopeFingerprint = trackingObj?.get("scope_fingerprint")?.jsonPrimitive?.contentOrNull,
        kids = trackingObj?.get("kids")?.jsonPrimitive?.booleanOrNull == true,
        consentRequired = trackingObj?.get("consent_required")?.jsonPrimitive?.booleanOrNull ?: isTracking,
        canInstall = trackingObj?.get("can_install")?.jsonPrimitive?.booleanOrNull ?: !(isTracking && trackingObj?.get("kids")?.jsonPrimitive?.booleanOrNull == true),
        overlap = overlap,
    )
}

suspend fun RemoteConnection.previewAddon(address: String): AddonInstallPreview {
    val response = call("/api/addons/preview", HttpMethod.Post, buildJsonObject {
        put("manifest_url", address)
    }).jsonObject
    return parseAddonInstallPreview(address, response)
}

suspend fun RemoteConnection.getAddonTrackingConsent(profile: String, addonId: String): AddonTrackingConsentUpdate {
    val numeric = addonNumericId(addonId)
    val response = call("/api/profiles/${profile.encodeURLPathPart()}/addons/$numeric/tracking-consent").jsonObject
    val tracking = parseAddonTrackingStatus(response)
        ?: throw RemoteFailure(502, "The server returned an unreadable watch-activity status.")
    val profileId = response["profile_id"]?.jsonPrimitive?.contentOrNull ?: profile
    return AddonTrackingConsentUpdate("addon:$numeric", profileId, tracking)
}

suspend fun RemoteConnection.setAddonTrackingConsent(
    profile: String,
    addonId: String,
    consented: Boolean? = null,
    nativeOverlapOptIn: Boolean? = null,
    scopeFingerprint: String? = null,
): AddonTrackingConsentUpdate {
    val numeric = addonNumericId(addonId)
    val body = buildJsonObject {
        consented?.let { put("consented", it) }
        nativeOverlapOptIn?.let { put("native_overlap_opt_in", it) }
        scopeFingerprint?.takeIf { it.isNotBlank() }?.let { put("scope_fingerprint", it) }
    }
    val response = call("/api/profiles/${profile.encodeURLPathPart()}/addons/$numeric/tracking-consent", HttpMethod.Put, body).jsonObject
    val tracking = parseAddonTrackingStatus(response)
        ?: throw RemoteFailure(502, "The server returned an unreadable watch-activity status.")
    val profileId = response["profile_id"]?.jsonPrimitive?.contentOrNull ?: profile
    return AddonTrackingConsentUpdate("addon:$numeric", profileId, tracking)
}
