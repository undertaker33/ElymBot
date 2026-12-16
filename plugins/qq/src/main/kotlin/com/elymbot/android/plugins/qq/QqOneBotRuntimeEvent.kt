package com.elymbot.android.plugins.qq

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal data class QqOneBotHeartbeat(
    val accountId: String?,
    val online: Boolean?,
    val good: Boolean?,
    val intervalMillis: Long?,
) {
    val isHealthy: Boolean
        get() = online != false && good != false
}

internal object QqOneBotRuntimeEventParser {
    fun heartbeat(payload: String): QqOneBotHeartbeat? {
        val event = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull() ?: return null
        if (event.string("post_type") != "meta_event" || event.string("meta_event_type") != "heartbeat") {
            return null
        }
        val status = event["status"] as? JsonObject ?: return null
        val online = status.booleanOrNull("online")
        val good = status.booleanOrNull("good")
        if (online == null && good == null) return null
        val intervalMillis = event.longOrNull("interval")?.takeIf { it > 0 }
        return QqOneBotHeartbeat(
            accountId = event["self_id"].qqIdOrNull(),
            online = online,
            good = good,
            intervalMillis = intervalMillis,
        )
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)
        ?.takeIf(JsonPrimitive::isString)
        ?.contentOrNull

    private fun JsonObject.booleanOrNull(key: String): Boolean? = (this[key] as? JsonPrimitive)
        ?.contentOrNull
        ?.toBooleanStrictOrNull()

    private fun JsonObject.longOrNull(key: String): Long? = (this[key] as? JsonPrimitive)
        ?.contentOrNull
        ?.toLongOrNull()
}
