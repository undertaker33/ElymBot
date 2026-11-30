package com.elymbot.core.tool

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ReplySubmitter
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyToolSourceTest {
    @Test
    fun describesSemanticSplittingAndSuggestedPauseGuidance() {
        val definition = ReplyToolSource(
            ReplySubmitter { ReplySubmissionResult.Accepted(emptyList()) },
        ).definition

        assertTrue(definition.description.contains("one complete message for a simple answer"))
        assertTrue(definition.description.contains("distinct semantic beats need separate delivery"))
        assertTrue(definition.description.contains("Ordinary continuations"))
        assertTrue(definition.description.contains("emphasis or a topic change"))
        assertTrue(definition.description.contains("first message should normally request no delay"))
        assertTrue(definition.description.contains("Submit all user-visible reply text through this tool"))
        assertTrue(definition.description.contains("finish with STOP and no tool calls"))
        assertTrue(
            definition.parametersJsonSchema.contains(
                "Additional pause after the host's length-based typing interval",
            ),
        )
    }

    @Test
    fun rejectsAggregateMessageTextAboveConfiguredLimitBeforeSubmission() = runBlocking {
        var submissions = 0
        val source = ReplyToolSource(
            ReplySubmitter {
                submissions += 1
                ReplySubmissionResult.Accepted(emptyList())
            },
        )
        val registry = ToolRegistry(listOf(source))
        val arguments = buildJsonObject {
            put("messages", buildJsonArray {
                repeat(4) {
                    add(buildJsonObject {
                        put("text", "x".repeat(ReplyToolSource.MAX_MESSAGE_CHARACTERS))
                        put("delayMillis", 0)
                    })
                }
            })
        }.toString()

        val result = registry.execute(
            ModelToolCall("reply-call", ReplyToolSource.TOOL_NAME, arguments),
            ToolExecutionContext(
                sessionId = "session",
                turnSequence = 1,
                attemptId = "attempt",
                historyUpperBoundExclusive = 1,
                scope = ToolScope.MAIN_SESSION,
            ),
        )

        assertEquals(ToolResultStatus.REJECTED, result.status)
        assertTrue(result.content.contains("messages[3].text"))
        assertTrue(result.content.length <= ToolRegistry.DEFAULT_MAX_RESULT_CHARACTERS)
        assertEquals(0, submissions)
    }

    @Test
    fun omittedDelayDefaultsToZeroAndIsDurablySubmitted() = runBlocking {
        var submission: com.elymbot.core.contract.ReplySubmission? = null
        val registry = ToolRegistry(
            listOf(ReplyToolSource(ReplySubmitter {
                submission = it
                ReplySubmissionResult.Accepted(listOf("message-1"))
            })),
        )

        val result = registry.execute(
            ModelToolCall("reply-call", ReplyToolSource.TOOL_NAME, """{"messages":[{"text":"hello"}]}"""),
            ToolExecutionContext(
                sessionId = "session",
                turnSequence = 1,
                attemptId = "attempt",
                historyUpperBoundExclusive = 1,
                scope = ToolScope.MAIN_SESSION,
            ),
        )

        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertEquals(0L, submission?.messages?.single()?.suggestedDelayMillis)
        assertEquals("hello", submission?.messages?.single()?.text)
    }

    @Test
    fun explicitInvalidDelayHasFieldLevelFeedbackWithoutEchoingArguments() = runBlocking {
        val registry = ToolRegistry(listOf(ReplyToolSource(ReplySubmitter { ReplySubmissionResult.Accepted(emptyList()) })))
        val invalidArguments = listOf(
            """{"messages":[{"text":"private body","delayMillis":-1}]}""",
            """{"messages":[{"text":"private body","delayMillis":"0"}]}""",
        )

        for (arguments in invalidArguments) {
            val result = registry.execute(
                ModelToolCall("reply-call", ReplyToolSource.TOOL_NAME, arguments),
                ToolExecutionContext(
                    sessionId = "session",
                    turnSequence = 1,
                    attemptId = "attempt",
                    historyUpperBoundExclusive = 1,
                    scope = ToolScope.MAIN_SESSION,
                ),
            )

            assertEquals(ToolResultStatus.REJECTED, result.status)
            assertTrue(result.content, result.content.contains("arguments.messages[0].delayMillis"))
            assertFalse(result.content.contains("private body"))
        }
    }

    @Test
    fun callerCancellationDuringDurableSubmissionPropagates() = runTest {
        val submitStarted = CompletableDeferred<Unit>()
        val registry = ToolRegistry(
            listOf(
                ReplyToolSource(
                    ReplySubmitter {
                        submitStarted.complete(Unit)
                        awaitCancellation()
                    },
                ),
            ),
        )
        val job = launch {
            registry.execute(
                ModelToolCall("reply-call", ReplyToolSource.TOOL_NAME, """{"messages":[{"text":"hello","delayMillis":0}]}"""),
                ToolExecutionContext(
                    sessionId = "session",
                    turnSequence = 1,
                    attemptId = "attempt",
                    historyUpperBoundExclusive = 1,
                    scope = ToolScope.MAIN_SESSION,
                ),
            )
        }

        submitStarted.await()
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
    }
}
