package com.niefigger.hub.generator.warp

import org.json.JSONArray
import org.json.JSONObject

internal object DpiSettingsCodec {
    fun decodeCustom(array: JSONArray?): List<DpiStrategyCatalog.Custom> =
        (0 until (array?.length() ?: 0)).mapNotNull { index ->
            val item = array?.optJSONObject(index) ?: return@mapNotNull null
            val rawId = item.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
            // Migrate older custom IDs into a namespace separate from built-ins.
            val id = if (rawId.startsWith("custom-")) rawId else "custom-$rawId"
            if (!DpiStrategyCatalog.validCustomId(id)) return@mapNotNull null
            DpiStrategyCatalog.Custom(id, item.optString("name"), item.optString("args"), item.optBoolean("enabled", true))
        }.distinctBy { it.id }

    fun encodeCustom(custom: List<DpiStrategyCatalog.Custom>): JSONArray =
        JSONArray().apply {
            custom.filter { DpiStrategyCatalog.validCustomId(it.id) }.distinctBy { it.id }.forEach {
                put(JSONObject().put("id", it.id).put("name", it.name)
                    .put("args", it.args).put("enabled", it.enabled))
            }
        }
}
