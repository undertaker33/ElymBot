package com.elymbot.core.agent

import com.elymbot.core.context.CompiledContext
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.context.ContextLimitExceededException
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentFailure
import com.elymbot.core.contract.AgentFailureKind
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentExecutionSnapshot
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentTerminalStatus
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
import com.elymbot.core.tool.DefaultToolResultMaterializer
import com.elymbot.core.tool.ToolResultReadToolSource
import com.elymbot.core.tool.ToolRegistry
import com.elymbot.core.tool.ToolQueryToolSource
import java.time.Clock
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withTimeout

class ReActAgentRuntime(
    private val modelGateway: ModelGateway,
    private val contextCompiler: ContextCompiler,
    private val historyReader: HistoryReader,
    private val maxModelCalls: Int = DEFAULT_MAX_MODEL_CALLS,
    private val maxToolCalls: Int = DEFAULT_MAX_TOOL_CALLS,
    private val toolTimeoutMillis: Long = ToolRegistry.DEFAULT_TOOL_TIMEOUT_MILLIS,
    private val turnTimeoutMillis: Long = DEFAULT_TURN_TIMEOUT_MILLIS,
    private val clock: Clock = Clock.systemUTC(),
) : AgentRuntime {
    init {
        require(maxModelCalls > 0)
        require(maxToolCalls >= 0)
        require(toolTimeoutMillis > 0)
        require(turnTimeoutMillis > 0)
    }

    override fun run(request: AgentRequest): Flow<AgentEvent> = channelFlow {
        val ownerJob = currentCoroutineContext()[Job]
        var modelCallCount = 0
        var toolCallCount = 0
        var activeToolCall = false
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
        emitSnapshot(AgentExecutionPhase.RUNNING)
        try {
            val successfullySilent = withTimeout(turnTimeoutMillis) {
                runTurn(request, { event -> send(event) }) { models, tools, active ->
                    modelCallCount = models
                    toolCallCount = tools
                    activeToolCall = active
                    emitSnapshot(AgentExecutionPhase.RUNNING)
                }
            }
            emitSnapshot(AgentExecutionPhase.COMPLETED)
            send(finished(request, AgentTerminalStatus.COMPLETED, successfulSilence = successfullySilent))
        } catch (timeout: TimeoutCancellationException) {
            if (ownerJob?.isActive == false) throw timeout
            emitSnapshot(AgentExecutionPhase.TIMED_OUT, AgentFailureKind.NETWORK)
            send(
                finished(
                    request,
                    AgentTerminalStatus.TIMED_OUT,
                    AgentFailure(AgentFailureKind.NETWORK, retryable = true),
                ),
            )
        } catch (failure: AgentRunFailure) {
            emitSnapshot(phaseFor(failure.status), failure.failure.kind)
            send(finished(request, failure.status, failure.failure))
        } catch (limit: ContextLimitExceededException) {
            emitSnapshot(AgentExecutionPhase.FAILED, AgentFailureKind.CONTEXT_LIMIT)
            send(
                finished(
                    request,
                    AgentTerminalStatus.CONTEXT_LIMIT,
                    AgentFailure(AgentFailureKind.CONTEXT_LIMIT, retryable = false),
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emitSnapshot(AgentExecutionPhase.FAILED, AgentFailureKind.INTERNAL)
            send(
                finished(
                    request,
                    AgentTerminalStatus.FAILED,
                    AgentFailure(AgentFailureKind.INTERNAL, retryable = false),
                ),
            )
        }
    }.buffer(Channel.RENDEZVOUS)

    private suspend fun runTurn(
        originalRequest: AgentRequest,
        emitEvent: suspend (AgentEvent) -> Unit,
        emitSnapshot: suspend (modelCalls: Int, toolCalls: Int, activeToolCall: Boolean) -> Unit,
    ): Boolean {
        val localTimeInstruction = localTimeInstruction(originalRequest)
        val request = prepareVision(originalRequest)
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

        while (true) {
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
            emitSnapshot(modelCalls, toolCalls, false)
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
                requestModel(request, compiled)
            } catch (contextLimit: ModelRequestException.ContextLimit) {
                if (contextRecoveryUsed || modelCalls >= maxModelCalls) {
                    throw AgentRunFailure(
                        AgentTerminalStatus.CONTEXT_LIMIT,
                        AgentFailure(AgentFailureKind.CONTEXT_LIMIT, retryable = false),
                    )
                }
                contextRecoveryUsed = true
                modelCalls += 1
                emitSnapshot(modelCalls, toolCalls, false)
                compiled = try {
                    contextCompiler.compile(
                        request,
                        tools,
                        batches,
                        forceCompaction = true,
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
                try {
                    requestModel(request, compiled)
                } catch (retryFailure: ModelRequestException.ContextLimit) {
                    throw AgentRunFailure(
                        AgentTerminalStatus.CONTEXT_LIMIT,
                        AgentFailure(AgentFailureKind.CONTEXT_LIMIT, retryable = false),
                    )
                } catch (retryFailure: ModelRequestException) {
                    throw retryFailure.toAgentRunFailure()
                }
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
                    for ((toolCallOrdinal, call) in modelAttempt.toolCalls.withIndex()) {
                        val isReplyCall = call.name == ReplyToolSource.TOOL_NAME
                        if (isReplyCall) replyToolAttempted = true
                        val acceptedReplyBatchCountBefore = if (isReplyCall) replyToolSource.acceptedBatchCount else 0
                        val result = if (toolCalls >= maxToolCalls) {
                            exceededToolLimit = true
                            ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, "Tool execution limit reached.")
                        } else {
                            toolCalls += 1
                            emitSnapshot(modelCalls, toolCalls, false)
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
                                    emitSnapshot(modelCalls, toolCalls, active)
                                },
                                onProgress = {},
                            )
                            if (call.name == ToolQueryToolSource.TOOL_NAME &&
                                execution.materialization.modelResult.status == ToolResultStatus.SUCCESS
                            ) {
                                newlyQueriedReceipts = newlyQueriedReceipts + execution.queryReceipts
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
                    }
                    queryReceipts = queryReceipts + newlyQueriedReceipts
                    batches += batchMessages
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
                    if (replyRejected) {
                        if (replyCorrectionAllowed && !repairableReplyCorrectionUsed && modelCalls < maxModelCalls) {
                            repairableReplyCorrectionUsed = true
                            replyCorrectionInstruction = REJECTED_REPLY_CORRECTION
                            continue
                        }
                        throw protocolFailure()
                    }
                    if (replyAcceptedInBatch) {
                        unresolvedReplyRejection = false
                        replyCorrectionInstruction = null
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

    private suspend fun prepareVision(original: AgentRequest): AgentRequest {
        val userTextParts = original.currentInput.content.filterIsInstance<Text>()
        val images = original.currentInput.content.filterIsInstance<ModelContentPart.Image>()
        if (images.isEmpty()) return original
        when (original.primaryModel.capabilities.vision) {
            CapabilityStatus.SUPPORTED -> return original
            CapabilityStatus.UNKNOWN -> throw AgentRunFailure(
                AgentTerminalStatus.FAILED,
                AgentFailure(AgentFailureKind.VISION_CAPABILITY_UNKNOWN, retryable = false),
            )

            CapabilityStatus.UNSUPPORTED -> Unit
        }
        val vision = original.visionModel ?: throw AgentRunFailure(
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
        val description = requestVisionDescription(vision, images)
        val content = buildList<ModelContentPart> {
            addAll(userTextParts)
            add(Text("Image description:\n$description"))
        }
        return original.copy(currentInput = original.currentInput.copy(content = content))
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
