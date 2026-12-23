package org.viptv.app.connection

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import uniffi.viptv_core.normalize

internal actual fun canonicalApiErrorMessage(status: Int, error: String?, code: String?): String? = runCatching {
    val payload = buildJsonObject {
        put("status", status)
        if (error != null) put("error", error)
        if (code != null) put("error_code", code)
    }
    Json.parseToJsonElement(normalize("apiError", payload.toString(), "")).jsonObject["message"]?.jsonPrimitive?.contentOrNull
}.getOrNull()
