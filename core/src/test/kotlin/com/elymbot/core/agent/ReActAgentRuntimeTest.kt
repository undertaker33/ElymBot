package com.elymbot.core.agent

import com.elymbot.core.context.ContextBudget
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.context.ConservativeContextTokenCounter
import com.elymbot.core.context.DefaultModelContextBudgetProvider
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentFailureKind
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.HistoryMessageStatus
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
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ReplySubmitter
import com.elymbot.core.contract.SummaryCommitResult
import com.elymbot.core.contract.ToolAccessContext
import com.elymbot.core.contract.ToolAccessDecision
import com.elymbot.core.contract.ToolAccessDenial
import com.elymbot.core.contract.ToolAccessPolicy
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolResultPage
import com.elymbot.core.contract.ToolResultReference
import com.elymbot.core.contract.ToolResultStore
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import com.elymbot.core.tool.ReplyToolSource
import com.elymbot.core.tool.ToolQueryToolSource
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReActAgentRuntimeTest {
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
            listOf(true, false, true, false, true, false),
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

        val events = runtime(gateway, maxModelCalls = 2).run(input).toList()
        val finished = events.last() as AgentEvent.Finished

        assertEquals(listOf("list"), order)
        assertEquals(2, gateway.requests.size)
        assertEquals(AgentTerminalStatus.COMPLETED, finished.status)
        assertFalse(finished.successfulSilence)
    }

    @Test
    fun laterReadOnlySuccessCannotHideFailureOrSideEffectAfterAcceptedReply() = runTest {
        suspend fun finishAfterUnsettledCall(name: String, status: ToolResultStatus): Pair<AgentEvent.Finished, List<String>> {
            val order = mutableListOf<String>()
            val gateway = FakeGateway { call, _ ->
                val requested = when (call) {
                    1 -> ModelToolCall("reply-id", "reply", """{"messages":[{"text":"queued"}]}""")
                    2 -> ModelToolCall("middle-id", name, "{}")
                    else -> ModelToolCall("list-id", "list", "{}")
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

        assertEquals(listOf("failed", "list"), failedToolOrder)
        assertEquals(listOf("write", "list"), sideEffectOrder)
        assertEquals(AgentTerminalStatus.FAILED, failedToolFinish.status)
        assertEquals(AgentFailureKind.EXECUTION_LIMIT, failedToolFinish.failure?.kind)
        assertEquals(AgentTerminalStatus.FAILED, sideEffectFinish.status)
        assertEquals(AgentFailureKind.EXECUTION_LIMIT, sideEffectFinish.failure?.kind)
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
    fun turnTimeoutWhileToolIsActiveEmitsInactiveTerminalSnapshot() = runTest {
        val gateway = FakeGateway { _, _ ->
            modelResponse {
                emit(
                    ModelResponsePart.Terminal(
                        ModelFinishReason.TOOL_CALLS,
                        listOf(ModelToolCall("blocking-id", "blocking", "{}")),
                    ),
                )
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

        val events = runtime(gateway, turnTimeoutMillis = 10, toolTimeoutMillis = 1_000)
            .run(request(toolSources = listOf(blockingTool)))
            .toList()
        val terminalSnapshot = events.filterIsInstance<AgentEvent.Snapshot>().last().value

        assertTrue(events.filterIsInstance<AgentEvent.Snapshot>().any { it.value.activeToolCall })
        assertEquals(AgentExecutionPhase.TIMED_OUT, terminalSnapshot.phase)
        assertFalse(terminalSnapshot.activeToolCall)
        assertEquals(AgentTerminalStatus.TIMED_OUT, (events.last() as AgentEvent.Finished).status)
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

    private fun runtime(
        gateway: FakeGateway,
        maxModelCalls: Int = 8,
        maxToolCalls: Int = 16,
        clock: Clock = Clock.systemUTC(),
        turnTimeoutMillis: Long = 20_000,
        toolTimeoutMillis: Long = 10_000,
    ) = ReActAgentRuntime(
        modelGateway = gateway,
        contextCompiler = ContextCompiler(
            historyReader = EmptyHistoryReader,
            summaryStore = EmptySummaryStore,
            modelGateway = gateway,
            budgetProvider = DefaultModelContextBudgetProvider(ContextBudget()),
        ),
        historyReader = EmptyHistoryReader,
        maxModelCalls = maxModelCalls,
        maxToolCalls = maxToolCalls,
        toolTimeoutMillis = toolTimeoutMillis,
        turnTimeoutMillis = turnTimeoutMillis,
        clock = clock,
    )

    private fun request(toolSources: List<ToolSource> = emptyList()) = AgentRequest(
        sessionId = "session-1",
        executionId = "execution-1",
        attemptId = "attempt-1",
        turnSequence = 10,
        historyUpperBoundExclusive = 10,
        persona = PersonaPrompt("persona-1", "Persona", "Be helpful."),
        primaryModel = selection("model-1", CapabilityStatus.SUPPORTED),
        currentInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("Question?"))),
        toolScope = ToolScope.PERSONA_SESSION,
        toolSources = toolSources,
        replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(emptyList()) },
    )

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
