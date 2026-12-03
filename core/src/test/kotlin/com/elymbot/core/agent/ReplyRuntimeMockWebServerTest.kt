package com.elymbot.core.agent

import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.HistoryReadPage
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.HistoryReader
import com.elymbot.core.contract.HistorySummary
import com.elymbot.core.contract.HistorySummaryCandidate
import com.elymbot.core.contract.HistorySummaryStore
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelMessage
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRole
import com.elymbot.core.contract.ModelSelection
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PersonaPrompt
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ReplySubmitter
import com.elymbot.core.contract.SummaryCommitResult
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import com.elymbot.core.model.ModelServiceConnection
import com.elymbot.core.model.ModelServiceConnectionProvider
import com.elymbot.core.model.OpenAiCompatibleModelGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class ReplyRuntimeMockWebServerTest {
    @Test
    fun acceptedReplyBatchIsNotResubmittedAcrossToolStepsButDistinctBatchIs() = runBlocking {
        Fixture().use { fixture ->
            val messageA = "A".repeat(73)
            val messageB = "B".repeat(53)
            fixture.answer(completion(null, call("reply-step-0", "reply", replyArguments(messageA to 0, messageB to 800))))
            fixture.answer(completion(null, call("inspect-step-1", "inspect", "{}")))
            fixture.answer(
                completion(
                    null,
                    call("reply-duplicate-step-2", "reply", replyArguments(messageA to 0, messageB to 800)),
                    call("reply-distinct-step-2", "reply", replyArguments("distinct new reply" to 0)),
                ),
            )
            fixture.answer(completion(null))

            val events = fixture.run()
            val requests = List(4) { fixture.takeRequest() }
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()
            val lastToolResults = toolResults(requests.last()).takeLast(2)

            assertEquals(AgentTerminalStatus.COMPLETED, finished.status)
            assertFalse(finished.successfulSilence)
            assertEquals(listOf("inspect"), fixture.executedTools)
            assertEquals(2, fixture.submissions.size)
            assertEquals(listOf(messageA, messageB), fixture.submissions[0].messages.map(ReplyMessage::text))
            assertEquals(listOf(0L, 800L), fixture.submissions[0].messages.map(ReplyMessage::suggestedDelayMillis))
            assertEquals(listOf("distinct new reply"), fixture.submissions[1].messages.map(ReplyMessage::text))
            assertEquals(0, fixture.submissions[0].context.toolStepOrdinal)
            assertEquals(2, fixture.submissions[1].context.toolStepOrdinal)
            assertEquals(1, fixture.submissions[1].context.toolCallOrdinal)
            assertEquals("reply-duplicate-step-2", lastToolResults[0].first)
            assertTrue(lastToolResults[0].second.contains("already accepted"))
            assertEquals("Reply accepted for durable delivery (1 message).", lastToolResults[1].second)
            assertTrue(events.none { it is AgentEvent.AssistantFeedback })
        }
    }

    @Test
    fun duplicateReplyAcknowledgementDoesNotClearAnotherReplyRejection() = runBlocking {
        val messageA = "A".repeat(73)
        val messageB = "B".repeat(53)
        val repeatedArguments = replyArguments(messageA to 0, messageB to 800)
        Fixture(
            replyResults = listOf(
                ReplySubmissionResult.Accepted(listOf("accepted-a", "accepted-b")),
                ReplySubmissionResult.Rejected(com.elymbot.core.contract.ReplyRejectionCode.INVALID_REQUEST),
            ),
        ).use { fixture ->
            fixture.answer(completion(null, call("reply-original", "reply", repeatedArguments)))
            fixture.answer(
                completion(
                    null,
                    call("reply-duplicate-with-rejection", "reply", repeatedArguments),
                    call("reply-rejected-other", "reply", replyArguments("not accepted" to 0)),
                ),
            )
            fixture.answer(completion(null, call("reply-duplicate-during-correction", "reply", repeatedArguments)))
            fixture.answer(completion(null))

            val events = fixture.run()
            val requests = List(4) { fixture.takeRequest() }
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()

            assertEquals(AgentTerminalStatus.FAILED, finished.status)
            assertEquals(com.elymbot.core.contract.AgentFailureKind.PROTOCOL, finished.failure?.kind)
            assertEquals(2, fixture.submissions.size)
            assertEquals(listOf(messageA, messageB), fixture.submissions[0].messages.map(ReplyMessage::text))
            assertEquals(listOf("not accepted"), fixture.submissions[1].messages.map(ReplyMessage::text))
            assertTrue(systemPrompts(requests[2]).joinToString("\n").contains("Review the `reply` tool results"))
            assertTrue(toolResults(requests[3]).last().second.contains("already accepted"))
            assertTrue(events.none { it is AgentEvent.AssistantFeedback })
            assertEquals(null, withContext(Dispatchers.IO) { fixture.server.takeRequest(100, TimeUnit.MILLISECONDS) })
        }
    }

    @Test
    fun failedReplyIsNotReplayedForDuplicateLaterInSameBatch() = runBlocking {
        Fixture(
            replyResults = listOf(
                ReplySubmissionResult.Failed(com.elymbot.core.contract.ReplyFailureCode.PERSISTENCE),
                ReplySubmissionResult.Accepted(listOf("must-not-be-used")),
            ),
        ).use { fixture ->
            val repeatedArguments = replyArguments("possibly queued" to 0)
            fixture.answer(
                completion(
                    null,
                    call("reply-failed", "reply", repeatedArguments),
                    call("reply-repeat", "reply", repeatedArguments),
                    call("inspect-after-reply", "inspect", "{}"),
                ),
            )

            val events = fixture.run()
            val request = fixture.takeRequest()
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()

            assertEquals(AgentTerminalStatus.FAILED, finished.status)
            assertEquals(com.elymbot.core.contract.AgentFailureKind.INTERNAL, finished.failure?.kind)
            assertEquals(1, fixture.submissions.size)
            assertEquals(listOf("possibly queued"), fixture.submissions.single().messages.map(ReplyMessage::text))
            assertEquals(listOf("inspect"), fixture.executedTools)
            assertEquals(emptyList<String>(), toolIds(request))
            assertTrue(events.none { it is AgentEvent.AssistantFeedback })
            assertEquals(null, withContext(Dispatchers.IO) { fixture.server.takeRequest(100, TimeUnit.MILLISECONDS) })
        }
    }

    @Test
    fun durableReplyCallsAreOrderedAndTheRuntimeContinuesWithoutExposingRawText() = runBlocking {
        Fixture().use { fixture ->
            fixture.answer(completion("private draft", call("reused-id", "reply", replyArguments("first" to 0, "second" to 40))))
            fixture.answer(completion(null, call("inspect-call", "inspect", "{}")))
            fixture.answer(completion(null, call("reused-id", "reply", replyArguments("last" to 50))))
            fixture.answer(completion("ordinary private final"))

            val events = fixture.run()
            val requests = List(4) { fixture.takeRequest() }

            assertEquals(listOf("inspect"), fixture.executedTools)
            assertEquals(2, fixture.submissions.size)
            assertEquals(listOf("first", "second"), fixture.submissions[0].messages.map(ReplyMessage::text))
            assertEquals(listOf(0L, 40L), fixture.submissions[0].messages.map(ReplyMessage::suggestedDelayMillis))
            assertEquals(listOf("last"), fixture.submissions[1].messages.map(ReplyMessage::text))
            assertEquals(0, fixture.submissions[0].context.toolStepOrdinal)
            assertEquals(0, fixture.submissions[0].context.toolCallOrdinal)
            assertEquals("reused-id", fixture.submissions[0].context.toolCallId)
            assertEquals(2, fixture.submissions[1].context.toolStepOrdinal)
            assertEquals(0, fixture.submissions[1].context.toolCallOrdinal)
            assertEquals("reused-id", fixture.submissions[1].context.toolCallId)
            assertTrue(events.filterIsInstance<AgentEvent.Finished>().single().status == AgentTerminalStatus.COMPLETED)
            assertFalse(events.any { it is AgentEvent.AssistantFeedback })
            requests.forEach { request ->
                assertEquals("false", request.getValue("stream").jsonPrimitive.content)
                assertTrue(request.getValue("tools").jsonArray.any { it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content == "reply" })
                assertTrue(request.getValue("tools").jsonArray.any { it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content == "HistoryRead" })
            }
            assertEquals(emptyList<String>(), toolIds(requests[0]))
            assertEquals(listOf("reused-id"), toolIds(requests[1]))
            assertEquals(listOf("reused-id", "inspect-call"), toolIds(requests[2]))
            assertEquals(listOf("reused-id", "inspect-call", "reused-id"), toolIds(requests[3]))
            assertEquals(
                listOf("Reply accepted for durable delivery (2 messages)."),
                toolResults(requests[1]).map { it.second },
            )
            assertEquals(
                listOf("Reply accepted for durable delivery (2 messages).", "private inspect result"),
                toolResults(requests[2]).map { it.second },
            )
            assertEquals(
                listOf("Reply accepted for durable delivery (2 messages).", "private inspect result", "Reply accepted for durable delivery (1 message)."),
                toolResults(requests[3]).map { it.second },
            )
            assertEquals("execution-1", fixture.submissions[0].context.executionId)
            assertEquals("attempt-1", fixture.submissions[0].context.attemptId)
            assertEquals(10L, fixture.submissions[0].context.turnSequence)
        }
    }

    @Test
    fun emptyStopIsExplicitSilenceButOrdinaryTextFallsBackAfterOneCorrection() = runBlocking {
        Fixture().use { silent ->
            silent.answer(completion(null))
            val events = silent.run()
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()
            assertEquals(AgentTerminalStatus.COMPLETED, finished.status)
            assertTrue(finished.successfulSilence)
            assertFalse(events.any { it is AgentEvent.AssistantFeedback })
            assertEquals("false", silent.takeRequest().getValue("stream").jsonPrimitive.content)
        }

        Fixture().use { plainText ->
            plainText.answer(completion("ordinary response"))
            plainText.answer(completion("still ordinary response"))
            val events = plainText.run()
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()
            val requests = List(2) { plainText.takeRequest() }
            assertEquals(AgentTerminalStatus.COMPLETED, finished.status)
            assertFalse(finished.successfulSilence)
            assertEquals(listOf("still ordinary response"), plainText.submissions.single().messages.map(ReplyMessage::text))
            assertTrue(events.none { it is AgentEvent.AssistantFeedback })
            assertTrue(requests[1].toString().contains("previous model turn returned ordinary assistant text"))
            assertTrue(requests[1].toString().contains("Do not emit ordinary assistant text"))
            assertFalse(requests[1].toString().contains("ordinary response"))
            assertEquals(null, withContext(Dispatchers.IO) { plainText.server.takeRequest(100, TimeUnit.MILLISECONDS) })
        }
        Unit
    }

    @Test
    fun missingReplyAndInvalidReplyUseIndependentCorrectionBudgets() = runBlocking {
        Fixture().use { fixture ->
            val privatePlainText = "private text that must stay withheld"
            fixture.answer(completion(privatePlainText))
            fixture.answer(completion(null, call("blank-reply", "reply", replyArguments("   " to 0))))
            fixture.answer(completion(null, call("corrected-reply", "reply", replyArguments("delivered" to 0))))
            fixture.answer(completion(null))

            val events = fixture.run()
            val requests = List(4) { fixture.takeRequest() }
            val missingReplyPrompt = systemPrompts(requests[1]).joinToString("\n")
            val invalidReplyPrompt = systemPrompts(requests[2]).joinToString("\n")
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()

            assertTrue(missingReplyPrompt.contains("previous model turn returned ordinary assistant text"))
            assertFalse(requests[1].toString().contains(privatePlainText))
            assertEquals("messages[0].text must not be blank.", toolResults(requests[2]).single().second)
            assertTrue(invalidReplyPrompt.contains("Review the `reply` tool results"))
            assertEquals(listOf("delivered"), fixture.submissions.single().messages.map(ReplyMessage::text))
            assertEquals(AgentTerminalStatus.COMPLETED, finished.status)
            assertTrue(events.none { it is AgentEvent.AssistantFeedback })
        }
    }

    @Test
    fun blankReplyTailAfterAcceptedDeliveryIsNoOpAndLiteralStopCompletes() = runBlocking {
        Fixture().use { fixture ->
            fixture.answer(completion(null, call("accepted-reply", "reply", replyArguments("already delivered" to 0))))
            fixture.answer(completion(null, call("blank-tail", "reply", replyArguments("" to 0, "  " to 0))))
            fixture.answer(completion(null))

            val events = fixture.run()
            val requests = List(3) { fixture.takeRequest() }
            val tailResults = toolResults(requests[2]).takeLast(1)
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()

            assertEquals(1, fixture.submissions.size)
            assertEquals(listOf("already delivered"), fixture.submissions.single().messages.map(ReplyMessage::text))
            assertEquals(1, tailResults.size)
            assertTrue(tailResults.single().second.contains("no additional messages were submitted"))
            assertEquals(AgentTerminalStatus.COMPLETED, finished.status)
            assertFalse(finished.successfulSilence)
            assertTrue(events.none { it is AgentEvent.AssistantFeedback })
        }
    }

    @Test
    fun blankReplyBeforeAcceptanceStaysUnresolvedWhenTheModelStopsEmpty() = runBlocking {
        Fixture().use { fixture ->
            fixture.answer(completion(null, call("blank-before-acceptance", "reply", replyArguments("  " to 0))))
            fixture.answer(completion(null))

            val events = fixture.run()
            val requests = List(2) { fixture.takeRequest() }
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()

            assertEquals(0, fixture.submissions.size)
            assertEquals("messages[0].text must not be blank.", toolResults(requests[1]).single().second)
            assertTrue(systemPrompts(requests[1]).joinToString("\n").contains("Review the `reply` tool results"))
            assertEquals(AgentTerminalStatus.FAILED, finished.status)
            assertEquals(com.elymbot.core.contract.AgentFailureKind.PROTOCOL, finished.failure?.kind)
            assertTrue(events.none { it is AgentEvent.AssistantFeedback })
        }
    }

    @Test
    fun rejectedReplyWithoutCorrectableFailureStopsWithoutReplayOrFeedback() = runBlocking {
        Fixture(replyResult = ReplySubmissionResult.Rejected(com.elymbot.core.contract.ReplyRejectionCode.NOT_AUTHORIZED)).use { fixture ->
            fixture.answer(completion(null, call("reply-1", "reply", replyArguments("not queued" to 0))))
            val events = fixture.run()
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()
            val requests = List(1) { fixture.takeRequest() }

            assertEquals(1, fixture.submissions.size)
            assertEquals(AgentTerminalStatus.FAILED, finished.status)
            assertEquals(com.elymbot.core.contract.AgentFailureKind.PROTOCOL, finished.failure?.kind)
            assertFalse(finished.successfulSilence)
            assertTrue(events.none { it is AgentEvent.AssistantFeedback })
            assertEquals(1, requests.size)
        }
    }

    @Test
    fun rootExtraAndMissingReplyFieldsReceiveOneBoundedCorrection() = runBlocking {
        val cases = listOf(
            """{"messages":[{"text":"not queued","delayMillis":0}],"extra":"ignored"}""" to
                "arguments contains an unsupported field.",
            """{"messages":[{"delayMillis":0}]}""" to
                "arguments.messages[0].text is required.",
        )

        for ((invalidArguments, expectedResult) in cases) {
            Fixture().use { fixture ->
                fixture.answer(completion(null, call("bad-reply", "reply", invalidArguments)))
                fixture.answer(completion(null, call("fixed-reply", "reply", replyArguments("corrected answer" to 0))))
                fixture.answer(completion(null))

                val events = fixture.run()
                val requests = List(3) { fixture.takeRequest() }
                val correctionResults = toolResults(requests[1])
                val correctionSystem = systemPrompts(requests[1]).joinToString("\n")

                assertEquals(listOf("corrected answer"), fixture.submissions.single().messages.map(ReplyMessage::text))
                assertEquals(expectedResult, correctionResults.single().second)
                assertTrue(correctionSystem.contains("Review the `reply` tool results"))
                assertTrue(correctionSystem.contains("reply"))
                assertTrue(events.none { it is AgentEvent.AssistantFeedback })
                assertEquals(AgentTerminalStatus.COMPLETED, events.filterIsInstance<AgentEvent.Finished>().single().status)
                assertEquals(3, requests.size)
                assertFalse(systemPrompts(requests[2]).joinToString("\n").contains("Review the `reply` tool results"))
            }
        }
    }

    @Test
    fun mixedAcceptedAndRejectedRepliesRetryOnlyUndeliveredContent() = runBlocking {
        Fixture(
            replyResults = listOf(
                ReplySubmissionResult.Accepted(listOf("queued-1")),
                ReplySubmissionResult.Rejected(com.elymbot.core.contract.ReplyRejectionCode.INVALID_REQUEST),
                ReplySubmissionResult.Accepted(listOf("queued-2")),
            ),
        ).use { fixture ->
            fixture.answer(
                completion(
                    null,
                    call("accepted-reply", "reply", replyArguments("already queued" to 0)),
                    call("rejected-reply", "reply", replyArguments("not accepted" to 0)),
                ),
            )
            fixture.answer(completion(null, call("corrected-reply", "reply", replyArguments("remaining content" to 0))))
            fixture.answer(completion(null))

            val events = fixture.run()
            val requests = List(3) { fixture.takeRequest() }
            val correctionResults = toolResults(requests[1]).map { it.second }
            val correctionSystem = systemPrompts(requests[1]).joinToString("\n")

            assertEquals(
                listOf("already queued", "not accepted", "remaining content"),
                fixture.submissions.flatMap { submission -> submission.messages.map(ReplyMessage::text) },
            )
            assertEquals(
                listOf(
                    "Reply accepted for durable delivery (1 message).",
                    "Reply was not accepted: INVALID_REQUEST.",
                ),
                correctionResults,
            )
            assertTrue(correctionSystem.contains("already queued for delivery; do not submit them again"))
            assertTrue(correctionSystem.contains("only content that remains undelivered"))
            assertTrue(events.none { it is AgentEvent.AssistantFeedback })
            assertEquals(AgentTerminalStatus.COMPLETED, events.filterIsInstance<AgentEvent.Finished>().single().status)
        }
    }

    @Test
    fun failedReplySubmissionIsNotRetried() = runBlocking {
        Fixture(replyResult = ReplySubmissionResult.Failed(com.elymbot.core.contract.ReplyFailureCode.PERSISTENCE)).use { fixture ->
            fixture.answer(completion(null, call("failed-reply", "reply", replyArguments("possibly queued" to 0))))

            val events = fixture.run()
            val requests = listOf(fixture.takeRequest())
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()

            assertEquals(1, fixture.submissions.size)
            assertEquals(1, requests.size)
            assertEquals(AgentTerminalStatus.FAILED, finished.status)
            assertEquals(com.elymbot.core.contract.AgentFailureKind.INTERNAL, finished.failure?.kind)
            assertTrue(events.none { it is AgentEvent.AssistantFeedback })
            assertEquals(null, withContext(Dispatchers.IO) { fixture.server.takeRequest(100, TimeUnit.MILLISECONDS) })
        }
    }

    @Test
    fun normalizedFiveSegmentInputProjectsOnlyTextAndSupportedImageToModel() = runBlocking {
        Fixture().use { fixture ->
            fixture.answer(completion(null))
            val base = fixture.request()
            val origin = MessageRoute("qq", "private-1", accountId = "account-1", actorId = "user-1")
            val modelRequest = base.copy(
                primaryModel = base.primaryModel.copy(
                    capabilities = base.primaryModel.capabilities.copy(vision = CapabilityStatus.SUPPORTED),
                ),
                currentInput = ModelMessage(
                    ModelRole.USER,
                    listOf(
                        ModelContentPart.Text("Describe this picture."),
                        ModelContentPart.Image(byteArrayOf(1, 2, 3), "image/png"),
                    ),
                ),
                inputMessage = AgentMessage(
                    messageId = "qq-message-1",
                    origin = origin,
                    target = MessageRoute("qq", "private-1", accountId = "account-1"),
                    reference = MessageReference(origin, "qq-parent-message"),
                    segments = listOf(
                        AgentMessageSegment.Text("Describe this picture."),
                        AgentMessageSegment.Image(MediaResourceReference("image-ref", "image/png")),
                        AgentMessageSegment.Audio(MediaResourceReference("audio-ref", "audio/ogg")),
                        AgentMessageSegment.Video(MediaResourceReference("video-ref", "video/mp4")),
                        AgentMessageSegment.File(MediaResourceReference("file-ref", "application/pdf", "report.pdf")),
                    ),
                ),
            )

            val events = fixture.runtime.run(modelRequest).toList()
            val body = fixture.takeRequest()
            val userContent = body.getValue("messages").jsonArray
                .single { it.jsonObject["role"]?.jsonPrimitive?.content == "user" }
                .jsonObject.getValue("content").jsonArray

            assertEquals(AgentTerminalStatus.COMPLETED, events.filterIsInstance<AgentEvent.Finished>().single().status)
            assertEquals(2, userContent.size)
            assertEquals("Describe this picture.", userContent[0].jsonObject.getValue("text").jsonPrimitive.content)
            val imageUrl = userContent[1].jsonObject.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content
            assertTrue(imageUrl.startsWith("data:image/png;base64,"))
            assertTrue(imageUrl.endsWith("AQID"))
            val encodedBody = body.toString()
            assertFalse(encodedBody.contains("audio-ref"))
            assertFalse(encodedBody.contains("video-ref"))
            assertFalse(encodedBody.contains("file-ref"))
        }
    }

    @Test
    fun unknownStructuredCapabilitySendsReplyToolsAndCorrectsWithoutProbe() = runBlocking {
        Fixture().use { fixture ->
            val withheldText = "ordinary assistant text must stay private"
            fixture.answer(completion(withheldText))
            fixture.answer(completion(null, call("reply-unknown", "reply", """{"messages":[{"text":"answer through reply"}]}""")))
            fixture.answer(completion(null))

            val events = fixture.run(CapabilityStatus.UNKNOWN)
            val requests = List(3) { fixture.takeRequest() }
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()
            val firstToolNames = requests.first().getValue("tools").jsonArray.map {
                it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content
            }
            val firstUserMessage = requests.first().getValue("messages").jsonArray.single {
                it.jsonObject["role"]?.jsonPrimitive?.content == "user"
            }.jsonObject.getValue("content").jsonPrimitive.content

            assertEquals(AgentTerminalStatus.COMPLETED, finished.status)
            assertFalse(finished.successfulSilence)
            assertEquals(1, fixture.submissions.size)
            assertEquals("answer through reply", fixture.submissions.single().messages.single().text)
            assertEquals(0L, fixture.submissions.single().messages.single().suggestedDelayMillis)
            assertTrue(firstToolNames.contains("reply"))
            assertTrue(firstToolNames.contains("HistoryRead"))
            assertFalse(firstToolNames.contains("capability_probe"))
            assertEquals("synthetic input", firstUserMessage)
            assertEquals("false", requests.first().getValue("stream").jsonPrimitive.content)
            assertFalse(requests.first().containsKey("tool_choice"))
            assertTrue(systemPrompts(requests[1]).joinToString("\n").contains("previous model turn returned ordinary assistant text"))
            assertFalse(requests[1].toString().contains(withheldText))
            assertTrue(events.none { it is AgentEvent.AssistantFeedback })
            assertEquals(null, withContext(Dispatchers.IO) { fixture.server.takeRequest(100, TimeUnit.MILLISECONDS) })
        }
    }

    @Test
    fun unknownStructuredCapabilityStillAllowsIntentionalEmptyStop() = runBlocking {
        Fixture().use { fixture ->
            fixture.answer(completion(null))

            val events = fixture.run(CapabilityStatus.UNKNOWN)
            val request = fixture.takeRequest()
            val toolNames = request.getValue("tools").jsonArray.map {
                it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content
            }
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()

            assertEquals(AgentTerminalStatus.COMPLETED, finished.status)
            assertTrue(finished.successfulSilence)
            assertTrue(toolNames.contains("reply"))
            assertTrue(fixture.submissions.isEmpty())
            assertTrue(events.none { it is AgentEvent.AssistantFeedback })
            assertEquals(null, withContext(Dispatchers.IO) { fixture.server.takeRequest(100, TimeUnit.MILLISECONDS) })
        }
    }

    @Test
    fun explicitlyUnsupportedStructuredCallsFailWithoutMakingARequest() = runBlocking {
        Fixture().use { fixture ->
            val events = fixture.run(CapabilityStatus.UNSUPPORTED)
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()

            assertEquals(AgentTerminalStatus.FAILED, finished.status)
            assertEquals(com.elymbot.core.contract.AgentFailureKind.MODEL_REJECTED, finished.failure?.kind)
            assertFalse(finished.successfulSilence)
            assertTrue(events.none { it is AgentEvent.AssistantFeedback })
            assertEquals(null, withContext(Dispatchers.IO) { fixture.server.takeRequest(100, TimeUnit.MILLISECONDS) })
        }
    }

    @Test
    fun cancellationDuringCompleteResponsePreventsReplySubmission() = runBlocking {
        Fixture().use { fixture ->
            fixture.answer(completion(null, call("late", "reply", replyArguments("late" to 0))), delayMillis = 1_200)
            val events = mutableListOf<AgentEvent>()
            val caller = launch { fixture.runtime.run(fixture.request()).toList(events) }
            withContext(Dispatchers.IO) { fixture.takeRequest() }

            caller.cancelAndJoin()

            assertTrue(caller.isCancelled)
            assertTrue(fixture.submissions.isEmpty())
            assertTrue(events.none { it is AgentEvent.Finished })
        }
    }

    private class Fixture(
        private val replyResult: ReplySubmissionResult = ReplySubmissionResult.Accepted(listOf("stored-message")),
        private val replyResults: List<ReplySubmissionResult>? = null,
    ) : AutoCloseable {
        val server = MockWebServer().also { it.start() }
        val submissions = mutableListOf<ReplySubmission>()
        val executedTools = mutableListOf<String>()
        private val gateway = OpenAiCompatibleModelGateway(
            connectionProvider = ModelServiceConnectionProvider {
                ModelServiceConnection(server.url("/v1").toString(), "synthetic-test-credential")
            },
        )
        val runtime = ReActAgentRuntime(
            gateway,
            ContextCompiler(modelGateway = gateway, historyReader = EmptyHistory, summaryStore = EmptySummaries),
            EmptyHistory,
        )

        fun request(capability: CapabilityStatus = CapabilityStatus.SUPPORTED): AgentRequest {
            val model = ModelReference("service-1", "fixture-model")
            return AgentRequest(
                sessionId = "session-1",
                executionId = "execution-1",
                attemptId = "attempt-1",
                turnSequence = 10,
                historyUpperBoundExclusive = 10,
                persona = PersonaPrompt("persona-1", "Persona", "Synthetic test."),
                primaryModel = ModelSelection(
                    model,
                    ModelCapabilityReport(
                        model,
                        availability = CapabilityStatus.SUPPORTED,
                        vision = CapabilityStatus.UNKNOWN,
                        structuredToolCalls = capability,
                    ),
                ),
                currentInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("synthetic input"))),
                toolScope = ToolScope.MAIN_SESSION,
                toolSources = listOf(InspectTool()),
                replySubmitter = ReplySubmitter { submission ->
                    val resultIndex = submissions.size
                    submissions += submission
                    replyResults?.getOrNull(resultIndex) ?: replyResult
                },
            )
        }

        suspend fun run(capability: CapabilityStatus = CapabilityStatus.SUPPORTED) = runtime.run(request(capability)).toList()

        fun answer(body: String, delayMillis: Long = 0) {
            server.enqueue(
                MockResponse.Builder()
                    .addHeader("Content-Type", "application/json")
                    .body(body)
                    .bodyDelay(delayMillis, TimeUnit.MILLISECONDS)
                    .build(),
            )
        }

        fun takeRequest(): JsonObject {
            val recorded = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
            assertEquals("/v1/chat/completions", recorded.url.encodedPath)
            return Json.parseToJsonElement(checkNotNull(recorded.body).utf8()).jsonObject
        }

        override fun close() = server.close()

        private inner class InspectTool : ToolSource {
            override val definition = ToolDefinition(
                id = "test.inspect",
                name = "inspect",
                description = "Synthetic ordinary tool",
                parametersJsonSchema = """{"type":"object","properties":{},"additionalProperties":false}""",
                scopes = setOf(ToolScope.MAIN_SESSION),
            )

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                executedTools += call.name
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "private inspect result")
            }
        }
    }

    private object EmptyHistory : HistoryReader {
        override suspend fun read(request: HistoryReadRequest) = HistoryReadPage(emptyList(), null, false)
    }

    private object EmptySummaries : HistorySummaryStore {
        override suspend fun read(sessionId: String, upperBoundExclusive: Long): List<HistorySummary> = emptyList()

        override suspend fun commit(candidate: HistorySummaryCandidate) = SummaryCommitResult.RejectedStaleCoverage
    }

    private fun toolIds(request: JsonObject) = request.getValue("messages").jsonArray
        .map { it.jsonObject }
        .filter { it["role"]?.jsonPrimitive?.content == "tool" }
        .map { it.getValue("tool_call_id").jsonPrimitive.content }

    private fun toolResults(request: JsonObject) = request.getValue("messages").jsonArray
        .map { it.jsonObject }
        .filter { it["role"]?.jsonPrimitive?.content == "tool" }
        .map { it.getValue("tool_call_id").jsonPrimitive.content to it.getValue("content").jsonPrimitive.content }

    private fun systemPrompts(request: JsonObject) = request.getValue("messages").jsonArray
        .map { it.jsonObject }
        .filter { it["role"]?.jsonPrimitive?.content == "system" }
        .map { it.getValue("content").jsonPrimitive.content }

    private fun replyArguments(vararg messages: Pair<String, Int>) = buildJsonObject {
        put("messages", buildJsonArray {
            messages.forEach { (text, delayMillis) ->
                add(buildJsonObject {
                    put("text", text)
                    put("delayMillis", delayMillis)
                })
            }
        })
    }.toString()

    private fun call(id: String, name: String, arguments: String) = buildJsonObject {
        put("id", id)
        put("type", "function")
        put("function", buildJsonObject {
            put("name", name)
            put("arguments", arguments)
        })
    }

    private fun completion(content: String?, vararg calls: JsonObject) = buildJsonObject {
        put("choices", buildJsonArray {
            add(buildJsonObject {
                put("index", 0)
                put("finish_reason", if (calls.isEmpty()) "stop" else "tool_calls")
                put("message", buildJsonObject {
                    put("role", "assistant")
                    if (content == null) put("content", JsonNull) else put("content", content)
                    if (calls.isNotEmpty()) put("tool_calls", buildJsonArray { calls.forEach { add(it) } })
                })
            })
        })
    }.toString()
}
