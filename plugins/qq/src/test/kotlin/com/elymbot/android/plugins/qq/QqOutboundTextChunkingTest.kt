package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QqOutboundTextChunkingTest {
    @Test
    fun splitsLongTextWithoutBreakingUnicodeAndPreservesTextOrder() {
        val text = "🙂".repeat(QQ_OUTBOUND_TEXT_CHUNK_CODE_POINTS + 2)

        val chunks = splitQqOutboundText(text)

        assertEquals(2, chunks.size)
        assertEquals(QQ_OUTBOUND_TEXT_CHUNK_CODE_POINTS, chunks.first().codePointCount(0, chunks.first().length))
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { chunk -> chunk.none { it == '\uFFFD' } })
    }

    @Test
    fun prefersParagraphBoundaryWithoutDroppingSeparators() {
        val text = "a".repeat(2_000) + "\n\n" + "b".repeat(2_000)

        val chunks = splitQqOutboundText(text)

        assertEquals(2, chunks.size)
        assertTrue(chunks.first().endsWith("\n\n"))
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { chunk -> chunk.codePointCount(0, chunk.length) <= QQ_OUTBOUND_TEXT_CHUNK_CODE_POINTS })
    }

    @Test
    fun paragraphBoundaryAtHardLimitDoesNotOverflowChunk() {
        val text = "a".repeat(QQ_OUTBOUND_TEXT_CHUNK_CODE_POINTS - 1) + "\n\n" + "b".repeat(2)

        val chunks = splitQqOutboundText(text)

        assertEquals(2, chunks.size)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { chunk -> chunk.codePointCount(0, chunk.length) <= QQ_OUTBOUND_TEXT_CHUNK_CODE_POINTS })
    }

    @Test
    fun laterFailureAfterDeliveredPrefixBecomesUnknownAndReferenceIsSentOnce() = runBlocking {
        val text = "x".repeat(QQ_OUTBOUND_TEXT_CHUNK_CODE_POINTS + 1)
        val sent = mutableListOf<Pair<String, Boolean>>()

        val result = deliverQqTextChunks(text, includeReplyReference = true) { chunk, includeReference ->
            sent += chunk to includeReference
            if (sent.size == 1) {
                PlatformDeliveryResult.Delivered("part-1")
            } else {
                PlatformDeliveryResult.Failed(PlatformDeliveryFailure.MESSAGE_REJECTED, retryable = false)
            }
        }

        assertEquals(PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.MESSAGE_REJECTED), result)
        assertEquals(2, sent.size)
        assertEquals(true, sent.first().second)
        assertEquals(false, sent.last().second)
        assertEquals(text, sent.joinToString("") { it.first })
    }

    @Test
    fun unknownFirstChunkStopsSequenceWithoutRetryingTheMessage() = runBlocking {
        var calls = 0
        val result = deliverQqTextChunks("x".repeat(QQ_OUTBOUND_TEXT_CHUNK_CODE_POINTS + 1), false) { _, _ ->
            calls += 1
            PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST)
        }

        assertEquals(PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST), result)
        assertEquals(1, calls)
    }
}
