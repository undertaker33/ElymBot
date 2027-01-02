package com.elymbot.android.data

import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.PlatformSegmentDetails
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Optional metadata is kept alongside the ordered message without changing the old format. */
internal object MessageHistoryContent {
    fun encode(
        message: AgentMessage,
        details: Map<Int, PlatformSegmentDetails> = emptyMap(),
        referenceInboxId: String? = null,
        tooLargeIndices: Set<Int> = emptySet(),
    ): String =
        buildJsonObject {
            AgentMessageJson.encode(message).forEach { (key, value) -> put(key, value) }
            referenceInboxId?.let { put("referenceInboxId", it) }
            if (tooLargeIndices.isNotEmpty()) put("tooLargeIndices", buildJsonArray {
                tooLargeIndices.sorted().filter { it in message.segments.indices }.forEach {
                    add(kotlinx.serialization.json.JsonPrimitive(it))
                }
            })
            if (details.isNotEmpty()) put("segmentDetails", buildJsonObject {
                details.forEach { (index, detail) -> put(index.toString(), encodeDetails(detail)) }
            })
        }.toString()

    fun referenceInboxId(value: String?): String? = value?.let {
        runCatching { Json.parseToJsonElement(it).jsonObject["referenceInboxId"]?.jsonPrimitive?.contentOrNull }.getOrNull()
    }

    fun tooLargeIndices(value: String?): Set<Int> = value?.let {
        runCatching {
            val json = Json.parseToJsonElement(it).jsonObject
            val count = AgentMessageJson.decode(json).segments.size
            (json["tooLargeIndices"] as? JsonArray).orEmpty().mapNotNull { index ->
                index.jsonPrimitive.intOrNull?.takeIf { position -> position in 0 until count }
            }.toSet()
        }.getOrNull()
    }.orEmpty()

    fun decode(value: String): Pair<AgentMessage, Map<Int, PlatformSegmentDetails>> {
        val json = Json.parseToJsonElement(value).jsonObject
        val message = AgentMessageJson.decode(json)
        val details = (json["segmentDetails"] as? JsonObject).orEmpty().mapNotNull { (key, detail) ->
            val index = key.toIntOrNull()?.takeIf { it in message.segments.indices } ?: return@mapNotNull null
            val decoded = (detail as? JsonObject)?.let(::decodeDetails) ?: return@mapNotNull null
            index to decoded
        }.toMap()
        return message to details
    }

    fun encodeDetails(detail: PlatformSegmentDetails): JsonObject = buildJsonObject {
        if (detail.inlineQuote) put("inlineQuote", true)
        if (detail.voice) put("voice", true)
        detail.transcript?.let { put("transcript", it) }
        detail.durationMillis?.let { put("durationMillis", it) }
    }

    fun decodeDetails(value: JsonObject): PlatformSegmentDetails = PlatformSegmentDetails(
        inlineQuote = value["inlineQuote"]?.jsonPrimitive?.booleanOrNull ?: false,
        voice = value["voice"]?.jsonPrimitive?.booleanOrNull ?: false,
        transcript = value["transcript"]?.jsonPrimitive?.contentOrNull,
        durationMillis = value["durationMillis"]?.jsonPrimitive?.longOrNull?.takeIf { it >= 0 },
    )
}
