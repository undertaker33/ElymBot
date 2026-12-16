package com.elymbot.core.tool

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ReplySubmitter
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionErrorCode
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyToolSourceTest {
    @Test
    fun blankReplyIsRejectedBeforeAnyAcceptedDelivery() = runBlocking {
        var submissions = 0
        val source = ReplyToolSource(ReplySubmitter {
            submissions += 1
            ReplySubmissionResult.Accepted(emptyList())
        })

        val blank = source.execute(
            replyCall("blank-before-acceptance", """{"messages":[{"text":"   "}]}"""),
            executionContext(),
        ) {}

        assertEquals(ToolResultStatus.REJECTED, blank.status)
        assertTrue(blank.content.contains("must not be blank"))
        assertEquals(0, submissions)
        assertEquals(0, source.acceptedBatchCount)
    }

    @Test
    fun allBlankReplyAfterAcceptedDeliveryIsANoOpWithoutIncreasingAcceptedCount() = runBlocking {
        var submissions = 0
        val source = ReplyToolSource(ReplySubmitter {
            submissions += 1
            ReplySubmissionResult.Accepted(listOf("stored"))
        })
        val accepted = source.execute(
            replyCall("accepted", """{"messages":[{"text":"delivered"}]}"""),
            executionContext(),
        ) {}
        val emptyTail = source.execute(
            replyCall("empty-tail", """{"messages":[{"text":""},{"text":"  "}]}"""),
            executionContext(step = 1),
        ) {}

        assertEquals(ToolResultStatus.SUCCESS, accepted.status)
        assertEquals(ToolResultStatus.SUCCESS, emptyTail.status)
        assertTrue(emptyTail.content.contains("no additional messages were submitted"))
        assertEquals(1, submissions)
        assertEquals(1, source.acceptedBatchCount)
    }

    @Test
    fun describesSemanticSplittingAndSuggestedPauseGuidance() {
        val definition = ReplyToolSource(
            ReplySubmitter { ReplySubmissionResult.Accepted(emptyList()) },
        ).definition

        assertTrue(definition.description.contains("one complete message for a simple answer"))
        assertTrue(definition.description.contains("separate messages only for distinct semantic beats"))
        assertTrue(definition.description.contains("not just to split at every newline or paragraph"))
        assertTrue(definition.description.contains("send that context here before AskUserQuestion"))
        assertTrue(definition.description.contains("Ordinary continuations"))
        assertTrue(definition.description.contains("emphasis or a topic change"))
        assertTrue(definition.description.contains("first message should normally request no delay"))
        assertTrue(definition.description.contains("Submit all user-visible reply text through this tool"))
        assertTrue(definition.description.contains("finish with STOP and no tool calls"))
        assertTrue(definition.description.contains("same ordered text batch again in this turn"))
        assertTrue(
            definition.parametersJsonSchema.contains(
                "Additional pause after the host's length-based typing interval",
            ),
        )
        assertTrue(definition.parametersJsonSchema.contains("\"maxLength\": 32000"))
    }

    @Test
    fun acceptsAndDurablySubmitsReplyLongerThanFourThousandCharacters() = runBlocking {
        val text = "长回复。".repeat(1_500)
        var submission: ReplySubmission? = null
        val source = ReplyToolSource(ReplySubmitter {
            submission = it
            ReplySubmissionResult.Accepted(listOf("message-1"))
        })
        val arguments = buildJsonObject {
            put("messages", buildJsonArray {
                add(buildJsonObject { put("text", text) })
            })
        }.toString()

        val result = source.execute(replyCall("long-reply", arguments), executionContext()) {}

        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertEquals(text, submission?.messages?.single()?.text)
        assertTrue(text.length > 4_000)
        assertTrue(text.length <= ReplyToolSource.MAX_MESSAGE_CHARACTERS)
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
                repeat(3) {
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
        assertTrue(result.content.contains("messages[2].text"))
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
    fun acceptedTextSequenceDeduplicatesIgnoringDelaysOnlyWithinSourceTurn() = runBlocking {
        val submissions = mutableListOf<ReplySubmission>()
        val submitter = ReplySubmitter {
            submissions += it
            ReplySubmissionResult.Accepted(emptyList())
        }
        val source = ReplyToolSource(submitter)
        val firstArguments = """{"messages":[{"text":"A","delayMillis":73},{"text":"A","delayMillis":53},{"text":"B","delayMillis":800}]}"""
        val duplicateArguments = """{"messages":[{"text":"A","delayMillis":0},{"text":"A","delayMillis":1},{"text":"B","delayMillis":2}]}"""

        val first = source.execute(replyCall("first-call", firstArguments), executionContext(step = 0)) {}
        val duplicate = source.execute(replyCall("duplicate-call", duplicateArguments), executionContext(step = 2)) {}

        assertEquals(ToolResultStatus.SUCCESS, first.status)
        assertEquals(ToolResultStatus.SUCCESS, duplicate.status)
        assertTrue(duplicate.content.contains("already accepted"))
        assertEquals(1, source.acceptedBatchCount)
        assertEquals(1, submissions.size)
        assertEquals(listOf("A", "A", "B"), submissions.single().messages.map { it.text })
        assertEquals(listOf(73L, 53L, 800L), submissions.single().messages.map { it.suggestedDelayMillis })

        val nextTurnSource = ReplyToolSource(submitter)
        val nextTurn = nextTurnSource.execute(replyCall("next-turn-call", duplicateArguments), executionContext()) {}

        assertEquals(ToolResultStatus.SUCCESS, nextTurn.status)
        assertEquals(1, nextTurnSource.acceptedBatchCount)
        assertEquals(2, submissions.size)
        assertEquals(listOf("A", "A", "B"), submissions.last().messages.map { it.text })
    }

    @Test
    fun rejectedTextBatchRemainsCorrectableButFailedTextBatchIsNotResubmitted() = runBlocking {
        var rejectionAttempts = 0
        val correctable = ReplyToolSource(ReplySubmitter {
            rejectionAttempts += 1
            if (rejectionAttempts == 1) {
                ReplySubmissionResult.Rejected(com.elymbot.core.contract.ReplyRejectionCode.INVALID_REQUEST)
            } else {
                ReplySubmissionResult.Accepted(emptyList())
            }
        })
        val arguments = """{"messages":[{"text":"same text"}]}"""

        val rejected = correctable.execute(replyCall("rejected", arguments), executionContext(step = 0)) {}
        assertEquals(ToolResultStatus.REJECTED, rejected.status)
        assertEquals(ToolExecutionErrorCode.REPLY_INVALID_REQUEST, rejected.executionError!!.code)
        assertEquals(
            ToolResultStatus.SUCCESS,
            correctable.execute(replyCall("corrected", arguments), executionContext(step = 1)) {}.status,
        )
        assertEquals(2, rejectionAttempts)
        assertEquals(1, correctable.acceptedBatchCount)

        var uncertainAttempts = 0
        val uncertain = ReplyToolSource(ReplySubmitter {
            uncertainAttempts += 1
            ReplySubmissionResult.Failed(com.elymbot.core.contract.ReplyFailureCode.PERSISTENCE)
        })
        val failed = uncertain.execute(replyCall("failed", arguments), executionContext(step = 0)) {}
        assertEquals(ToolResultStatus.FAILED, failed.status)
        assertEquals(ToolExecutionErrorCode.REPLY_OUTCOME_UNKNOWN, failed.executionError!!.code)
        val repeatedUnknown = uncertain.execute(replyCall("failed-again", arguments), executionContext(step = 1)) {}
        assertEquals(ToolResultStatus.FAILED, repeatedUnknown.status)
        assertTrue(repeatedUnknown.content.contains("not submitted again"))
        assertEquals(1, uncertainAttempts)
        assertEquals(0, uncertain.acceptedBatchCount)
    }

    @Test
    fun concurrentDuplicateCallsSubmitOnlyOnce() = runTest {
        val submitStarted = CompletableDeferred<Unit>()
        val releaseSubmit = CompletableDeferred<Unit>()
        val submissions = mutableListOf<ReplySubmission>()
        val source = ReplyToolSource(ReplySubmitter {
            submissions += it
            submitStarted.complete(Unit)
            releaseSubmit.await()
            ReplySubmissionResult.Accepted(emptyList())
        })
        val arguments = """{"messages":[{"text":"one batch"}]}"""

        val first = async { source.execute(replyCall("first", arguments), executionContext(step = 0)) {} }
        submitStarted.await()
        val duplicate = async { source.execute(replyCall("duplicate", arguments), executionContext(step = 1)) {} }
        yield()
        assertEquals(1, submissions.size)

        releaseSubmit.complete(Unit)
        assertEquals(ToolResultStatus.SUCCESS, first.await().status)
        assertEquals(ToolResultStatus.SUCCESS, duplicate.await().status)
        assertEquals(1, submissions.size)
        assertEquals(1, source.acceptedBatchCount)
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

    private fun replyCall(callId: String, arguments: String) = ModelToolCall(callId, ReplyToolSource.TOOL_NAME, arguments)

    private fun executionContext(step: Int = 0) = ToolExecutionContext(
        sessionId = "session",
        turnSequence = 1,
        attemptId = "attempt",
        historyUpperBoundExclusive = 2,
        scope = ToolScope.MAIN_SESSION,
        executionId = "execution",
        toolStepOrdinal = step,
    )
}
