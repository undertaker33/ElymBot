package com.elymbot.core.tool

import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.MediaReplySubmission
import com.elymbot.core.contract.MediaReplySubmitter
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReplyMediaKind
import com.elymbot.core.contract.ReplyMediaOption
import com.elymbot.core.contract.ReplyMediaSegment
import com.elymbot.core.contract.ReplyMediaSource
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ReplyRejectionCode
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionErrorCode
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MediaReplyToolSourceTest {
    private val option = ReplyMediaOption("opaque_1", ReplyMediaKind.IMAGE, "private/path/photo.png", ReplyMediaSource.REFERENCE)
    private val context = ToolExecutionContext(
        sessionId = "session", executionId = "execution", attemptId = "attempt", turnSequence = 1,
        historyUpperBoundExclusive = 1, scope = ToolScope.MAIN_SESSION,
    )

    @Test
    fun orderedMediaUsesOnlyOfferedTokensAndDoesNotDuplicate() = runBlocking {
        val host = Host()
        val tool = ReplyToolSource(host, listOf(option))
        assertFalse(tool.definition.description.contains("private/path"))
        val arguments = """{"messages":[{"segments":[{"text":"Here"},{"token":"opaque_1"},{"text":"Done"}]}]}"""
        repeat(2) {
            assertEquals(ToolResultStatus.SUCCESS, tool.execute(ModelToolCall("call-$it", "reply", arguments), context) {}.status)
        }
        assertEquals(1, host.sent.size)
        assertEquals(
            listOf(ReplyMediaSegment.Text("Here"), ReplyMediaSegment.Existing("opaque_1"), ReplyMediaSegment.Text("Done")),
            host.sent.single().messages.single().segments,
        )
        assertEquals(AgentExecutionKey("session", "execution", "attempt", 1), host.lastKey)
    }

    @Test
    fun rejectsForgedRevokedAndUnadvertisedTokens() = runBlocking {
        val host = Host()
        val tool = ReplyToolSource(host, listOf(option))
        fun call(token: String) = ModelToolCall("call", "reply", """{"messages":[{"segments":[{"token":"$token"}]}]}""")
        assertEquals(ToolResultStatus.REJECTED, tool.execute(call("forged"), context) {}.status)
        assertEquals(ToolResultStatus.REJECTED, ReplyToolSource(host).execute(call(option.token), context) {}.status)
        host.options = emptyList()
        assertEquals(ToolResultStatus.REJECTED, tool.execute(call(option.token), context) {}.status)
        assertEquals(0, host.sent.size)
    }

    @Test
    fun unknownSubmissionCannotBeRepeated() = runBlocking {
        val host = Host().apply { result = ReplySubmissionResult.Failed(com.elymbot.core.contract.ReplyFailureCode.PERSISTENCE) }
        val tool = ReplyToolSource(host, listOf(option))
        val call = ModelToolCall("call", "reply", """{"messages":[{"segments":[{"token":"opaque_1"}]}]}""")
        repeat(2) { assertEquals(ToolResultStatus.FAILED, tool.execute(call, context) {}.status) }
        assertEquals(1, host.sent.size)
    }

    @Test
    fun authorizationCheckFailureDoesNotMarkSubmissionUnknown() = runBlocking {
        val host = Host().apply { checkFailure = IllegalStateException("unavailable") }
        val tool = ReplyToolSource(host, listOf(option))
        val call = ModelToolCall("call", "reply", """{"messages":[{"segments":[{"token":"opaque_1"}]}]}""")
        assertEquals(ToolResultStatus.REJECTED, tool.execute(call, context) {}.status)
        assertEquals(0, host.sent.size)
        host.checkFailure = null
        assertEquals(ToolResultStatus.SUCCESS, tool.execute(call, context) {}.status)
        assertEquals(1, host.sent.size)
    }

    @Test
    fun invalidSubmissionIsCorrectableAndTextOnlySegmentsAreRejected() = runBlocking {
        val host = Host().apply { result = ReplySubmissionResult.Rejected(ReplyRejectionCode.INVALID_REQUEST) }
        val tool = ReplyToolSource(host, listOf(option))
        val media = ModelToolCall("call", "reply", """{"messages":[{"segments":[{"token":"opaque_1"}]}]}""")
        assertEquals(ToolExecutionErrorCode.REPLY_INVALID_REQUEST, tool.execute(media, context) {}.executionError?.code)
        val textOnly = ModelToolCall("text", "reply", """{"messages":[{"segments":[{"text":"hello"}]}]}""")
        assertEquals(ToolResultStatus.REJECTED, tool.execute(textOnly, context) {}.status)
        assertEquals(1, host.sent.size)
    }

    @Test
    fun cancellationDuringAuthorizationPropagatesWithoutSubmitting() = runBlocking {
        val host = Host().apply { checkFailure = kotlinx.coroutines.CancellationException("cancelled") }
        val tool = ReplyToolSource(host, listOf(option))
        val call = ModelToolCall("call", "reply", """{"messages":[{"segments":[{"token":"opaque_1"}]}]}""")
        val failure = try {
            tool.execute(call, context) {}
            null
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            cancelled
        }
        assertEquals("cancelled", failure?.message)
        host.checkFailure = null
        assertEquals(ToolResultStatus.SUCCESS, tool.execute(call, context) {}.status)
        assertEquals(1, host.sent.size)
    }

    private inner class Host : MediaReplySubmitter {
        var options = listOf(option)
        var lastKey: AgentExecutionKey? = null
        var result: ReplySubmissionResult = ReplySubmissionResult.Accepted(listOf("message"))
        var checkFailure: Exception? = null
        val sent = mutableListOf<MediaReplySubmission>()
        override suspend fun availableMedia(key: AgentExecutionKey): List<ReplyMediaOption> {
            lastKey = key
            checkFailure?.let { throw it }
            return options
        }
        override suspend fun submitMedia(submission: MediaReplySubmission): ReplySubmissionResult {
            sent += submission
            return result
        }
        override suspend fun submit(submission: ReplySubmission): ReplySubmissionResult = error("Unexpected text submission")
    }
}
