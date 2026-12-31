package com.elymbot.core.agent

import com.elymbot.core.context.ContextBudget
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.context.ConservativeContextTokenCounter
import com.elymbot.core.context.DefaultModelContextBudgetProvider
import com.elymbot.core.contract.AgentContextAccess
import com.elymbot.core.contract.AgentContextAccessProvider
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentControlAction
import com.elymbot.core.contract.AgentControlRejection
import com.elymbot.core.contract.AgentControlRequest
import com.elymbot.core.contract.AgentControlResult
import com.elymbot.core.contract.AgentContinuationCheckpoint
import com.elymbot.core.contract.AgentContinuationStore
import com.elymbot.core.contract.AgentContinuationSuspension
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentFailureKind
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AskUserReplyDeliveryLookup
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.HistoryMessageStatus
import com.elymbot.core.contract.AuthorizedHistoryImageReader
import com.elymbot.core.contract.HistoryImageReadRequest
import com.elymbot.core.contract.HistoryReadPage
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.HistoryReader
import com.elymbot.core.contract.HistoryRole
import com.elymbot.core.contract.HistorySummary
import com.elymbot.core.contract.HistorySummaryCandidate
import com.elymbot.core.contract.HistorySummaryStore
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelMessage
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelRequestException
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ModelRole
import com.elymbot.core.contract.ModelSelection
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PersonaPrompt
import com.elymbot.core.contract.PluginToolDiscovery
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmitter
import com.elymbot.core.contract.SummaryCommitResult
import com.elymbot.core.contract.ToolAccessContext
import com.elymbot.core.contract.ToolAccessDecision
import com.elymbot.core.contract.ToolAccessDenial
import com.elymbot.core.contract.ToolAccessPolicy
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionError
import com.elymbot.core.contract.ToolExecutionErrorCode
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolEffectCertainty
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolResultImageSource
import com.elymbot.core.contract.ToolRetryDisposition
import com.elymbot.core.contract.ToolResultPage
import com.elymbot.core.contract.ToolResultReference
import com.elymbot.core.contract.ToolResultStore
import com.elymbot.core.contract.ToolResultStoreErrorCode
import com.elymbot.core.contract.ToolResultStoreException
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import com.elymbot.core.tool.ReplyToolSource
import com.elymbot.core.tool.ToolQueryToolSource
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReActAgentRuntimeTest {
    @Test
    fun publicToolsReceiveOnlyTheHostProjectedInput() = runTest {
        val contexts = mutableListOf<ToolExecutionContext>()
        val order = mutableListOf<String>()
        val gateway = FakeGateway { call, _ ->
            if (call == 1) {
                ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("call", "search", "{}")))
            } else ModelResponse("", ModelFinishReason.STOP)
        }
        val safeInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("PUBLIC_INPUT")))
        val original = AgentMessage(
            origin = MessageRoute("community", "thread"),
            segments = listOf(AgentMessageSegment.Text("PRIVATE_INPUT")),
        )
        runtime(gateway).run(
            request(toolSources = listOf(RecordingTool("search", order, contexts = contexts))).copy(
                inputMessage = original,
                contextAccessProvider = AgentContextAccessProvider {
                    AgentContextAccess.Public("thread", "revision", safeInput, setOf("test.search"))
                },
            ),
        ).toList()
        assertEquals(listOf("search"), order)
        assertEquals(listOf(AgentMessageSegment.Text("PUBLIC_INPUT")), contexts.single().inputMessage?.segments)
    }

    @Test
    fun revokedPublicScopeStopsBeforeToolExecution() = runTest {
        val order = mutableListOf<String>()
        val safeInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("PUBLIC_INPUT")))
        var access: AgentContextAccess = AgentContextAccess.Public("thread", "revision-1", safeInput, setOf("test.search"))
        val gateway = FakeGateway { _, _ ->
            access = AgentContextAccess.Public("thread", "revision-2", safeInput)
            ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("call", "search", "{}")))
        }
        val events = runtime(gateway).run(
            request(toolSources = listOf(RecordingTool("search", order))).copy(
                contextAccessProvider = AgentContextAccessProvider { access },
            ),
        ).toList()
        assertTrue(order.isEmpty())
        assertEquals(1, gateway.requests.size)
        assertEquals(AgentTerminalStatus.FAILED, (events.last() as AgentEvent.Finished).status)
        val input = gateway.requests.single().messages.flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>().joinToString { it.value }
        assertTrue(input.contains("PUBLIC_INPUT"))
        assertFalse(input.contains("Question?"))
    }

    @Test
    fun askUserContinuationRebuildsSameExecutionWithoutResubmittingTheDeliveredQuestion() = runTest {
        val store = FakeContinuationStore()
        val submitter = AskUserTestSubmitter(delivered = false)
        val originalRequest = request(replySubmitter = submitter).copy(
            turnInitiator = AgentTurnInitiator(MessageRoute("app", "main", actorId = "owner"), "message-1"),
        )
        val firstGateway = FakeGateway { _, _ -> askUserResponse() }
        val firstRuntime = runtime(firstGateway, continuationStore = store)
        val firstEvents = mutableListOf<AgentEvent>()
        val firstJob = launch { firstRuntime.run(originalRequest).collect(firstEvents::add) }

        runCurrent()

        val initialCheckpoint = store.read(originalRequest.executionKey)
        assertEquals(AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING, initialCheckpoint?.suspension)
        assertEquals(originalRequest.turnInitiator, initialCheckpoint?.turnInitiator)
        assertEquals(1, initialCheckpoint?.modelCallCount)
        assertEquals(1, initialCheckpoint?.toolCallCount)
        assertEquals("ask-submission-execution-1", initialCheckpoint?.pendingAskUserSubmissionId)
        assertEquals(false, initialCheckpoint?.pendingAskUserDeliveryConfirmed)
        assertEquals(null, initialCheckpoint?.lastDeliveredAskUserSubmissionId)
        assertEquals(1, submitter.submissions.count { it.context.toolCallId == "ask-user-call" })
        assertFalse(firstEvents.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })

        assertEquals(
            AgentControlResult.Accepted,
            firstRuntime.control(
                controlRequest(originalRequest.executionKey, "pause-ask-user-pending", AgentControlAction.Pause),
            ),
        )
        runCurrent()
        val pausedCheckpoint = store.read(originalRequest.executionKey)
        assertEquals(AgentContinuationSuspension.PAUSED, pausedCheckpoint?.suspension)
        assertEquals("ask-submission-execution-1", pausedCheckpoint?.pendingAskUserSubmissionId)
        assertTrue(firstEvents.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.PAUSED
        })
        assertEquals(
            AgentControlResult.Accepted,
            firstRuntime.control(
                controlRequest(originalRequest.executionKey, "resume-ask-user-pending", AgentControlAction.Resume),
            ),
        )
        runCurrent()
        val checkpoint = store.read(originalRequest.executionKey)
        assertEquals(AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING, checkpoint?.suspension)
        assertEquals("ask-submission-execution-1", checkpoint?.pendingAskUserSubmissionId)
        assertTrue("resume-ask-user-pending" in checkpoint?.acceptedControlIds.orEmpty())

        firstJob.cancelAndJoin()

        val wrongRequest = originalRequest.copy(
            turnInitiator = AgentTurnInitiator(MessageRoute("app", "main", actorId = "other"), "message-1"),
        )
        val wrongGateway = FakeGateway { _, _ -> error("A mismatched checkpoint must not call the model") }
        val wrongEvents = runtime(wrongGateway, continuationStore = store).resume(wrongRequest).toList()
        assertEquals(AgentTerminalStatus.FAILED, (wrongEvents.last() as AgentEvent.Finished).status)
        assertTrue(wrongGateway.requests.isEmpty())
        assertEquals(checkpoint, store.read(originalRequest.executionKey))

        submitter.delivered = true
        val resumedGateway = FakeGateway { call, _ ->
            if (call == 1) replyResponse() else ModelResponse("", ModelFinishReason.STOP)
        }
        val resumedRuntime = runtime(resumedGateway, continuationStore = store)
        val resumedEvents = mutableListOf<AgentEvent>()
        val resumedJob = launch { resumedRuntime.resume(originalRequest).collect(resumedEvents::add) }
        runCurrent()

        assertTrue(resumedEvents.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
        assertEquals(
            AgentControlResult.Accepted,
            resumedRuntime.control(
                controlRequest(
                    originalRequest.executionKey,
                    "answer-after-restart",
                    AgentControlAction.Answer(controlMessage("Use the first option.")),
                ),
            ),
        )
        runCurrent()
        resumedJob.join()

        assertEquals(AgentTerminalStatus.COMPLETED, (resumedEvents.last() as AgentEvent.Finished).status)
        assertTrue(submitter.lookupCalls >= 2)
        assertEquals(3, resumedEvents.filterIsInstance<AgentEvent.Snapshot>().last().value.modelCallCount)
        assertEquals(2, resumedEvents.filterIsInstance<AgentEvent.Snapshot>().last().value.toolCallCount)
        assertEquals(1, submitter.submissions.count { it.context.toolCallId == "ask-user-call" })
        val resumedAskCall = resumedGateway.requests.first().messages
            .flatMap(ModelMessage::toolCalls)
            .single { it.name == "AskUserQuestion" }
        assertEquals("ask-user-call", resumedAskCall.callId)
        assertTrue(resumedGateway.requests.first().messages.any { it.toolCallId == resumedAskCall.callId })
        assertEquals(null, store.read(originalRequest.executionKey))
    }

    @Test
    fun modelBoundaryPauseCanBeRebuiltWithoutResettingTheModelBudget() = runTest {
        val store = FakeContinuationStore()
        val sentReplies = mutableListOf<String>()
        val submitter = ReplySubmitter { submission ->
            sentReplies += submission.messages.map { it.text }
            ReplySubmissionResult.Accepted(listOf("delivery-${submission.context.toolCallId}"))
        }
        val appRoute = MessageRoute("app", "session-1", actorId = "local-user")
        val originalInput = AgentMessage(
            messageId = "app-input-before-pause",
            origin = appRoute,
            segments = listOf(AgentMessageSegment.Text("Original App input.")),
        )
        val originalRequest = request(replySubmitter = submitter).copy(
            inputMessage = originalInput,
            turnInitiator = AgentTurnInitiator(appRoute, originalInput.messageId),
        )
        val activeGateway = FakeGateway { _, _ -> awaitCancellation() }
        val activeRuntime = runtime(activeGateway, maxModelCalls = 4, continuationStore = store)
        val activeEvents = mutableListOf<AgentEvent>()
        val activeJob = launch { activeRuntime.run(originalRequest).collect(activeEvents::add) }

        runCurrent()
        assertEquals(1, activeGateway.requests.size)
        assertEquals(
            AgentControlResult.Accepted,
            activeRuntime.control(
                controlRequest(originalRequest.executionKey, "pause-before-restart", AgentControlAction.Pause),
            ),
        )
        runCurrent()

        val checkpoint = store.read(originalRequest.executionKey)
        assertEquals(AgentContinuationSuspension.PAUSED, checkpoint?.suspension)
        assertEquals(1, checkpoint?.modelCallCount)
        assertEquals(originalRequest.turnInitiator, checkpoint?.turnInitiator)
        assertTrue("pause-before-restart" in checkpoint?.acceptedControlIds.orEmpty())
        assertTrue(activeEvents.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.PAUSED
        })
        activeJob.cancelAndJoin()

        val resumedGateway = FakeGateway { call, _ ->
            if (call == 1) {
                ModelResponse(
                    "",
                    ModelFinishReason.TOOL_CALLS,
                    listOf(ModelToolCall("resume-reply", "reply", """{"messages":[{"text":"Recovered answer."}]}""")),
                )
            } else {
                ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val resumedRuntime = runtime(resumedGateway, maxModelCalls = 4, continuationStore = store)
        val resumedEvents = mutableListOf<AgentEvent>()
        val resumedJob = launch { resumedRuntime.resume(originalRequest).collect(resumedEvents::add) }
        runCurrent()

        assertTrue(resumedEvents.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.PAUSED
        })
        assertTrue(resumedGateway.requests.isEmpty())
        assertEquals(
            AgentControlResult.Accepted,
            resumedRuntime.control(
                controlRequest(originalRequest.executionKey, "resume-after-restart", AgentControlAction.Resume),
            ),
        )
        runCurrent()
        resumedJob.join()

        assertEquals(2, resumedGateway.requests.size)
        assertEquals(3, resumedEvents.filterIsInstance<AgentEvent.Snapshot>().last().value.modelCallCount)
        assertEquals(1, resumedEvents.filterIsInstance<AgentEvent.Snapshot>().last().value.toolCallCount)
        assertTrue(resumedEvents.all { it.executionId == originalRequest.executionId && it.attemptId == originalRequest.attemptId })
        assertEquals(listOf("Recovered answer."), sentReplies)
        assertEquals(AgentTerminalStatus.COMPLETED, (resumedEvents.last() as AgentEvent.Finished).status)
        assertEquals(null, store.read(originalRequest.executionKey))
    }

    @Test
    fun reducedResumeBudgetFailsWithoutConsumingTheOriginalCheckpoint() = runTest {
        val store = FakeContinuationStore()
        val submitter = ReplySubmitter {
            ReplySubmissionResult.Accepted(listOf("budget-reply-delivery"))
        }
        val executionRequest = request(replySubmitter = submitter)
        val activeGateway = FakeGateway { call, _ ->
            if (call == 1) replyResponse() else awaitCancellation()
        }
        val activeRuntime = runtime(activeGateway, maxModelCalls = 4, continuationStore = store)
        val activeEvents = mutableListOf<AgentEvent>()
        val activeJob = launch { activeRuntime.run(executionRequest).collect(activeEvents::add) }

        runCurrent()
        assertEquals(2, activeGateway.requests.size)
        assertEquals(
            AgentControlResult.Accepted,
            activeRuntime.control(
                controlRequest(executionRequest.executionKey, "pause-before-budget-change", AgentControlAction.Pause),
            ),
        )
        runCurrent()
        val checkpoint = checkNotNull(store.read(executionRequest.executionKey))
        assertEquals(AgentContinuationSuspension.PAUSED, checkpoint.suspension)
        assertEquals(2, checkpoint.modelCallCount)
        assertEquals(1, checkpoint.toolCallCount)
        activeJob.cancelAndJoin()

        val reducedGateway = FakeGateway { _, _ -> error("Over-budget restore must not call the model") }
        val reducedEvents = runtime(
            reducedGateway,
            maxModelCalls = 1,
            continuationStore = store,
        ).resume(executionRequest).toList()

        assertEquals(AgentTerminalStatus.FAILED, (reducedEvents.last() as AgentEvent.Finished).status)
        assertEquals(AgentFailureKind.EXECUTION_LIMIT, (reducedEvents.last() as AgentEvent.Finished).failure?.kind)
        assertTrue(reducedGateway.requests.isEmpty())
        assertEquals(checkpoint, store.read(executionRequest.executionKey))

        val toolLimitedGateway = FakeGateway { _, _ -> error("Over-tool-budget restore must not call the model") }
        val toolLimitedEvents = runtime(
            toolLimitedGateway,
            maxModelCalls = 4,
            maxToolCalls = 0,
            continuationStore = store,
        ).resume(executionRequest).toList()

        assertEquals(AgentTerminalStatus.FAILED, (toolLimitedEvents.last() as AgentEvent.Finished).status)
        assertEquals(AgentFailureKind.TOOL_LIMIT, (toolLimitedEvents.last() as AgentEvent.Finished).failure?.kind)
        assertTrue(toolLimitedGateway.requests.isEmpty())
        assertEquals(checkpoint, store.read(executionRequest.executionKey))
    }

    @Test
    fun failedCheckpointCommitDoesNotPublishAPersistedPause() = runTest {
        val store = FakeContinuationStore(allowCommit = false)
        val gateway = FakeGateway { _, _ -> awaitCancellation() }
        val runtime = runtime(gateway, continuationStore = store)
        val executionRequest = request()
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(executionRequest.executionKey, "pause-store-failure", AgentControlAction.Pause),
            ),
        )
        runCurrent()
        job.join()

        assertFalse(events.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.PAUSED
        })
        assertEquals(AgentTerminalStatus.FAILED, (events.last() as AgentEvent.Finished).status)
        assertEquals(AgentFailureKind.INTERNAL, (events.last() as AgentEvent.Finished).failure?.kind)
        assertEquals(null, store.read(executionRequest.executionKey))
    }

    @Test
    fun stopQueuedDuringPauseCheckpointCommitSuppressesTheStalePauseSnapshot() = runTest {
        val commitStarted = CompletableDeferred<Unit>()
        val finishCommit = CompletableDeferred<Unit>()
        val store = FakeContinuationStore(
            beforeCommit = { checkpoint ->
                if (checkpoint.suspension == AgentContinuationSuspension.PAUSED) {
                    commitStarted.complete(Unit)
                    finishCommit.await()
                }
            },
        )
        val gateway = FakeGateway { _, _ -> awaitCancellation() }
        val executionRequest = request()
        val runtime = runtime(gateway, continuationStore = store)
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()
        assertEquals(1, gateway.requests.size)
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(executionRequest.executionKey, "pause-during-commit", AgentControlAction.Pause),
            ),
        )
        runCurrent()
        assertTrue(commitStarted.isCompleted)
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(executionRequest.executionKey, "stop-during-commit", AgentControlAction.Stop),
            ),
        )
        finishCommit.complete(Unit)
        runCurrent()
        job.join()

        assertFalse(events.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.PAUSED
        })
        assertEquals(AgentTerminalStatus.INTERRUPTED, (events.last() as AgentEvent.Finished).status)
        assertEquals(null, store.read(executionRequest.executionKey))
    }

    @Test
    fun answerQueuedDuringWaitingCheckpointCommitSuppressesTheStaleWaitingSnapshot() = runTest {
        val commitStarted = CompletableDeferred<Unit>()
        val finishCommit = CompletableDeferred<Unit>()
        val store = FakeContinuationStore(
            beforeCommit = { checkpoint ->
                if (checkpoint.suspension == AgentContinuationSuspension.WAITING_FOR_ANSWER) {
                    commitStarted.complete(Unit)
                    finishCommit.await()
                }
            },
        )
        val submitter = AskUserTestSubmitter(delivered = true)
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> askUserResponse()
                2 -> replyResponse()
                else -> ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val executionRequest = request(replySubmitter = submitter)
        val runtime = runtime(gateway, continuationStore = store)
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()
        assertTrue(commitStarted.isCompleted)
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(
                    executionRequest.executionKey,
                    "answer-during-wait-commit",
                    AgentControlAction.Answer(controlMessage("Continue now.")),
                ),
            ),
        )
        finishCommit.complete(Unit)
        runCurrent()
        job.join()

        assertFalse(events.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
        assertEquals(1, submitter.submissions.count { it.context.toolCallId == "ask-user-call" })
        assertEquals(null, store.read(executionRequest.executionKey))
    }

    @Test
    fun steeringAtStopTextBoundaryKeepsNextPauseCheckpointAvailable() = runTest {
        val stopResponseReturned = CompletableDeferred<Unit>()
        lateinit var runtime: ReActAgentRuntime
        var steerResult: AgentControlResult? = null
        val store = FakeContinuationStore()
        val gateway = FakeGateway { call, _ ->
            if (call == 1) {
                stopResponseReturned.complete(Unit)
                ModelResponse("This text is superseded by steering.", ModelFinishReason.STOP)
            } else {
                awaitCancellation()
            }
        }
        val executionRequest = request()
        runtime = runtime(gateway, continuationStore = store)
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }
        val steeringJob = launch {
            stopResponseReturned.await()
            kotlinx.coroutines.yield()
            kotlinx.coroutines.yield()
            steerResult = runtime.control(
                controlRequest(
                    executionRequest.executionKey,
                    "steer-after-stop-response",
                    AgentControlAction.Steer(controlMessage("Use updated direction.")),
                ),
            )
        }

        runCurrent()
        assertEquals(AgentControlResult.Accepted, steerResult)
        assertEquals(2, gateway.requests.size)
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(executionRequest.executionKey, "pause-after-stop-steer", AgentControlAction.Pause),
            ),
        )
        runCurrent()

        assertEquals(AgentContinuationSuspension.PAUSED, store.read(executionRequest.executionKey)?.suspension)
        assertTrue(events.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.PAUSED
        })
        job.cancelAndJoin()
        steeringJob.join()
    }

    @Test
    fun restoredAcceptedReplyIsNotSubmittedAgainWhenTheModelRepeatsIt() = runTest {
        val store = FakeContinuationStore()
        val deliveredTexts = mutableListOf<String>()
        val submitter = ReplySubmitter { submission ->
            deliveredTexts += submission.messages.map { it.text }
            ReplySubmissionResult.Accepted(listOf("delivered-${submission.context.toolCallId}"))
        }
        val executionRequest = request(replySubmitter = submitter)
        val firstGateway = FakeGateway { call, _ ->
            if (call == 1) {
                ModelResponse(
                    "",
                    ModelFinishReason.TOOL_CALLS,
                    listOf(ModelToolCall("accepted-reply", "reply", """{"messages":[{"text":"Already sent."}]}""")),
                )
            } else {
                awaitCancellation()
            }
        }
        val firstRuntime = runtime(firstGateway, continuationStore = store)
        val firstEvents = mutableListOf<AgentEvent>()
        val firstJob = launch { firstRuntime.run(executionRequest).collect(firstEvents::add) }

        runCurrent()
        assertEquals(listOf("Already sent."), deliveredTexts)
        assertTrue(firstGateway.requests.size >= 2)
        assertEquals(
            AgentControlResult.Accepted,
            firstRuntime.control(
                controlRequest(executionRequest.executionKey, "pause-after-reply", AgentControlAction.Pause),
            ),
        )
        runCurrent()

        val checkpoint = checkNotNull(store.read(executionRequest.executionKey))
        assertEquals(1, checkpoint.acceptedReplyCount)
        assertEquals(listOf(listOf("Already sent.")), checkpoint.acceptedReplyTextSequences)
        assertEquals(true, checkpoint.acceptedReplyTailSafeToClose)
        firstJob.cancelAndJoin()

        val resumedGateway = FakeGateway { call, _ ->
            if (call == 1) {
                ModelResponse(
                    "",
                    ModelFinishReason.TOOL_CALLS,
                    listOf(ModelToolCall("repeated-reply", "reply", """{"messages":[{"text":"Already sent."}]}""")),
                )
            } else {
                ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val resumedRuntime = runtime(resumedGateway, continuationStore = store)
        val resumedEvents = mutableListOf<AgentEvent>()
        val resumedJob = launch { resumedRuntime.resume(executionRequest).collect(resumedEvents::add) }
        runCurrent()
        assertEquals(
            AgentControlResult.Accepted,
            resumedRuntime.control(
                controlRequest(executionRequest.executionKey, "resume-after-reply", AgentControlAction.Resume),
            ),
        )
        runCurrent()
        resumedJob.join()

        assertEquals(listOf("Already sent."), deliveredTexts)
        assertEquals(AgentTerminalStatus.COMPLETED, (resumedEvents.last() as AgentEvent.Finished).status)
        assertEquals(4, resumedEvents.filterIsInstance<AgentEvent.Snapshot>().last().value.modelCallCount)
    }

    @Test
    fun advertisesToolResultReadOnlyWhenTheHostProvidesAStore() = runTest {
        val store = object : ToolResultStore {
            override suspend fun persist(sessionId: String, content: String): ToolResultReference =
                error("Not used")

            override suspend fun readPage(
                sessionId: String,
                ref: String,
                offset: Long,
                limitBytes: Int,
            ): ToolResultPage = error("Not used")
        }
        val withStore = FakeGateway { _, _ -> ModelResponse("", ModelFinishReason.STOP) }
        val withoutStore = FakeGateway { _, _ -> ModelResponse("", ModelFinishReason.STOP) }

        val withStoreEvents = runtime(withStore).run(request().copy(toolResultStore = store)).toList()
        val withoutStoreEvents = runtime(withoutStore).run(request()).toList()

        assertEquals(AgentTerminalStatus.COMPLETED, (withStoreEvents.last() as AgentEvent.Finished).status)
        assertEquals(AgentTerminalStatus.COMPLETED, (withoutStoreEvents.last() as AgentEvent.Finished).status)
        assertTrue(withStore.requests.single().tools.any { it.name == "ToolResultRead" })
        assertFalse(withoutStore.requests.single().tools.any { it.name == "ToolResultRead" })
    }

    @Test
    fun executesToolBatchInOrderReturnsResultsByIdAndContinues() = runTest {
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> modelResponse {
                    emit(ModelResponsePart.Text("I will check."))
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("id-a", "alpha", "{}"), ModelToolCall("id-b", "beta", "{}")),
                        ),
                    )
                }
                2 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("reply-id", "reply", """{"messages":[{"text":"Answer."}]}""")),
                        ),
                    )
                }
                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val order = mutableListOf<String>()
        val sources = listOf(
            RecordingTool("alpha", order),
            RecordingTool("beta", order),
        )
        val runtime = runtime(gateway)

        val events = runtime.run(request(toolSources = sources)).toList()

        assertEquals(listOf("alpha", "beta"), order)
        assertEquals(3, gateway.requests.size)
        assertTrue(gateway.requests.first().tools.any { it.name == "reply" })
        val resultMessages = gateway.requests[1].messages.filter { it.role == ModelRole.TOOL }
        assertEquals(listOf("id-a", "id-b"), resultMessages.map { it.toolCallId })
        assertEquals(listOf("result:alpha", "result:beta"), resultMessages.map { (it.content.single() as ModelContentPart.Text).value })
        assertEquals(
            listOf(true, true, false, true, true, false, true, false),
            events.filterIsInstance<AgentEvent.ToolProgress>().map { it.active },
        )
        assertTrue(events.none { it is AgentEvent.AssistantFeedback && it.text.startsWith("Started ") })
        assertTrue(events.none { it is AgentEvent.AssistantFeedback })
        val snapshots = events.filterIsInstance<AgentEvent.Snapshot>().map { it.value }
        assertEquals(AgentExecutionPhase.RUNNING, snapshots.first().phase)
        assertTrue(snapshots.any { it.activeToolCall && it.toolCallCount > 0 })
        assertEquals(AgentExecutionPhase.COMPLETED, snapshots.last().phase)
        assertEquals(3, snapshots.last().toolCallCount)
        assertTrue(snapshots.all { it.executionKey.executionId == "execution-1" })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
        assertFalse((events.last() as AgentEvent.Finished).successfulSilence)
        assertTrue(events.all { it.executionId == "execution-1" && it.attemptId == "attempt-1" })
    }

    @Test
    fun carriesProviderReasoningOnlyWithSameTurnAssistantToolCallHistory() = runTest {
        val call = ModelToolCall("lookup-id", "lookup", "{}")
        val reasoning = "Compare the lookup result with the current question."
        val gateway = FakeGateway { callNumber, _ ->
            if (callNumber == 1) {
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(call),
                            reasoningContent = reasoning,
                        ),
                    )
                }
            } else {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }

        val events = runtime(gateway)
            .run(request(toolSources = listOf(RecordingTool("lookup", mutableListOf()))))
            .toList()
        val assistantToolCall = gateway.requests[1].messages.single { message ->
            message.role == ModelRole.ASSISTANT && message.toolCalls.singleOrNull()?.callId == call.callId
        }

        assertEquals(reasoning, assistantToolCall.reasoningContent)
        assertTrue(events.none { it is AgentEvent.AssistantFeedback && it.text.contains(reasoning) })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun rejectedToolResultIsReturnedAndModelCanContinue() = runTest {
        val gateway = FakeGateway { call, _ ->
            if (call == 1) modelResponse {
                emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("id-x", "denied", "{}"))))
            } else modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
        }
        val rejected = object : ToolSource {
            override val definition = agentTestTool("denied")
            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ) = ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, "operation not permitted")
        }

        val events = runtime(gateway).run(request(toolSources = listOf(rejected))).toList()
        val result = gateway.requests[1].messages.single { it.role == ModelRole.TOOL }

        assertEquals("id-x", result.toolCallId)
        assertEquals("operation not permitted", (result.content.single() as ModelContentPart.Text).value)
        assertTrue(events.none { it is AgentEvent.AssistantFeedback })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun duplicateToolCallIdsFailBeforeAnySourceExecutes() = runTest {
        val gateway = FakeGateway { _, _ ->
            modelResponse {
                emit(
                    ModelResponsePart.Terminal(
                        ModelFinishReason.TOOL_CALLS,
                        listOf(
                            ModelToolCall("duplicate-id", "alpha", "{}"),
                            ModelToolCall("duplicate-id", "alpha", "{}"),
                        ),
                    ),
                )
            }
        }
        val executed = mutableListOf<String>()

        val events = runtime(gateway)
            .run(request(toolSources = listOf(RecordingTool("alpha", executed))))
            .toList()
        val finished = events.last() as AgentEvent.Finished

        assertTrue(executed.isEmpty())
        assertEquals(AgentTerminalStatus.FAILED, finished.status)
        assertEquals(AgentFailureKind.PROTOCOL, finished.failure?.kind)
    }

    @Test
    fun repeatedProviderCallIdsAcrossStepsGetDistinctHostOrdinals() = runTest {
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(
                                ModelToolCall("reused-id", "alpha", "{}"),
                                ModelToolCall("other-id", "alpha", "{}"),
                            ),
                        ),
                    )
                }

                2 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("reused-id", "alpha", "{}")),
                        ),
                    )
                }

                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val order = mutableListOf<String>()
        val contexts = mutableListOf<ToolExecutionContext>()

        val events = runtime(gateway)
            .run(request(toolSources = listOf(RecordingTool("alpha", order, contexts = contexts))))
            .toList()

        assertEquals(listOf("alpha", "alpha", "alpha"), order)
        assertEquals(listOf(0 to 0, 0 to 1, 1 to 0), contexts.map { it.toolStepOrdinal to it.toolCallOrdinal })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun pluginToolsRequireTurnQueryAndReceiptDoesNotAuthorizeAnotherInstallation() = runTest {
        val alphaInstallation = ToolInstallationIdentity("alpha-plugin", "alpha-instance-1")
        val betaInstallation = ToolInstallationIdentity("beta-plugin", "beta-instance-1")
        val inputMessage = AgentMessage(
            messageId = "qq-message-18",
            origin = MessageRoute("qq", "private-chat-1", accountId = "bot-1", actorId = "user-2"),
            target = MessageRoute("qq", "private-chat-1", accountId = "bot-1"),
            segments = listOf(com.elymbot.core.contract.AgentMessageSegment.Text("question")),
        )
        val turnInitiator = AgentTurnInitiator(inputMessage.origin, inputMessage.messageId)
        val authorized = mutableListOf<ToolAccessContext>()
        val advertised = mutableListOf<ToolAccessContext>()
        val alphaOrder = mutableListOf<String>()
        val alphaContexts = mutableListOf<ToolExecutionContext>()
        val betaOrder = mutableListOf<String>()
        val alpha = RecordingTool("plugin-alpha", alphaOrder, contexts = alphaContexts)
        val beta = RecordingTool("plugin-beta", betaOrder)
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): Boolean {
                advertised += context
                if (owner == ToolRegistrationOwner.Host) return true
                val installation = (owner as? ToolRegistrationOwner.Plugin)?.installation ?: return false
                return context.installationIdentity == installation && context.scope == ToolScope.MAIN_SESSION &&
                    context.inputMessage == inputMessage && context.turnInitiator == turnInitiator
            }

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision {
                authorized += context
                if (owner == ToolRegistrationOwner.Host) return ToolAccessDecision.Allowed
                val installation = (owner as? ToolRegistrationOwner.Plugin)?.installation
                    ?: return ToolAccessDecision.Rejected(ToolAccessDenial.HOST_AUTHORITY_REQUIRED)
                return if (
                    context.installationIdentity == installation && context.scope == ToolScope.MAIN_SESSION &&
                    context.inputMessage == inputMessage && context.turnInitiator == turnInitiator
                ) {
                    ToolAccessDecision.Allowed
                } else {
                    ToolAccessDecision.Rejected(ToolAccessDenial.ROUTE_NOT_AUTHORIZED)
                }
            }
        }
        val gateway = FakeGateway { call, modelRequest ->
            suspend fun response(toolCall: ModelToolCall) = modelResponse {
                emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, listOf(toolCall)))
            }
            when (call) {
                1 -> {
                    assertTrue(modelRequest.tools.any { it.name == ToolQueryToolSource.TOOL_NAME })
                    assertFalse(modelRequest.tools.any { it.name == "plugin-alpha" || it.name == "plugin-beta" })
                    response(ModelToolCall("unqueried-beta", "plugin-beta", "{}"))
                }

                2 -> {
                    val previousResults = modelRequest.messages.filter { it.role == ModelRole.TOOL }
                    assertTrue(previousResults.any { result ->
                        result.content.filterIsInstance<ModelContentPart.Text>().any { it.value.contains("ToolQuery is required") }
                    })
                    response(
                        ModelToolCall(
                            "query-alpha",
                            ToolQueryToolSource.TOOL_NAME,
                            """{"toolName":"plugin-alpha"}""",
                        ),
                    )
                }

                3 -> {
                    assertTrue(modelRequest.tools.any { it.name == "plugin-alpha" })
                    assertFalse(modelRequest.tools.any { it.name == "plugin-beta" })
                    val previousResults = modelRequest.messages.filter { it.role == ModelRole.TOOL }
                    assertTrue(previousResults.any { result ->
                        result.content.filterIsInstance<ModelContentPart.Text>().any { it.value.contains("available") }
                    })
                    response(ModelToolCall("wrong-installation", "plugin-beta", "{}"))
                }

                4 -> {
                    assertTrue(modelRequest.tools.any { it.name == "plugin-alpha" })
                    assertFalse(modelRequest.tools.any { it.name == "plugin-beta" })
                    response(ModelToolCall("queried-alpha", "plugin-alpha", "{}"))
                }

                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val input = request().copy(
            toolScope = ToolScope.MAIN_SESSION,
            inputMessage = inputMessage,
            turnInitiator = turnInitiator,
            toolRegistrations = listOf(
                ToolRegistration(alpha, ToolRegistrationOwner.Plugin(alphaInstallation)),
                ToolRegistration(beta, ToolRegistrationOwner.Plugin(betaInstallation)),
            ),
            toolAccessPolicy = policy,
        )

        val events = runtime(gateway).run(input).toList()

        assertEquals(listOf("plugin-alpha"), alphaOrder)
        assertEquals(listOf(3 to 0), alphaContexts.map { it.toolStepOrdinal to it.toolCallOrdinal })
        assertEquals(turnInitiator, alphaContexts.single().turnInitiator)
        assertTrue(authorized.filter { it.installationIdentity != null }.all { it.turnInitiator == turnInitiator })
        assertTrue(advertised.filter { it.installationIdentity != null }.all { it.turnInitiator == turnInitiator })
        assertTrue(betaOrder.isEmpty())
        assertEquals(5, gateway.requests.size)
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun runtimePreservesHostNormalizedIdentityAcrossAppAndQqInputs() = runTest {
        val order = mutableListOf<String>()
        val contexts = mutableListOf<ToolExecutionContext>()
        val source = RecordingTool("source_identity", order, contexts = contexts)
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("app-source-call", source.definition.name, "{}")),
                        ),
                    )
                }

                2, 5 -> replyResponse()
                4 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("qq-source-call", source.definition.name, "{}")),
                        ),
                    )
                }

                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val runtime = runtime(gateway)

        fun requestForSource(
            route: MessageRoute,
            target: MessageRoute?,
            messageId: String,
            text: String,
            executionId: String,
            attemptId: String,
            turnSequence: Long,
        ): AgentRequest {
            val input = AgentMessage(
                messageId = messageId,
                origin = route,
                target = target,
                segments = listOf(AgentMessageSegment.Text(text)),
            )
            return request(
                toolSources = listOf(source),
                sessionId = "session-1",
                executionId = executionId,
                attemptId = attemptId,
                turnSequence = turnSequence,
            ).copy(
                currentInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text(text))),
                toolScope = ToolScope.MAIN_SESSION,
                inputMessage = input,
                turnInitiator = AgentTurnInitiator(route, messageId),
            )
        }

        val appRoute = MessageRoute("app", "session-1", actorId = "local-user")
        val qqRoute = MessageRoute("qq", "owner-chat", accountId = "bot-1", actorId = "owner-1")
        val appRequest = requestForSource(
            route = appRoute,
            target = null,
            messageId = "app-message-1",
            text = "App source input",
            executionId = "app-execution-1",
            attemptId = "app-attempt-1",
            turnSequence = 21,
        )
        val qqRequest = requestForSource(
            route = qqRoute,
            target = MessageRoute("qq", "owner-chat", accountId = "bot-1"),
            messageId = "qq-message-1",
            text = "QQ source input",
            executionId = "qq-execution-1",
            attemptId = "qq-attempt-1",
            turnSequence = 22,
        )

        val appEvents = runtime.run(appRequest).toList()
        val qqEvents = runtime.run(qqRequest).toList()

        assertEquals(listOf("source_identity", "source_identity"), order)
        assertEquals(listOf("app-execution-1", "qq-execution-1"), contexts.map { it.executionId })
        assertEquals(listOf("app-attempt-1", "qq-attempt-1"), contexts.map { it.attemptId })
        assertEquals(listOf(21L, 22L), contexts.map { it.turnSequence })
        assertEquals(listOf(21L, 22L), contexts.map { it.historyUpperBoundExclusive })
        assertEquals(listOf(0 to 0, 0 to 0), contexts.map { it.toolStepOrdinal to it.toolCallOrdinal })
        assertEquals(
            listOf(appRequest.turnInitiator, qqRequest.turnInitiator),
            contexts.map { it.turnInitiator },
        )
        assertEquals(listOf(appRequest.inputMessage, qqRequest.inputMessage), contexts.map { it.inputMessage })
        assertEquals(listOf("app", "qq"), contexts.map { it.inputMessage?.origin?.channelId })
        assertTrue(appEvents.all { it.executionId == appRequest.executionId && it.attemptId == appRequest.attemptId })
        assertTrue(qqEvents.all { it.executionId == qqRequest.executionId && it.attemptId == qqRequest.attemptId })
        assertEquals(AgentTerminalStatus.COMPLETED, (appEvents.last() as AgentEvent.Finished).status)
        assertEquals(AgentTerminalStatus.COMPLETED, (qqEvents.last() as AgentEvent.Finished).status)
        assertEquals(6, gateway.requests.size)
    }

    @Test
    fun runtimeListsScopedPluginMetadataAndAddsSchemaAfterEmptyToolQuery() = runTest {
        val identity = ToolInstallationIdentity("inventory-plugin", "inventory-instance")
        val source = object : ToolSource {
            override val definition = agentTestTool("inventory_lookup").copy(
                description = "Read the current inventory snapshot.",
                parametersJsonSchema = """{"type":"object","properties":{"category":{"type":"string"}},"required":["category"],"additionalProperties":false}""",
                scopes = setOf(ToolScope.MAIN_SESSION),
            )

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ) = ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "inventory")
        }
        val discovery = PluginToolDiscovery(
            definition = source.definition,
            installationIdentity = identity,
            preconditions = listOf("The main session must be active."),
        )
        val policy = object : ToolAccessPolicy {
            override fun supportsPluginToolDiscovery(): Boolean = true

            override fun discoverPluginTools(context: ToolAccessContext): List<PluginToolDiscovery> = listOf(discovery)

            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): Boolean = owner == ToolRegistrationOwner.Host ||
                (owner == ToolRegistrationOwner.Plugin(identity) && context.scope == ToolScope.MAIN_SESSION)

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision = if (owner == ToolRegistrationOwner.Host || owner == ToolRegistrationOwner.Plugin(identity)) {
                ToolAccessDecision.Allowed
            } else {
                ToolAccessDecision.Rejected(ToolAccessDenial.ROUTE_NOT_AUTHORIZED)
            }
        }
        val gateway = FakeGateway { call, modelRequest ->
            when (call) {
                1 -> {
                    assertTrue(modelRequest.tools.any { it.name == ToolQueryToolSource.TOOL_NAME })
                    assertFalse(modelRequest.tools.any { it.name == source.definition.name })
                    val systemText = modelRequest.messages.first().content
                        .filterIsInstance<ModelContentPart.Text>()
                        .joinToString("\n") { it.value }
                    assertTrue(systemText.contains("Do not guess a tool name"))
                    assertTrue(systemText.contains(source.definition.name))
                    assertTrue(systemText.contains(source.definition.description))
                    assertTrue(systemText.contains("The main session must be active."))
                    assertFalse(systemText.contains("\"required\":[\"category\"]"))
                    modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(ModelToolCall("query-inventory", ToolQueryToolSource.TOOL_NAME, "{}")),
                            ),
                        )
                    }
                }

                2 -> {
                    val schema = modelRequest.tools.single { it.name == source.definition.name }
                    assertEquals(source.definition.description, schema.description)
                    assertEquals(source.definition.parametersJsonSchema, schema.parametersJsonSchema)
                    val queryResult = modelRequest.messages.last { it.role == ModelRole.TOOL }.content
                        .filterIsInstance<ModelContentPart.Text>()
                        .joinToString("\n") { it.value }
                    assertTrue(queryResult.contains("\"status\":\"available\""))
                    assertTrue(queryResult.contains("The main session must be active."))
                    modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(ModelToolCall("final-inventory-reply", "reply", """{"messages":[{"text":"Done."}]}""")),
                            ),
                        )
                    }
                }

                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val events = runtime(gateway).run(
            request(
                sessionId = "main",
                replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(listOf("inventory-reply")) },
            ).copy(
                toolScope = ToolScope.MAIN_SESSION,
                toolRegistrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(identity))),
                toolAccessPolicy = policy,
            ),
        ).toList()

        assertEquals(3, gateway.requests.size)
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun revokedPluginPermissionIsRecheckedAfterSuccessfulToolQuery() = runTest {
        val installation = ToolInstallationIdentity("qq-plugin", "instance-8")
        val inputMessage = AgentMessage(
            messageId = "qq-message-19",
            origin = MessageRoute("qq", "private-chat-1", accountId = "bot-1", actorId = "user-2"),
            target = MessageRoute("qq", "private-chat-1", accountId = "bot-1"),
            segments = listOf(com.elymbot.core.contract.AgentMessageSegment.Text("question")),
        )
        val turnInitiator = AgentTurnInitiator(inputMessage.origin, inputMessage.messageId)
        var active = true
        var executions = 0
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): Boolean = owner == ToolRegistrationOwner.Host ||
                (active && owner == ToolRegistrationOwner.Plugin(installation) &&
                    context.installationIdentity == installation && context.turnInitiator == turnInitiator)

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision = if (owner == ToolRegistrationOwner.Host) {
                ToolAccessDecision.Allowed
            } else if (
                active && owner == ToolRegistrationOwner.Plugin(installation) &&
                context.installationIdentity == installation && context.turnInitiator == turnInitiator
            ) {
                ToolAccessDecision.Allowed
            } else {
                ToolAccessDecision.Rejected(ToolAccessDenial.INSTALLATION_INACTIVE)
            }
        }
        val source = object : ToolSource {
            override val definition = agentTestTool("plugin-revoked")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                executions += 1
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "executed")
            }
        }
        val gateway = FakeGateway { call, modelRequest ->
            when (call) {
                1 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(
                                ModelToolCall(
                                    "query-plugin",
                                    ToolQueryToolSource.TOOL_NAME,
                                    """{"toolName":"plugin-revoked"}""",
                                ),
                            ),
                        ),
                    )
                }

                2 -> {
                    assertTrue(modelRequest.tools.any { it.name == "plugin-revoked" })
                    active = false
                    modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(ModelToolCall("revoked-call", "plugin-revoked", "{}")),
                            ),
                        )
                    }
                }

                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val events = runtime(gateway).run(
            request().copy(
                toolScope = ToolScope.MAIN_SESSION,
                inputMessage = inputMessage,
                turnInitiator = turnInitiator,
                toolRegistrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(installation))),
                toolAccessPolicy = policy,
            ),
        ).toList()

        assertEquals(0, executions)
        assertFalse(gateway.requests[2].tools.any { it.name == "plugin-revoked" })
        assertTrue(gateway.requests[2].messages.filter { it.role == ModelRole.TOOL }.any { result ->
            result.content.filterIsInstance<ModelContentPart.Text>().any { it.value.contains("inactive") }
        })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun pluginQueryReceiptDoesNotCarryAcrossAgentTurns() = runTest {
        val installation = ToolInstallationIdentity("qq-plugin", "instance-9")
        val inputMessage = AgentMessage(
            messageId = "qq-message-20",
            origin = MessageRoute("qq", "private-chat-1", accountId = "bot-1", actorId = "user-2"),
            target = MessageRoute("qq", "private-chat-1", accountId = "bot-1"),
            segments = listOf(com.elymbot.core.contract.AgentMessageSegment.Text("question")),
        )
        val turnInitiator = AgentTurnInitiator(inputMessage.origin, inputMessage.messageId)
        var executions = 0
        val source = object : ToolSource {
            override val definition = agentTestTool("plugin-turn-bound")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                executions += 1
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "executed")
            }
        }
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): Boolean = owner == ToolRegistrationOwner.Host ||
                (owner == ToolRegistrationOwner.Plugin(installation) && context.turnInitiator == turnInitiator)

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision = if (
                owner == ToolRegistrationOwner.Host ||
                (owner == ToolRegistrationOwner.Plugin(installation) && context.turnInitiator == turnInitiator)
            ) {
                ToolAccessDecision.Allowed
            } else {
                ToolAccessDecision.Rejected(ToolAccessDenial.ROUTE_NOT_AUTHORIZED)
            }
        }
        var turnIndex = 1
        var callInTurn = 0
        val gateway = FakeGateway { _, modelRequest ->
            callInTurn += 1
            if (turnIndex == 1) {
                when (callInTurn) {
                    1 -> modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(
                                    ModelToolCall(
                                        "query-turn-one",
                                        ToolQueryToolSource.TOOL_NAME,
                                        """{"toolName":"plugin-turn-bound"}""",
                                    ),
                                ),
                            ),
                        )
                    }

                    2 -> {
                        assertTrue(modelRequest.tools.any { it.name == "plugin-turn-bound" })
                        modelResponse {
                            emit(
                                ModelResponsePart.Terminal(
                                    ModelFinishReason.TOOL_CALLS,
                                    listOf(ModelToolCall("call-turn-one", "plugin-turn-bound", "{}")),
                                ),
                            )
                        }
                    }

                    else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
                }
            } else {
                when (callInTurn) {
                    1 -> {
                        assertFalse(modelRequest.tools.any { it.name == "plugin-turn-bound" })
                        modelResponse {
                            emit(
                                ModelResponsePart.Terminal(
                                    ModelFinishReason.TOOL_CALLS,
                                    listOf(ModelToolCall("call-turn-two", "plugin-turn-bound", "{}")),
                                ),
                            )
                        }
                    }

                    else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
                }
            }
        }
        val agentRuntime = runtime(gateway)
        val baseRequest = request().copy(
            toolScope = ToolScope.MAIN_SESSION,
            inputMessage = inputMessage,
            turnInitiator = turnInitiator,
            toolRegistrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(installation))),
            toolAccessPolicy = policy,
        )

        val firstEvents = agentRuntime.run(baseRequest).toList()
        turnIndex = 2
        callInTurn = 0
        val secondEvents = agentRuntime.run(
            baseRequest.copy(
                executionId = "execution-2",
                attemptId = "attempt-2",
                turnSequence = 11,
                historyUpperBoundExclusive = 11,
            ),
        ).toList()

        assertEquals(1, executions)
        assertEquals(AgentTerminalStatus.COMPLETED, (firstEvents.last() as AgentEvent.Finished).status)
        assertEquals(AgentTerminalStatus.COMPLETED, (secondEvents.last() as AgentEvent.Finished).status)
        val secondTurnToolResults = gateway.requests.last().messages.filter { it.role == ModelRole.TOOL }
        assertTrue(secondTurnToolResults.any { result ->
            result.content.filterIsInstance<ModelContentPart.Text>().any { it.value.contains("ToolQuery is required") }
        })
    }

    @Test
    fun hardContextLimitRetriesTheCurrentModelRequestOnlyOnce() = runTest {
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> modelResponse {
                    emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("id-a", "alpha", "{}"))))
                }

                2 -> modelResponse { throw ModelRequestException.ContextLimit("too large") }
                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val toolOrder = mutableListOf<String>()
        val events = runtime(gateway, maxModelCalls = 3)
            .run(request(toolSources = listOf(RecordingTool("alpha", toolOrder))))
            .toList()

        assertEquals(3, gateway.requests.size)
        assertEquals(listOf("alpha"), toolOrder)
        assertEquals(
            gateway.requests[1].messages.filter { it.role == ModelRole.TOOL },
            gateway.requests[2].messages.filter { it.role == ModelRole.TOOL },
        )
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun stopDuringContextLimitCompactionPreventsTheModelRetry() = runTest {
        val summaryStarted = CompletableDeferred<Unit>()
        val releaseSummary = CompletableDeferred<Unit>()
        val normalRequests = mutableListOf<ModelRequest>()
        val summaryRequests = mutableListOf<ModelRequest>()
        val gateway = FakeGateway { _, modelRequest ->
            if (modelRequest.maxOutputTokens != null) {
                summaryRequests += modelRequest
                summaryStarted.complete(Unit)
                releaseSummary.await()
                ModelResponse("Earlier tool results are summarized.", ModelFinishReason.STOP)
            } else {
                normalRequests += modelRequest
                when (normalRequests.size) {
                    1 -> modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(ModelToolCall("id-alpha", "alpha", "{}")),
                            ),
                        )
                    }

                    2 -> modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(ModelToolCall("id-beta", "beta", "{}")),
                            ),
                        )
                    }

                    3 -> modelResponse { throw ModelRequestException.ContextLimit("server context limit") }
                    else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
                }
            }
        }
        val contextCompiler = ContextCompiler(
            historyReader = EmptyHistoryReader,
            summaryStore = EmptySummaryStore,
            modelGateway = gateway,
            budgetProvider = DefaultModelContextBudgetProvider(ContextBudget()),
        )
        val runtime = ReActAgentRuntime(
            modelGateway = gateway,
            contextCompiler = contextCompiler,
            historyReader = EmptyHistoryReader,
            turnTimeoutMillis = 20_000,
        )
        val executionRequest = request(
            toolSources = listOf(
                RecordingTool("alpha", mutableListOf(), "result:alpha " + "x".repeat(2_000)),
                RecordingTool("beta", mutableListOf()),
            ),
            replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(emptyList()) },
        )
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()
        assertTrue(summaryStarted.isCompleted)
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(controlRequest(executionRequest.executionKey, "stop-context-recovery", AgentControlAction.Stop)),
        )
        releaseSummary.complete(Unit)
        runCurrent()
        job.join()

        assertEquals(1, summaryRequests.size)
        assertEquals(3, normalRequests.size)
        assertEquals(AgentTerminalStatus.INTERRUPTED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun serverContextLimitCompactsOlderToolBatchesWhenLocalBudgetHasRoom() = runTest {
        val budget = ContextBudget()
        val toolOrder = mutableListOf<String>()
        val normalRequests = mutableListOf<ModelRequest>()
        val summaryRequests = mutableListOf<ModelRequest>()
        val gateway = FakeGateway { _, modelRequest ->
            if (modelRequest.maxOutputTokens != null) {
                summaryRequests += modelRequest
                modelResponse {
                    emit(ModelResponsePart.Text("Earlier alpha result is summarized."))
                    emit(ModelResponsePart.Terminal(ModelFinishReason.STOP))
                }
            } else {
                normalRequests += modelRequest
                when (normalRequests.size) {
                    1 -> modelResponse {
                        emit(ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("id-a", "alpha", "{}")),
                        ))
                    }

                    2 -> modelResponse {
                        emit(ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("id-b", "beta", "{}")),
                        ))
                    }

                    3 -> modelResponse { throw ModelRequestException.ContextLimit("server context limit") }
                    else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
                }
            }
        }
        val contextCompiler = ContextCompiler(
            historyReader = EmptyHistoryReader,
            summaryStore = EmptySummaryStore,
            modelGateway = gateway,
            budgetProvider = DefaultModelContextBudgetProvider(budget),
        )
        val runtime = ReActAgentRuntime(
            modelGateway = gateway,
            contextCompiler = contextCompiler,
            historyReader = EmptyHistoryReader,
            maxModelCalls = 4,
            turnTimeoutMillis = 20_000,
        )

        val events = runtime.run(
            request(
                toolSources = listOf(
                    RecordingTool("alpha", toolOrder, "result:alpha " + "x".repeat(2_000)),
                    RecordingTool("beta", toolOrder),
                ),
            ).copy(
                replySubmitter = com.elymbot.core.contract.ReplySubmitter {
                    com.elymbot.core.contract.ReplySubmissionResult.Accepted(emptyList())
                },
            ),
        ).toList()

        assertEquals(listOf("alpha", "beta"), toolOrder)
        assertEquals(4, normalRequests.size)
        assertEquals(1, summaryRequests.size)

        val rejectedRequest = normalRequests[2]
        val retryRequest = normalRequests[3]
        val localEstimate = ConservativeContextTokenCounter().estimate(rejectedRequest.messages, rejectedRequest.tools)
        assertTrue(localEstimate < budget.compressionTriggerTokens)
        assertTrue(localEstimate < budget.inputLimitTokens)

        val rejectedText = rejectedRequest.messages
            .flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }
        assertTrue(rejectedText.contains("result:alpha"))
        assertTrue(rejectedText.contains("result:beta"))
        assertFalse(rejectedText.contains("Earlier alpha result is summarized."))
        assertTrue(
            summaryRequests.single().messages.flatMap { it.content }
                .filterIsInstance<ModelContentPart.Text>()
                .any { it.value.contains("result:alpha") },
        )

        val retryText = retryRequest.messages
            .flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }
        assertTrue(retryText.contains("Earlier alpha result is summarized."))
        assertFalse(retryText.contains("result:alpha"))
        assertTrue(retryText.contains("result:beta"))
        assertEquals(listOf("id-b"), retryRequest.messages.flatMap { it.toolCalls }.map { it.callId })
        assertEquals(listOf("id-b"), retryRequest.messages.filter { it.role == ModelRole.TOOL }.map { it.toolCallId })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun thrownToolFailureIsReturnedAndModelCanContinue() = runTest {
        val gateway = FakeGateway { call, _ ->
            if (call == 1) modelResponse {
                emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("id-fail", "broken", "{}"))))
            } else modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
        }
        val broken = object : ToolSource {
            override val definition = agentTestTool("broken")
            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult = error("private source detail")
        }

        val events = runtime(gateway).run(request(toolSources = listOf(broken))).toList()
        val result = gateway.requests[1].messages.single { it.role == ModelRole.TOOL }

        assertEquals("id-fail", result.toolCallId)
        assertEquals("Tool execution failed.", (result.content.single() as ModelContentPart.Text).value)
        assertTrue(events.none { it is AgentEvent.AssistantFeedback })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun repeatedUnknownToolFailuresCorrectThenFuseToOneReplyOnlyCloseout() = runTest {
        val gateway = FakeGateway { call, modelRequest ->
            when (call) {
                4 -> assertTrue(
                    modelRequest.messages.flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                        .any { it.value.contains("Several tool calls have failed in a row") },
                )
                6 -> assertEquals(listOf("reply"), modelRequest.tools.map { it.name })
            }
            if (call == 6) {
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(
                                ModelToolCall(
                                    "final-reply",
                                    "reply",
                                    """{"messages":[{"text":"The operation could not be confirmed."}]}""",
                                ),
                            ),
                        ),
                    )
                }
            } else {
                val repeatedCall = ModelToolCall(
                    "failure-$call",
                    "uncertain-operation",
                    if (call % 2 == 0) "{ }" else "{   }",
                )
                val calls = if (call == 5) {
                    listOf(repeatedCall, ModelToolCall("unstarted-after-fuse", "uncertain-operation", "{}"))
                } else {
                    listOf(repeatedCall)
                }
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, calls)) }
            }
        }
        val executions = mutableListOf<String>()
        val uncertainOperation = object : ToolSource {
            override val definition = agentTestTool("uncertain-operation")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                executions += call.callId
                return ToolExecutionResult(call.callId, ToolResultStatus.FAILED, "The external result is unknown.")
            }
        }
        val input = request(
            toolSources = listOf(uncertainOperation),
            replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(listOf("final-delivery")) },
        )

        val events = runtime(gateway).run(input).toList()
        val finished = events.last() as AgentEvent.Finished
        val pairedToolIds = gateway.requests.last().messages
            .filter { it.role == ModelRole.TOOL }
            .mapNotNull { it.toolCallId }
            .toSet()

        assertEquals(listOf("failure-1"), executions)
        assertTrue(pairedToolIds.containsAll((1..5).map { "failure-$it" } + "unstarted-after-fuse"))
        assertEquals(AgentTerminalStatus.COMPLETED, finished.status)
        assertEquals(6, gateway.requests.size)
    }

    @Test
    fun repeatedToolQueryFailuresFuseToOneReplyOnlyCloseout() = runTest {
        val identity = ToolInstallationIdentity("query-fuse-plugin", "query-fuse-instance")
        val source = RecordingTool("query-fuse-target", mutableListOf())
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): Boolean = owner == ToolRegistrationOwner.Host || owner == ToolRegistrationOwner.Plugin(identity)

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision = if (canAdvertise(definition, owner, context)) {
                ToolAccessDecision.Allowed
            } else {
                ToolAccessDecision.Rejected(ToolAccessDenial.HOST_AUTHORITY_REQUIRED)
            }
        }
        val submissions = mutableListOf<ReplySubmission>()
        var replyCalls = 0
        val gateway = FakeGateway { call, modelRequest ->
            if (call == 4) {
                assertTrue(modelRequest.messages.flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                    .any { it.value.contains("Several tool calls have failed in a row") })
            }
            if (call == 6) {
                assertEquals(listOf("reply"), modelRequest.tools.map { it.name })
                assertTrue(modelRequest.messages.any { message ->
                    message.toolCallId == "query-after-fuse" &&
                        message.content.filterIsInstance<ModelContentPart.Text>()
                            .any { it.value.contains("closed after the repeated tool-failure stop threshold") }
                })
                replyCalls += 1
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(
                                ModelToolCall(
                                    "query-fuse-reply",
                                    "reply",
                                    """{"messages":[{"text":"Tool discovery could not be completed."}]}""",
                                ),
                            ),
                        ),
                    )
                }
            } else {
                assertTrue(modelRequest.tools.any { it.name == ToolQueryToolSource.TOOL_NAME })
                val queryCall = ModelToolCall(
                    if (call == 5) "query-failure-5" else "query-failure-$call",
                    ToolQueryToolSource.TOOL_NAME,
                    """{"unsupported":true}""",
                )
                val calls = if (call == 5) {
                    listOf(queryCall, ModelToolCall("query-after-fuse", ToolQueryToolSource.TOOL_NAME, "{}"))
                } else {
                    listOf(queryCall)
                }
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, calls)) }
            }
        }
        val input = request(
            replySubmitter = ReplySubmitter { submission ->
                submissions += submission
                ReplySubmissionResult.Accepted(listOf("query-fuse-delivery"))
            },
        ).copy(
            toolScope = ToolScope.MAIN_SESSION,
            toolRegistrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(identity))),
            toolAccessPolicy = policy,
        )

        val events = runtime(gateway, maxModelCalls = 12, maxToolCalls = 24).run(input).toList()
        val closeout = gateway.requests.last()
        val queryFailureResults = (1..5).map { callId ->
            closeout.messages.single { it.role == ModelRole.TOOL && it.toolCallId == "query-failure-$callId" }
        }

        assertTrue(queryFailureResults.all { message ->
            message.content.filterIsInstance<ModelContentPart.Text>()
                .any { it.value.contains("arguments contains an unsupported field") }
        })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
        assertEquals(6, gateway.requests.size)
        assertEquals(1, replyCalls)
        assertEquals(1, submissions.size)
    }

    @Test
    fun repeatedSuccessfulToolQueriesFuseAsNoProgressBeforeOneReplyCloseout() = runTest {
        val identity = ToolInstallationIdentity("query-stagnation-plugin", "query-stagnation-instance")
        val source = RecordingTool("query-stagnation-target", mutableListOf())
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): Boolean = owner == ToolRegistrationOwner.Host || owner == ToolRegistrationOwner.Plugin(identity)

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision = if (canAdvertise(definition, owner, context)) {
                ToolAccessDecision.Allowed
            } else {
                ToolAccessDecision.Rejected(ToolAccessDenial.HOST_AUTHORITY_REQUIRED)
            }
        }
        val submissions = mutableListOf<ReplySubmission>()
        var replyCalls = 0
        val gateway = FakeGateway { call, modelRequest ->
            if (call == 5) {
                assertTrue(modelRequest.messages.flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                    .any { it.value.contains("repeat a short cycle") })
            }
            if (call == 7) {
                assertEquals(listOf("reply"), modelRequest.tools.map { it.name })
                assertTrue(modelRequest.messages.flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                    .any { it.value.contains("single reserved final response step") })
                replyCalls += 1
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(
                                ModelToolCall(
                                    "query-stagnation-reply",
                                    "reply",
                                    """{"messages":[{"text":"The tool catalog did not change."}]}""",
                                ),
                            ),
                        ),
                    )
                }
            } else {
                assertTrue(modelRequest.tools.any { it.name == ToolQueryToolSource.TOOL_NAME })
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(
                                ModelToolCall(
                                    "query-no-progress-$call",
                                    ToolQueryToolSource.TOOL_NAME,
                                    "{}",
                                ),
                            ),
                        ),
                    )
                }
            }
        }
        val input = request(
            replySubmitter = ReplySubmitter { submission ->
                submissions += submission
                ReplySubmissionResult.Accepted(listOf("query-stagnation-delivery"))
            },
        ).copy(
            toolScope = ToolScope.MAIN_SESSION,
            toolRegistrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(identity))),
            toolAccessPolicy = policy,
        )

        val events = runtime(gateway, maxModelCalls = 12, maxToolCalls = 24).run(input).toList()
        val repeatedQueryResults = gateway.requests.drop(1).map { modelRequest ->
            modelRequest.messages.last { it.role == ModelRole.TOOL }
                .content.filterIsInstance<ModelContentPart.Text>()
                .single().value
        }

        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
        assertEquals(7, gateway.requests.size)
        assertEquals(6, repeatedQueryResults.size)
        assertEquals(1, repeatedQueryResults.distinct().size)
        assertTrue(repeatedQueryResults.all { it.contains("\"status\":\"available\"") })
        assertEquals(1, replyCalls)
        assertEquals(1, submissions.size)
    }

    @Test
    fun successBeforeFailureInOneBatchDoesNotEraseTheTrailingFailureStreak() = runTest {
        val gateway = FakeGateway { call, modelRequest ->
            when (call) {
                1 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(
                                ModelToolCall("progress-first", "progress", "{}"),
                                ModelToolCall("failure-last", "failure", "{}"),
                            ),
                        ),
                    )
                }
                2, 3 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("failure-$call", "failure", "{}")),
                        ),
                    )
                }
                else -> {
                    assertTrue(modelRequest.messages.flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                        .any { it.value.contains("Several tool calls have failed in a row") })
                    modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
                }
            }
        }
        val order = mutableListOf<String>()
        val sources = listOf(
            RecordingTool("progress", order, result = "new value"),
            StatusTool("failure", ToolResultStatus.FAILED, order),
        )

        val events = runtime(gateway).run(request(toolSources = sources)).toList()

        assertEquals(listOf("progress", "failure"), order)
        assertEquals(4, gateway.requests.size)
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun alternatingSuccessfulToolResultsFuseAfterThreeCorrectionsAndFiveRepeats() = runTest {
        val gateway = FakeGateway { call, modelRequest ->
            if (call == 6) {
                assertTrue(modelRequest.messages.flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                    .any { it.value.contains("repeat a short cycle") })
                assertTrue(modelRequest.tools.any { it.name == "alternating" })
            }
            if (call == 8) assertEquals(listOf("reply"), modelRequest.tools.map { it.name })
            if (call == 8) {
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(
                                ModelToolCall(
                                    "cycle-reply",
                                    "reply",
                                    """{"messages":[{"text":"The state was checked."}]}""",
                                ),
                            ),
                        ),
                    )
                }
            } else {
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("cycle-$call", "alternating", "{}")),
                        ),
                    )
                }
            }
        }
        var resultIndex = 0
        val tool = object : ToolSource {
            override val definition = agentTestTool("alternating")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                val result = if (resultIndex++ % 2 == 0) "state-A" else "state-B"
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, result)
            }
        }
        val input = request(
            toolSources = listOf(tool),
            replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(listOf("cycle-delivery")) },
        )

        val events = runtime(gateway).run(input).toList()

        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
        assertEquals(8, gateway.requests.size)
        assertEquals(7, resultIndex)
        (1..7).forEach { index ->
            assertTrue(
                gateway.requests[index].messages.filter { it.role == ModelRole.TOOL }
                    .any { it.toolCallId == "cycle-$index" },
            )
        }
    }

    @Test
    fun successfulNewToolResultResetsFailureCount() = runTest {
        val gateway = FakeGateway { call, _ ->
            val toolCall = when (call) {
                1 -> ModelToolCall("fail-a-1", "fail-a", "{}")
                2 -> ModelToolCall("fail-b-2", "fail-b", "{}")
                3 -> ModelToolCall("progress-3", "progress", "{}")
                4 -> ModelToolCall("fail-a-4", "fail-a", "{}")
                5 -> ModelToolCall("fail-b-5", "fail-b", "{}")
                else -> null
            }
            if (toolCall == null) {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            } else {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, listOf(toolCall))) }
            }
        }
        val failedNames = setOf("fail-a", "fail-b")
        val sources = (failedNames + "progress").map { name ->
            object : ToolSource {
                override val definition = agentTestTool(name)

                override suspend fun execute(
                    call: ModelToolCall,
                    context: ToolExecutionContext,
                    onProgress: suspend (ToolProgress) -> Unit,
                ): ToolExecutionResult = if (name == "progress") {
                    ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "new state confirmed")
                } else {
                    ToolExecutionResult(call.callId, ToolResultStatus.FAILED, "operation outcome unknown")
                }
            }
        }

        val events = runtime(gateway).run(request(toolSources = sources)).toList()

        assertEquals(6, gateway.requests.size)
        assertTrue(gateway.requests.none { request ->
            request.messages.flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                .any { it.value.contains("Several tool calls have failed in a row") }
        })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun longAggregateModelDelayWithProgressDoesNotTimeoutTheTurn() = runTest {
        val turnTimeoutMillis = 50L
        val delayPerModelStepMillis = 40L
        val gateway = FakeGateway { call, _ ->
            delay(delayPerModelStepMillis)
            when (call) {
                1, 2 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("progress-$call", "progress", "{}")),
                        ),
                    )
                }

                3 -> replyResponse()
                4 -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
                else -> error("Unexpected model request $call")
            }
        }
        val progressResults = mutableListOf<String>()
        val progressTool = object : ToolSource {
            override val definition = agentTestTool("progress")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                val result = "confirmed-state-${progressResults.size + 1}"
                progressResults += result
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, result)
            }
        }
        val acceptedReplies = mutableListOf<ReplySubmission>()

        val events = runtime(gateway, turnTimeoutMillis = turnTimeoutMillis).run(
            request(
                toolSources = listOf(progressTool),
                replySubmitter = ReplySubmitter { submission ->
                    acceptedReplies += submission
                    ReplySubmissionResult.Accepted(listOf("delayed-progress-reply"))
                },
            ),
        ).toList()

        assertTrue(testScheduler.currentTime >= delayPerModelStepMillis * 4)
        assertEquals(4, gateway.requests.size)
        assertEquals(listOf("confirmed-state-1", "confirmed-state-2"), progressResults)
        assertEquals(1, acceptedReplies.size)
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun unknownAndAppliedEffectsAreNotRetriedForEquivalentJsonArguments() = runTest {
        val gateway = FakeGateway { call, _ ->
            val requested = when (call) {
                1 -> ModelToolCall("unknown-first", "unknown-effect", """{"a":1,"b":2}""")
                2 -> ModelToolCall("unknown-repeat", "unknown-effect", """{ "b":2, "a":1 }""")
                3 -> ModelToolCall("applied-first", "applied-effect", """{"a":1,"b":2}""")
                4 -> ModelToolCall("applied-repeat", "applied-effect", """{ "b":2, "a":1 }""")
                else -> null
            }
            if (requested == null) {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            } else {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, listOf(requested))) }
            }
        }
        val executions = mutableListOf<String>()
        val sources = listOf(
            "unknown-effect" to ToolEffectCertainty.UNKNOWN,
            "applied-effect" to ToolEffectCertainty.APPLIED,
        ).map { (name, certainty) ->
            object : ToolSource {
                override val definition = ToolDefinition(
                    id = "test.$name",
                    name = name,
                    description = "Test operation",
                    parametersJsonSchema = """{"type":"object","properties":{"a":{"type":"integer"},"b":{"type":"integer"}},"required":["a","b"],"additionalProperties":false}""",
                    scopes = setOf(ToolScope.PERSONA_SESSION, ToolScope.MAIN_SESSION),
                )

                override suspend fun execute(
                    call: ModelToolCall,
                    context: ToolExecutionContext,
                    onProgress: suspend (ToolProgress) -> Unit,
                ): ToolExecutionResult {
                    executions += call.name
                    return ToolExecutionResult(call.callId, ToolResultStatus.FAILED, "operation result unavailable")
                        .withExecutionError(
                            ToolExecutionError(
                                code = ToolExecutionErrorCode.EXECUTION_FAILED,
                                retryDisposition = ToolRetryDisposition.VERIFY_BEFORE_RETRY,
                                effectCertainty = certainty,
                            ),
                        )
                }
            }
        }

        val events = runtime(gateway).run(request(toolSources = sources)).toList()
        val pairedToolIds = gateway.requests.last().messages.filter { it.role == ModelRole.TOOL }
            .mapNotNull { it.toolCallId }.toSet()

        assertEquals(listOf("unknown-effect", "applied-effect"), executions)
        assertTrue(pairedToolIds.containsAll(listOf("unknown-first", "unknown-repeat", "applied-first", "applied-repeat")))
        val unknownRepeatReceipt = events.filterIsInstance<AgentEvent.ToolProgress>()
            .single { it.callId == "unknown-repeat" && it.receipt != null }
            .receipt!!
        assertEquals(ToolResultStatus.REJECTED, unknownRepeatReceipt.status)
        assertEquals(ToolExecutionErrorCode.OPERATION_OUTCOME_UNKNOWN, unknownRepeatReceipt.errorCode)
        assertEquals(ToolRetryDisposition.DO_NOT_RETRY, unknownRepeatReceipt.retryDisposition)
        assertEquals(ToolEffectCertainty.UNKNOWN, unknownRepeatReceipt.effectCertainty)
        assertTrue(unknownRepeatReceipt.failureText.orEmpty().contains("verify the current state"))
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun runtimeBridgesBoundedProgressAndStructuredFailureReceipt() = runTest {
        val gateway = FakeGateway { call, _ ->
            if (call == 1) {
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("progress-call-1", "progress_receipt", "{}")),
                        ),
                    )
                }
            } else {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val progressSource = object : ToolSource {
            override val definition = agentTestTool("progress_receipt")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                onProgress(ToolProgress("Reading current data"))
                return ToolExecutionResult(
                    callId = call.callId,
                    status = ToolResultStatus.FAILED,
                    content = "Operation failed for password=tool-secret-value",
                ).withExecutionError(
                    ToolExecutionError(
                        code = ToolExecutionErrorCode.EXECUTION_FAILED,
                        retryDisposition = ToolRetryDisposition.VERIFY_BEFORE_RETRY,
                        effectCertainty = ToolEffectCertainty.UNKNOWN,
                    ),
                )
            }
        }

        val events = runtime(gateway).run(request(toolSources = listOf(progressSource))).toList()
        val toolEvents = events.filterIsInstance<AgentEvent.ToolProgress>()
        val progressEvent = toolEvents.single { it.progressText != null }
        val completionEvent = toolEvents.single { it.receipt != null }
        val receipt = completionEvent.receipt!!

        assertEquals("execution-1", progressEvent.executionId)
        assertEquals("attempt-1", progressEvent.attemptId)
        assertEquals("progress-call-1", progressEvent.callId)
        assertEquals("progress_receipt", progressEvent.toolName)
        assertEquals(0, progressEvent.toolStepOrdinal)
        assertEquals(0, progressEvent.toolCallOrdinal)
        assertTrue(progressEvent.active)
        assertEquals("Reading current data", progressEvent.progressText)
        assertFalse(progressEvent.toString().contains("Reading current data"))
        assertEquals(false, completionEvent.active)
        assertEquals("progress-call-1", completionEvent.callId)
        assertEquals(ToolResultStatus.FAILED, receipt.status)
        assertEquals(ToolExecutionErrorCode.EXECUTION_FAILED, receipt.errorCode)
        assertEquals(ToolRetryDisposition.VERIFY_BEFORE_RETRY, receipt.retryDisposition)
        assertEquals(ToolEffectCertainty.UNKNOWN, receipt.effectCertainty)
        assertFalse(receipt.failureText.orEmpty().contains("tool-secret-value"))
        assertTrue(receipt.failureText.orEmpty().contains("[redacted]"))
        assertTrue(receipt.failureText.orEmpty().length <= 240)
    }

    @Test
    fun storageFailurePreviewIsRemovedFromModelErrorAndToolReceipt() = runTest {
        val marker = "STORAGE_PREVIEW_SECRET_MARKER"
        var persistedContent: String? = null
        val failingStore = object : ToolResultStore {
            override suspend fun persist(sessionId: String, content: String): ToolResultReference {
                persistedContent = content
                throw ToolResultStoreException(ToolResultStoreErrorCode.STORAGE_UNAVAILABLE)
            }

            override suspend fun readPage(sessionId: String, ref: String, offset: Long, limitBytes: Int): ToolResultPage =
                error("No result was stored")
        }
        val gateway = FakeGateway { call, _ ->
            if (call == 1) {
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("large-result-call", "large_result", "{}")),
                        ),
                    )
                }
            } else {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val largeResultTool = object : ToolSource {
            override val definition = agentTestTool("large_result")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ) = ToolExecutionResult(
                callId = call.callId,
                status = ToolResultStatus.SUCCESS,
                content = "$marker ${"result ".repeat(2_000)}",
            )
        }

        val events = runtime(gateway).run(
            request(toolSources = listOf(largeResultTool)).copy(toolResultStore = failingStore),
        ).toList()
        val completion = events.filterIsInstance<AgentEvent.ToolProgress>()
            .single { it.callId == "large-result-call" && it.receipt != null }
        val receipt = completion.receipt!!
        val toolResultText = gateway.requests[1].messages
            .single { it.role == ModelRole.TOOL && it.toolCallId == "large-result-call" }
            .content.filterIsInstance<ModelContentPart.Text>()
            .single().value

        assertTrue(persistedContent.orEmpty().contains(marker))
        assertEquals(ToolResultStatus.SUCCESS, receipt.status)
        assertEquals(ToolExecutionErrorCode.RESULT_STORAGE_FAILED, receipt.errorCode)
        assertEquals(ToolRetryDisposition.VERIFY_BEFORE_RETRY, receipt.retryDisposition)
        assertEquals(ToolEffectCertainty.UNKNOWN, receipt.effectCertainty)
        assertFalse(toolResultText.contains(marker))
        assertFalse(receipt.failureText.orEmpty().contains(marker))
        assertFalse(completion.toString().contains(marker))
        assertTrue(toolResultText.contains("check its state before repeating it"))
        assertTrue(toolResultText.length <= 240)
    }

    @Test
    fun runtimeCallsEnforceConstPatternAndOneOfSchemas() = runTest {
        val calls = listOf(
            ModelToolCall("schema-const-valid", "schema_choice", """{"fixed":"only"}"""),
            ModelToolCall("schema-const-invalid", "schema_choice", """{"fixed":"wrong"}"""),
            ModelToolCall("schema-pattern-valid", "schema_choice", """{"code":"ABCD"}"""),
            ModelToolCall("schema-pattern-invalid", "schema_choice", """{"code":"lowercase"}"""),
            ModelToolCall("schema-oneof-valid", "schema_choice", """{"choice":"red"}"""),
            ModelToolCall("schema-oneof-invalid", "schema_choice", """{"choice":"green"}"""),
        )
        val gateway = FakeGateway { call, _ ->
            calls.getOrNull(call - 1)?.let { requested ->
                modelResponse {
                    emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, listOf(requested)))
                }
            } ?: modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
        }
        var executed = 0
        val source = object : ToolSource {
            override val definition = ToolDefinition(
                id = "schema-choice",
                name = "schema_choice",
                description = "schema validation test",
                parametersJsonSchema = """
                    {
                      "type":"object",
                      "properties":{
                        "fixed":{"const":"only"},
                        "code":{"type":"string","pattern":"^[A-Z]{2,5}$"},
                        "choice":{"oneOf":[{"const":"red"},{"const":"blue"}]}
                      },
                      "additionalProperties":false
                    }
                """.trimIndent(),
                scopes = setOf(ToolScope.PERSONA_SESSION, ToolScope.MAIN_SESSION),
            )

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                executed += 1
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "accepted")
            }
        }

        val events = runtime(gateway).run(request(toolSources = listOf(source))).toList()
        val receipts = events.filterIsInstance<AgentEvent.ToolProgress>()
            .mapNotNull { event -> event.receipt?.let { event.callId to it } }
            .toMap()
        val finalMessages = gateway.requests.last().messages.filter { it.role == ModelRole.TOOL }
        val invalidCalls = listOf("schema-const-invalid", "schema-pattern-invalid", "schema-oneof-invalid")

        assertEquals(3, executed)
        assertTrue(finalMessages.mapNotNull { it.toolCallId }.containsAll(invalidCalls))
        assertEquals(
            listOf(true, false),
            events.filterIsInstance<AgentEvent.ToolProgress>()
                .filter { it.callId == "schema-const-invalid" }
                .map { it.active },
        )
        invalidCalls.forEach { callId ->
            assertEquals(ToolResultStatus.REJECTED, receipts.getValue(callId).status)
            assertEquals(ToolExecutionErrorCode.INVALID_ARGUMENTS, receipts.getValue(callId).errorCode)
            assertEquals(ToolRetryDisposition.SAFE_TO_RETRY, receipts.getValue(callId).retryDisposition)
            assertEquals(ToolEffectCertainty.NO_EFFECT, receipts.getValue(callId).effectCertainty)
        }
        assertTrue(receipts.getValue("schema-const-invalid").failureText.orEmpty().contains("arguments.fixed"))
        assertTrue(receipts.getValue("schema-pattern-invalid").failureText.orEmpty().contains("arguments.code"))
        assertTrue(receipts.getValue("schema-oneof-invalid").failureText.orEmpty().contains("exactly one allowed schema"))
    }

    @Test
    fun acceptedSteeringResetsToolFailureAndShortCycleState() = runTest {
        lateinit var runtime: ReActAgentRuntime
        val key = AgentExecutionKey("session-1", "execution-1", "attempt-1", 10)
        var steerResult: AgentControlResult? = null
        val gateway = FakeGateway { call, modelRequest ->
            if (call == 3) {
                assertTrue(modelRequest.messages.filter { it.role == ModelRole.USER }
                    .flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                    .any { it.value.contains("Continue after the first errors.") })
            }
            if (call == 5) {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            } else {
                val toolName = if (call % 2 == 1) "fail-a" else "fail-b"
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("steer-failure-$call", toolName, "{}")),
                        ),
                    )
                }
            }
        }
        val sources = listOf("fail-a", "fail-b").map { name ->
            object : ToolSource {
                override val definition = agentTestTool(name)

                override suspend fun execute(
                    call: ModelToolCall,
                    context: ToolExecutionContext,
                    onProgress: suspend (ToolProgress) -> Unit,
                ): ToolExecutionResult {
                    if (call.callId == "steer-failure-2") {
                        steerResult = runtime.control(
                            controlRequest(
                                key,
                                "steer-after-two-failures",
                                AgentControlAction.Steer(controlMessage("Continue after the first errors.")),
                            ),
                        )
                    }
                    return ToolExecutionResult(call.callId, ToolResultStatus.FAILED, "operation outcome unknown")
                }
            }
        }
        runtime = runtime(gateway)

        val events = runtime.run(request(toolSources = sources)).toList()

        assertEquals(AgentControlResult.Accepted, steerResult)
        assertTrue(gateway.requests.none { request ->
            request.messages.flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                .any { it.value.contains("Several tool calls have failed in a row") }
        })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun steeringCancelsUnfinishedFailureCloseoutAndPreservesTheReservedFinalReply() = runTest {
        lateinit var runtime: ReActAgentRuntime
        val key = AgentExecutionKey("session-1", "execution-1", "attempt-1", 10)
        var steerResult: AgentControlResult? = null
        val submissions = mutableListOf<String>()
        val gateway = FakeGateway { call, modelRequest ->
            when (call) {
                1 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("prior-reply", "reply", """{"messages":[{"text":"Initial response."}]}""")),
                        ),
                    )
                }
                in 2..6 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("failure-$call", "failure-$call", "{}")),
                        ),
                    )
                }
                7 -> {
                    assertEquals(listOf("reply"), modelRequest.tools.map { it.name })
                    steerResult = runtime.control(
                        controlRequest(
                            key,
                            "steer-during-pending-closeout",
                            AgentControlAction.Steer(controlMessage("Check the state once more.")),
                        ),
                    )
                    awaitCancellation()
                }
                else -> {
                    assertEquals(listOf("reply"), modelRequest.tools.map { it.name })
                    assertTrue(modelRequest.messages.filter { it.role == ModelRole.USER }
                        .flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                        .any { it.value.contains("Check the state once more.") })
                    modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(ModelToolCall("final-reply", "reply", """{"messages":[{"text":"Final note."}]}""")),
                            ),
                        )
                    }
                }
            }
        }
        val failingSources = (2..6).map { index ->
            object : ToolSource {
                override val definition = agentTestTool("failure-$index")

                override suspend fun execute(
                    call: ModelToolCall,
                    context: ToolExecutionContext,
                    onProgress: suspend (ToolProgress) -> Unit,
                ): ToolExecutionResult = ToolExecutionResult(
                    call.callId,
                    ToolResultStatus.FAILED,
                    "The operation outcome is unknown.",
                )
            }
        }
        val submitter = ReplySubmitter { submission ->
            submissions += submission.messages.joinToString("|") { it.text }
            ReplySubmissionResult.Accepted(listOf("delivered-${submission.context.toolCallId}"))
        }
        runtime = runtime(gateway)

        val events = runtime.run(request(toolSources = failingSources, replySubmitter = submitter)).toList()

        assertEquals(AgentControlResult.Accepted, steerResult)
        assertEquals(8, gateway.requests.size)
        assertEquals(listOf("Initial response.", "Final note."), submissions)
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun pauseThenSteerAfterCloseoutModelResponseDoesNotConsumeUnsentReply() = runTest {
        lateinit var runtime: ReActAgentRuntime
        val key = AgentExecutionKey("session-1", "execution-1", "attempt-1", 10)
        val closeoutResponseReturned = CompletableDeferred<Unit>()
        var pauseResult: AgentControlResult? = null
        val submissions = mutableListOf<String>()
        val gateway = FakeGateway { call, modelRequest ->
            when (call) {
                1 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("prior-reply", "reply", """{"messages":[{"text":"Initial response."}]}""")),
                        ),
                    )
                }
                in 2..6 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("failure-$call", "failure-$call", "{}")),
                        ),
                    )
                }
                7 -> {
                    assertEquals(listOf("reply"), modelRequest.tools.map { it.name })
                    closeoutResponseReturned.complete(Unit)
                    replyResponse().also { }
                }
                else -> {
                    assertEquals(listOf("reply"), modelRequest.tools.map { it.name })
                    modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(ModelToolCall("final-reply", "reply", """{"messages":[{"text":"Final after steering."}]}""")),
                            ),
                        )
                    }
                }
            }
        }
        val failingSources = (2..6).map { index ->
            object : ToolSource {
                override val definition = agentTestTool("failure-$index")

                override suspend fun execute(
                    call: ModelToolCall,
                    context: ToolExecutionContext,
                    onProgress: suspend (ToolProgress) -> Unit,
                ): ToolExecutionResult = ToolExecutionResult(
                    call.callId,
                    ToolResultStatus.FAILED,
                    "The operation outcome is unknown.",
                )
            }
        }
        val submitter = ReplySubmitter { submission ->
            submissions += submission.messages.joinToString("|") { it.text }
            ReplySubmissionResult.Accepted(listOf("delivered-${submission.context.toolCallId}"))
        }
        runtime = runtime(gateway)
        val events = mutableListOf<AgentEvent>()
        val runJob = launch { runtime.run(request(toolSources = failingSources, replySubmitter = submitter)).collect(events::add) }
        val pauseJob = launch {
            closeoutResponseReturned.await()
            pauseResult = runtime.control(
                controlRequest(key, "pause-after-closeout-response", AgentControlAction.Pause),
            )
        }

        runCurrent()
        assertTrue(closeoutResponseReturned.isCompleted)
        assertEquals(AgentControlResult.Accepted, pauseResult)
        assertTrue(events.filterIsInstance<AgentEvent.Snapshot>().any { it.value.phase == AgentExecutionPhase.PAUSED })
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(
                    key,
                    "steer-after-closeout-pause",
                    AgentControlAction.Steer(controlMessage("Check once more before replying.")),
                ),
            ),
        )
        runJob.join()
        pauseJob.join()

        assertEquals(listOf("Initial response.", "Final after steering."), submissions)
        assertEquals(8, gateway.requests.size)
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun pauseThenSteerAtFinalReplyProgressSnapshotPreservesLastToolSlot() = runTest {
        lateinit var runtime: ReActAgentRuntime
        val key = AgentExecutionKey("session-1", "execution-1", "attempt-1", 10)
        val closeoutResponseReturned = CompletableDeferred<Unit>()
        var pauseResult: AgentControlResult? = null
        var steerResult: AgentControlResult? = null
        var controlQueued = false
        val submissions = mutableListOf<String>()
        val gateway = FakeGateway { call, modelRequest ->
            when (call) {
                1 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("prior-reply", "reply", """{"messages":[{"text":"Initial response."}]}""")),
                        ),
                    )
                }
                in 2..6 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("failure-$call", "failure-$call", "{}")),
                        ),
                    )
                }
                7 -> {
                    assertEquals(listOf("reply"), modelRequest.tools.map { it.name })
                    closeoutResponseReturned.complete(Unit)
                    replyResponse()
                }
                else -> {
                    assertEquals(listOf("reply"), modelRequest.tools.map { it.name })
                    val closedCall = modelRequest.messages.last { message ->
                        message.role == ModelRole.ASSISTANT && message.toolCalls.any { it.callId == "reply-after-control" }
                    }
                    assertEquals(1, closedCall.toolCalls.size)
                    assertTrue(modelRequest.messages.filter { it.role == ModelRole.TOOL }
                        .any { result -> result.toolCallId == "reply-after-control" &&
                            result.content.filterIsInstance<ModelContentPart.Text>().any { it.value.contains("steered") }
                        })
                    modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(ModelToolCall("final-reply", "reply", """{"messages":[{"text":"Final after steering."}]}""")),
                            ),
                        )
                    }
                }
            }
        }
        val failingSources = (2..6).map { index ->
            object : ToolSource {
                override val definition = agentTestTool("failure-$index")

                override suspend fun execute(
                    call: ModelToolCall,
                    context: ToolExecutionContext,
                    onProgress: suspend (ToolProgress) -> Unit,
                ): ToolExecutionResult = ToolExecutionResult(
                    call.callId,
                    ToolResultStatus.FAILED,
                    "The operation outcome is unknown.",
                )
            }
        }
        val submitter = ReplySubmitter { submission ->
            submissions += submission.messages.joinToString("|") { it.text }
            ReplySubmissionResult.Accepted(listOf("delivered-${submission.context.toolCallId}"))
        }
        runtime = runtime(gateway, maxToolCalls = 7)
        val events = mutableListOf<AgentEvent>()
        val runJob = launch {
            runtime.run(request(toolSources = failingSources, replySubmitter = submitter)).collect { event ->
                events += event
                if (!controlQueued && event is AgentEvent.Snapshot &&
                    event.value.modelCallCount == 7 && event.value.toolCallCount == 6 &&
                    !event.value.activeToolCall && closeoutResponseReturned.isCompleted
                ) {
                    controlQueued = true
                    pauseResult = runtime.control(
                        controlRequest(key, "pause-on-final-reply-boundary", AgentControlAction.Pause),
                    )
                } else if (controlQueued && pauseResult == AgentControlResult.Accepted &&
                    event is AgentEvent.Snapshot && event.value.phase == AgentExecutionPhase.PAUSED
                ) {
                    steerResult = runtime.control(
                        controlRequest(
                            key,
                            "steer-on-final-reply-boundary",
                            AgentControlAction.Steer(controlMessage("Check once more before replying.")),
                        ),
                    )
                }
            }
        }

        runJob.join()

        assertTrue(controlQueued)
        assertEquals(AgentControlResult.Accepted, pauseResult)
        assertEquals(AgentControlResult.Accepted, steerResult)
        assertEquals(8, gateway.requests.size)
        assertEquals(listOf("Initial response.", "Final after steering."), submissions)
        assertEquals(7, events.filterIsInstance<AgentEvent.Snapshot>().maxOf { it.value.toolCallCount })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun contextRecoveryCloseoutChecksPauseAndSteerAfterModelResponseWithoutExceedingBudget() = runTest {
        lateinit var runtime: ReActAgentRuntime
        val key = AgentExecutionKey("session-1", "execution-1", "attempt-1", 10)
        val closeoutResponseReturned = CompletableDeferred<Unit>()
        var pauseResult: AgentControlResult? = null
        var replySubmissions = 0
        val gateway = FakeGateway { call, modelRequest ->
            when (call) {
                1 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("before-limit", "alpha", "{}")),
                        ),
                    )
                }
                2 -> modelResponse { throw ModelRequestException.ContextLimit("too large") }
                else -> {
                    assertEquals(listOf("reply"), modelRequest.tools.map { it.name })
                    closeoutResponseReturned.complete(Unit)
                    modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(ModelToolCall("unsent-recovery-reply", "reply", """{"messages":[{"text":"Not sent."}]}""")),
                            ),
                        )
                    }
                }
            }
        }
        val submitter = ReplySubmitter {
            replySubmissions += 1
            ReplySubmissionResult.Accepted(listOf("unexpected-delivery"))
        }
        runtime = runtime(gateway, maxModelCalls = 3)
        val events = mutableListOf<AgentEvent>()
        val runJob = launch {
            runtime.run(request(toolSources = listOf(RecordingTool("alpha", mutableListOf())), replySubmitter = submitter))
                .collect(events::add)
        }
        val pauseJob = launch {
            closeoutResponseReturned.await()
            pauseResult = runtime.control(
                controlRequest(key, "pause-recovery-closeout", AgentControlAction.Pause),
            )
        }

        runCurrent()
        assertTrue(closeoutResponseReturned.isCompleted)
        assertEquals(AgentControlResult.Accepted, pauseResult)
        assertTrue(events.filterIsInstance<AgentEvent.Snapshot>().any { it.value.phase == AgentExecutionPhase.PAUSED })
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(
                    key,
                    "steer-recovery-closeout",
                    AgentControlAction.Steer(controlMessage("Do not send the stale recovery answer.")),
                ),
            ),
        )
        runJob.join()
        pauseJob.join()

        val finished = events.last() as AgentEvent.Finished
        assertEquals(3, gateway.requests.size)
        assertEquals(0, replySubmissions)
        assertEquals(AgentTerminalStatus.FAILED, finished.status)
        assertEquals(AgentFailureKind.EXECUTION_LIMIT, finished.failure?.kind)
    }

    @Test
    fun plainTextCloseoutAfterEarlierReplyIsSubmittedAsFinalExplanation() = runTest {
        val submissions = mutableListOf<String>()
        val gateway = FakeGateway { call, modelRequest ->
            if (call == 1) {
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("prior-reply", "reply", """{"messages":[{"text":"Initial response."}]}""")),
                        ),
                    )
                }
            } else if (call in 2..6) {
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("failure-$call", "failure-$call", "{}")),
                        ),
                    )
                }
            } else {
                assertEquals(listOf("reply"), modelRequest.tools.map { it.name })
                modelResponse {
                    emit(ModelResponsePart.Text("The tool outcome could not be confirmed."))
                    emit(ModelResponsePart.Terminal(ModelFinishReason.STOP))
                }
            }
        }
        val failingSources = (2..6).map { index ->
            object : ToolSource {
                override val definition = agentTestTool("failure-$index")

                override suspend fun execute(
                    call: ModelToolCall,
                    context: ToolExecutionContext,
                    onProgress: suspend (ToolProgress) -> Unit,
                ): ToolExecutionResult = ToolExecutionResult(
                    call.callId,
                    ToolResultStatus.FAILED,
                    "The operation outcome is unknown.",
                )
            }
        }
        val submitter = ReplySubmitter { submission ->
            submissions += submission.messages.joinToString("|") { it.text }
            ReplySubmissionResult.Accepted(listOf("delivered-${submission.context.toolCallId}"))
        }

        val events = runtime(gateway).run(request(toolSources = failingSources, replySubmitter = submitter)).toList()

        assertEquals(listOf("Initial response.", "The tool outcome could not be confirmed."), submissions)
        assertEquals(7, gateway.requests.size)
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun nonCloseoutStopTextAfterEarlierReplyExplainsTrailingFailure() = runTest {
        val submissions = mutableListOf<String>()
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> replyResponse()
                2 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("failed-after-reply", "failed-after-reply", "{}")),
                        ),
                    )
                }
                else -> modelResponse {
                    emit(ModelResponsePart.Text("The operation outcome is still unknown."))
                    emit(ModelResponsePart.Terminal(ModelFinishReason.STOP))
                }
            }
        }
        val failingTool = object : ToolSource {
            override val definition = agentTestTool("failed-after-reply")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult = ToolExecutionResult(
                call.callId,
                ToolResultStatus.FAILED,
                "The operation outcome is unknown.",
            )
        }
        val submitter = ReplySubmitter { submission ->
            submissions += submission.messages.joinToString("|") { it.text }
            ReplySubmissionResult.Accepted(listOf("delivered-${submission.context.toolCallId}"))
        }

        val events = runtime(gateway).run(request(toolSources = listOf(failingTool), replySubmitter = submitter)).toList()

        assertEquals(listOf("Thanks, continuing.", "The operation outcome is still unknown."), submissions)
        assertEquals(3, gateway.requests.size)
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun invalidToolInBudgetTriggeredCloseoutPreservesToolLimitFailure() = runTest {
        val gateway = FakeGateway { call, _ ->
            val name = if (call == 1) "ordinary" else "not-reply"
            modelResponse {
                emit(
                    ModelResponsePart.Terminal(
                        ModelFinishReason.TOOL_CALLS,
                        listOf(ModelToolCall("tool-$call", name, "{}")),
                    ),
                )
            }
        }
        val order = mutableListOf<String>()

        val events = runtime(gateway, maxModelCalls = 3, maxToolCalls = 2)
            .run(request(toolSources = listOf(RecordingTool("ordinary", order))))
            .toList()

        val finished = events.last() as AgentEvent.Finished
        assertEquals(listOf("ordinary"), order)
        assertEquals(2, gateway.requests.size)
        assertEquals(AgentTerminalStatus.FAILED, finished.status)
        assertEquals(AgentFailureKind.TOOL_LIMIT, finished.failure?.kind)
    }

    @Test
    fun acceptedStopAtRepeatedFailureFusePreventsReservedCloseout() = runTest {
        lateinit var runtime: ReActAgentRuntime
        val key = AgentExecutionKey("session-1", "execution-1", "attempt-1", 10)
        var stopResult: AgentControlResult? = null
        val executions = mutableListOf<String>()
        val names = (1..5).map { "failing-$it" }
        val sources = names.map { name ->
            object : ToolSource {
                override val definition = agentTestTool(name)

                override suspend fun execute(
                    call: ModelToolCall,
                    context: ToolExecutionContext,
                    onProgress: suspend (ToolProgress) -> Unit,
                ): ToolExecutionResult {
                    executions += call.callId
                    if (name == "failing-5") {
                        stopResult = runtime.control(
                            controlRequest(key, "stop-on-fuse", AgentControlAction.Stop),
                        )
                    }
                    return ToolExecutionResult(call.callId, ToolResultStatus.FAILED, "operation outcome unknown")
                }
            }
        }
        val gateway = FakeGateway { call, _ ->
            val toolCall = ModelToolCall("failure-$call", names[call - 1], "{}")
            val calls = if (call == 5) {
                listOf(toolCall, ModelToolCall("never-started", "failing-1", "{}"))
            } else {
                listOf(toolCall)
            }
            modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, calls)) }
        }
        runtime = runtime(gateway)

        val events = runtime.run(request(toolSources = sources)).toList()

        assertEquals(AgentControlResult.Accepted, stopResult)
        assertEquals((1..5).map { "failure-$it" }, executions)
        assertEquals(5, gateway.requests.size)
        assertEquals(AgentTerminalStatus.INTERRUPTED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun singleModelAndToolBudgetStillAllowsOneNormalOperation() = runTest {
        val gateway = FakeGateway { call, _ ->
            if (call == 1) {
                modelResponse {
                    emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("normal-step", "normal", "{}"))))
                }
            } else {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val order = mutableListOf<String>()

        val events = runtime(gateway, maxModelCalls = 2, maxToolCalls = 1)
            .run(request(toolSources = listOf(RecordingTool("normal", order))))
            .toList()

        assertEquals(listOf("normal"), order)
        assertEquals(2, gateway.requests.size)
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun toolLimitStopsBeforeExecutingExcessCalls() = runTest {
        val gateway = FakeGateway { _, _ ->
            modelResponse {
                emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("id-a", "alpha", "{}"))))
            }
        }
        val order = mutableListOf<String>()

        val events = runtime(gateway, maxToolCalls = 0)
            .run(request(toolSources = listOf(RecordingTool("alpha", order))))
            .toList()
        val finish = events.last() as AgentEvent.Finished

        assertTrue(order.isEmpty())
        assertEquals(1, gateway.requests.size)
        assertEquals(AgentFailureKind.TOOL_LIMIT, finish.failure!!.kind)
    }

    @Test
    fun visionFallbackDescribesImageThenSendsTextToPrimary() = runTest {
        val gateway = FakeGateway { call, _ ->
            if (call == 1) modelResponse {
                emit(ModelResponsePart.Text("A blue boat on a lake."))
                emit(ModelResponsePart.Terminal(ModelFinishReason.STOP))
            } else modelResponse {
                emit(ModelResponsePart.Terminal(ModelFinishReason.STOP))
            }
        }
        val input = request().copy(
            primaryModel = selection("model-1", CapabilityStatus.UNSUPPORTED),
            visionModel = selection("vision", CapabilityStatus.SUPPORTED),
            currentInput = ModelMessage(
                ModelRole.USER,
                listOf(
                    ModelContentPart.Text("What is in this picture?"),
                    ModelContentPart.Image(byteArrayOf(1, 2, 3), "image/png"),
                ),
            ),
        )

        val events = runtime(gateway).run(input).toList()
        val visionRequest = gateway.requests[0]
        val primaryRequest = gateway.requests[1]
        val primaryUserText = primaryRequest.messages.last().content.filterIsInstance<ModelContentPart.Text>().joinToString { it.value }

        assertEquals("vision", visionRequest.model.modelId)
        assertTrue(visionRequest.messages.flatMap { it.content }.any { it is ModelContentPart.Image })
        assertEquals("model-1", primaryRequest.model.modelId)
        assertFalse(primaryRequest.messages.flatMap { it.content }.any { it is ModelContentPart.Image })
        assertTrue(primaryUserText.contains("What is in this picture?"))
        assertTrue(primaryUserText.contains("A blue boat on a lake."))
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun visionFallbackPreservesImagePositionsAndDoesNotCombineFrames() = runTest {
        val gateway = FakeGateway { _, modelRequest ->
            if (modelRequest.model.modelId == "vision") {
                val image = modelRequest.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Image>().single()
                ModelResponse("frame-${image.bytes.single()}", ModelFinishReason.STOP)
            } else ModelResponse("", ModelFinishReason.STOP)
        }
        val input = request().copy(
            primaryModel = selection("primary", CapabilityStatus.UNSUPPORTED),
            visionModel = selection("vision", CapabilityStatus.SUPPORTED),
            currentInput = ModelMessage(ModelRole.USER, listOf(
                ModelContentPart.Image(byteArrayOf(1), "image/png"),
                ModelContentPart.Text("at 00:10"),
                ModelContentPart.Image(byteArrayOf(2), "image/png"),
                ModelContentPart.Text("at 00:20"),
                ModelContentPart.Image(byteArrayOf(3), "image/png"),
            )),
        )
        runtime(gateway).run(input).toList()
        assertEquals(listOf("vision", "vision", "vision", "primary"), gateway.requests.map { it.model.modelId })
        val content = gateway.requests.last().messages.last().content.filterIsInstance<ModelContentPart.Text>().joinToString("") { it.value }
        val markers = listOf("frame-1", "at 00:10", "frame-2", "at 00:20", "frame-3").map { content.indexOf(it) }
        assertTrue(markers.all { it >= 0 })
        assertEquals(markers.sorted(), markers)
        assertTrue(content.contains("Image 2 description:"))
        assertFalse(gateway.requests.last().messages.flatMap { it.content }.any { it is ModelContentPart.Image })
    }

    @Test
    fun visionFallbackRechecksAccessBeforeSendingTheNextImage() = runTest {
        var access: AgentContextAccess = AgentContextAccess.Full
        val gateway = FakeGateway { _, _ ->
            access = AgentContextAccess.Public("other", "rev", ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("safe"))))
            ModelResponse("first image", ModelFinishReason.STOP)
        }
        val input = request().copy(
            primaryModel = selection("primary", CapabilityStatus.UNSUPPORTED),
            visionModel = selection("vision", CapabilityStatus.SUPPORTED),
            contextAccessProvider = AgentContextAccessProvider { access },
            currentInput = ModelMessage(ModelRole.USER, listOf(
                ModelContentPart.Image(byteArrayOf(1), "image/png"),
                ModelContentPart.Image(byteArrayOf(2), "image/png"),
            )),
        )
        val events = runtime(gateway).run(input).toList()
        assertEquals(listOf("vision"), gateway.requests.map { it.model.modelId })
        assertEquals(AgentTerminalStatus.FAILED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun mediaOptionLookupCannotHideAChangedContextAuthority() = runTest {
        var access: AgentContextAccess = AgentContextAccess.Full
        val host = object : com.elymbot.core.contract.MediaReplySubmitter {
            override suspend fun availableMedia(key: AgentExecutionKey): List<com.elymbot.core.contract.ReplyMediaOption> {
                access = AgentContextAccess.Public("other", "rev", ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("safe"))))
                error("lookup unavailable")
            }
            override suspend fun submitMedia(submission: com.elymbot.core.contract.MediaReplySubmission): ReplySubmissionResult =
                error("Unexpected media submission")
            override suspend fun submit(submission: ReplySubmission): ReplySubmissionResult = error("Unexpected text submission")
        }
        val gateway = FakeGateway { _, _ -> error("Changed authority must not call a model") }
        val events = runtime(gateway).run(request().copy(
            replySubmitter = host,
            contextAccessProvider = AgentContextAccessProvider { access },
        )).toList()
        assertTrue(gateway.requests.isEmpty())
        assertEquals(AgentTerminalStatus.FAILED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun historyImageIsReauthorizedAndDeliveredAfterTheToolBatch() = runTest {
        val reader = TestHistoryImageReader()
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(
                    ModelToolCall("image", "HistoryRead", """{"imageLocator":"opaque_1"}"""),
                    ModelToolCall("history", "HistoryRead", "{}"),
                ))
                2 -> replyResponse()
                else -> ModelResponse("", ModelFinishReason.STOP)
            }
        }
        runtime(gateway, historyReader = reader).run(request()).toList()
        val messages = gateway.requests[1].messages
        val imageIndex = messages.indexOfFirst { message -> message.content.any { it is ModelContentPart.Image } }
        assertTrue(imageIndex > 0)
        assertEquals(ModelRole.USER, messages[imageIndex].role)
        assertEquals(ModelRole.TOOL, messages[imageIndex - 1].role)
        assertEquals(2, messages.take(imageIndex).count { it.role == ModelRole.TOOL })
        assertTrue(reader.requests.size >= 2)
        assertTrue(reader.requests.all { it.executionKey == request().executionKey && it.historyUpperBoundExclusive == 10L })
        assertFalse(messages.filter { it.role == ModelRole.TOOL }.any { message -> message.content.any { it is ModelContentPart.Image } })
    }

    @Test
    fun pluginImagesAreProjectedOnlyForTheAuthorizedInvocation() = runTest {
        for (disposition in listOf(ImageDisposition.ALLOW, ImageDisposition.REVOKE, ImageDisposition.POLICY_FAILURE)) {
            val identity = ToolInstallationIdentity("reader", "install")
            var active = true
            var reads = 0
            var authorizationsAfterRead = 0
            val source = object : ToolResultImageSource {
                override val definition = ToolDefinition("reader.post", "ReadPost", "Read a post",
                    """{"type":"object","properties":{},"additionalProperties":false}""", setOf(ToolScope.PERSONA_SESSION))
                override fun isReadOnly(call: ModelToolCall) = true
                override suspend fun execute(call: ModelToolCall, context: ToolExecutionContext, onProgress: suspend (ToolProgress) -> Unit): ToolExecutionResult {
                    assertEquals(identity, context.installationIdentity)
                    if (disposition == ImageDisposition.REVOKE) active = false
                    return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "post body")
                }
                override suspend fun readToolImages(call: ModelToolCall, context: ToolExecutionContext): List<ModelContentPart.Image> {
                    reads++
                    assertEquals("read", call.callId)
                    assertEquals("execution-1", context.executionId)
                    assertEquals(identity, context.installationIdentity)
                    return (1..6).map { ModelContentPart.Image(byteArrayOf(it.toByte()), "image/png") }
                }
            }
            val policy = object : ToolAccessPolicy {
                override fun canAdvertise(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) =
                    owner == ToolRegistrationOwner.Host || active && owner == ToolRegistrationOwner.Plugin(identity)

                override suspend fun authorize(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext): ToolAccessDecision {
                    if (owner == ToolRegistrationOwner.Plugin(identity) && reads > 0 &&
                        ++authorizationsAfterRead == 2 && disposition == ImageDisposition.POLICY_FAILURE
                    ) error("Image authorization unavailable")
                    return if (canAdvertise(definition, owner, context)) ToolAccessDecision.Allowed
                    else ToolAccessDecision.Rejected(ToolAccessDenial.INSTALLATION_INACTIVE)
                }
            }
            val gateway = FakeGateway { call, _ ->
                when (call) {
                    1 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("query", "ToolQuery", """{"toolName":"ReadPost"}""")))
                    2 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("read", "ReadPost", "{}")))
                    3 -> replyResponse()
                    else -> ModelResponse("", ModelFinishReason.STOP)
                }
            }
            val events = runtime(gateway).run(request(
                replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(listOf("image-reply")) },
            ).copy(
                toolRegistrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(identity))), toolAccessPolicy = policy,
            )).toList()
            assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
            val messages = gateway.requests[2].messages
            assertTrue(messages.any { it.role == ModelRole.TOOL && it.content == listOf(ModelContentPart.Text("post body")) })
            val images = messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Image>()
            assertEquals(if (disposition == ImageDisposition.ALLOW) 4 else 0, images.size)
            assertEquals(if (disposition == ImageDisposition.REVOKE) 0 else 1, reads)
            assertFalse(messages.filter { it.role == ModelRole.TOOL }.any { m -> m.content.any { it is ModelContentPart.Image } })
            if (disposition == ImageDisposition.ALLOW) {
                val index = messages.indexOfFirst { m -> m.content.any { it is ModelContentPart.Image } }
                assertEquals(ModelRole.USER, messages[index].role)
                assertEquals(ModelRole.TOOL, messages[index - 1].role)
            }
        }
    }

    private enum class ImageDisposition { ALLOW, REVOKE, POLICY_FAILURE }

    @Test
    fun imageFreeToolCallsKeepEarlierAttachmentsAndProduceNoImageWarning() = runTest {
        val identity = ToolInstallationIdentity("reader", "install")
        val calls = (1..6).map { ModelToolCall("read-$it", "ReadPost", """{"post":$it}""") }
        val valid = calls[0].callId
        val malformed = calls[1].callId
        val inspected = mutableListOf<String>()
        val read = mutableListOf<String>()
        val source = object : ToolResultImageSource {
            override val definition = ToolDefinition("reader.post", "ReadPost", "Read a post",
                """{"type":"object","properties":{"post":{"type":"integer"}},"required":["post"],"additionalProperties":false}""",
                setOf(ToolScope.PERSONA_SESSION))

            override fun isReadOnly(call: ModelToolCall) = true

            override suspend fun execute(call: ModelToolCall, context: ToolExecutionContext, onProgress: suspend (ToolProgress) -> Unit) =
                ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "post body")

            override fun hasToolImages(call: ModelToolCall, context: ToolExecutionContext): Boolean {
                assertEquals(identity, context.installationIdentity)
                inspected += call.callId
                return call.callId == valid || call.callId == malformed
            }

            override suspend fun readToolImages(call: ModelToolCall, context: ToolExecutionContext): List<ModelContentPart.Image> {
                read += call.callId
                return when (call.callId) {
                    valid -> listOf(ModelContentPart.Image(byteArrayOf(1), "image/png"))
                    malformed -> listOf(ModelContentPart.Image(byteArrayOf(2), "unknown/bad"))
                    else -> emptyList()
                }
            }
        }
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) = true
            override suspend fun authorize(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) =
                ToolAccessDecision.Allowed
        }
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("query", "ToolQuery", """{"toolName":"ReadPost"}""")))
                2 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, calls)
                3 -> replyResponse()
                else -> ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val events = runtime(gateway).run(request(
            replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(listOf("image-reply")) },
        ).copy(
            toolRegistrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(identity))),
            toolAccessPolicy = policy,
        )).toList()

        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
        assertEquals(calls.map { it.callId }, inspected)
        assertEquals(listOf(valid, malformed), read)
        val messages = gateway.requests[2].messages
        val attachments = messages.filter { it.role == ModelRole.USER }.flatMap { it.content }
        assertEquals(1.toByte(), attachments.filterIsInstance<ModelContentPart.Image>().single().bytes.single())
        assertEquals(1, attachments.count { it is ModelContentPart.Text && it.value.startsWith("Image unavailable") })
        assertEquals(6, messages.count { it.role == ModelRole.TOOL && it.content == listOf(ModelContentPart.Text("post body")) })
    }

    @Test
    fun existingMaterialImageProjectionStillUsesTheHostReader() = runTest {
        val locator = "a".repeat(64) + "-0"
        var imageReads = 0
        val reader = object : com.elymbot.core.contract.MaterialFileImageReader {
            override suspend fun execute(context: ToolExecutionContext, request: com.elymbot.core.contract.MaterialFileRequest) =
                com.elymbot.core.contract.MaterialFileResult(com.elymbot.core.contract.MaterialFileStatus.SUCCESS,
                    kotlinx.serialization.json.buildJsonObject { put("imageLocator", kotlinx.serialization.json.JsonPrimitive(locator)) })
            override suspend fun readMaterialImage(context: ToolExecutionContext, request: com.elymbot.core.contract.MaterialFileRequest.Read, locator: String): ModelContentPart.Image {
                imageReads++
                assertEquals(listOf("photo.png"), request.path)
                return ModelContentPart.Image(byteArrayOf(9), "image/png")
            }
        }
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("material", "MaterialRead", """{"path":"photo.png"}""")))
                2 -> {
                    assertEquals(1, imageReads)
                    replyResponse()
                }
                else -> ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val source = com.elymbot.core.tool.MaterialFileToolSource(com.elymbot.core.tool.MaterialFileToolKind.READ, reader)
        val events = runtime(gateway).run(request(
            replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(listOf("material-reply")) },
        ).copy(toolRegistrations = listOf(ToolRegistration(source)))).toList()
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
        assertEquals(9.toByte(), gateway.requests[1].messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Image>().single().bytes.single())
    }

    @Test
    fun laterFinalAuthorizationRevokesEarlierImagesAndDescriptionsBeforeModelDelivery() = runTest {
        for (fallback in listOf(false, true)) {
            var firstActive = true
            var secondRead = false
            var firstRechecked = false
            var revokedDuringFinalAuthorization = false
            fun source(name: String, marker: Byte, second: Boolean) = object : ToolResultImageSource {
                override val definition = ToolDefinition("reader.$name", name, "Read a post",
                    """{"type":"object","properties":{},"additionalProperties":false}""", setOf(ToolScope.PERSONA_SESSION))
                override fun isReadOnly(call: ModelToolCall) = true
                override suspend fun execute(call: ModelToolCall, context: ToolExecutionContext, onProgress: suspend (ToolProgress) -> Unit) =
                    ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "$name body")
                override suspend fun readToolImages(call: ModelToolCall, context: ToolExecutionContext): List<ModelContentPart.Image> {
                    if (second) secondRead = true
                    return if (!second) listOf(ModelContentPart.Image(byteArrayOf(marker), "image/png")) else listOf(
                        ModelContentPart.Image(byteArrayOf(marker), "image/png"),
                        ModelContentPart.Image(byteArrayOf(3), "image/png;bad"),
                        ModelContentPart.Image(ByteArray(12 * 1024 * 1024 + 1), "image/png"),
                    )
                }
            }
            val a = source("ReadA", 1, false)
            val b = source("ReadB", 2, true)
            val installA = ToolInstallationIdentity("a", "install-a")
            val installB = ToolInstallationIdentity("b", "install-b")
            val policy = object : ToolAccessPolicy {
                override fun canAdvertise(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) =
                    owner == ToolRegistrationOwner.Host || owner == ToolRegistrationOwner.Plugin(installB) ||
                        (owner == ToolRegistrationOwner.Plugin(installA) && firstActive)

                override suspend fun authorize(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext): ToolAccessDecision {
                    if (owner == ToolRegistrationOwner.Plugin(installA) && secondRead) firstRechecked = true
                    if (owner == ToolRegistrationOwner.Plugin(installB) && firstRechecked && firstActive) {
                        yield()
                        firstActive = false
                        revokedDuringFinalAuthorization = true
                    }
                    return if (canAdvertise(definition, owner, context)) ToolAccessDecision.Allowed
                    else ToolAccessDecision.Rejected(ToolAccessDenial.INSTALLATION_REPLACED)
                }
            }
            var primaryCalls = 0
            val gateway = FakeGateway { _, modelRequest ->
                if (modelRequest.model.modelId == "vision") {
                    val marker = modelRequest.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Image>().last().bytes.single()
                    ModelResponse("description-$marker", ModelFinishReason.STOP)
                } else when (++primaryCalls) {
                    1 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("query", "ToolQuery", "{}")))
                    2 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(
                        ModelToolCall("a", "ReadA", "{}"), ModelToolCall("b", "ReadB", "{}")))
                    3 -> replyResponse()
                    else -> ModelResponse("", ModelFinishReason.STOP)
                }
            }
            val input = request(
                replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(listOf("image-reply")) },
            ).copy(
                primaryModel = selection("primary", if (fallback) CapabilityStatus.UNSUPPORTED else CapabilityStatus.SUPPORTED),
                visionModel = selection("vision", CapabilityStatus.SUPPORTED),
                toolRegistrations = listOf(ToolRegistration(a, ToolRegistrationOwner.Plugin(installA)),
                    ToolRegistration(b, ToolRegistrationOwner.Plugin(installB))), toolAccessPolicy = policy,
            )
            val events = runtime(gateway).run(input).toList()
            assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
            assertTrue(revokedDuringFinalAuthorization)
            val finalPrimary = gateway.requests.filter { it.model.modelId == "primary" }[2].messages.flatMap { it.content }
            if (fallback) {
                assertEquals(listOf(1.toByte(), 2.toByte()), gateway.requests.filter { it.model.modelId == "vision" }
                    .flatMap { it.messages }.flatMap { it.content }.filterIsInstance<ModelContentPart.Image>().map { it.bytes.single() })
                val text = finalPrimary.filterIsInstance<ModelContentPart.Text>().joinToString { it.value }
                assertFalse(text.contains("description-1"))
                assertTrue(text.contains("description-2"))
                assertTrue(finalPrimary.none { it is ModelContentPart.Image })
            } else {
                assertEquals(listOf(2.toByte()), finalPrimary.filterIsInstance<ModelContentPart.Image>().map { it.bytes.single() })
            }
        }
    }

    @Test
    fun sessionRevokedDuringFinalImageAuthorizationPreventsModelDelivery() = runTest {
        for (fallback in listOf(false, true)) {
            var access: AgentContextAccess = AgentContextAccess.Full
            val identity = ToolInstallationIdentity("reader", "install")
            var imageRead = false
            var authorizationsAfterRead = 0
            val source = object : ToolResultImageSource {
                override val definition = ToolDefinition("reader.post", "ReadPost", "Read a post",
                    """{"type":"object","properties":{},"additionalProperties":false}""", setOf(ToolScope.PERSONA_SESSION))
                override fun isReadOnly(call: ModelToolCall) = true
                override suspend fun execute(call: ModelToolCall, context: ToolExecutionContext, onProgress: suspend (ToolProgress) -> Unit) =
                    ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "post body")

                override suspend fun readToolImages(call: ModelToolCall, context: ToolExecutionContext): List<ModelContentPart.Image> {
                    imageRead = true
                    return listOf(ModelContentPart.Image(byteArrayOf(1), "image/png"))
                }
            }
            val input = request()
            val policy = object : ToolAccessPolicy {
                override fun canAdvertise(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) = true

                override suspend fun authorize(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext): ToolAccessDecision {
                    if (owner == ToolRegistrationOwner.Plugin(identity) && imageRead && ++authorizationsAfterRead == 2) {
                        yield()
                        access = AgentContextAccess.Public("public", "changed", input.currentInput, emptySet())
                    }
                    return ToolAccessDecision.Allowed
                }
            }
            val gateway = FakeGateway { call, _ ->
                when (call) {
                    1 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("query", "ToolQuery", """{"toolName":"ReadPost"}""")))
                    2 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("read", "ReadPost", "{}")))
                    else -> error("Revoked session reached the model")
                }
            }
            val events = runtime(gateway).run(input.copy(
                primaryModel = selection("primary", if (fallback) CapabilityStatus.UNSUPPORTED else CapabilityStatus.SUPPORTED),
                visionModel = selection("vision", CapabilityStatus.SUPPORTED),
                contextAccessProvider = AgentContextAccessProvider { access },
                toolRegistrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(identity))),
                toolAccessPolicy = policy,
            )).toList()
            assertEquals(2, authorizationsAfterRead)
            assertEquals(listOf("primary", "primary"), gateway.requests.map { it.model.modelId })
            assertEquals(AgentTerminalStatus.FAILED, (events.last() as AgentEvent.Finished).status)
        }
    }

    @Test
    fun historyImageRevokedBeforeDeliveryIsNotSent() = runTest {
        val reader = TestHistoryImageReader(revokeAfterFirstRead = true)
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(
                    ModelToolCall("image", "HistoryRead", """{"imageLocator":"opaque_1"}"""),
                ))
                2 -> replyResponse()
                else -> ModelResponse("", ModelFinishReason.STOP)
            }
        }
        runtime(gateway, historyReader = reader).run(request()).toList()
        assertTrue(reader.requests.size >= 2)
        assertFalse(gateway.requests[1].messages.any { message -> message.content.any { it is ModelContentPart.Image } })
    }

    @Test
    fun historyImageIsNotDeliveredAfterPublicAuthorityNarrows() = runTest {
        val input = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("public")))
        var access: AgentContextAccess = AgentContextAccess.Public("thread", "revision-1", input, setOf("public.read"))
        val reader = object : com.elymbot.core.contract.AuthorizedPublicHistoryImageReader {
            override suspend fun read(request: HistoryReadRequest) = HistoryReadPage(emptyList(), null, false)
            override suspend fun readAuthorizedImage(request: HistoryImageReadRequest): ModelContentPart.Image? = null
            override suspend fun readPublicAuthorizedImage(request: HistoryImageReadRequest): ModelContentPart.Image {
                access = AgentContextAccess.Public("thread", "revision-2", input, emptySet())
                return ModelContentPart.Image(byteArrayOf(1, 2, 3), "image/png")
            }
        }
        val gateway = FakeGateway { _, _ -> ModelResponse("", ModelFinishReason.TOOL_CALLS,
            listOf(ModelToolCall("image", "HistoryRead", """{"imageLocator":"opaque_1"}"""))) }
        val initial = access
        val events = runtime(gateway, historyReader = reader).run(request().copy(contextAccess = initial,
            contextAccessProvider = AgentContextAccessProvider { access })).toList()
        assertEquals(1, gateway.requests.size)
        assertEquals(AgentTerminalStatus.FAILED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun replyModeKeepsSupportedPrimaryVisionInputOnNonStreamingRequest() = runTest {
        val gateway = FakeGateway { _, _ ->
            modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
        }
        val input = request().copy(
            primaryModel = selection("model-1", CapabilityStatus.SUPPORTED),
            currentInput = ModelMessage(
                ModelRole.USER,
                listOf(
                    ModelContentPart.Text("Describe this image."),
                    ModelContentPart.Image(byteArrayOf(1, 2, 3), "image/png"),
                ),
            ),
            replySubmitter = com.elymbot.core.contract.ReplySubmitter {
                com.elymbot.core.contract.ReplySubmissionResult.Accepted(listOf("queued"))
            },
        )

        val events = runtime(gateway).run(input).toList()

        assertEquals(1, gateway.requests.size)

        assertTrue(gateway.requests.single().messages.flatMap { it.content }.any { it is ModelContentPart.Image })
        assertTrue((events.last() as AgentEvent.Finished).successfulSilence)
    }

    @Test
    fun replyModeCorrectsFirstPlainStopInTheUsersLanguageWithoutResendingItsText() = runTest {
        val rawBody = "模型未通过 reply 提交的正文。"
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> modelResponse {
                    emit(ModelResponsePart.Text(rawBody))
                    emit(ModelResponsePart.Terminal(ModelFinishReason.STOP))
                }

                2 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(
                                ModelToolCall(
                                    "reply-id",
                                    "reply",
                                    """{"messages":[{"text":"你好。","delayMillis":0}]}""",
                                ),
                            ),
                        ),
                    )
                }

                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val submissions = mutableListOf<com.elymbot.core.contract.ReplySubmission>()
        val input = request().copy(
            currentInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("请用中文回复我。"))),
            replySubmitter = com.elymbot.core.contract.ReplySubmitter { submission ->
                submissions += submission
                com.elymbot.core.contract.ReplySubmissionResult.Accepted(listOf("reply-message-1"))
            },
        )

        val events = runtime(gateway).run(input).toList()
        val correctionRequest = gateway.requests[1]
        val correctionPrompt = correctionRequest.messages
            .filter { it.role == ModelRole.SYSTEM }
            .flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }
        val correctionSystemMessages = correctionRequest.messages
            .filter { it.role == ModelRole.SYSTEM }
            .map { message -> message.content.filterIsInstance<ModelContentPart.Text>().joinToString("\n") { it.value } }
        val followUpPrompt = gateway.requests[2].messages
            .filter { it.role == ModelRole.SYSTEM }
            .flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }

        assertEquals(3, gateway.requests.size)

        assertTrue(correctionRequest.tools.any { it.name == "reply" })
        assertTrue(correctionPrompt.contains("reply"))
        assertTrue(correctionPrompt.contains("was withheld and was not delivered"))
        assertTrue(correctionPrompt.contains("Do not emit ordinary assistant text"))
        assertEquals(1, correctionSystemMessages.size)
        assertTrue(correctionSystemMessages.single().contains("Active persona: Persona\nBe helpful."))
        assertTrue(correctionSystemMessages.single().contains("previous model turn returned ordinary assistant text"))
        assertFalse(followUpPrompt.contains("previous model turn returned ordinary assistant text"))
        assertFalse(correctionRequest.messages.flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>().any { it.value.contains(rawBody) })
        assertEquals(listOf("你好。"), submissions.single().messages.map { it.text })
        assertEquals("execution-1", submissions.single().context.executionId)
        assertEquals("attempt-1", submissions.single().context.attemptId)
        assertEquals("reply-id", submissions.single().context.toolCallId)
        assertTrue(events.none { it is AgentEvent.AssistantFeedback })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun replyModeFallsBackAfterOneCorrectionAndSplitsLongPlainText() = runTest {
        val privateFirstBody = "first private body"
        val longPlainText = "🧭界".repeat(16_000)
        val gateway = FakeGateway { call, _ ->
            modelResponse {
                emit(ModelResponsePart.Text(if (call == 1) privateFirstBody else longPlainText))
                emit(ModelResponsePart.Terminal(ModelFinishReason.STOP))
            }
        }
        val submissions = mutableListOf<com.elymbot.core.contract.ReplySubmission>()
        val input = request().copy(
            currentInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("请回答。"))),
            replySubmitter = com.elymbot.core.contract.ReplySubmitter {
                submissions += it
                com.elymbot.core.contract.ReplySubmissionResult.Accepted(emptyList())
            },
        )

        val events = runtime(gateway).run(input).toList()
        val finish = events.last() as AgentEvent.Finished
        val correctionPrompt = gateway.requests[1].messages
            .filter { it.role == ModelRole.SYSTEM }
            .flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }

        assertEquals(2, gateway.requests.size)
        assertTrue(correctionPrompt.contains("reply"))
        assertFalse(gateway.requests[1].messages.flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>().any { text -> text.value.contains(privateFirstBody) })
        assertTrue(events.none { it is AgentEvent.AssistantFeedback })
        assertEquals(AgentTerminalStatus.COMPLETED, finish.status)
        assertEquals(1, submissions.size)
        assertEquals(longPlainText, submissions.single().messages.joinToString("") { it.text })
        assertTrue(submissions.single().messages.size > 1)
        assertTrue(submissions.single().messages.all { it.text.length <= ReplyToolSource.MAX_MESSAGE_CHARACTERS })
        assertTrue(submissions.single().messages.all { !Character.isHighSurrogate(it.text.last()) })
        assertTrue(submissions.single().messages.all { !Character.isLowSurrogate(it.text.first()) })
        assertEquals("host-reply-fallback", submissions.single().context.toolCallId)
    }

    @Test
    fun replyModeSkipsWhitespaceOnlyFallbackChunksInsteadOfFailingAValidReply() = runTest {
        val gateway = FakeGateway { call, _ ->
            modelResponse {
                emit(ModelResponsePart.Text(if (call == 1) "private response" else " ".repeat(32_001) + "Delivered."))
                emit(ModelResponsePart.Terminal(ModelFinishReason.STOP))
            }
        }
        val submissions = mutableListOf<com.elymbot.core.contract.ReplySubmission>()
        val input = request().copy(
            replySubmitter = ReplySubmitter {
                submissions += it
                ReplySubmissionResult.Accepted(emptyList())
            },
        )

        val events = runtime(gateway).run(input).toList()

        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
        assertEquals(1, submissions.size)
        assertTrue(submissions.single().messages.none { it.text.isBlank() })
        assertEquals("Delivered.", submissions.single().messages.joinToString("") { it.text }.trimStart())
    }

    @Test
    fun replyModeCorrectsArgumentsMustBeJsonObjectRejection() = runTest {
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("bad-reply", "reply", "not-json")),
                        ),
                    )
                }
                2 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("good-reply", "reply", """{"messages":[{"text":"Corrected."}]}""")),
                        ),
                    )
                }
                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val submissions = mutableListOf<com.elymbot.core.contract.ReplySubmission>()
        val input = request().copy(
            replySubmitter = ReplySubmitter {
                submissions += it
                ReplySubmissionResult.Accepted(listOf("accepted"))
            },
        )

        val events = runtime(gateway).run(input).toList()
        val correctionText = gateway.requests[1].messages.first { it.role == ModelRole.SYSTEM }
            .content.filterIsInstance<ModelContentPart.Text>().single().value

        assertEquals(3, gateway.requests.size)
        assertTrue(correctionText.contains("Rejected results were not accepted"))
        assertEquals(listOf("Corrected."), submissions.single().messages.map { it.text })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun replyModeDoesNotTreatBlankStopAfterCorrectionAsSuccessfulSilence() = runTest {
        val gateway = FakeGateway { call, _ ->
            if (call == 1) {
                modelResponse {
                    emit(ModelResponsePart.Text("private plain response"))
                    emit(ModelResponsePart.Terminal(ModelFinishReason.STOP))
                }
            } else {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val input = request().copy(
            replySubmitter = com.elymbot.core.contract.ReplySubmitter {
                com.elymbot.core.contract.ReplySubmissionResult.Accepted(emptyList())
            },
        )

        val events = runtime(gateway).run(input).toList()
        val finish = events.last() as AgentEvent.Finished

        assertEquals(2, gateway.requests.size)
        assertFalse(finish.successfulSilence)
        assertEquals(AgentTerminalStatus.FAILED, finish.status)
        assertEquals(AgentFailureKind.PROTOCOL, finish.failure?.kind)
        assertTrue(events.none { it is AgentEvent.AssistantFeedback })
    }

    @Test
    fun replyModeDoesNotUseCorrectionWhenNoModelCallBudgetRemains() = runTest {
        val gateway = FakeGateway { _, _ ->
            modelResponse {
                emit(ModelResponsePart.Text("private plain response"))
                emit(ModelResponsePart.Terminal(ModelFinishReason.STOP))
            }
        }
        val input = request().copy(
            replySubmitter = com.elymbot.core.contract.ReplySubmitter {
                com.elymbot.core.contract.ReplySubmissionResult.Accepted(emptyList())
            },
        )

        val events = runtime(gateway, maxModelCalls = 1).run(input).toList()

        assertEquals(1, gateway.requests.size)
        assertEquals(AgentTerminalStatus.FAILED, (events.last() as AgentEvent.Finished).status)
        assertEquals(AgentFailureKind.PROTOCOL, (events.last() as AgentEvent.Finished).failure?.kind)
        assertTrue(events.none { it is AgentEvent.AssistantFeedback })
    }

    @Test
    fun settledReplyOnlyBatchCompletesAtTheModelCallLimit() = runTest {
        val gateway = FakeGateway { _, _ ->
            modelResponse {
                emit(
                    ModelResponsePart.Terminal(
                        ModelFinishReason.TOOL_CALLS,
                        listOf(
                            ModelToolCall(
                                "reply-id",
                                "reply",
                                """{"messages":[{"text":"already queued"}]}""",
                            ),
                        ),
                    ),
                )
            }
        }
        var accepted = 0
        val input = request().copy(
            replySubmitter = ReplySubmitter {
                accepted += 1
                ReplySubmissionResult.Accepted(listOf("queued"))
            },
        )

        val events = runtime(gateway, maxModelCalls = 1).run(input).toList()
        val finished = events.last() as AgentEvent.Finished

        assertEquals(1, gateway.requests.size)
        assertEquals(1, accepted)
        assertEquals(AgentTerminalStatus.COMPLETED, finished.status)
        assertFalse(finished.successfulSilence)
        assertTrue(events.none { it is AgentEvent.AssistantFeedback })
    }

    @Test
    fun acceptedReplyCanBeFollowedBySuccessfulReadOnlyCallsAtTheModelCallLimit() = runTest {
        val order = mutableListOf<String>()
        val gateway = FakeGateway { call, _ ->
            val toolCall = if (call == 1) {
                ModelToolCall("reply-id", "reply", """{"messages":[{"text":"queued"}]}""")
            } else {
                ModelToolCall("list-id", "list", "{}")
            }
            modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, listOf(toolCall))) }
        }
        val input = request(toolSources = listOf(ReadOnlyTestTool("list", order))).copy(
            replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(listOf("queued")) },
        )

        val events = runtime(gateway, maxModelCalls = 3).run(input).toList()
        val finished = events.last() as AgentEvent.Finished

        assertEquals(listOf("list"), order)
        assertEquals(2, gateway.requests.size)
        assertEquals(AgentTerminalStatus.COMPLETED, finished.status)
        assertFalse(finished.successfulSilence)
    }

    @Test
    fun replyOnlyCloseoutSettlesAnUnfinishedCallAfterAnAcceptedReply() = runTest {
        suspend fun finishAfterUnsettledCall(name: String, status: ToolResultStatus): Pair<AgentEvent.Finished, List<String>> {
            val order = mutableListOf<String>()
            val gateway = FakeGateway { call, modelRequest ->
                val requested = when (call) {
                    1 -> ModelToolCall("reply-id", "reply", """{"messages":[{"text":"queued"}]}""")
                    2 -> ModelToolCall("middle-id", name, "{}")
                    else -> {
                        assertEquals(listOf("reply"), modelRequest.tools.map { it.name })
                        ModelToolCall("closeout-id", "reply", """{"messages":[{"text":"Checked."}]}""")
                    }
                }
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, listOf(requested))) }
            }
            val input = request(
                toolSources = listOf(StatusTool(name, status, order), ReadOnlyTestTool("list", order)),
            ).copy(
                replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(listOf("queued")) },
            )
            val events = runtime(gateway, maxModelCalls = 3).run(input).toList()
            return (events.last() as AgentEvent.Finished) to order
        }

        val (failedToolFinish, failedToolOrder) = finishAfterUnsettledCall("failed", ToolResultStatus.FAILED)
        val (sideEffectFinish, sideEffectOrder) = finishAfterUnsettledCall("write", ToolResultStatus.SUCCESS)

        assertEquals(listOf("failed"), failedToolOrder)
        assertEquals(listOf("write"), sideEffectOrder)
        assertEquals(AgentTerminalStatus.COMPLETED, failedToolFinish.status)
        assertEquals(AgentTerminalStatus.COMPLETED, sideEffectFinish.status)
    }

    @Test
    fun sideEffectAfterAcceptedReplyInSameBatchPreventsLimitCloseout() = runTest {
        val order = mutableListOf<String>()
        val gateway = FakeGateway { _, _ ->
            modelResponse {
                emit(
                    ModelResponsePart.Terminal(
                        ModelFinishReason.TOOL_CALLS,
                        listOf(
                            ModelToolCall("reply-id", "reply", """{"messages":[{"text":"queued"}]}"""),
                            ModelToolCall("write-id", "write", "{}"),
                        ),
                    ),
                )
            }
        }
        val input = request(toolSources = listOf(StatusTool("write", ToolResultStatus.SUCCESS, order))).copy(
            replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(listOf("queued")) },
        )

        val events = runtime(gateway, maxModelCalls = 1).run(input).toList()
        val finished = events.last() as AgentEvent.Finished

        assertEquals(listOf("write"), order)
        assertEquals(AgentTerminalStatus.FAILED, finished.status)
        assertEquals(AgentFailureKind.EXECUTION_LIMIT, finished.failure?.kind)
    }

    @Test
    fun localTimeUsesOneConfiguredZoneSnapshotForTheWholeTurn() = runTest {
        val clock = IncrementingClock()
        val gateway = FakeGateway { call, _ ->
            if (call == 1) {
                modelResponse {
                    emit(ModelResponsePart.Terminal(ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("lookup-id", "lookup", "{}"))))
                }
            } else {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val input = request(toolSources = listOf(RecordingTool("lookup", mutableListOf())))
            .copy(localTimeZoneId = "Asia/Shanghai")

        runtime(gateway, clock = clock).run(input).toList()

        val timeMessages = gateway.requests.map { request -> request.messages.first() }
        val timeTexts = timeMessages.map { message ->
            assertEquals(ModelRole.SYSTEM, message.role)
            message.content.filterIsInstance<ModelContentPart.Text>().single().value
        }
        val expected = "Current local date and time: 2025-04-05T21:06 [Asia/Shanghai]"

        assertEquals(1, clock.reads)
        assertTrue(timeTexts.all { expected in it })
        assertTrue(gateway.requests.all { request -> request.messages.count { it.role == ModelRole.SYSTEM } == 1 })
    }

    @Test
    fun replyModeDoesNotCorrectAfterAReplyHasBeenAccepted() = runTest {
        val rawBody = "ordinary response after accepted reply"
        val gateway = FakeGateway { call, _ ->
            if (call == 1) {
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(
                                ModelToolCall(
                                    "reply-id",
                                    "reply",
                                    """{"messages":[{"text":"queued","delayMillis":0}]}""",
                                ),
                            ),
                        ),
                    )
                }
            } else {
                modelResponse {
                    emit(ModelResponsePart.Text(rawBody))
                    emit(ModelResponsePart.Terminal(ModelFinishReason.STOP))
                }
            }
        }
        var acceptedCount = 0
        val input = request().copy(
            replySubmitter = com.elymbot.core.contract.ReplySubmitter {
                acceptedCount += 1
                com.elymbot.core.contract.ReplySubmissionResult.Accepted(listOf("queued"))
            },
        )

        val events = runtime(gateway).run(input).toList()
        val finish = events.last() as AgentEvent.Finished

        assertEquals(2, gateway.requests.size)
        assertEquals(1, acceptedCount)
        assertTrue(events.none { it is AgentEvent.AssistantFeedback })
        assertFalse(finish.successfulSilence)
        assertEquals(AgentTerminalStatus.COMPLETED, finish.status)
    }

    @Test
    fun unknownPrimaryVisionCapabilityStopsBeforeCallingModel() = runTest {
        val gateway = FakeGateway { _, _ -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) } }
        val input = request().copy(
            primaryModel = selection("model-1", CapabilityStatus.UNKNOWN),
            currentInput = ModelMessage(
                ModelRole.USER,
                listOf(ModelContentPart.Image(byteArrayOf(1), "image/png")),
            ),
        )

        val events = runtime(gateway).run(input).toList()
        val finish = events.last() as AgentEvent.Finished

        assertEquals(0, gateway.requests.size)
        assertEquals(AgentFailureKind.VISION_CAPABILITY_UNKNOWN, finish.failure!!.kind)
    }

    @Test
    fun apiRejectedAuthenticationStatusMapsToAuthenticationFailure() = runTest {
        val gateway = FakeGateway { _, _ ->
            modelResponse { throw ModelRequestException.ApiRejected("unauthorized", "request rejected", httpStatusCode = 401) }
        }

        val events = runtime(gateway).run(request()).toList()

        assertEquals(AgentFailureKind.AUTHENTICATION, (events.last() as AgentEvent.Finished).failure!!.kind)
    }

    @Test
    fun supportedPrimaryReceivesImageDirectly() = runTest {
        val gateway = FakeGateway { _, _ -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) } }
        val input = request().copy(
            currentInput = ModelMessage(
                ModelRole.USER,
                listOf(ModelContentPart.Text("Look at this"), ModelContentPart.Image(byteArrayOf(7), "image/jpeg")),
            ),
        )

        runtime(gateway).run(input).toList()

        assertEquals(1, gateway.requests.size)
        assertTrue(gateway.requests.single().messages.flatMap { it.content }.any { it is ModelContentPart.Image })
    }

    @Test
    fun callerCancellationPropagatesWithoutFinishedEvent() = runTest {
        val gateway = FakeGateway { _, _ -> modelResponse { awaitCancellation() } }
        val job = launch { runtime(gateway).run(request()).collect { } }
        runCurrent()
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
    }

    @Test
    fun stopCancelsActiveModelRequestAndFinishesOnlyThatExecution() = runTest {
        val modelStarted = CompletableDeferred<Unit>()
        var modelCancelled = false
        val gateway = FakeGateway { _, _ ->
            modelStarted.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                modelCancelled = true
            }
        }
        val runtime = runtime(gateway)
        val executionRequest = request()
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()
        assertTrue(modelStarted.isCompleted)
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(controlRequest(executionRequest.executionKey, "stop-model", AgentControlAction.Stop)),
        )
        runCurrent()
        job.join()

        assertTrue(modelCancelled)
        assertFalse(job.isCancelled)
        assertEquals(AgentTerminalStatus.INTERRUPTED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun acceptedStopWinsAConcurrentPrimaryModelFailure() = runTest {
        lateinit var runtime: ReActAgentRuntime
        var stopResult: AgentControlResult? = null
        val executionRequest = request()
        val gateway = FakeGateway { _, _ ->
            stopResult = runtime.control(
                controlRequest(executionRequest.executionKey, "stop-before-model-failure", AgentControlAction.Stop),
            )
            throw IllegalStateException("model failed after Stop was accepted")
        }
        runtime = runtime(gateway)

        val events = runtime.run(executionRequest).toList()

        assertEquals(AgentControlResult.Accepted, stopResult)
        assertEquals(AgentTerminalStatus.INTERRUPTED, (events.last() as AgentEvent.Finished).status)
        assertEquals(AgentExecutionPhase.INTERRUPTED, events.filterIsInstance<AgentEvent.Snapshot>().last().value.phase)
    }

    @Test
    fun acceptedStopDuringFallbackReplySubmitPreservesSubmissionAndWinsCompletion() = runTest {
        lateinit var runtime: ReActAgentRuntime
        var stopResult: AgentControlResult? = null
        var fallbackSubmission: ReplySubmission? = null
        val executionKey = AgentExecutionKey("session-1", "execution-1", "attempt-1", 10)
        val executionRequest = request(
            replySubmitter = { submission ->
                fallbackSubmission = submission
                stopResult = runtime.control(
                    controlRequest(executionKey, "stop-during-fallback-reply", AgentControlAction.Stop),
                )
                ReplySubmissionResult.Accepted(listOf("fallback-message"))
            },
        )
        val gateway = FakeGateway { call, _ ->
            if (call <= 2) ModelResponse("Plain text fallback.", ModelFinishReason.STOP)
            else modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
        }
        runtime = runtime(gateway)

        val events = runtime.run(executionRequest).toList()

        assertEquals(AgentControlResult.Accepted, stopResult)
        assertEquals("host-reply-fallback", fallbackSubmission?.context?.toolCallId)
        assertEquals("Plain text fallback.", fallbackSubmission?.messages?.single()?.text)
        assertEquals(AgentTerminalStatus.INTERRUPTED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun acceptedStopDuringFailedFinalReplyToolWinsFailureSettlement() = runTest {
        lateinit var runtime: ReActAgentRuntime
        var stopResult: AgentControlResult? = null
        val executionKey = AgentExecutionKey("session-1", "execution-1", "attempt-1", 10)
        val executionRequest = request(
            replySubmitter = { _ ->
                stopResult = runtime.control(
                    controlRequest(executionKey, "stop-during-reply-failure", AgentControlAction.Stop),
                )
                ReplySubmissionResult.Failed(com.elymbot.core.contract.ReplyFailureCode.INTERNAL)
            },
        )
        val gateway = FakeGateway { _, _ ->
            modelResponse {
                emit(
                    ModelResponsePart.Terminal(
                        ModelFinishReason.TOOL_CALLS,
                        listOf(
                            ModelToolCall(
                                "failed-reply-call",
                                "reply",
                                """{"messages":[{"text":"This submission fails."}]}""",
                            ),
                        ),
                    ),
                )
            }
        }
        runtime = runtime(gateway)

        val events = runtime.run(executionRequest).toList()

        assertEquals(AgentControlResult.Accepted, stopResult)
        assertEquals(AgentTerminalStatus.INTERRUPTED, (events.last() as AgentEvent.Finished).status)
        assertEquals(1, gateway.requests.size)
    }

    @Test
    fun acceptedStopAtTheToolCallLimitClosesTheUnstartedRemainder() = runTest {
        lateinit var runtime: ReActAgentRuntime
        var stopResult: AgentControlResult? = null
        val executionKey = AgentExecutionKey("session-1", "execution-1", "attempt-1", 10)
        val order = mutableListOf<String>()
        val stoppingTool = object : ToolSource {
            override val definition = agentTestTool("stop-at-limit")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                order += call.callId
                stopResult = runtime.control(
                    controlRequest(executionKey, "stop-at-tool-limit", AgentControlAction.Stop),
                )
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "completed before Stop")
            }
        }
        val gateway = FakeGateway { _, _ ->
            modelResponse {
                emit(
                    ModelResponsePart.Terminal(
                        ModelFinishReason.TOOL_CALLS,
                        listOf(
                            ModelToolCall("started-call", "stop-at-limit", "{}"),
                            ModelToolCall("unstarted-call-a", "stop-at-limit", "{}"),
                            ModelToolCall("unstarted-call-b", "stop-at-limit", "{}"),
                        ),
                    ),
                )
            }
        }
        runtime = runtime(gateway, maxToolCalls = 1)

        val events = runtime.run(request(toolSources = listOf(stoppingTool))).toList()

        assertEquals(AgentControlResult.Accepted, stopResult)
        assertEquals(listOf("started-call"), order)
        assertEquals(1, gateway.requests.size)
        assertEquals(AgentTerminalStatus.INTERRUPTED, (events.last() as AgentEvent.Finished).status)
        val startedCallEvents = events.filterIsInstance<AgentEvent.ToolProgress>()
            .filter { it.callId == "started-call" }
        assertEquals(listOf(true, false), startedCallEvents.map { it.active })
        assertEquals(ToolResultStatus.SUCCESS, startedCallEvents.last().receipt?.status)
        assertFalse(events.filterIsInstance<AgentEvent.ToolProgress>().any {
            it.callId == "unstarted-call-a" || it.callId == "unstarted-call-b"
        })
    }

    @Test
    fun callerCancellationDuringToolKeepsCancellationAndDoesNotForceCompletionEvent() = runTest {
        val toolStarted = CompletableDeferred<Unit>()
        val gateway = FakeGateway { _, _ ->
            modelResponse {
                emit(
                    ModelResponsePart.Terminal(
                        ModelFinishReason.TOOL_CALLS,
                        listOf(ModelToolCall("cancelled-call", "blocking-cancel", "{}")),
                    ),
                )
            }
        }
        val blockingTool = object : ToolSource {
            override val definition = agentTestTool("blocking-cancel")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                toolStarted.complete(Unit)
                awaitCancellation()
            }
        }
        val events = mutableListOf<AgentEvent>()
        val job = launch {
            runtime(gateway).run(request(toolSources = listOf(blockingTool))).collect(events::add)
        }

        runCurrent()
        toolStarted.await()
        assertEquals(
            listOf(true),
            events.filterIsInstance<AgentEvent.ToolProgress>().map { it.active },
        )
        assertEquals("cancelled-call", events.filterIsInstance<AgentEvent.ToolProgress>().single().callId)

        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertEquals(listOf(true), events.filterIsInstance<AgentEvent.ToolProgress>().map { it.active })
        assertFalse(events.any { it is AgentEvent.Finished })
    }

    @Test
    fun toolTimeoutWhileActiveLeavesProtocolPairAndInactiveTerminalSnapshot() = runTest {
        val gateway = FakeGateway { call, _ ->
            if (call == 1) modelResponse {
                emit(
                    ModelResponsePart.Terminal(
                        ModelFinishReason.TOOL_CALLS,
                        listOf(ModelToolCall("blocking-id", "blocking", "{}")),
                    ),
                )
            } else {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.OUTPUT_LIMIT)) }
            }
        }
        val blockingTool = object : ToolSource {
            override val definition = agentTestTool("blocking")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult = awaitCancellation()
        }

        val events = runtime(gateway, turnTimeoutMillis = 1_000, toolTimeoutMillis = 10)
            .run(request(toolSources = listOf(blockingTool)))
            .toList()
        val terminalSnapshot = events.filterIsInstance<AgentEvent.Snapshot>().last().value

        assertTrue(events.filterIsInstance<AgentEvent.Snapshot>().any { it.value.activeToolCall })
        assertEquals(AgentExecutionPhase.FAILED, terminalSnapshot.phase)
        assertFalse(terminalSnapshot.activeToolCall)
        assertTrue(gateway.requests[1].messages.any { message ->
            message.role == ModelRole.TOOL && message.toolCallId == "blocking-id" &&
                message.content.filterIsInstance<ModelContentPart.Text>().any { it.value.contains("timed out") }
        })
        val toolEvents = events.filterIsInstance<AgentEvent.ToolProgress>()
            .filter { it.callId == "blocking-id" }
        assertEquals(listOf(true, false), toolEvents.map { it.active })
        assertEquals(ToolResultStatus.FAILED, toolEvents.last().receipt?.status)
        assertEquals(ToolExecutionErrorCode.EXECUTION_TIMED_OUT, toolEvents.last().receipt?.errorCode)
        assertEquals(ToolEffectCertainty.UNKNOWN, toolEvents.last().receipt?.effectCertainty)
        assertEquals(AgentTerminalStatus.OUTPUT_LIMIT, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun activeModelRequestTimeoutStillTerminatesTheRun() = runTest {
        val gateway = FakeGateway { _, _ -> modelResponse { awaitCancellation() } }
        val events = runtime(gateway, turnTimeoutMillis = 10).run(request()).toList()
        val terminalSnapshot = events.filterIsInstance<AgentEvent.Snapshot>().last().value

        assertEquals(AgentExecutionPhase.TIMED_OUT, terminalSnapshot.phase)
        assertFalse(terminalSnapshot.activeToolCall)
        assertEquals(AgentTerminalStatus.TIMED_OUT, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun activeVisionRequestTimeoutIsBoundedAndCancelsTheRequest() = runTest {
        var visionCancelled = false
        val gateway = FakeGateway { _, modelRequest ->
            if (modelRequest.model.modelId == "vision-model") {
                try {
                    awaitCancellation()
                } finally {
                    visionCancelled = true
                }
            } else {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }

        val events = runtime(gateway, turnTimeoutMillis = 10).run(visionRequest()).toList()

        assertTrue(visionCancelled)
        assertEquals(1, gateway.requests.size)
        assertEquals(AgentTerminalStatus.TIMED_OUT, (events.last() as AgentEvent.Finished).status)
        assertEquals(
            AgentExecutionPhase.TIMED_OUT,
            events.filterIsInstance<AgentEvent.Snapshot>().last().value.phase,
        )
    }

    @Test
    fun steerWhilePausedCancelsVisionStepAndResumesWithRunningSnapshot() = runTest {
        val firstVisionStarted = CompletableDeferred<Unit>()
        var visionCancelled = false
        var visionCalls = 0
        val gateway = FakeGateway { _, modelRequest ->
            if (modelRequest.model.modelId == "vision-model") {
                visionCalls += 1
                if (visionCalls == 1) {
                    firstVisionStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        visionCancelled = true
                    }
                } else {
                    ModelResponse("A small red object.", ModelFinishReason.STOP)
                }
            } else {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val runtime = runtime(gateway, turnTimeoutMillis = 10_000)
        val executionRequest = visionRequest()
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()
        assertTrue(firstVisionStarted.isCompleted)
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(controlRequest(executionRequest.executionKey, "pause-vision", AgentControlAction.Pause)),
        )
        runCurrent()
        assertTrue(visionCancelled)
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(
                    executionRequest.executionKey,
                    "steer-paused-vision",
                    AgentControlAction.Steer(controlMessage("Continue after checking the image.")),
                ),
            ),
        )
        job.join()

        val phases = events.filterIsInstance<AgentEvent.Snapshot>().map { it.value.phase }
        val pausedIndex = phases.indexOf(AgentExecutionPhase.PAUSED)
        assertTrue(pausedIndex >= 0)
        assertEquals(AgentExecutionPhase.RUNNING, phases[pausedIndex + 1])
        assertEquals(2, visionCalls)
        assertEquals(3, gateway.requests.size)
        assertTrue(gateway.requests.last().messages.any { message ->
            message.role == ModelRole.USER && message.content.filterIsInstance<ModelContentPart.Text>()
                .joinToString("\n") { it.value }
                .let { it.contains("Image description:\nA small red object.") &&
                    it.contains("Continue after checking the image.") }
        })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun stopCancelsActiveVisionRequestAndFinishesInterrupted() = runTest {
        val visionStarted = CompletableDeferred<Unit>()
        var visionCancelled = false
        val gateway = FakeGateway { _, modelRequest ->
            if (modelRequest.model.modelId == "vision-model") {
                visionStarted.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    visionCancelled = true
                }
            } else {
                modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val runtime = runtime(gateway)
        val executionRequest = visionRequest()
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()
        assertTrue(visionStarted.isCompleted)
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(controlRequest(executionRequest.executionKey, "stop-vision", AgentControlAction.Stop)),
        )
        runCurrent()
        job.join()

        assertTrue(visionCancelled)
        assertEquals(1, gateway.requests.size)
        assertEquals(AgentTerminalStatus.INTERRUPTED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun modelFailureAfterToolCompletionEmitsInactiveTerminalSnapshot() = runTest {
        val gateway = FakeGateway { call, _ ->
            if (call == 1) {
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("lookup-id", "lookup", "{}")),
                        ),
                    )
                }
            } else {
                throw IllegalStateException("model unavailable")
            }
        }

        val tool = StatusTool("lookup", ToolResultStatus.SUCCESS, mutableListOf())
        val events = runtime(gateway).run(request(toolSources = listOf(tool))).toList()
        val terminalSnapshot = events.filterIsInstance<AgentEvent.Snapshot>().last().value

        assertTrue(events.filterIsInstance<AgentEvent.Snapshot>().any { it.value.activeToolCall })
        assertEquals(AgentExecutionPhase.FAILED, terminalSnapshot.phase)
        assertFalse(terminalSnapshot.activeToolCall)
        assertEquals(AgentTerminalStatus.FAILED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun askUserQuestionIsNotAdvertisedWithoutTheDurableDeliveryCapability() = runTest {
        val gateway = FakeGateway { _, modelRequest ->
            assertFalse(modelRequest.tools.any { it.name == "AskUserQuestion" })
            modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
        }

        val events = runtime(gateway).run(request()).toList()

        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun askUserDoesNotEnterWaitingUntilExactDeliveryCallbackAndThenContinuesSameTurn() = runTest {
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> askUserResponse()
                2 -> replyResponse()
                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val submitter = AskUserTestSubmitter(delivered = false)
        val runtime = runtime(gateway)
        val executionRequest = request(replySubmitter = submitter)
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()

        assertTrue(job.isActive)
        assertEquals(1, submitter.lookupCalls)
        assertEquals(1, submitter.submissions.size)
        assertFalse(events.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.STALE_EXECUTION),
            runtime.notifyAskUserReplyDelivered(
                executionRequest.executionKey.copy(attemptId = "other-attempt"),
                submitter.messageId(executionRequest.executionId),
            ),
        )

        assertEquals(
            AgentControlResult.Accepted,
            runtime.notifyAskUserReplyDelivered(
                executionRequest.executionKey,
                submitter.messageId(executionRequest.executionId),
            ),
        )
        runCurrent()
        assertEquals(
            1,
            events.filterIsInstance<AgentEvent.Snapshot>().count {
                it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
            },
        )

        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(
                    executionRequest.executionKey,
                    "answer-1",
                    AgentControlAction.Answer(controlMessage("Use option two.")),
                ),
            ),
        )
        job.join()

        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
        assertTrue(gateway.requests.last().messages.any { message ->
            message.role == ModelRole.USER && message.content.filterIsInstance<ModelContentPart.Text>()
                .any { it.value.contains("Use option two.") }
        })
    }

    @Test
    fun askUserDeliveryLookupFailureFailsClosedAndKeepsPendingCheckpoint() = runTest {
        val gateway = FakeGateway { _, _ -> askUserResponse() }
        val continuationStore = FakeContinuationStore()
        val submitter = AskUserTestSubmitter(
            delivered = false,
            onLookup = { _, _ -> error("delivery lookup unavailable") },
        )
        val executionRequest = request(replySubmitter = submitter)
        val events = runtime(gateway, continuationStore = continuationStore)
            .run(executionRequest)
            .toList()

        val checkpoint = checkNotNull(continuationStore.read(executionRequest.executionKey))
        val finished = events.filterIsInstance<AgentEvent.Finished>().single()
        assertEquals(AgentTerminalStatus.FAILED, finished.status)
        assertEquals(AgentFailureKind.INTERNAL, finished.failure?.kind)
        assertFalse(events.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
        assertEquals(1, gateway.requests.size)
        assertEquals(1, submitter.submissions.size)
        assertEquals(1, submitter.lookupCalls)
        assertEquals(AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING, checkpoint.suspension)
        assertEquals(
            submitter.messageId(executionRequest.executionId),
            checkpoint.pendingAskUserSubmissionId,
        )
        assertFalse(checkpoint.pendingAskUserDeliveryConfirmed)
        assertEquals(null, checkpoint.lastDeliveredAskUserSubmissionId)
    }

    @Test
    fun steerIsRejectedUntilAskUserDeliveryAndPauseResumeDoNotChangeTheFactGate() = runTest {
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> askUserResponse()
                2 -> replyResponse()
                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val submitter = AskUserTestSubmitter(delivered = false)
        val runtime = runtime(gateway)
        val executionRequest = request(replySubmitter = submitter)
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.REENTRANT),
            runtime.control(
                controlRequest(executionRequest.executionKey, "steer-running", AgentControlAction.Steer(controlMessage("steer"))),
            ),
        )
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(controlRequest(executionRequest.executionKey, "pause-while-pending", AgentControlAction.Pause)),
        )
        runCurrent()
        assertTrue(events.filterIsInstance<AgentEvent.Snapshot>().any { it.value.phase == AgentExecutionPhase.PAUSED })
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.REENTRANT),
            runtime.control(
                controlRequest(executionRequest.executionKey, "steer-paused", AgentControlAction.Steer(controlMessage("steer"))),
            ),
        )

        assertEquals(
            AgentControlResult.Accepted,
            runtime.notifyAskUserReplyDelivered(
                executionRequest.executionKey,
                submitter.messageId(executionRequest.executionId),
            ),
        )
        runCurrent()
        assertFalse(events.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(controlRequest(executionRequest.executionKey, "resume-pending", AgentControlAction.Resume)),
        )
        runCurrent()
        assertEquals(
            1,
            events.filterIsInstance<AgentEvent.Snapshot>().count {
                it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
            },
        )
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(executionRequest.executionKey, "answer-after-resume", AgentControlAction.Answer(controlMessage("Answer."))),
            ),
        )
        job.join()

        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun stopWinsExactAskUserBackfillAndCallbackRace() = runTest {
        lateinit var runtime: ReActAgentRuntime
        var deliveryCallback: AgentControlResult? = null
        var stopResult: AgentControlResult? = null
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> askUserResponse()
                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val executionRequest = request(
            replySubmitter = AskUserTestSubmitter(
                delivered = true,
                onLookup = { key, messageId ->
                    deliveryCallback = runtime.notifyAskUserReplyDelivered(key, messageId)
                    stopResult = runtime.control(controlRequest(key, "stop-during-delivery-backfill", AgentControlAction.Stop))
                },
            ),
        )
        runtime = runtime(gateway)
        val events = runtime.run(executionRequest).toList()

        assertEquals(AgentControlResult.Accepted, deliveryCallback)
        assertEquals(AgentControlResult.Accepted, stopResult)
        assertEquals(AgentTerminalStatus.INTERRUPTED, (events.last() as AgentEvent.Finished).status)
        assertFalse(events.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
    }

    @Test
    fun correctableReplyRejectionSurvivesAskUserAnswerAfterRuntimeRebuild() = runTest {
        val store = FakeContinuationStore()
        val firstGateway = FakeGateway { _, _ ->
            modelResponse {
                emit(
                    ModelResponsePart.Terminal(
                        ModelFinishReason.TOOL_CALLS,
                        listOf(
                            ModelToolCall("rejected-reply", "reply", "{}"),
                            ModelToolCall(
                                "ask-user-call",
                                "AskUserQuestion",
                                """{"question":"Which option should I use?"}""",
                            ),
                        ),
                    ),
                )
            }
        }
        val submitter = AskUserTestSubmitter(delivered = false)
        val executionRequest = request(replySubmitter = submitter)
        val firstRuntime = runtime(firstGateway, continuationStore = store)
        val firstEvents = mutableListOf<AgentEvent>()
        val firstJob = launch { firstRuntime.run(executionRequest).collect(firstEvents::add) }

        runCurrent()
        val checkpoint = checkNotNull(store.read(executionRequest.executionKey))
        assertEquals(true, checkpoint.unresolvedReplyRejection)
        assertEquals(true, checkpoint.pendingAskUserReplyRejection)
        assertEquals(true, checkpoint.pendingAskUserReplyCorrectionAllowed)
        assertFalse(firstEvents.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
        assertEquals(1, firstGateway.requests.size)
        firstJob.cancelAndJoin()

        submitter.delivered = true
        val resumedGateway = FakeGateway { call, modelRequest ->
            when (call) {
                1 -> {
                    val correctionBatch = modelRequest.messages
                        .filter { it.role == ModelRole.ASSISTANT && it.toolCalls.isNotEmpty() }
                        .last()
                    assertEquals(listOf("rejected-reply", "ask-user-call"), correctionBatch.toolCalls.map { it.callId })
                    val pairedResults = modelRequest.messages.filter { it.role == ModelRole.TOOL }
                        .associateBy { it.toolCallId }
                    assertEquals(setOf("rejected-reply", "ask-user-call"), pairedResults.keys)
                    assertTrue(modelRequest.messages.flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                        .any { it.value.contains("Review the `reply` tool results in the most recent tool batch") })
                    assertTrue(modelRequest.messages.filter { it.role == ModelRole.USER }
                        .flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                        .any { it.value.contains("Use the second option.") })
                    modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(
                                    ModelToolCall(
                                        "corrected-reply",
                                        "reply",
                                        """{"messages":[{"text":"Corrected answer."}]}""",
                                    ),
                                ),
                            ),
                        )
                    }
                }

                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val resumedRuntime = runtime(resumedGateway, continuationStore = store)
        val resumedEvents = mutableListOf<AgentEvent>()
        val resumedJob = launch { resumedRuntime.resume(executionRequest).collect(resumedEvents::add) }
        runCurrent()
        assertTrue(resumedEvents.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
        assertEquals(
            AgentControlResult.Accepted,
            resumedRuntime.control(
                controlRequest(
                    executionRequest.executionKey,
                    "answer-correctable-reply",
                    AgentControlAction.Answer(controlMessage("Use the second option.")),
                ),
            ),
        )
        runCurrent()
        resumedJob.join()

        assertEquals(2, resumedGateway.requests.size)
        assertEquals(AgentTerminalStatus.COMPLETED, (resumedEvents.last() as AgentEvent.Finished).status)
        assertEquals(1, submitter.submissions.count { it.context.toolCallId == "ask-user-call" })
        assertEquals(null, store.read(executionRequest.executionKey))
    }

    @Test
    fun restoredRunKeepsLaterAskUserReplyCorrectionWithItsNewToolBatch() = runTest {
        val store = FakeContinuationStore()
        val executionKey = AgentExecutionKey("session-1", "execution-1", "attempt-1", 10)
        val submissions = mutableListOf<ReplySubmission>()
        val askUserSubmissionIds = mutableListOf<String>()
        val deliveredAskUserSubmissionIds = mutableSetOf<String>()
        val submitter = object : ReplySubmitter, AskUserReplyDeliveryLookup {
            override suspend fun submit(submission: ReplySubmission): ReplySubmissionResult {
                submissions += submission
                val messageId = "submission-${submission.context.toolCallId}-${submissions.size}"
                if (submission.context.toolCallId.startsWith("ask-")) {
                    askUserSubmissionIds += messageId
                }
                return ReplySubmissionResult.Accepted(listOf(messageId))
            }

            override suspend fun isReplyDelivered(
                reportedExecutionKey: AgentExecutionKey,
                submissionMessageId: String,
            ): Boolean = reportedExecutionKey == executionKey && submissionMessageId in deliveredAskUserSubmissionIds
        }
        val executionRequest = request(replySubmitter = submitter)
        val firstGateway = FakeGateway { _, _ -> askUserResponse() }
        val firstRuntime = runtime(firstGateway, continuationStore = store)
        val firstJob = launch { firstRuntime.run(executionRequest).collect { } }
        runCurrent()

        val initialCheckpoint = checkNotNull(store.read(executionKey))
        assertFalse(initialCheckpoint.pendingAskUserReplyRejection)
        assertEquals(1, askUserSubmissionIds.size)
        firstJob.cancelAndJoin()
        deliveredAskUserSubmissionIds += askUserSubmissionIds.single()

        val resumedGateway = FakeGateway { call, modelRequest ->
            when (call) {
                1 -> {
                    assertTrue(modelRequest.messages.filter { it.role == ModelRole.USER }
                        .flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                        .any { it.value.contains("Answer the original question.") })
                    modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(
                                    ModelToolCall("later-rejected-reply", "reply", "{}"),
                                    ModelToolCall(
                                        "ask-later",
                                        "AskUserQuestion",
                                        """{"question":"Should I correct the reply?"}""",
                                    ),
                                ),
                            ),
                        )
                    }
                }

                2 -> {
                    assertTrue(modelRequest.messages.flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                        .any { it.value.contains("Review the `reply` tool results in the most recent tool batch") })
                    assertTrue(modelRequest.messages.filter { it.role == ModelRole.USER }
                        .flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                        .any { it.value.contains("Answer the follow-up question.") })
                    modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(
                                    ModelToolCall(
                                        "corrected-after-later-ask",
                                        "reply",
                                        """{"messages":[{"text":"Corrected after the follow-up."}]}""",
                                    ),
                                ),
                            ),
                        )
                    }
                }

                else -> ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val resumedRuntime = runtime(resumedGateway, continuationStore = store)
        val resumedEvents = mutableListOf<AgentEvent>()
        val resumedJob = launch { resumedRuntime.resume(executionRequest).collect(resumedEvents::add) }
        runCurrent()
        assertTrue(resumedEvents.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
        assertEquals(
            AgentControlResult.Accepted,
            resumedRuntime.control(
                controlRequest(executionKey, "answer-original-question", AgentControlAction.Answer(
                    controlMessage("Answer the original question."),
                )),
            ),
        )
        runCurrent()
        assertEquals(2, askUserSubmissionIds.size)
        val laterAskUserId = askUserSubmissionIds.last()
        val pendingCheckpoint = checkNotNull(store.read(executionKey))
        assertEquals(laterAskUserId, pendingCheckpoint.pendingAskUserSubmissionId)
        assertEquals(true, pendingCheckpoint.pendingAskUserReplyRejection)
        assertEquals(true, pendingCheckpoint.pendingAskUserReplyCorrectionAllowed)
        assertEquals(
            AgentControlResult.Accepted,
            resumedRuntime.notifyAskUserReplyDelivered(executionKey, laterAskUserId),
        )
        runCurrent()
        assertTrue(resumedEvents.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
        assertEquals(
            AgentControlResult.Accepted,
            resumedRuntime.control(
                controlRequest(executionKey, "answer-follow-up-question", AgentControlAction.Answer(
                    controlMessage("Answer the follow-up question."),
                )),
            ),
        )
        runCurrent()
        resumedJob.join()

        assertEquals(AgentTerminalStatus.COMPLETED, (resumedEvents.last() as AgentEvent.Finished).status)
        assertEquals(3, resumedGateway.requests.size)
        val correctionText = "Review the `reply` tool results in the most recent tool batch"
        assertEquals(
            1,
            resumedGateway.requests.count { request ->
                request.messages.flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                    .any { it.value.contains(correctionText) }
            },
        )
        assertEquals(2, submissions.count { it.context.toolCallId.startsWith("ask-") })
        assertEquals(1, submissions.count { it.context.toolCallId == "corrected-after-later-ask" })
        assertEquals(null, store.read(executionKey))
    }

    @Test
    fun acceptedReplyClearsPriorCorrectionBeforeApplyingSteering() = runTest {
        lateinit var runtime: ReActAgentRuntime
        val executionKey = AgentExecutionKey("session-1", "execution-1", "attempt-1", 10)
        var steerResult: AgentControlResult? = null
        val submitter = ReplySubmitter { submission ->
            if (submission.context.toolCallId == "accepted-reply") {
                steerResult = runtime.control(
                    controlRequest(
                        executionKey,
                        "steer-after-accepted-reply",
                        AgentControlAction.Steer(controlMessage("Use the delivered result.")),
                    ),
                )
            }
            ReplySubmissionResult.Accepted(listOf("reply-${submission.context.toolCallId}"))
        }
        val gateway = FakeGateway { call, modelRequest ->
            when (call) {
                1 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(ModelToolCall("rejected-first", "reply", "{}")),
                        ),
                    )
                }

                2 -> {
                    assertTrue(modelRequest.messages.flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                        .any { it.value.contains("Review the `reply` tool results") })
                    modelResponse {
                        emit(
                            ModelResponsePart.Terminal(
                                ModelFinishReason.TOOL_CALLS,
                                listOf(
                                    ModelToolCall(
                                        "accepted-reply",
                                        "reply",
                                        """{"messages":[{"text":"Delivered result."}]}""",
                                    ),
                                    ModelToolCall("unstarted-after-reply", "not-registered", "{}"),
                                ),
                            ),
                        )
                    }
                }

                else -> {
                    val pairedCalls = modelRequest.messages.last {
                        it.role == ModelRole.ASSISTANT && it.toolCalls.any { call -> call.callId == "accepted-reply" }
                    }
                    assertEquals(listOf("accepted-reply", "unstarted-after-reply"), pairedCalls.toolCalls.map { it.callId })
                    val pairedResults = modelRequest.messages.filter { it.role == ModelRole.TOOL }
                        .associateBy { it.toolCallId }
                    assertTrue(pairedResults.keys.containsAll(setOf("accepted-reply", "unstarted-after-reply")))
                    assertTrue(pairedResults.getValue("unstarted-after-reply").content
                        .filterIsInstance<ModelContentPart.Text>().any { it.value.contains("steered") })
                    assertTrue(modelRequest.messages.filter { it.role == ModelRole.USER }
                        .flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                        .any { it.value.contains("Use the delivered result.") })
                    modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
                }
            }
        }
        runtime = runtime(gateway)
        val events = runtime.run(request(replySubmitter = submitter)).toList()

        assertEquals(AgentControlResult.Accepted, steerResult)
        assertEquals(3, gateway.requests.size)
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun steeringDoesNotMaskNonRetryableReplyRejection() = runTest {
        lateinit var runtime: ReActAgentRuntime
        val executionKey = AgentExecutionKey("session-1", "execution-1", "attempt-1", 10)
        var steerResult: AgentControlResult? = null
        var submissionCount = 0
        val submitter = ReplySubmitter {
            submissionCount += 1
            steerResult = runtime.control(
                controlRequest(
                    executionKey,
                    "steer-after-stale-reply-rejection",
                    AgentControlAction.Steer(controlMessage("Do not hide the stale result.")),
                ),
            )
            ReplySubmissionResult.Rejected(com.elymbot.core.contract.ReplyRejectionCode.STALE_ATTEMPT)
        }
        val gateway = FakeGateway { call, _ ->
            if (call == 1) {
                modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(
                                ModelToolCall(
                                    "stale-reply",
                                    "reply",
                                    """{"messages":[{"text":"Stale submission."}]}""",
                                ),
                                ModelToolCall("unstarted-after-rejection", "not-registered", "{}"),
                            ),
                        ),
                    )
                }
            } else {
                replyResponse()
            }
        }
        runtime = runtime(gateway)

        val events = runtime.run(request(replySubmitter = submitter)).toList()

        assertEquals(AgentControlResult.Accepted, steerResult)
        assertEquals(1, submissionCount)
        assertEquals(1, gateway.requests.size)
        assertEquals(AgentTerminalStatus.FAILED, (events.last() as AgentEvent.Finished).status)
        assertEquals(AgentFailureKind.PROTOCOL, events.filterIsInstance<AgentEvent.Snapshot>().last().value.failureKind)
    }

    @Test
    fun earlyDurableAskUserFactIsBackfilledOnceAndDuplicateCallbackIsRejected() = runTest {
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> askUserResponse()
                2 -> replyResponse()
                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val runtime = runtime(gateway)
        var earlyCallbackResult: AgentControlResult? = null
        val submitter = AskUserTestSubmitter(
            delivered = true,
            onSubmitted = { key, messageId ->
                earlyCallbackResult = runtime.notifyAskUserReplyDelivered(key, messageId)
            },
        )
        val executionRequest = request(replySubmitter = submitter)
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()

        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.STALE_EXECUTION),
            earlyCallbackResult,
        )
        assertEquals(1, submitter.lookupCalls)
        assertEquals(
            1,
            events.filterIsInstance<AgentEvent.Snapshot>().count {
                it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
            },
        )
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.DUPLICATE),
            runtime.notifyAskUserReplyDelivered(
                executionRequest.executionKey,
                submitter.messageId(executionRequest.executionId),
            ),
        )
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(
                    executionRequest.executionKey,
                    "answer-early-1",
                    AgentControlAction.Answer(controlMessage("Free text answer.")),
                ),
            ),
        )
        job.join()

        assertEquals(1, events.filterIsInstance<AgentEvent.Snapshot>().count {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun cancellationWhileWaitingForAskUserPropagatesAndRetiresOnlyThatExecution() = runTest {
        val gateway = FakeGateway { _, _ -> askUserResponse() }
        val submitter = AskUserTestSubmitter(delivered = false)
        val runtime = runtime(gateway, turnTimeoutMillis = 10)
        val executionRequest = request(replySubmitter = submitter)
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()
        assertTrue(job.isActive)
        advanceTimeBy(100)
        runCurrent()
        assertTrue(job.isActive)
        assertFalse(events.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertFalse(events.any { it is AgentEvent.Finished })
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.STALE_EXECUTION),
            runtime.control(
                controlRequest(executionRequest.executionKey, "late-stop", AgentControlAction.Stop),
            ),
        )
    }

    @Test
    fun pauseWaitsForActiveToolBoundaryAndResumeContinuesSameToolBatch() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val blocking = object : ToolSource {
            override val definition = agentTestTool("blocking-pause")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                order += call.name
                started.complete(Unit)
                release.await()
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "finished blocking tool")
            }
        }
        val pending = RecordingTool("pending-after-pause", order)
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(
                                ModelToolCall("blocking-id", "blocking-pause", "{}"),
                                ModelToolCall("pending-id", "pending-after-pause", "{}"),
                            ),
                        ),
                    )
                }
                2 -> replyResponse()
                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val continuationStore = FakeContinuationStore()
        val runtime = runtime(gateway, continuationStore = continuationStore)
        val executionRequest = request(toolSources = listOf(blocking, pending))
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()
        assertTrue(started.isCompleted)
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(controlRequest(executionRequest.executionKey, "pause-1", AgentControlAction.Pause)),
        )
        runCurrent()
        assertFalse(events.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.PAUSED
        })

        release.complete(Unit)
        runCurrent()
        assertTrue(events.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.PAUSED
        })
        assertEquals(null, continuationStore.read(executionRequest.executionKey))
        assertEquals(listOf("blocking-pause"), order)

        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(controlRequest(executionRequest.executionKey, "resume-1", AgentControlAction.Resume)),
        )
        job.join()

        assertEquals(listOf("blocking-pause", "pending-after-pause"), order)
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun steeringClosesUnstartedCallsAndAppliesToTheSameTurn() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val blocking = object : ToolSource {
            override val definition = agentTestTool("blocking-steer")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                order += call.name
                started.complete(Unit)
                release.await()
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "first action completed")
            }
        }
        val pending = RecordingTool("pending-after-steer", order)
        val gateway = FakeGateway { call, modelRequest ->
            when (call) {
                1 -> modelResponse {
                    emit(
                        ModelResponsePart.Terminal(
                            ModelFinishReason.TOOL_CALLS,
                            listOf(
                                ModelToolCall("blocking-id", "blocking-steer", "{}"),
                                ModelToolCall("pending-id", "pending-after-steer", "{}"),
                            ),
                        ),
                    )
                }
                2 -> {
                    val originalCalls = modelRequest.messages.single { message ->
                        message.role == ModelRole.ASSISTANT && message.toolCalls.any { it.callId == "blocking-id" }
                    }.toolCalls.map { it.callId }
                    assertEquals(listOf("blocking-id", "pending-id"), originalCalls)
                    val pairedResults = modelRequest.messages.filter { it.role == ModelRole.TOOL }
                        .associateBy { it.toolCallId }
                    assertEquals(setOf("blocking-id", "pending-id"), pairedResults.keys)
                    assertTrue(pairedResults.getValue("pending-id").content.filterIsInstance<ModelContentPart.Text>()
                        .any { it.value.contains("steered") })
                    assertTrue(modelRequest.messages.filter { it.role == ModelRole.USER }
                        .flatMap { it.content.filterIsInstance<ModelContentPart.Text>() }
                        .any { it.value.contains("Use the new direction") })
                    replyResponse()
                }
                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val runtime = runtime(gateway)
        val executionRequest = request(toolSources = listOf(blocking, pending))
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()
        assertTrue(started.isCompleted)
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(
                    executionRequest.executionKey,
                    "steer-1",
                    AgentControlAction.Steer(controlMessage("Use the new direction.")),
                ),
            ),
        )
        release.complete(Unit)
        job.join()

        assertEquals(listOf("blocking-steer"), order)
        assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun stopOverridesQueuedSteerAtToolBoundaryAndClosesRemainingCalls() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val blocking = object : ToolSource {
            override val definition = agentTestTool("blocking-stop")

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                order += call.name
                started.complete(Unit)
                release.await()
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "first action completed")
            }
        }
        val pending = RecordingTool("pending-after-stop", order)
        val gateway = FakeGateway { _, _ ->
            modelResponse {
                emit(
                    ModelResponsePart.Terminal(
                        ModelFinishReason.TOOL_CALLS,
                        listOf(
                            ModelToolCall("blocking-id", "blocking-stop", "{}"),
                            ModelToolCall("pending-id", "pending-after-stop", "{}"),
                        ),
                    ),
                )
            }
        }
        val runtime = runtime(gateway)
        val executionRequest = request(toolSources = listOf(blocking, pending))
        val events = mutableListOf<AgentEvent>()
        val job = launch { runtime.run(executionRequest).collect(events::add) }

        runCurrent()
        assertTrue(started.isCompleted)
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(
                    executionRequest.executionKey,
                    "steer-before-stop",
                    AgentControlAction.Steer(controlMessage("This turn is superseded.")),
                ),
            ),
        )
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(controlRequest(executionRequest.executionKey, "stop-now", AgentControlAction.Stop)),
        )
        release.complete(Unit)
        job.join()

        assertEquals(listOf("blocking-stop"), order)
        assertEquals(1, gateway.requests.size)
        assertEquals(AgentExecutionPhase.INTERRUPTED, events.filterIsInstance<AgentEvent.Snapshot>().last().value.phase)
        assertEquals(AgentTerminalStatus.INTERRUPTED, (events.last() as AgentEvent.Finished).status)
    }

    @Test
    fun controlRoutingIsIsolatedAcrossConcurrentExecutions() = runTest {
        val gateway = FakeGateway { call, _ ->
            when (call) {
                1, 2 -> askUserResponse()
                3 -> replyResponse()
                else -> modelResponse { emit(ModelResponsePart.Terminal(ModelFinishReason.STOP)) }
            }
        }
        val runtime = runtime(gateway)
        val firstSubmitter = AskUserTestSubmitter(delivered = true)
        val secondSubmitter = AskUserTestSubmitter(delivered = true)
        val firstRequest = request(
            sessionId = "session-1",
            executionId = "execution-1",
            attemptId = "attempt-1",
            turnSequence = 10,
            replySubmitter = firstSubmitter,
        )
        val secondRequest = request(
            sessionId = "session-2",
            executionId = "execution-2",
            attemptId = "attempt-2",
            turnSequence = 11,
            replySubmitter = secondSubmitter,
        )
        val firstEvents = mutableListOf<AgentEvent>()
        val secondEvents = mutableListOf<AgentEvent>()
        val firstJob = launch { runtime.run(firstRequest).collect(firstEvents::add) }
        val secondJob = launch { runtime.run(secondRequest).collect(secondEvents::add) }

        runCurrent()
        assertTrue(firstEvents.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
        assertTrue(secondEvents.filterIsInstance<AgentEvent.Snapshot>().any {
            it.value.phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        })
        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(
                controlRequest(
                    firstRequest.executionKey,
                    "first-answer",
                    AgentControlAction.Answer(controlMessage("First session answer.")),
                ),
            ),
        )
        runCurrent()
        assertTrue(firstEvents.any { it is AgentEvent.Finished })
        assertFalse(secondEvents.any { it is AgentEvent.Finished })
        assertTrue(secondJob.isActive)

        assertEquals(
            AgentControlResult.Accepted,
            runtime.control(controlRequest(secondRequest.executionKey, "stop-second", AgentControlAction.Stop)),
        )
        firstJob.join()
        secondJob.join()
        assertEquals(AgentTerminalStatus.COMPLETED, (firstEvents.last() as AgentEvent.Finished).status)
        assertEquals(AgentTerminalStatus.INTERRUPTED, (secondEvents.last() as AgentEvent.Finished).status)
    }

    private fun runtime(
        gateway: FakeGateway,
        maxModelCalls: Int = 8,
        maxToolCalls: Int = 16,
        clock: Clock = Clock.systemUTC(),
        turnTimeoutMillis: Long = 20_000,
        toolTimeoutMillis: Long = 10_000,
        continuationStore: AgentContinuationStore? = null,
        historyReader: HistoryReader = EmptyHistoryReader,
    ) = ReActAgentRuntime(
        modelGateway = gateway,
        contextCompiler = ContextCompiler(
            historyReader = historyReader,
            summaryStore = EmptySummaryStore,
            modelGateway = gateway,
            budgetProvider = DefaultModelContextBudgetProvider(ContextBudget()),
        ),
        historyReader = historyReader,
        maxModelCalls = maxModelCalls,
        maxToolCalls = maxToolCalls,
        toolTimeoutMillis = toolTimeoutMillis,
        turnTimeoutMillis = turnTimeoutMillis,
        clock = clock,
        continuationStore = continuationStore,
    )

    private fun request(
        toolSources: List<ToolSource> = emptyList(),
        sessionId: String = "session-1",
        executionId: String = "execution-1",
        attemptId: String = "attempt-1",
        turnSequence: Long = 10,
        replySubmitter: ReplySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(emptyList()) },
    ) = AgentRequest(
        sessionId = sessionId,
        executionId = executionId,
        attemptId = attemptId,
        turnSequence = turnSequence,
        historyUpperBoundExclusive = turnSequence,
        persona = PersonaPrompt("persona-1", "Persona", "Be helpful."),
        primaryModel = selection("model-1", CapabilityStatus.SUPPORTED),
        currentInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("Question?"))),
        toolScope = ToolScope.PERSONA_SESSION,
        toolSources = toolSources,
        replySubmitter = replySubmitter,
    )

    private fun visionRequest() = request().copy(
        primaryModel = selection("primary-model", CapabilityStatus.UNSUPPORTED),
        visionModel = selection("vision-model", CapabilityStatus.SUPPORTED),
        currentInput = ModelMessage(
            ModelRole.USER,
            listOf(
                ModelContentPart.Text("What is in this image?"),
                ModelContentPart.Image(byteArrayOf(7), "image/jpeg"),
            ),
        ),
    )

    private fun askUserResponse() = ModelResponse(
        text = "",
        finishReason = ModelFinishReason.TOOL_CALLS,
        toolCalls = listOf(
            ModelToolCall("ask-user-call", "AskUserQuestion", """{"question":"Which option should I use?"}"""),
        ),
    )

    private fun replyResponse() = ModelResponse(
        text = "",
        finishReason = ModelFinishReason.TOOL_CALLS,
        toolCalls = listOf(
            ModelToolCall("reply-after-control", "reply", """{"messages":[{"text":"Thanks, continuing."}]}"""),
        ),
    )

    private fun controlMessage(text: String) = AgentMessage(
        origin = MessageRoute("app", "main"),
        segments = listOf(AgentMessageSegment.Text(text)),
    )

    private fun controlRequest(
        executionKey: AgentExecutionKey,
        id: String,
        action: AgentControlAction,
    ) = AgentControlRequest(
        executionKey = executionKey,
        controlId = id,
        principal = MessageRoute("app", "main"),
        action = action,
    )

    private class AskUserTestSubmitter(
        var delivered: Boolean,
        private val onSubmitted: (suspend (AgentExecutionKey, String) -> Unit)? = null,
        private val onLookup: (suspend (AgentExecutionKey, String) -> Unit)? = null,
    ) : ReplySubmitter, AskUserReplyDeliveryLookup {
        val submissions = mutableListOf<ReplySubmission>()
        var lookupCalls = 0
            private set

        override suspend fun submit(submission: ReplySubmission): ReplySubmissionResult {
            submissions += submission
            val id = messageId(submission.context.executionId)
            onSubmitted?.invoke(
                AgentExecutionKey(
                    sessionId = submission.context.sessionId,
                    executionId = submission.context.executionId,
                    attemptId = submission.context.attemptId,
                    turnSequence = submission.context.turnSequence,
                ),
                id,
            )
            return ReplySubmissionResult.Accepted(listOf(id))
        }

        override suspend fun isReplyDelivered(
            executionKey: AgentExecutionKey,
            submissionMessageId: String,
        ): Boolean {
            lookupCalls += 1
            onLookup?.invoke(executionKey, submissionMessageId)
            if (!delivered || submissionMessageId != messageId(executionKey.executionId)) return false
            return submissions.any { submission ->
                submission.context.sessionId == executionKey.sessionId &&
                    submission.context.executionId == executionKey.executionId &&
                    submission.context.attemptId == executionKey.attemptId &&
                    submission.context.turnSequence == executionKey.turnSequence
            }
        }

        fun messageId(executionId: String) = "ask-submission-$executionId"
    }

    private fun selection(modelId: String, vision: CapabilityStatus) = ModelSelection(
        ModelReference("service-1", modelId),
        ModelCapabilityReport(
            ModelReference("service-1", modelId),
            availability = CapabilityStatus.SUPPORTED,
            vision = vision,
            structuredToolCalls = CapabilityStatus.SUPPORTED,
        ),
    )

    private class RecordingTool(
        name: String,
        private val order: MutableList<String>,
        private val result: String = "result:$name",
        private val contexts: MutableList<ToolExecutionContext>? = null,
    ) : ToolSource {
        override val definition = agentTestTool(name)

        override suspend fun execute(
            call: ModelToolCall,
            context: ToolExecutionContext,
            onProgress: suspend (ToolProgress) -> Unit,
        ): ToolExecutionResult {
            order += call.name
            contexts?.add(context)
            onProgress(ToolProgress("Started ${call.name}"))
            return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, result)
        }
    }

    private class ReadOnlyTestTool(
        name: String,
        private val order: MutableList<String>,
    ) : ReadOnlyToolSource {
        override val definition = agentTestTool(name)

        override fun isReadOnly(call: ModelToolCall): Boolean = true

        override suspend fun execute(
            call: ModelToolCall,
            context: ToolExecutionContext,
            onProgress: suspend (ToolProgress) -> Unit,
        ): ToolExecutionResult {
            order += call.name
            return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "result:${call.name}")
        }
    }

    private class StatusTool(
        name: String,
        private val status: ToolResultStatus,
        private val order: MutableList<String>,
    ) : ToolSource {
        override val definition = agentTestTool(name)

        override suspend fun execute(
            call: ModelToolCall,
            context: ToolExecutionContext,
            onProgress: suspend (ToolProgress) -> Unit,
        ): ToolExecutionResult {
            order += call.name
            return ToolExecutionResult(call.callId, status, "result:${call.name}")
        }
    }

    private class IncrementingClock : Clock() {
        var reads = 0
            private set

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = Instant.parse("2025-04-05T13:06:07Z").plusSeconds(reads++.toLong())
    }

    private class FakeGateway(
        private val answer: suspend (Int, ModelRequest) -> ModelResponse,
    ) : ModelGateway {
        val requests = mutableListOf<ModelRequest>()

        override suspend fun listModels(serviceId: String): List<String> = emptyList()

        override suspend fun probe(model: ModelReference): ModelCapabilityReport = error("Not used")

        override suspend fun complete(request: ModelRequest): ModelResponse {
            requests += request
            return answer(requests.size, request)
        }
    }

    private class FakeContinuationStore(
        private val allowCommit: Boolean = true,
        private val beforeCommit: suspend (AgentContinuationCheckpoint) -> Unit = {},
    ) : AgentContinuationStore {
        private val checkpoints = mutableMapOf<AgentExecutionKey, AgentContinuationCheckpoint>()

        override suspend fun commit(checkpoint: AgentContinuationCheckpoint): Boolean {
            if (!allowCommit) return false
            beforeCommit(checkpoint)
            checkpoints[checkpoint.executionKey] = checkpoint
            return true
        }

        override suspend fun read(executionKey: AgentExecutionKey): AgentContinuationCheckpoint? =
            checkpoints[executionKey]

        override suspend fun claim(executionKey: AgentExecutionKey, checkpointId: String): Boolean {
            val existing = checkpoints[executionKey] ?: return false
            if (existing.checkpointId != checkpointId) return false
            checkpoints.remove(executionKey)
            return true
        }

        override suspend fun discard(executionKey: AgentExecutionKey, checkpointId: String): Boolean {
            val existing = checkpoints[executionKey] ?: return true
            if (existing.checkpointId != checkpointId) return false
            checkpoints.remove(executionKey)
            return true
        }
    }

    private sealed interface ModelResponsePart {
        data class Text(val value: String) : ModelResponsePart

        data class Terminal(
            val finishReason: ModelFinishReason,
            val toolCalls: List<ModelToolCall> = emptyList(),
            val reasoningContent: String? = null,
        ) : ModelResponsePart
    }

    private class ModelResponseBuilder {
        private val text = StringBuilder()
        private var terminal: ModelResponsePart.Terminal? = null

        fun emit(part: ModelResponsePart) {
            when (part) {
                is ModelResponsePart.Text -> text.append(part.value)
                is ModelResponsePart.Terminal -> terminal = part
            }
        }

        fun build(): ModelResponse {
            val result = terminal ?: error("A fake model response needs a terminal result.")
            return ModelResponse(text.toString(), result.finishReason, result.toolCalls, result.reasoningContent)
        }
    }

    private suspend fun modelResponse(block: suspend ModelResponseBuilder.() -> Unit): ModelResponse =
        ModelResponseBuilder().apply { block() }.build()

    private object EmptyHistoryReader : HistoryReader {
        override suspend fun read(request: HistoryReadRequest) = HistoryReadPage(emptyList(), null, false)
    }

    private class TestHistoryImageReader(private val revokeAfterFirstRead: Boolean = false) : AuthorizedHistoryImageReader {
        val requests = mutableListOf<HistoryImageReadRequest>()

        override suspend fun read(request: HistoryReadRequest) = HistoryReadPage(emptyList(), null, false)

        override suspend fun readAuthorizedImage(request: HistoryImageReadRequest): ModelContentPart.Image? {
            requests += request
            return if (revokeAfterFirstRead && requests.size > 1) null else ModelContentPart.Image(byteArrayOf(1, 2, 3), "image/png")
        }
    }

    private object EmptySummaryStore : HistorySummaryStore {
        override suspend fun read(sessionId: String, upperBoundExclusive: Long): List<HistorySummary> = emptyList()

        override suspend fun commit(candidate: HistorySummaryCandidate) = SummaryCommitResult.RejectedStaleCoverage
    }
}

private fun agentTestTool(name: String) = ToolDefinition(
    id = "test.$name",
    name = name,
    description = "Test tool",
    parametersJsonSchema = """{"type":"object","properties":{},"additionalProperties":false}""",
    scopes = setOf(ToolScope.PERSONA_SESSION, ToolScope.MAIN_SESSION),
)
