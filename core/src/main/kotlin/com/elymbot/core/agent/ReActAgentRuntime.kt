package com.elymbot.core.agent

import com.elymbot.core.context.CompiledContext
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.context.ContextLimitExceededException
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentControlRejection
import com.elymbot.core.contract.AgentControlRequest
import com.elymbot.core.contract.AgentControlResult
import com.elymbot.core.contract.AgentFailure
import com.elymbot.core.contract.AgentFailureKind
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentExecutionSnapshot
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentRuntimeControl
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.AskUserReplyDeliveryLookup
import com.elymbot.core.contract.AskUserSubmissionMetadata
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.HistoryReader
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelMessage
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelRequestException
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ModelRole
import com.elymbot.core.contract.ModelSelection
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ModelToolDefinition
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ToolAccessContext
import com.elymbot.core.contract.ToolEffectCertainty
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolExecutionErrorCode
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolRetryDisposition
import com.elymbot.core.contract.ToolQueryReceipt
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ModelContentPart.Text
import com.elymbot.core.tool.HistoryReadToolSource
import com.elymbot.core.tool.ReplyToolSource
import com.elymbot.core.tool.AskUserQuestionToolSource
import com.elymbot.core.tool.DefaultToolResultMaterializer
import com.elymbot.core.tool.ToolResultReadToolSource
import com.elymbot.core.tool.ToolRegistry
import com.elymbot.core.tool.ToolQueryToolSource
import java.time.Clock
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Runs ordered tool turns. [turnTimeoutMillis] bounds active model calls; user pause and AskUser
 * waits are not timed as active work.
 */
class ReActAgentRuntime(
    private val modelGateway: ModelGateway,
    private val contextCompiler: ContextCompiler,
    private val historyReader: HistoryReader,
    private val maxModelCalls: Int = DEFAULT_MAX_MODEL_CALLS,
    private val maxToolCalls: Int = DEFAULT_MAX_TOOL_CALLS,
    private val toolTimeoutMillis: Long = ToolRegistry.DEFAULT_TOOL_TIMEOUT_MILLIS,
    private val turnTimeoutMillis: Long = DEFAULT_TURN_TIMEOUT_MILLIS,
    private val clock: Clock = Clock.systemUTC(),
) : AgentRuntime, AgentRuntimeControl {
    private val activeControls = ConcurrentHashMap<AgentExecutionKey, AgentControlCoordinator>()

    init {
        require(maxModelCalls > 0)
        require(maxToolCalls >= 0)
        require(toolTimeoutMillis > 0)
        require(turnTimeoutMillis > 0)
    }

    override fun run(request: AgentRequest): Flow<AgentEvent> = channelFlow {
        val coordinator = AgentControlCoordinator(request.executionKey)
        if (activeControls.putIfAbsent(request.executionKey, coordinator) != null) {
            send(
                AgentEvent.Snapshot(
                    AgentExecutionSnapshot(
                        executionKey = request.executionKey,
                        phase = AgentExecutionPhase.FAILED,
                        failureKind = AgentFailureKind.INTERNAL,
                    ),
                ),
            )
            send(
                finished(
                    request,
                    AgentTerminalStatus.FAILED,
                    AgentFailure(AgentFailureKind.INTERNAL, retryable = false),
                ),
            )
            return@channelFlow
        }
        val ownerJob = currentCoroutineContext()[Job]
        var modelCallCount = 0
        var toolCallCount = 0
        var activeToolCall = false
        var terminalPhase: AgentExecutionPhase? = null
        suspend fun emitSnapshot(phase: AgentExecutionPhase, failureKind: AgentFailureKind? = null) {
            if (phase != AgentExecutionPhase.RUNNING) activeToolCall = false
            send(
                AgentEvent.Snapshot(
                    AgentExecutionSnapshot(
                        executionKey = request.executionKey,
                        phase = phase,
                        modelCallCount = modelCallCount,
                        toolCallCount = toolCallCount,
                        activeToolCall = activeToolCall,
                        failureKind = failureKind,
                    ),
                ),
            )
        }
        suspend fun retireControl(phase: AgentExecutionPhase): AgentExecutionPhase {
            val settledPhase = withContext(NonCancellable) {
                val effectivePhase = coordinator.finish(phase)
                activeControls.remove(request.executionKey, coordinator)
                effectivePhase
            }
            terminalPhase = settledPhase
            return settledPhase
        }
        suspend fun finishRun(
            status: AgentTerminalStatus,
            failure: AgentFailure? = null,
            successfulSilence: Boolean = false,
        ) {
            val settledPhase = retireControl(phaseFor(status))
            val settledStatus = if (settledPhase == AgentExecutionPhase.INTERRUPTED) {
                AgentTerminalStatus.INTERRUPTED
            } else {
                status
            }
            val settledFailure = failure.takeUnless { settledStatus == AgentTerminalStatus.INTERRUPTED }
            emitSnapshot(settledPhase, settledFailure?.kind)
            send(
                finished(
                    request,
                    settledStatus,
                    settledFailure,
                    successfulSilence = successfulSilence && settledStatus == AgentTerminalStatus.COMPLETED,
                ),
            )
        }
        try {
            emitSnapshot(AgentExecutionPhase.RUNNING)
            val successfullySilent = runTurn(
                originalRequest = request,
                coordinator = coordinator,
                emitEvent = { event -> send(event) },
                emitProgressSnapshot = { models, tools, active ->
                    modelCallCount = models
                    toolCallCount = tools
                    activeToolCall = active
                    emitSnapshot(AgentExecutionPhase.RUNNING)
                },
                emitPhaseSnapshot = { phase -> emitSnapshot(phase) },
            )
            finishRun(AgentTerminalStatus.COMPLETED, successfulSilence = successfullySilent)
        } catch (timeout: TimeoutCancellationException) {
            if (ownerJob?.isActive == false) throw timeout
            finishRun(
                AgentTerminalStatus.TIMED_OUT,
                AgentFailure(AgentFailureKind.NETWORK, retryable = true),
            )
        } catch (_: AgentRunStopped) {
            finishRun(AgentTerminalStatus.INTERRUPTED)
        } catch (failure: AgentRunFailure) {
            finishRun(failure.status, failure.failure)
        } catch (limit: ContextLimitExceededException) {
            finishRun(
                AgentTerminalStatus.CONTEXT_LIMIT,
                AgentFailure(AgentFailureKind.CONTEXT_LIMIT, retryable = false),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            finishRun(
                AgentTerminalStatus.FAILED,
                AgentFailure(AgentFailureKind.INTERNAL, retryable = false),
            )
        } finally {
            withContext(NonCancellable) {
                coordinator.finish(terminalPhase ?: AgentExecutionPhase.INTERRUPTED)
                activeControls.remove(request.executionKey, coordinator)
            }
        }
    }.buffer(Channel.RENDEZVOUS)

    override suspend fun control(request: AgentControlRequest): AgentControlResult =
        activeControls[request.executionKey]?.submit(request)
            ?: AgentControlResult.Rejected(AgentControlRejection.STALE_EXECUTION)

    override suspend fun notifyAskUserReplyDelivered(
        executionKey: AgentExecutionKey,
        submissionMessageId: String,
    ): AgentControlResult = activeControls[executionKey]?.notifyAskUserReplyDelivered(
        reportedExecutionKey = executionKey,
        submissionMessageId = submissionMessageId,
    ) ?: AgentControlResult.Rejected(AgentControlRejection.STALE_EXECUTION)

    private suspend fun runTurn(
        originalRequest: AgentRequest,
        coordinator: AgentControlCoordinator,
        emitEvent: suspend (AgentEvent) -> Unit,
        emitProgressSnapshot: suspend (modelCalls: Int, toolCalls: Int, activeToolCall: Boolean) -> Unit,
        emitPhaseSnapshot: suspend (phase: AgentExecutionPhase) -> Unit,
    ): Boolean {
        val localTimeInstruction = localTimeInstruction(originalRequest)
        val request = prepareVision(originalRequest, coordinator, emitPhaseSnapshot)
        val askUserDeliveryLookup = request.replySubmitter as? AskUserReplyDeliveryLookup
        // UNKNOWN means there is no capability evidence, not that the provider refused tools.
        if (request.primaryModel.capabilities.structuredToolCalls == CapabilityStatus.UNSUPPORTED) {
            throw AgentRunFailure(
                AgentTerminalStatus.FAILED,
                AgentFailure(AgentFailureKind.MODEL_REJECTED, retryable = false),
            )
        }
        val replyToolSource = ReplyToolSource(request.replySubmitter)
        val registrations = buildList {
            addAll(request.toolRegistrations)
            add(ToolRegistration(replyToolSource))
            add(ToolRegistration(HistoryReadToolSource(historyReader)))
            request.toolResultStore?.let { store ->
                add(ToolRegistration(ToolResultReadToolSource(store)))
            }
            if (askUserDeliveryLookup != null) {
                add(ToolRegistration(AskUserQuestionToolSource(request.replySubmitter)))
            }
        }
        val registry = try {
            ToolRegistry(
                sources = request.toolSources,
                executionTimeoutMillis = toolTimeoutMillis,
                registrations = registrations,
                accessPolicy = request.toolAccessPolicy,
                resultMaterializer = DefaultToolResultMaterializer(store = request.toolResultStore),
            )
        } catch (_: IllegalArgumentException) {
            throw AgentRunFailure(
                AgentTerminalStatus.FAILED,
                AgentFailure(AgentFailureKind.INTERNAL, retryable = false),
            )
        }
        val toolAccessContext = ToolAccessContext(
            scope = request.toolScope,
            sessionId = request.sessionId,
            executionId = request.executionId,
            attemptId = request.attemptId,
            turnSequence = request.turnSequence,
            historyUpperBoundExclusive = request.historyUpperBoundExclusive,
            inputMessage = request.inputMessage,
        ).withTurnInitiator(request.turnInitiator)
        var queryReceipts = emptySet<ToolQueryReceipt>()
        val batches = mutableListOf<List<ModelMessage>>()
        var toolBatchSummary: String? = null
        var modelCalls = 0
        var toolCalls = 0
        var toolStepOrdinal = 0
        var replyToolAttempted = false
        var acceptedReplies = 0
        var missingReplyCorrectionUsed = false
        var repairableReplyCorrectionUsed = false
        var replyCorrectionInstruction: String? = null
        var unresolvedReplyRejection = false
        var acceptedReplyTailSafeToClose = false
        var contextRecoveryUsed = false

        suspend fun applyControlsAtSafeBoundary(): AgentMessage? {
            while (true) {
                when (val directive = coordinator.nextAtSafeBoundary()) {
                    AgentControlDirective.Continue -> return null
                    AgentControlDirective.Pause -> emitPhaseSnapshot(AgentExecutionPhase.PAUSED)
                    AgentControlDirective.Resume -> emitPhaseSnapshot(AgentExecutionPhase.RUNNING)
                    AgentControlDirective.AskUserDelivered -> emitPhaseSnapshot(AgentExecutionPhase.WAITING_FOR_ANSWER)
                    AgentControlDirective.Stop -> {
                        emitPhaseSnapshot(AgentExecutionPhase.STOPPING)
                        throw AgentRunStopped()
                    }
                    AgentControlDirective.Terminated -> throw AgentRunStopped()
                    is AgentControlDirective.Answer -> {
                        emitPhaseSnapshot(AgentExecutionPhase.RUNNING)
                        return directive.message
                    }
                    is AgentControlDirective.Steer -> {
                        emitPhaseSnapshot(AgentExecutionPhase.RUNNING)
                        return directive.message
                    }
                }
            }
        }

        fun appendControlMessage(message: AgentMessage) {
            val content = message.segments.mapNotNull { segment ->
                when (segment) {
                    is AgentMessageSegment.Text -> Text(segment.value)
                    is AgentMessageSegment.Image -> Text("[An image attachment accompanied this same-turn message.] ")
                    is AgentMessageSegment.Audio -> Text("[An audio attachment accompanied this same-turn message.] ")
                    is AgentMessageSegment.Video -> Text("[A video attachment accompanied this same-turn message.] ")
                    is AgentMessageSegment.File -> Text("[A file attachment accompanied this same-turn message.] ")
                }
            }
            batches += listOf(ModelMessage(role = ModelRole.USER, content = content))
        }

        fun appendClosedToolCalls(
            destination: MutableList<ModelMessage>,
            calls: List<ModelToolCall>,
            startIndex: Int,
            reason: String,
        ) {
            for (index in startIndex until calls.size) {
                val call = calls[index]
                destination += ModelMessage(
                    role = ModelRole.TOOL,
                    content = listOf(Text(reason)),
                    toolCallId = call.callId,
                )
            }
        }

        fun closeUnstartedModelCalls(modelAttempt: ModelResponse, reason: String) {
            val calls = modelAttempt.toolCalls
            if (modelAttempt.finishReason != ModelFinishReason.TOOL_CALLS || calls.isEmpty() ||
                calls.any { it.callId.isBlank() } || calls.map { it.callId }.toSet().size != calls.size
            ) {
                return
            }
            toolStepOrdinal += 1
            val closedBatch = mutableListOf(
                ModelMessage(
                    role = ModelRole.ASSISTANT,
                    content = modelAttempt.text.takeIf(String::isNotEmpty)?.let { listOf(Text(it)) }.orEmpty(),
                    toolCallId = null,
                    toolCalls = calls,
                    reasoningContent = modelAttempt.reasoningContent,
                ),
            )
            appendClosedToolCalls(closedBatch, calls, 0, reason)
            batches.add(closedBatch)
        }

        while (true) {
            val pendingControlMessage = applyControlsAtSafeBoundary()
            if (pendingControlMessage != null) {
                appendControlMessage(pendingControlMessage)
                continue
            }
            if (modelCalls >= maxModelCalls) {
                if (acceptedReplies > 0 && !unresolvedReplyRejection && acceptedReplyTailSafeToClose) return false
                throw AgentRunFailure(
                    AgentTerminalStatus.FAILED,
                    AgentFailure(AgentFailureKind.EXECUTION_LIMIT, retryable = false),
                )
            }
            val tools = registry.definitionsFor(toolAccessContext, queryReceipts).map { definition ->
                ModelToolDefinition(definition.name, definition.description, definition.parametersJsonSchema)
            }
            if (tools.none { it.name == ReplyToolSource.TOOL_NAME }) throw protocolFailure()
            modelCalls += 1
            emitProgressSnapshot(modelCalls, toolCalls, false)
            var compiled = try {
                contextCompiler.compile(
                    request,
                    tools,
                    batches,
                    toolBatchSummary = toolBatchSummary,
                    hostInstruction = listOfNotNull(localTimeInstruction, replyCorrectionInstruction).joinToString("\n"),
                )
            } catch (limit: ContextLimitExceededException) {
                throw limit
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw AgentRunFailure(
                    AgentTerminalStatus.FAILED,
                    AgentFailure(AgentFailureKind.INTERNAL, retryable = false),
                )
            }
            toolBatchSummary = compiled.toolBatchSummary
            if (compiled.droppedToolBatchCount > 0) {
                repeat(compiled.droppedToolBatchCount.coerceAtMost(batches.size)) { batches.removeAt(0) }
            }

            val modelAttempt = try {
                val initialAttempt = requestModelOrControl(request, compiled, coordinator)
                if (initialAttempt == null) {
                    val controlMessage = applyControlsAtSafeBoundary()
                    if (controlMessage != null) appendControlMessage(controlMessage)
                    continue
                }
                val initialControl = try {
                    applyControlsAtSafeBoundary()
                } catch (stopped: AgentRunStopped) {
                    closeUnstartedModelCalls(
                        initialAttempt,
                        "Tool call was closed without execution because the turn was stopped.",
                    )
                    throw stopped
                }
                if (initialControl != null) {
                    closeUnstartedModelCalls(
                        initialAttempt,
                        "Tool call was closed without execution because the turn was steered.",
                    )
                    appendControlMessage(initialControl)
                    continue
                }
                initialAttempt
            } catch (contextLimit: ModelRequestException.ContextLimit) {
                val preRecoveryControl = applyControlsAtSafeBoundary()
                if (preRecoveryControl != null) {
                    appendControlMessage(preRecoveryControl)
                    continue
                }
                if (contextRecoveryUsed || modelCalls >= maxModelCalls) {
                    throw AgentRunFailure(
                        AgentTerminalStatus.CONTEXT_LIMIT,
                        AgentFailure(AgentFailureKind.CONTEXT_LIMIT, retryable = false),
                    )
                }
                contextRecoveryUsed = true
                modelCalls += 1
                emitProgressSnapshot(modelCalls, toolCalls, false)
                compiled = try {
                    contextCompiler.recoverAfterContextLimit(
                        request,
                        tools,
                        activeToolBatches = batches,
                        toolBatchSummary = toolBatchSummary,
                        hostInstruction = listOfNotNull(localTimeInstruction, replyCorrectionInstruction).joinToString("\n"),
                    )
                } catch (limit: ContextLimitExceededException) {
                    throw limit
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    throw AgentRunFailure(
                        AgentTerminalStatus.FAILED,
                        AgentFailure(AgentFailureKind.INTERNAL, retryable = false),
                    )
                }
                toolBatchSummary = compiled.toolBatchSummary
                if (compiled.droppedToolBatchCount > 0) {
                    repeat(compiled.droppedToolBatchCount.coerceAtMost(batches.size)) { batches.removeAt(0) }
                }
                val postRecoveryControl = applyControlsAtSafeBoundary()
                if (postRecoveryControl != null) {
                    appendControlMessage(postRecoveryControl)
                    continue
                }
                val recoveredAttempt = try {
                    requestModelOrControl(request, compiled, coordinator)
                } catch (retryFailure: ModelRequestException.ContextLimit) {
                    throw AgentRunFailure(
                        AgentTerminalStatus.CONTEXT_LIMIT,
                        AgentFailure(AgentFailureKind.CONTEXT_LIMIT, retryable = false),
                    )
                } catch (retryFailure: ModelRequestException) {
                    throw retryFailure.toAgentRunFailure()
                }
                if (recoveredAttempt == null) {
                    val controlMessage = applyControlsAtSafeBoundary()
                    if (controlMessage != null) appendControlMessage(controlMessage)
                    continue
                }
                val recoveredControl = try {
                    applyControlsAtSafeBoundary()
                } catch (stopped: AgentRunStopped) {
                    closeUnstartedModelCalls(
                        recoveredAttempt,
                        "Tool call was closed without execution because the turn was stopped.",
                    )
                    throw stopped
                }
                if (recoveredControl != null) {
                    closeUnstartedModelCalls(
                        recoveredAttempt,
                        "Tool call was closed without execution because the turn was steered.",
                    )
                    appendControlMessage(recoveredControl)
                    continue
                }
                recoveredAttempt
            } catch (failure: ModelRequestException) {
                throw failure.toAgentRunFailure()
            }
            when (modelAttempt.finishReason) {
                ModelFinishReason.STOP -> {
                    if (modelAttempt.toolCalls.isNotEmpty()) throw protocolFailure()
                    if (modelAttempt.text.isNotBlank()) {
                        if (acceptedReplies > 0 && !unresolvedReplyRejection) return false
                        if (acceptedReplies == 0 && !unresolvedReplyRejection &&
                            !missingReplyCorrectionUsed && modelCalls < maxModelCalls
                        ) {
                            missingReplyCorrectionUsed = true
                            replyCorrectionInstruction = UNSENT_REPLY_CORRECTION
                            continue
                        }
                        if (acceptedReplies == 0 && !unresolvedReplyRejection && missingReplyCorrectionUsed) {
                            submitUnsentPlainText(request, modelAttempt.text, toolStepOrdinal)
                            return false
                        }
                        throw protocolFailure()
                    }
                    if (modelAttempt.text.isBlank() && unresolvedReplyRejection) throw protocolFailure()
                    if (modelAttempt.text.isBlank() && acceptedReplies == 0) {
                        if (replyToolAttempted || missingReplyCorrectionUsed || repairableReplyCorrectionUsed) {
                            throw protocolFailure()
                        }
                        return true
                    }
                    return false
                }

                ModelFinishReason.OUTPUT_LIMIT -> {
                    if (modelAttempt.toolCalls.isNotEmpty()) throw protocolFailure()
                    throw AgentRunFailure(
                        AgentTerminalStatus.OUTPUT_LIMIT,
                        AgentFailure(AgentFailureKind.OUTPUT_LIMIT, retryable = true),
                    )
                }

                ModelFinishReason.TOOL_CALLS -> {
                    if (modelAttempt.toolCalls.isEmpty()) throw protocolFailure()
                    if (modelAttempt.toolCalls.map { it.callId }.any(String::isBlank) ||
                        modelAttempt.toolCalls.map { it.callId }.toSet().size != modelAttempt.toolCalls.size
                    ) {
                        throw protocolFailure()
                    }
                    val assistantMessage = ModelMessage(
                        role = ModelRole.ASSISTANT,
                        content = modelAttempt.text.takeIf(String::isNotEmpty)?.let { listOf(Text(it)) }.orEmpty(),
                        toolCallId = null,
                        toolCalls = modelAttempt.toolCalls,
                        reasoningContent = modelAttempt.reasoningContent,
                    )
                    val batchMessages = mutableListOf(assistantMessage)
                    var exceededToolLimit = false
                    var replyRejected = false
                    var replyCorrectionAllowed = true
                    var replyExecutionFailed = false
                    var replyAcceptedInBatch = false
                    val currentToolStepOrdinal = toolStepOrdinal++
                    val receiptsForModelBatch = queryReceipts
                    var newlyQueriedReceipts = emptySet<ToolQueryReceipt>()
                    var steeringAfterBatch: AgentMessage? = null
                    var stopAfterBatch = false
                    var askUserSubmission: AskUserSubmissionMetadata? = null
                    for ((toolCallOrdinal, call) in modelAttempt.toolCalls.withIndex()) {
                        val controlMessage = try {
                            applyControlsAtSafeBoundary()
                        } catch (stopped: AgentRunStopped) {
                            appendClosedToolCalls(
                                batchMessages,
                                modelAttempt.toolCalls,
                                toolCallOrdinal,
                                "Tool call was closed without execution because the turn was stopped.",
                            )
                            stopAfterBatch = true
                            break
                        }
                        if (controlMessage != null) {
                            appendClosedToolCalls(
                                batchMessages,
                                modelAttempt.toolCalls,
                                toolCallOrdinal,
                                "Tool call was closed without execution because the turn was steered.",
                            )
                            steeringAfterBatch = controlMessage
                            break
                        }
                        val isReplyCall = call.name == ReplyToolSource.TOOL_NAME
                        if (isReplyCall) replyToolAttempted = true
                        val acceptedReplyBatchCountBefore = if (isReplyCall) replyToolSource.acceptedBatchCount else 0
                        val result = if (toolCalls >= maxToolCalls) {
                            exceededToolLimit = true
                            ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, "Tool execution limit reached.")
                        } else {
                            toolCalls += 1
                            emitProgressSnapshot(modelCalls, toolCalls, false)
                            val execution = registry.executeObserved(
                                call = call,
                                context = ToolExecutionContext(
                                    sessionId = request.sessionId,
                                    turnSequence = request.turnSequence,
                                    attemptId = request.attemptId,
                                    historyUpperBoundExclusive = request.historyUpperBoundExclusive,
                                    scope = request.toolScope,
                                    executionId = request.executionId,
                                    inputMessage = request.inputMessage,
                                    toolStepOrdinal = currentToolStepOrdinal,
                                    toolCallOrdinal = toolCallOrdinal,
                                ).withTurnInitiator(request.turnInitiator),
                                queryReceipts = receiptsForModelBatch,
                                onExecutionState = { active ->
                                    emitEvent(AgentEvent.ToolProgress(request.executionId, request.attemptId, active))
                                    emitProgressSnapshot(modelCalls, toolCalls, active)
                                },
                                onProgress = {},
                            )
                            if (call.name == ToolQueryToolSource.TOOL_NAME &&
                                execution.materialization.modelResult.status == ToolResultStatus.SUCCESS
                            ) {
                                newlyQueriedReceipts = newlyQueriedReceipts + execution.queryReceipts
                            }
                            if (execution.askUserSubmission != null) {
                                if (execution.askUserSubmission.executionKey != request.executionKey ||
                                    execution.materialization.modelResult.status != ToolResultStatus.SUCCESS
                                ) {
                                    throw protocolFailure()
                                }
                                askUserSubmission = execution.askUserSubmission
                                    coordinator.expectAskUserReplyDelivery(askUserSubmission.submissionMessageId)
                            }
                            execution.materialization.modelResult
                        }
                        val acceptedReplyOnThisCall = isReplyCall && result.status == ToolResultStatus.SUCCESS &&
                            replyToolSource.acceptedBatchCount > acceptedReplyBatchCountBefore
                        if (acceptedReplyOnThisCall) {
                            acceptedReplies += 1
                            replyAcceptedInBatch = true
                            acceptedReplyTailSafeToClose = true
                        } else if (acceptedReplies > 0 &&
                            (result.status != ToolResultStatus.SUCCESS ||
                                (!isReplyCall && !registry.isReadOnly(call)))
                        ) {
                            acceptedReplyTailSafeToClose = false
                        }
                        if (isReplyCall && result.status == ToolResultStatus.REJECTED) {
                            replyRejected = true
                            replyCorrectionAllowed = replyCorrectionAllowed && result.canCorrectReply()
                        }
                        if (isReplyCall && result.status == ToolResultStatus.FAILED) {
                            replyExecutionFailed = true
                        }
                        batchMessages += ModelMessage(
                            role = ModelRole.TOOL,
                            content = listOf(Text(result.content)),
                            toolCallId = call.callId,
                        )
                        if (askUserSubmission != null) {
                            appendClosedToolCalls(
                                batchMessages,
                                modelAttempt.toolCalls,
                                toolCallOrdinal + 1,
                                "Tool call was closed without execution while the run waits for the user's answer.",
                            )
                            break
                        }
                    }
                    queryReceipts = queryReceipts + newlyQueriedReceipts
                    batches += batchMessages
                    if (stopAfterBatch) throw AgentRunStopped()
                    if (replyRejected) unresolvedReplyRejection = true
                    if (replyExecutionFailed) {
                        throw AgentRunFailure(
                            AgentTerminalStatus.FAILED,
                            AgentFailure(AgentFailureKind.INTERNAL, retryable = false),
                        )
                    }
                    if (exceededToolLimit) {
                        throw AgentRunFailure(
                            AgentTerminalStatus.FAILED,
                            AgentFailure(AgentFailureKind.TOOL_LIMIT, retryable = false),
                        )
                    }
                    if (replyAcceptedInBatch) {
                        unresolvedReplyRejection = false
                        replyCorrectionInstruction = null
                    }
                    if (askUserSubmission != null) {
                        val metadata = askUserSubmission
                        val delivered = try {
                            checkNotNull(askUserDeliveryLookup).isReplyDelivered(
                                metadata.executionKey,
                                metadata.submissionMessageId,
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            throw AgentRunFailure(
                                AgentTerminalStatus.FAILED,
                                AgentFailure(AgentFailureKind.INTERNAL, retryable = false),
                            )
                        }
                        if (delivered) {
                            coordinator.notifyAskUserReplyDelivered(
                                metadata.executionKey,
                                metadata.submissionMessageId,
                            )
                        }
                        val answerOrSteering = applyControlsAtSafeBoundary()
                        if (answerOrSteering != null) {
                            appendControlMessage(answerOrSteering)
                        }
                    }
                    if (replyRejected) {
                        if (replyCorrectionAllowed && !repairableReplyCorrectionUsed && modelCalls < maxModelCalls) {
                            repairableReplyCorrectionUsed = true
                            replyCorrectionInstruction = REJECTED_REPLY_CORRECTION
                            if (steeringAfterBatch != null) {
                                appendControlMessage(steeringAfterBatch)
                            }
                            continue
                        }
                        throw protocolFailure()
                    }
                    if (steeringAfterBatch != null) {
                        appendControlMessage(steeringAfterBatch)
                        continue
                    }
                }
            }
        }
    }

    private suspend fun requestModel(
        request: AgentRequest,
        compiled: CompiledContext,
    ): ModelResponse {
        try {
            return modelGateway.complete(
                ModelRequest(
                    model = request.primaryModel.reference,
                    messages = compiled.messages,
                    tools = compiled.toolDefinitions,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ModelRequestException) {
            throw failure
        } catch (_: Exception) {
            throw ModelRequestException.Protocol("The model response could not be completed.")
        }
    }

    private suspend fun requestModelOrControl(
        request: AgentRequest,
        compiled: CompiledContext,
        coordinator: AgentControlCoordinator,
    ): ModelResponse? = requestActiveStepOrControl(coordinator) {
        requestModel(request, compiled)
    }

    private suspend fun <T> requestActiveStepOrControl(
        coordinator: AgentControlCoordinator,
        request: suspend () -> T,
    ): T? = withTimeout(turnTimeoutMillis) {
        supervisorScope {
            val activeStep = async { request() }
            val completion = Channel<ActiveStepRaceResult<T>>(capacity = 1)
            val activeStepWaiter = launch {
                try {
                    completion.send(ActiveStepRaceResult.Response(activeStep.await()))
                } catch (failure: Throwable) {
                    if (isActive) completion.send(ActiveStepRaceResult.Failure(failure)) else throw failure
                }
            }
            val controlWaiter = launch {
                coordinator.awaitSignal()
                completion.send(ActiveStepRaceResult.Control)
            }
            try {
                when (val result = completion.receive()) {
                    is ActiveStepRaceResult.Response -> result.response
                    is ActiveStepRaceResult.Failure -> throw result.failure
                    ActiveStepRaceResult.Control -> {
                        activeStep.cancelAndJoin()
                        null
                    }
                }
            } finally {
                activeStep.cancelAndJoin()
                activeStepWaiter.cancelAndJoin()
                controlWaiter.cancelAndJoin()
                completion.close()
            }
        }
    }

    private suspend fun submitUnsentPlainText(
        request: AgentRequest,
        text: String,
        toolStepOrdinal: Int,
    ) {
        val messages = splitFallbackReply(text)
        val submission = ReplySubmission(
            context = ReplySubmissionContext(
                sessionId = request.sessionId,
                executionId = request.executionId,
                attemptId = request.attemptId,
                turnSequence = request.turnSequence,
                toolStepOrdinal = toolStepOrdinal,
                toolCallOrdinal = 0,
                toolCallId = FALLBACK_REPLY_TOOL_CALL_ID,
            ),
            messages = messages,
        )
        val result = try {
            request.replySubmitter.submit(submission)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw AgentRunFailure(
                AgentTerminalStatus.FAILED,
                AgentFailure(AgentFailureKind.INTERNAL, retryable = false),
            )
        }
        when (result) {
            is ReplySubmissionResult.Accepted -> Unit
            is ReplySubmissionResult.Rejected -> throw protocolFailure()
            is ReplySubmissionResult.Failed -> throw AgentRunFailure(
                AgentTerminalStatus.FAILED,
                AgentFailure(AgentFailureKind.INTERNAL, retryable = false),
            )
        }
    }

    private fun splitFallbackReply(text: String): List<ReplyMessage> {
        val messages = mutableListOf<ReplyMessage>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + ReplyToolSource.MAX_MESSAGE_CHARACTERS, text.length)
            if (end < text.length && Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) {
                end -= 1
            }
            val chunk = text.substring(start, end)
            if (chunk.isNotBlank()) messages += ReplyMessage(text = chunk, suggestedDelayMillis = 0)
            start = end
        }
        if (messages.isEmpty()) throw protocolFailure()
        return messages
    }

    private fun localTimeInstruction(request: AgentRequest): String? {
        val zoneId = request.localTimeZoneId?.let { id -> runCatching { ZoneId.of(id) }.getOrNull() } ?: return null
        val localTime = DateTimeFormatter
            .ofPattern("uuuu-MM-dd'T'HH:mm '['VV']'", Locale.ROOT)
            .format(clock.instant().atZone(zoneId))
        return "Current local date and time: $localTime"
    }

    private suspend fun prepareVision(
        original: AgentRequest,
        coordinator: AgentControlCoordinator,
        emitPhaseSnapshot: suspend (AgentExecutionPhase) -> Unit,
    ): AgentRequest {
        var request = original
        val images = request.currentInput.content.filterIsInstance<ModelContentPart.Image>()
        if (images.isEmpty()) return request
        when (request.primaryModel.capabilities.vision) {
            CapabilityStatus.SUPPORTED -> return request
            CapabilityStatus.UNKNOWN -> throw AgentRunFailure(
                AgentTerminalStatus.FAILED,
                AgentFailure(AgentFailureKind.VISION_CAPABILITY_UNKNOWN, retryable = false),
            )

            CapabilityStatus.UNSUPPORTED -> Unit
        }
        val vision = request.visionModel ?: throw AgentRunFailure(
            AgentTerminalStatus.FAILED,
            AgentFailure(AgentFailureKind.VISION_MODEL_MISSING, retryable = false),
        )
        when (vision.capabilities.vision) {
            CapabilityStatus.UNSUPPORTED -> throw AgentRunFailure(
                AgentTerminalStatus.FAILED,
                AgentFailure(AgentFailureKind.VISION_MODEL_MISSING, retryable = false),
            )

            CapabilityStatus.UNKNOWN -> throw AgentRunFailure(
                AgentTerminalStatus.FAILED,
                AgentFailure(AgentFailureKind.VISION_CAPABILITY_UNKNOWN, retryable = false),
            )

            CapabilityStatus.SUPPORTED -> Unit
        }
        while (true) {
            val description = requestActiveStepOrControl(coordinator) {
                requestVisionDescription(vision, images)
            }
            if (description != null) {
                val content = buildList<ModelContentPart> {
                    addAll(request.currentInput.content.filterIsInstance<Text>())
                    add(Text("Image description:\n$description"))
                }
                return request.copy(currentInput = request.currentInput.copy(content = content))
            }

            while (true) {
                when (val directive = coordinator.nextAtSafeBoundary()) {
                    AgentControlDirective.Continue -> break
                    AgentControlDirective.Pause -> emitPhaseSnapshot(AgentExecutionPhase.PAUSED)
                    AgentControlDirective.Resume -> emitPhaseSnapshot(AgentExecutionPhase.RUNNING)
                    AgentControlDirective.AskUserDelivered -> emitPhaseSnapshot(AgentExecutionPhase.WAITING_FOR_ANSWER)
                    AgentControlDirective.Stop,
                    AgentControlDirective.Terminated -> throw AgentRunStopped()

                    is AgentControlDirective.Answer -> {
                        emitPhaseSnapshot(AgentExecutionPhase.RUNNING)
                        request = appendControlToInput(request, directive.message)
                    }

                    is AgentControlDirective.Steer -> {
                        emitPhaseSnapshot(AgentExecutionPhase.RUNNING)
                        request = appendControlToInput(request, directive.message)
                    }
                }
            }
        }
    }

    private fun appendControlToInput(request: AgentRequest, message: AgentMessage): AgentRequest {
        val content = message.segments.mapNotNull { segment ->
            when (segment) {
                is AgentMessageSegment.Text -> Text(segment.value)
                is AgentMessageSegment.Image -> Text("[An image attachment accompanied this same-turn message.] ")
                is AgentMessageSegment.Audio -> Text("[An audio attachment accompanied this same-turn message.] ")
                is AgentMessageSegment.Video -> Text("[A video attachment accompanied this same-turn message.] ")
                is AgentMessageSegment.File -> Text("[A file attachment accompanied this same-turn message.] ")
            }
        }
        return request.copy(currentInput = request.currentInput.copy(content = request.currentInput.content + content))
    }

    private suspend fun requestVisionDescription(
        vision: ModelSelection,
        images: List<ModelContentPart.Image>,
    ): String {
        val response = try {
            modelGateway.complete(
                ModelRequest(
                    model = vision.reference,
                    messages = listOf(
                        ModelMessage(
                            role = ModelRole.SYSTEM,
                            content = listOf(Text("Describe the attached image content objectively and concisely. Do not answer a user question.")),
                        ),
                        ModelMessage(
                            role = ModelRole.USER,
                            content = listOf(Text("Describe the attached image or images.")) + images,
                        ),
                    ),
                    maxOutputTokens = MAX_VISION_DESCRIPTION_TOKENS,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ModelRequestException) {
            throw failure.toAgentRunFailure()
        } catch (_: Exception) {
            throw protocolFailure()
        }
        val text = response.text.trim()
        if (response.finishReason != ModelFinishReason.STOP || response.toolCalls.isNotEmpty() || text.isEmpty()) {
            throw AgentRunFailure(
                AgentTerminalStatus.FAILED,
                AgentFailure(AgentFailureKind.MODEL_REJECTED, retryable = false),
            )
        }
        return text.take(MAX_VISION_DESCRIPTION_CHARACTERS)
    }

    private fun ModelRequestException.toAgentRunFailure(): AgentRunFailure = when (this) {
        is ModelRequestException.Network -> AgentRunFailure(
            AgentTerminalStatus.FAILED,
            AgentFailure(AgentFailureKind.NETWORK, retryable = true),
        )

        is ModelRequestException.HttpStatus -> if (statusCode == 401 || statusCode == 403) {
            AgentRunFailure(AgentTerminalStatus.FAILED, AgentFailure(AgentFailureKind.AUTHENTICATION, retryable = false))
        } else {
            AgentRunFailure(AgentTerminalStatus.FAILED, AgentFailure(AgentFailureKind.MODEL_REJECTED, retryable = statusCode >= 500 || statusCode == 429))
        }

        is ModelRequestException.ApiRejected -> if (httpStatusCode == 401 || httpStatusCode == 403) {
            AgentRunFailure(AgentTerminalStatus.FAILED, AgentFailure(AgentFailureKind.AUTHENTICATION, retryable = false))
        } else {
            AgentRunFailure(AgentTerminalStatus.FAILED, AgentFailure(AgentFailureKind.MODEL_REJECTED, retryable = false))
        }

        is ModelRequestException.Protocol -> AgentRunFailure(
            AgentTerminalStatus.FAILED,
            AgentFailure(AgentFailureKind.PROTOCOL, retryable = false),
        )

        is ModelRequestException.ContextLimit -> AgentRunFailure(
            AgentTerminalStatus.CONTEXT_LIMIT,
            AgentFailure(AgentFailureKind.CONTEXT_LIMIT, retryable = false),
        )

        is ModelRequestException.TimedOut -> AgentRunFailure(
            AgentTerminalStatus.TIMED_OUT,
            AgentFailure(AgentFailureKind.NETWORK, retryable = true),
        )
    }

    private fun ToolExecutionResult.canCorrectReply(): Boolean {
        if (status != ToolResultStatus.REJECTED) return false
        val error = executionError ?: return false
        return error.effectCertainty == ToolEffectCertainty.NO_EFFECT &&
            error.retryDisposition == ToolRetryDisposition.SAFE_TO_RETRY &&
            error.code in setOf(
                ToolExecutionErrorCode.INVALID_ARGUMENTS,
                ToolExecutionErrorCode.REPLY_INVALID_REQUEST,
            )
    }

    private fun protocolFailure() = AgentRunFailure(
        AgentTerminalStatus.FAILED,
        AgentFailure(AgentFailureKind.PROTOCOL, retryable = false),
    )

    private fun finished(
        request: AgentRequest,
        status: AgentTerminalStatus,
        failure: AgentFailure? = null,
        successfulSilence: Boolean = false,
    ) = AgentEvent.Finished(request.executionId, request.attemptId, status, failure, successfulSilence)

    private fun phaseFor(status: AgentTerminalStatus): AgentExecutionPhase = when (status) {
        AgentTerminalStatus.COMPLETED -> AgentExecutionPhase.COMPLETED
        AgentTerminalStatus.INTERRUPTED -> AgentExecutionPhase.INTERRUPTED
        AgentTerminalStatus.TIMED_OUT -> AgentExecutionPhase.TIMED_OUT
        AgentTerminalStatus.FAILED,
        AgentTerminalStatus.CONTEXT_LIMIT,
        AgentTerminalStatus.OUTPUT_LIMIT -> AgentExecutionPhase.FAILED
    }

    private class AgentRunFailure(
        val status: AgentTerminalStatus,
        val failure: AgentFailure,
    ) : RuntimeException()

    private class AgentRunStopped : RuntimeException()

    private sealed interface ActiveStepRaceResult<out T> {
        data class Response<T>(val response: T) : ActiveStepRaceResult<T>

        data class Failure(val failure: Throwable) : ActiveStepRaceResult<Nothing>

        data object Control : ActiveStepRaceResult<Nothing>
    }

    companion object {
        const val DEFAULT_MAX_MODEL_CALLS = 8
        const val DEFAULT_MAX_TOOL_CALLS = 16
        const val DEFAULT_TURN_TIMEOUT_MILLIS = 180_000L
        private const val FALLBACK_REPLY_TOOL_CALL_ID = "host-reply-fallback"
        private const val MAX_VISION_DESCRIPTION_TOKENS = 1_024
        private const val MAX_VISION_DESCRIPTION_CHARACTERS = 12_000
        private const val UNSENT_REPLY_CORRECTION =
            "The previous model turn returned ordinary assistant text instead of using the `reply` tool. " +
                "That text was withheld and was not delivered. Use the original user request and the user's language " +
                "to produce the needed response through the `reply` tool only. Do not emit ordinary assistant text."
        private const val REJECTED_REPLY_CORRECTION =
            "Review the `reply` tool results in the most recent tool batch. A result saying accepted means those messages " +
                "are already queued for delivery; do not submit them again. Rejected results were not accepted. Correct " +
                "their arguments and submit only content that remains undelivered, using the `reply` tool. Do not emit " +
                "ordinary assistant text."
    }
}
