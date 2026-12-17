package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.AgentMessageSegment
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val QQ_OUTBOUND_TEXT_CHUNK_CODE_POINTS = 3_500

/** Splits text at code point boundaries and keeps real mentions in their original order. */
internal fun qqOutboundChunks(segments: List<AgentMessageSegment>): List<List<JsonObject>> {
    val chunks = mutableListOf<List<JsonObject>>()
    var current = mutableListOf<JsonObject>()
    var remaining = QQ_OUTBOUND_TEXT_CHUNK_CODE_POINTS
    fun flush() {
        if (current.isNotEmpty()) chunks += current
        current = mutableListOf()
        remaining = QQ_OUTBOUND_TEXT_CHUNK_CODE_POINTS
    }
    segments.forEach { segment ->
        when (segment) {
            is AgentMessageSegment.Text -> {
                var start = 0
                while (start < segment.value.length) {
                    if (remaining == 0) flush()
                    val count = minOf(remaining, segment.value.codePointCount(start, segment.value.length))
                    val end = segment.value.offsetByCodePoints(start, count)
                    val value = segment.value.substring(start, end)
                    current += buildJsonObject {
                        put("type", "text")
                        put("data", buildJsonObject { put("text", value) })
                    }
                    remaining -= count
                    start = end
                }
            }
            is AgentMessageSegment.Mention -> {
                if (remaining == 0) flush()
                current += buildJsonObject {
                    put("type", "at")
                    put("data", buildJsonObject { put("qq", segment.accountId) })
                }
                remaining--
            }
            else -> error("Unsupported QQ outbound segment")
        }
    }
    flush()
    return chunks
}

internal fun splitQqOutboundText(
    text: String,
    maxCodePoints: Int = QQ_OUTBOUND_TEXT_CHUNK_CODE_POINTS,
): List<String> {
    require(maxCodePoints > 0)
    if (text.isEmpty()) return listOf("")

    val chunks = mutableListOf<String>()
    var start = 0
    while (start < text.length) {
        val hardEnd = try {
            text.offsetByCodePoints(start, maxCodePoints)
        } catch (_: IndexOutOfBoundsException) {
            text.length
        }
        val end = if (hardEnd == text.length) {
            hardEnd
        } else {
            val minimumPreferredBreak = try {
                text.offsetByCodePoints(start, maxOf(1, maxCodePoints / MIN_PREFERRED_BREAK_DIVISOR))
            } catch (_: IndexOutOfBoundsException) {
                text.length
            }
            val paragraphBreak = text.lastIndexOf("\n\n", hardEnd - 2)
                .takeIf { it >= minimumPreferredBreak }
                ?.plus(2)
            val lineBreak = text.lastIndexOf('\n', hardEnd - 1)
                .takeIf { it >= minimumPreferredBreak }
                ?.plus(1)
            paragraphBreak ?: lineBreak ?: hardEnd
        }
        chunks += text.substring(start, end)
        start = end
    }
    return chunks
}

internal suspend fun deliverQqTextChunks(
    text: String,
    includeReplyReference: Boolean,
    sendChunk: suspend (text: String, includeReplyReference: Boolean) -> PlatformDeliveryResult,
): PlatformDeliveryResult {
    var lastMessageId: String? = null
    splitQqOutboundText(text).forEachIndexed { index, chunk ->
        val result = sendChunk(chunk, includeReplyReference && index == 0)
        when (result) {
            is PlatformDeliveryResult.Delivered -> lastMessageId = result.remoteMessageId ?: lastMessageId
            is PlatformDeliveryResult.Failed -> {
                return if (index == 0) result else PlatformDeliveryResult.Unknown(result.reason)
            }
            is PlatformDeliveryResult.Unknown -> return result
        }
    }
    return PlatformDeliveryResult.Delivered(lastMessageId)
}

private const val MIN_PREFERRED_BREAK_DIVISOR = 2
