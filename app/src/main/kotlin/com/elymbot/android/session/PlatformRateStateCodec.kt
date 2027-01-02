package com.elymbot.android.session

import kotlinx.serialization.json.*

internal object PlatformRateStateCodec {
    fun encode(state: PlatformRateLimitState): String = buildJsonObject {
        put("accepted", buildJsonArray { state.acceptedAt.forEach { add(it) } })
        put("stashed", buildJsonArray { state.stashed.forEach { item -> add(buildJsonObject {
            put("id", item.messageId); put("created", item.createdAt); put("age", item.maxAgeMillis)
        }) } })
    }.toString()

    fun decode(json: String): PlatformRateLimitState? = runCatching {
        val obj = Json.parseToJsonElement(json).jsonObject
        PlatformRateLimitState(obj.getValue("accepted").jsonArray.map { it.jsonPrimitive.long },
            obj.getValue("stashed").jsonArray.map { element ->
                val item = element.jsonObject
                PlatformRateStash(item.getValue("id").jsonPrimitive.content, item.getValue("created").jsonPrimitive.long,
                    item.getValue("age").jsonPrimitive.long)
            })
    }.getOrNull()
}
