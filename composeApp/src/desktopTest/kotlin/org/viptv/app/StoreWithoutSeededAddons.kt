package org.viptv.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import uniffi.viptv_core.LocalEngine
import uniffi.viptv_core.SecretStore

// A fresh store seeds Cinemeta once; removing it leaves a store that stays without it on every reopen.
internal fun storeWithoutSeededAddons(path: String, secrets: SecretStore): String {
    LocalEngine(path, secrets).use { engine ->
        Json.parseToJsonElement(engine.addons()).jsonArray
            .map { it.jsonObject.getValue("id").jsonPrimitive.content }
            .forEach(engine::removeAddon)
    }
    return path
}
