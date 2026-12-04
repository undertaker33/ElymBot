package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult

internal const val QQ_OUTBOUND_TEXT_CHUNK_CODE_POINTS = 3_500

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
