package com.elymbot.core.agent

import com.elymbot.core.context.CompiledContext
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.context.ContextLimitExceededException
import com.elymbot.core.contract.AgentContextAccess
import com.elymbot.core.contract.requireCurrentContextAccess
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentToolReceipt
import com.elymbot.core.contract.AgentControlRejection
import com.elymbot.core.contract.AgentControlRequest
import com.elymbot.core.contract.AgentControlResult
import com.elymbot.core.contract.AgentContinuationCheckpoint
import com.elymbot.core.contract.AgentContinuationStore
import com.elymbot.core.contract.AgentContinuationSuspension
import com.elymbot.core.contract.AgentFailure
import com.elymbot.core.contract.AgentFailureKind
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentExecutionSnapshot
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentRuntimeContinuation
import com.elymbot.core.contract.AgentRuntimeControl
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.AskUserReplyDeliveryLookup
import com.elymbot.core.contract.AskUserSubmissionMetadata
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.HistoryReader
import com.elymbot.core.contract.AuthorizedHistoryMaterialReader
import com.elymbot.core.contract.HistoryAttachmentKey
import com.elymbot.core.contract.HistoryImageReadRequest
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
import com.elymbot.core.contract.ToolExecutionError
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolExecutionErrorCode
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolRetryDisposition
import com.elymbot.core.contract.ToolQueryReceipt
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ModelContentPart.Text
import com.elymbot.core.tool.HistoryReadToolSource
import com.elymbot.core.tool.MaterialFileToolSource
import com.elymbot.core.tool.HISTORY_IMAGE_AVAILABLE
import com.elymbot.core.tool.HISTORY_ATTACHMENT_IMAGE_AVAILABLE
import com.elymbot.core.tool.HISTORY_IMAGE_LOCATOR
import com.elymbot.core.tool.readHistoryImage
import com.elymbot.core.tool.ReplyToolSource
import com.elymbot.core.tool.AskUserQuestionToolSource
import com.elymbot.core.tool.DefaultToolResultMaterializer
import com.elymbot.core.tool.ToolResultReadToolSource
import com.elymbot.core.tool.ToolRegistry
import com.elymbot.core.tool.ToolImageReadReceipt
import com.elymbot.core.tool.ToolQueryToolSource
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Clock
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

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
    private val continuationStore: AgentContinuationStore? = null,
) : AgentRuntime, AgentRuntimeControl, AgentRuntimeContinuation {
    private val activeControls = ConcurrentHashMap<AgentExecutionKey, AgentControlCoordinator>()

    init {
        require(maxModelCalls > 0)
        require(maxToolCalls >= 0)
        require(toolTimeoutMillis > 0)
        require(turnTimeoutMillis > 0)
    }

    override fun run(request: AgentRequest): Flow<AgentEvent> = runInternal(request, restore = false)

    override fun resume(request: AgentRequest): Flow<AgentEvent> = runInternal(request, restore = true)

    private fun runInternal(inputRequest: AgentRequest, restore: Boolean): Flow<AgentEvent> = channelFlow {
        val access = try {
            inputRequest.contextAccessProvider?.current(inputRequest.executionKey) ?: inputRequest.contextAccess
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            send(finished(inputRequest, AgentTerminalStatus.FAILED, AgentFailure(AgentFailureKind.INTERNAL, false)))
            return@channelFlow
        }
        val request = inputRequest.copy(
            contextAccess = access,
            currentInput = (access as? AgentContextAccess.Public)?.currentInput ?: inputRequest.currentInput,
            inputMessage = if (access is AgentContextAccess.Public) {
                inputRequest.inputMessage?.copy(
                    segments = access.currentInput.content.filterIsInstance<Text>()
                        .map { AgentMessageSegment.Text(it.value) },
                )
            } else inputRequest.inputMessage,
        )
        val restoredCheckpoint = if (restore) {
            val store = continuationStore
            if (store == null || activeControls.containsKey(request.executionKey)) {
                null
            } else {
                try {
                    store.read(request.executionKey)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
        } else {
            null
        }
        if (restore && (restoredCheckpoint == null || !restoredCheckpoint.matches(request))) {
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
        val restoreBudgetFailureKind = restoredCheckpoint?.let { checkpoint ->
            when {
                checkpoint.toolCallCount > minOf(maxToolCalls, checkpoint.maxToolCalls) -> AgentFailureKind.TOOL_LIMIT
                checkpoint.modelCallCount > minOf(maxModelCalls, checkpoint.maxModelCalls) -> {
                    AgentFailureKind.EXECUTION_LIMIT
                }

                else -> null
            }
        }
        if (restore && restoreBudgetFailureKind != null) {
            send(
                AgentEvent.Snapshot(
                    AgentExecutionSnapshot(
                        executionKey = request.executionKey,
                        phase = AgentExecutionPhase.FAILED,
                        failureKind = restoreBudgetFailureKind,
                    ),
                ),
            )
            send(
                finished(
                    request,
                    AgentTerminalStatus.FAILED,
                    AgentFailure(restoreBudgetFailureKind, retryable = false),
                ),
            )
            return@channelFlow
        }
        val coordinator = AgentControlCoordinator(
            executionKey = request.executionKey,
            initialPhase = restoredCheckpoint?.toExecutionPhase() ?: AgentExecutionPhase.RUNNING,
            initialAcceptedControlIds = restoredCheckpoint?.acceptedControlIds.orEmpty(),
            initialPendingAskUserSubmissionId = restoredCheckpoint?.pendingAskUserSubmissionId,
            initialAskUserDeliveryConfirmed = restoredCheckpoint?.pendingAskUserDeliveryConfirmed ?: false,
            initialLastDeliveredAskUserSubmissionId = restoredCheckpoint?.lastDeliveredAskUserSubmissionId,
        )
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
        var modelCallCount = restoredCheckpoint?.modelCallCount ?: 0
        var toolCallCount = restoredCheckpoint?.toolCallCount ?: 0
        var activeToolCall = false
        var terminalPhase: AgentExecutionPhase? = null
        val answeredHistoryInputTurnSequences = linkedSetOf<Long>()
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
                    answeredHistoryInputTurnSequences = answeredHistoryInputTurnSequences
                        .takeIf { settledStatus == AgentTerminalStatus.COMPLETED && !successfulSilence }
                        .orEmpty(),
                ),
            )
        }
        try {
            emitSnapshot(restoredCheckpoint?.toExecutionPhase() ?: AgentExecutionPhase.RUNNING)
            val successfullySilent = runTurn(
                originalRequest = request,
                coordinator = coordinator,
                restoredCheckpoint = restoredCheckpoint,
                continuationStore = continuationStore,
                emitEvent = { event -> send(event) },
                emitProgressSnapshot = { models, tools, active ->
                    modelCallCount = models
                    toolCallCount = tools
                    activeToolCall = active
                    emitSnapshot(AgentExecutionPhase.RUNNING)
                },
                emitPhaseSnapshot = { phase -> emitSnapshot(phase) },
                answeredHistoryInputTurnSequences = answeredHistoryInputTurnSequences,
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
        restoredCheckpoint: AgentContinuationCheckpoint?,
        continuationStore: AgentContinuationStore?,
        emitEvent: suspend (AgentEvent) -> Unit,
        emitProgressSnapshot: suspend (modelCalls: Int, toolCalls: Int, activeToolCall: Boolean) -> Unit,
        emitPhaseSnapshot: suspend (phase: AgentExecutionPhase) -> Unit,
        answeredHistoryInputTurnSequences: MutableSet<Long>,
    ): Boolean {
        val localTimeInstruction = localTimeInstruction(originalRequest)
        var request = originalRequest
        val askUserDeliveryLookup = originalRequest.replySubmitter as? AskUserReplyDeliveryLookup
        lateinit var replyToolSource: ReplyToolSource
        lateinit var registry: ToolRegistry
        lateinit var toolAccessContext: ToolAccessContext
        var queryReceipts = emptySet<ToolQueryReceipt>()
        val imageReceipts = linkedMapOf<ModelToolCall, ToolImageReadReceipt>()
        val batches = restoredCheckpoint?.closedBatches.orEmpty().mapTo(mutableListOf()) { it.toList() }
        var toolBatchSummary: String? = restoredCheckpoint?.toolBatchSummary
        val maxModelCalls = minOf(this.maxModelCalls, restoredCheckpoint?.maxModelCalls ?: this.maxModelCalls)
        val maxToolCalls = minOf(this.maxToolCalls, restoredCheckpoint?.maxToolCalls ?: this.maxToolCalls)
        var modelCalls = restoredCheckpoint?.modelCallCount ?: 0
        var toolCalls = restoredCheckpoint?.toolCallCount ?: 0
        var toolStepOrdinal = restoredCheckpoint?.toolStepOrdinal ?: 0
        var replyToolAttempted = restoredCheckpoint?.replyToolAttempted ?: false
        var acceptedReplies = restoredCheckpoint?.acceptedReplyCount ?: 0
        val acceptedReplyTextSequences = restoredCheckpoint?.acceptedReplyTextSequences
            .orEmpty()
            .mapTo(mutableListOf()) { it.toList() }
        var missingReplyCorrectionUsed = restoredCheckpoint?.missingReplyCorrectionUsed ?: false
        var repairableReplyCorrectionUsed = restoredCheckpoint?.repairableReplyCorrectionUsed ?: false
        var replyCorrectionInstruction: String? = restoredCheckpoint?.replyCorrectionInstruction
        var unresolvedReplyRejection = restoredCheckpoint?.unresolvedReplyRejection ?: false
        var pendingAskUserReplyRejection = restoredCheckpoint?.pendingAskUserReplyRejection ?: false
        var pendingAskUserReplyCorrectionAllowed =
            restoredCheckpoint?.pendingAskUserReplyCorrectionAllowed ?: false
        var restoredAskUserReplyRejectionPending =
            restoredCheckpoint?.pendingAskUserReplyRejection ?: false
        var acceptedReplyTailSafeToClose = restoredCheckpoint?.acceptedReplyTailSafeToClose ?: false
        var contextRecoveryUsed = restoredCheckpoint?.contextRecoveryUsed ?: false
        val closeoutReserved = maxModelCalls >= 2 && maxToolCalls >= 2
        val normalModelCallLimit = if (closeoutReserved) maxModelCalls - 1 else maxModelCalls
        val normalToolCallLimit = if (closeoutReserved) maxToolCalls - 1 else maxToolCalls
        var closeoutUsed = restoredCheckpoint?.closeoutUsed ?: false
        var toolCloseoutFailureKind: AgentFailureKind? = restoredCheckpoint?.toolCloseoutFailureKind
        var consecutiveToolFailures = restoredCheckpoint?.consecutiveToolFailures ?: 0
        var repeatedBatchCount = restoredCheckpoint?.repeatedBatchCount ?: 0
        var failureCorrectionIssued = restoredCheckpoint?.failureCorrectionIssued ?: false
        var stagnationCorrectionIssued = restoredCheckpoint?.stagnationCorrectionIssued ?: false
        var toolLoopCorrectionInstruction: String? = restoredCheckpoint?.toolLoopCorrectionInstruction
        val recentBatchFingerprints = restoredCheckpoint?.recentBatchFingerprints.orEmpty().toMutableList()
        val unknownEffectCallFingerprints = restoredCheckpoint?.unknownEffectCallFingerprints.orEmpty().toMutableSet()
        var checkpointBoundaryAvailable = true
        var activeCheckpointId: String? = restoredCheckpoint?.checkpointId

        fun refreshToolLoopCorrection() {
            toolLoopCorrectionInstruction = listOfNotNull(
                TOOL_FAILURE_CORRECTION.takeIf { failureCorrectionIssued },
                TOOL_STAGNATION_CORRECTION.takeIf { stagnationCorrectionIssued },
            ).joinToString("\n").ifEmpty { null }
        }

        fun resetToolLoopState(clearFingerprints: Boolean) {
            consecutiveToolFailures = 0
            repeatedBatchCount = 0
            failureCorrectionIssued = false
            stagnationCorrectionIssued = false
            toolCloseoutFailureKind = null
            if (clearFingerprints) recentBatchFingerprints.clear()
            refreshToolLoopCorrection()
        }

        fun currentHostInstruction(closeoutOnly: Boolean = false): String = listOfNotNull(
            localTimeInstruction,
            toolLoopCorrectionInstruction,
            registry.pluginDiscoveryInstruction(toolAccessContext).takeUnless { closeoutOnly },
            replyCorrectionInstruction,
            FINAL_REPLY_ONLY_CLOSEOUT.takeIf { closeoutOnly },
        ).joinToString("\n")

        fun settlePendingAskUserReplyRejection() {
            if (!pendingAskUserReplyRejection) return
            val correctionAllowed = pendingAskUserReplyCorrectionAllowed &&
                !repairableReplyCorrectionUsed && modelCalls < maxModelCalls
            pendingAskUserReplyRejection = false
            pendingAskUserReplyCorrectionAllowed = false
            if (!correctionAllowed) throw protocolFailure()
            repairableReplyCorrectionUsed = true
            replyCorrectionInstruction = REJECTED_REPLY_CORRECTION
        }

        fun loopFailure(kind: AgentFailureKind): AgentRunFailure = AgentRunFailure(
            AgentTerminalStatus.FAILED,
            AgentFailure(kind, retryable = false),
        )

        suspend fun commitCheckpoint(suspension: AgentContinuationSuspension): Boolean {
            val store = continuationStore ?: return true
            if (!checkpointBoundaryAvailable) return true
            val controlState = coordinator.checkpointState() ?: return false
            val expectedPhase = when (suspension) {
                AgentContinuationSuspension.PAUSED -> AgentExecutionPhase.PAUSED
                AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING -> AgentExecutionPhase.RUNNING
                AgentContinuationSuspension.WAITING_FOR_ANSWER -> AgentExecutionPhase.WAITING_FOR_ANSWER
            }
            if (controlState.phase != expectedPhase) return false
            val checkpoint = AgentContinuationCheckpoint(
                checkpointId = UUID.randomUUID().toString(),
                executionKey = originalRequest.executionKey,
                turnInitiator = originalRequest.turnInitiator,
                requestFingerprint = requestFingerprint(originalRequest),
                suspension = suspension,
                closedBatches = batches.map { it.toList() },
                toolBatchSummary = toolBatchSummary,
                modelCallCount = modelCalls,
                toolCallCount = toolCalls,
                maxModelCalls = maxModelCalls,
                maxToolCalls = maxToolCalls,
                toolStepOrdinal = toolStepOrdinal,
                replyToolAttempted = replyToolAttempted,
                acceptedReplyCount = acceptedReplies,
                acceptedReplyTextSequences = acceptedReplyTextSequences.map { it.toList() },
                acceptedReplyTailSafeToClose = acceptedReplyTailSafeToClose,
                unresolvedReplyRejection = unresolvedReplyRejection,
                missingReplyCorrectionUsed = missingReplyCorrectionUsed,
                repairableReplyCorrectionUsed = repairableReplyCorrectionUsed,
                replyCorrectionInstruction = replyCorrectionInstruction,
                contextRecoveryUsed = contextRecoveryUsed,
                closeoutUsed = closeoutUsed,
                toolCloseoutFailureKind = toolCloseoutFailureKind,
                consecutiveToolFailures = consecutiveToolFailures,
                repeatedBatchCount = repeatedBatchCount,
                failureCorrectionIssued = failureCorrectionIssued,
                stagnationCorrectionIssued = stagnationCorrectionIssued,
                toolLoopCorrectionInstruction = toolLoopCorrectionInstruction,
                recentBatchFingerprints = recentBatchFingerprints.toList(),
                unknownEffectCallFingerprints = unknownEffectCallFingerprints.toSet(),
                acceptedControlIds = controlState.acceptedControlIds,
                pendingAskUserSubmissionId = controlState.pendingAskUserSubmissionId,
                pendingAskUserDeliveryConfirmed = controlState.askUserDeliveryConfirmed,
                lastDeliveredAskUserSubmissionId = controlState.lastDeliveredAskUserSubmissionId,
                pendingAskUserReplyRejection = pendingAskUserReplyRejection,
                pendingAskUserReplyCorrectionAllowed = pendingAskUserReplyCorrectionAllowed,
            )
            val committed = try {
                store.commit(checkpoint)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (!committed) throw loopFailure(AgentFailureKind.INTERNAL)
            activeCheckpointId = checkpoint.checkpointId
            val currentControlState = coordinator.checkpointState() ?: return false
            return currentControlState.phase == expectedPhase &&
                currentControlState.acceptedControlIds == controlState.acceptedControlIds
        }

        suspend fun claimActiveCheckpoint() {
            val checkpointId = activeCheckpointId ?: return
            val store = continuationStore ?: throw loopFailure(AgentFailureKind.INTERNAL)
            val claimed = try {
                store.claim(originalRequest.executionKey, checkpointId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (!claimed) throw loopFailure(AgentFailureKind.INTERNAL)
            activeCheckpointId = null
        }

        suspend fun discardActiveCheckpoint(stopMustWin: Boolean = false) {
            val checkpointId = activeCheckpointId ?: return
            val store = continuationStore ?: return
            val discarded = try {
                store.discard(originalRequest.executionKey, checkpointId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            activeCheckpointId = null
            if (!discarded && !stopMustWin) throw loopFailure(AgentFailureKind.INTERNAL)
        }

        fun recordToolResultFailure(call: ModelToolCall, result: ToolExecutionResult): Boolean {
            if (call.name == ReplyToolSource.TOOL_NAME) return false
            if (result.status == ToolResultStatus.SUCCESS) {
                consecutiveToolFailures = 0
                failureCorrectionIssued = false
                if (toolCloseoutFailureKind == AgentFailureKind.EXECUTION_LIMIT) {
                    toolCloseoutFailureKind = null
                }
                refreshToolLoopCorrection()
                return false
            }
            consecutiveToolFailures += 1
            if (consecutiveToolFailures >= TOOL_FUSE_STOP_THRESHOLD) {
                toolCloseoutFailureKind = AgentFailureKind.EXECUTION_LIMIT
                return true
            }
            if (consecutiveToolFailures >= TOOL_FUSE_CORRECTION_THRESHOLD && !failureCorrectionIssued) {
                failureCorrectionIssued = true
                refreshToolLoopCorrection()
                return true
            }
            return false
        }

        fun recordCompletedBatch(calls: List<ModelToolCall>, results: List<ToolExecutionResult>) {
            if (calls.isEmpty() || calls.size != results.size) return
            val progressPairs = calls.zip(results).filter { (call, _) -> call.name != ReplyToolSource.TOOL_NAME }
            if (progressPairs.isEmpty()) return
            val fingerprint = batchFingerprint(
                progressPairs.map { it.first },
                progressPairs.map { it.second },
            )
            val isShortCycleRepeat = fingerprint == recentBatchFingerprints.lastOrNull() ||
                fingerprint == recentBatchFingerprints.getOrNull(recentBatchFingerprints.lastIndex - 1)
            if (isShortCycleRepeat) {
                repeatedBatchCount += 1
                if (repeatedBatchCount >= TOOL_FUSE_STOP_THRESHOLD) {
                    toolCloseoutFailureKind = AgentFailureKind.EXECUTION_LIMIT
                } else if (repeatedBatchCount >= TOOL_FUSE_CORRECTION_THRESHOLD && !stagnationCorrectionIssued) {
                    stagnationCorrectionIssued = true
                    refreshToolLoopCorrection()
                }
            } else {
                repeatedBatchCount = 0
                if (progressPairs.any { it.second.status == ToolResultStatus.SUCCESS }) {
                    stagnationCorrectionIssued = false
                    refreshToolLoopCorrection()
                }
            }
            recentBatchFingerprints += fingerprint
            if (recentBatchFingerprints.size > SHORT_CYCLE_WINDOW_SIZE) {
                recentBatchFingerprints.removeAt(0)
            }
        }

        fun appendRejectedToolCalls(
            destination: MutableList<ModelMessage>,
            calls: List<ModelToolCall>,
            reason: String,
        ) {
            calls.forEach { call ->
                destination += ModelMessage(
                    role = ModelRole.TOOL,
                    content = listOf(Text(reason)),
                    toolCallId = call.callId,
                )
            }
        }

        suspend fun applyControlsAtSafeBoundary(): AgentMessage? {
            while (true) {
                yield()
                when (val directive = coordinator.nextAtSafeBoundary()) {
                    AgentControlDirective.Continue -> return null
                    AgentControlDirective.Pause -> {
                        if (!commitCheckpoint(AgentContinuationSuspension.PAUSED)) continue
                        emitPhaseSnapshot(AgentExecutionPhase.PAUSED)
                    }
                    AgentControlDirective.Resume -> {
                        val controlState = coordinator.checkpointState() ?: continue
                        if (activeCheckpointId != null && controlState.pendingAskUserSubmissionId != null) {
                            if (!commitCheckpoint(AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING)) continue
                        } else {
                            claimActiveCheckpoint()
                        }
                        emitPhaseSnapshot(AgentExecutionPhase.RUNNING)
                    }
                    AgentControlDirective.AskUserDelivered -> {
                        if (!commitCheckpoint(AgentContinuationSuspension.WAITING_FOR_ANSWER)) continue
                        emitPhaseSnapshot(AgentExecutionPhase.WAITING_FOR_ANSWER)
                    }
                    AgentControlDirective.Stop -> {
                        discardActiveCheckpoint(stopMustWin = true)
                        emitPhaseSnapshot(AgentExecutionPhase.STOPPING)
                        throw AgentRunStopped()
                    }
                    AgentControlDirective.Terminated -> throw AgentRunStopped()
                    is AgentControlDirective.Answer -> {
                        claimActiveCheckpoint()
                        if (restoredAskUserReplyRejectionPending) {
                            restoredAskUserReplyRejectionPending = false
                            settlePendingAskUserReplyRejection()
                        }
                        resetToolLoopState(clearFingerprints = true)
                        emitPhaseSnapshot(AgentExecutionPhase.RUNNING)
                        return directive.message
                    }
                    is AgentControlDirective.Steer -> {
                        claimActiveCheckpoint()
                        resetToolLoopState(clearFingerprints = true)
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
                    else -> Text(segment.describeForModel())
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

        if (restoredCheckpoint?.pendingAskUserSubmissionId != null &&
            !restoredCheckpoint.pendingAskUserDeliveryConfirmed
        ) {
            val lookup = askUserDeliveryLookup ?: throw loopFailure(AgentFailureKind.INTERNAL)
            val delivered = try {
                lookup.isReplyDelivered(
                    restoredCheckpoint.executionKey,
                    restoredCheckpoint.pendingAskUserSubmissionId,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw loopFailure(AgentFailureKind.INTERNAL)
            }
            if (delivered) {
                coordinator.notifyAskUserReplyDelivered(
                    restoredCheckpoint.executionKey,
                    restoredCheckpoint.pendingAskUserSubmissionId,
                )
            }
        }
        val initialControlMessage = applyControlsAtSafeBoundary()
        if (initialControlMessage != null) appendControlMessage(initialControlMessage)

        request = prepareVision(originalRequest, coordinator, emitPhaseSnapshot)
        // UNKNOWN means there is no capability evidence, not that the provider refused tools.
        if (request.primaryModel.capabilities.structuredToolCalls == CapabilityStatus.UNSUPPORTED) {
            throw AgentRunFailure(
                AgentTerminalStatus.FAILED,
                AgentFailure(AgentFailureKind.MODEL_REJECTED, retryable = false),
            )
        }
        val mediaOptions = (request.replySubmitter as? com.elymbot.core.contract.MediaReplySubmitter)?.let { media ->
            request.requireCurrentContextAccess()
            val options = try {
                media.availableMedia(request.executionKey)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            request.requireCurrentContextAccess()
            options
        }.orEmpty()
        replyToolSource = ReplyToolSource(request.replySubmitter, mediaOptions)
        val registrations = buildList {
            addAll(request.toolRegistrations)
            add(ToolRegistration(replyToolSource))
            add(ToolRegistration(HistoryReadToolSource(historyReader)))
            request.toolResultStore?.takeIf { request.contextAccess == AgentContextAccess.Full }?.let { store ->
                add(ToolRegistration(ToolResultReadToolSource(store)))
            }
            if (askUserDeliveryLookup != null) {
                add(ToolRegistration(AskUserQuestionToolSource(request.replySubmitter)))
            }
        }
        registry = try {
            ToolRegistry(
                sources = request.toolSources,
                executionTimeoutMillis = toolTimeoutMillis,
                registrations = registrations,
                accessPolicy = request.toolAccessPolicy,
                resultMaterializer = DefaultToolResultMaterializer(store = request.toolResultStore.takeIf { request.contextAccess == AgentContextAccess.Full }),
            )
        } catch (_: IllegalArgumentException) {
            throw AgentRunFailure(
                AgentTerminalStatus.FAILED,
                AgentFailure(AgentFailureKind.INTERNAL, retryable = false),
            )
        }
        toolAccessContext = ToolAccessContext(
            scope = request.toolScope,
            sessionId = request.sessionId,
            executionId = request.executionId,
            attemptId = request.attemptId,
            turnSequence = request.turnSequence,
            historyUpperBoundExclusive = request.historyUpperBoundExclusive,
            inputMessage = request.inputMessage,
            publicScopeId = (request.contextAccess as? AgentContextAccess.Public)?.scopeId,
            publicAllowedToolIds = (request.contextAccess as? AgentContextAccess.Public)?.publicToolIds(),
        ).withTurnInitiator(request.turnInitiator, request.isScheduledTurn)

        while (true) {
            val pendingControlMessage = applyControlsAtSafeBoundary()
            if (pendingControlMessage != null) {
                appendControlMessage(pendingControlMessage)
                continue
            }
            var closeoutOnly = false
            var closeoutForContextRecovery = false
            val closeoutRequiredByModelBudget = closeoutReserved && modelCalls >= normalModelCallLimit
            val closeoutRequiredByToolBudget = closeoutReserved && toolCalls >= normalToolCallLimit
            val closeoutRequiredByBudget = closeoutRequiredByModelBudget || closeoutRequiredByToolBudget
            val closeoutBudgetFailureKind = when {
                closeoutRequiredByModelBudget -> AgentFailureKind.EXECUTION_LIMIT
                closeoutRequiredByToolBudget -> AgentFailureKind.TOOL_LIMIT
                else -> null
            }
            if ((toolCloseoutFailureKind != null || closeoutRequiredByBudget || modelCalls >= maxModelCalls) &&
                acceptedReplies > 0 && !unresolvedReplyRejection && acceptedReplyTailSafeToClose
            ) {
                return false
            }
            if (toolCloseoutFailureKind != null || closeoutRequiredByBudget) {
                val failureKind = toolCloseoutFailureKind ?: closeoutBudgetFailureKind ?: AgentFailureKind.EXECUTION_LIMIT
                if (!closeoutReserved || closeoutUsed || modelCalls >= maxModelCalls || toolCalls >= maxToolCalls) {
                    throw loopFailure(failureKind)
                }
                closeoutOnly = true
            } else if (modelCalls >= maxModelCalls) {
                throw loopFailure(AgentFailureKind.EXECUTION_LIMIT)
            }
            val availableTools = registry.definitionsFor(toolAccessContext, queryReceipts).map { definition ->
                ModelToolDefinition(definition.name, definition.description, definition.parametersJsonSchema)
            }
            val tools = if (closeoutOnly) {
                availableTools.filter { it.name == ReplyToolSource.TOOL_NAME }
            } else {
                availableTools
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
                    hostInstruction = currentHostInstruction(closeoutOnly),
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
                val initialAttempt = requestModelOrControl(request, compiled, coordinator, registry, imageReceipts, queryReceipts)
                if (initialAttempt == null) {
                    val controlMessage = applyControlsAtSafeBoundary()
                    if (controlMessage != null) appendControlMessage(controlMessage)
                    continue
                }
                answeredHistoryInputTurnSequences += compiled.includedUnansweredUserInputTurnSequences
                checkpointBoundaryAvailable = false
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
                    checkpointBoundaryAvailable = true
                    continue
                }
                initialAttempt
            } catch (contextLimit: ModelRequestException.ContextLimit) {
                val preRecoveryControl = applyControlsAtSafeBoundary()
                if (preRecoveryControl != null) {
                    appendControlMessage(preRecoveryControl)
                    continue
                }
                val recoveryUsesCloseout = closeoutReserved && !closeoutOnly &&
                    modelCalls >= normalModelCallLimit
                if (contextRecoveryUsed || closeoutUsed || modelCalls >= maxModelCalls || toolCalls >= maxToolCalls) {
                    throw AgentRunFailure(
                        AgentTerminalStatus.CONTEXT_LIMIT,
                        AgentFailure(AgentFailureKind.CONTEXT_LIMIT, retryable = false),
                    )
                }
                contextRecoveryUsed = true
                if (recoveryUsesCloseout) {
                    closeoutOnly = true
                    closeoutForContextRecovery = true
                }
                modelCalls += 1
                emitProgressSnapshot(modelCalls, toolCalls, false)
                val recoveryTools = if (closeoutOnly) {
                    tools.filter { it.name == ReplyToolSource.TOOL_NAME }
                } else {
                    tools
                }
                compiled = try {
                    contextCompiler.recoverAfterContextLimit(
                        request,
                        recoveryTools,
                        activeToolBatches = batches,
                        toolBatchSummary = toolBatchSummary,
                        hostInstruction = currentHostInstruction(closeoutOnly),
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
                    requestModelOrControl(request, compiled, coordinator, registry, imageReceipts, queryReceipts)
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
                answeredHistoryInputTurnSequences += compiled.includedUnansweredUserInputTurnSequences
                checkpointBoundaryAvailable = false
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
                    checkpointBoundaryAvailable = true
                    continue
                }
                recoveredAttempt
            } catch (failure: ModelRequestException) {
                throw failure.toAgentRunFailure()
            }
            when (modelAttempt.finishReason) {
                ModelFinishReason.STOP -> {
                    if (modelAttempt.toolCalls.isNotEmpty()) throw protocolFailure()
                    checkpointBoundaryAvailable = true
                    if (modelAttempt.text.isNotBlank()) {
                        if (acceptedReplies > 0 && !unresolvedReplyRejection) {
                            val finalControl = applyControlsAtSafeBoundary()
                            if (finalControl != null) {
                                appendControlMessage(finalControl)
                                continue
                            }
                            if (acceptedReplyTailSafeToClose) return false
                            if (closeoutOnly) closeoutUsed = true
                            submitUnsentPlainText(request, modelAttempt.text, toolStepOrdinal)
                            return false
                        }
                        if (closeoutOnly && !unresolvedReplyRejection) {
                            val lastControl = applyControlsAtSafeBoundary()
                            if (lastControl != null) {
                                appendControlMessage(lastControl)
                                continue
                            }
                            closeoutUsed = true
                            submitUnsentPlainText(request, modelAttempt.text, toolStepOrdinal)
                            return false
                        }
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
                        if (closeoutOnly && !closeoutForContextRecovery) {
                            throw loopFailure(
                                toolCloseoutFailureKind ?: closeoutBudgetFailureKind ?: AgentFailureKind.EXECUTION_LIMIT,
                            )
                        }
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
                    if (closeoutOnly && (modelAttempt.toolCalls.size != 1 ||
                            modelAttempt.toolCalls.single().name != ReplyToolSource.TOOL_NAME)
                    ) {
                        val rejectedBatch = mutableListOf(
                            ModelMessage(
                                role = ModelRole.ASSISTANT,
                                content = modelAttempt.text.takeIf(String::isNotEmpty)?.let { listOf(Text(it)) }.orEmpty(),
                                toolCallId = null,
                                toolCalls = modelAttempt.toolCalls,
                                reasoningContent = modelAttempt.reasoningContent,
                            ),
                        )
                        appendRejectedToolCalls(
                            rejectedBatch,
                            modelAttempt.toolCalls,
                            "The final model step may only submit one reply; no other tool was executed.",
                        )
                        batches += rejectedBatch
                        throw loopFailure(
                            toolCloseoutFailureKind ?: closeoutBudgetFailureKind ?: AgentFailureKind.EXECUTION_LIMIT,
                        )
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
                    var batchCompleteForStagnation = true
                    val executedBatchCalls = mutableListOf<ModelToolCall>()
                    val executedBatchResults = mutableListOf<ToolExecutionResult>()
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
                            batchCompleteForStagnation = false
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
                            batchCompleteForStagnation = false
                            break
                        }
                        val isReplyCall = call.name == ReplyToolSource.TOOL_NAME
                        val acceptedReplyBatchCountBefore = if (isReplyCall) replyToolSource.acceptedBatchCount else 0
                        val closeoutReplyCall = closeoutOnly && isReplyCall
                        val hardToolLimitReached = toolCalls >= maxToolCalls
                        val normalToolLimitReached = closeoutReserved && !closeoutOnly && !isReplyCall &&
                            toolCalls >= normalToolCallLimit
                        if (hardToolLimitReached || normalToolLimitReached) {
                            if (hardToolLimitReached) exceededToolLimit = true
                            val reason = if (hardToolLimitReached) {
                                "Tool execution limit reached; this call was not started."
                            } else {
                                "The remaining tool calls were closed at the normal tool budget; only the reserved reply may continue."
                            }
                            appendClosedToolCalls(batchMessages, modelAttempt.toolCalls, toolCallOrdinal, reason)
                            batchCompleteForStagnation = false
                            break
                        }
                        if (closeoutReplyCall) {
                            // Publish the safe-point snapshot without charging the final tool slot yet.
                            emitProgressSnapshot(modelCalls, toolCalls, false)
                            val finalControl = try {
                                applyControlsAtSafeBoundary()
                            } catch (stopped: AgentRunStopped) {
                                appendClosedToolCalls(
                                    batchMessages,
                                    modelAttempt.toolCalls,
                                    toolCallOrdinal,
                                    "Tool call was closed without execution because the turn was stopped.",
                                )
                                stopAfterBatch = true
                                batchCompleteForStagnation = false
                                break
                            }
                            if (finalControl != null) {
                                appendClosedToolCalls(
                                    batchMessages,
                                    modelAttempt.toolCalls,
                                    toolCallOrdinal,
                                    "Tool call was closed without execution because the turn was steered.",
                                )
                                steeringAfterBatch = finalControl
                                batchCompleteForStagnation = false
                                break
                            }
                        } else {
                            toolCalls += 1
                            emitProgressSnapshot(modelCalls, toolCalls, false)
                        }
                        if (isReplyCall) replyToolAttempted = true
                        if (closeoutReplyCall) {
                            toolCalls += 1
                            closeoutUsed = true
                        }
                        val callFingerprint = operationFingerprint(call)
                        val replyTextSequence = call.replyTextSequenceOrNull()
                        var completionAttempted = false
                        var artifactRefId: String? = null
                        suspend fun emitCompletion(result: ToolExecutionResult) {
                            if (completionAttempted) return
                            completionAttempted = true
                            emitEvent(
                                toolProgressEvent(
                                    request = request,
                                    call = call,
                                    toolStepOrdinal = currentToolStepOrdinal,
                                    toolCallOrdinal = toolCallOrdinal,
                                    active = false,
                                    result = result,
                                    artifactRefId = artifactRefId,
                                ),
                            )
                        }
                        val result = try {
                            emitEvent(
                                toolProgressEvent(
                                    request = request,
                                    call = call,
                                    toolStepOrdinal = currentToolStepOrdinal,
                                    toolCallOrdinal = toolCallOrdinal,
                                    active = true,
                                ),
                            )
                            val toolResult = if (replyTextSequence != null &&
                                replyTextSequence in acceptedReplyTextSequences
                            ) {
                                ToolExecutionResult(
                                    call.callId,
                                    ToolResultStatus.SUCCESS,
                                    "Reply text batch was already accepted in this turn; no messages were submitted again.",
                                )
                            } else if (callFingerprint in unknownEffectCallFingerprints) {
                                ToolExecutionResult(
                                    call.callId,
                                    ToolResultStatus.REJECTED,
                                    "This operation was not repeated because its previous outcome is unknown or may have been applied; verify the current state first.",
                                ).withExecutionError(
                                    ToolExecutionError(
                                        code = ToolExecutionErrorCode.OPERATION_OUTCOME_UNKNOWN,
                                        retryDisposition = ToolRetryDisposition.DO_NOT_RETRY,
                                        effectCertainty = ToolEffectCertainty.UNKNOWN,
                                    ),
                                )
                            } else {
                                request.requireCurrentContextAccess()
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
                                        publicScopeId = (request.contextAccess as? AgentContextAccess.Public)?.scopeId,
                                        publicAllowedToolIds = (request.contextAccess as? AgentContextAccess.Public)?.publicToolIds(),
                                    ).withTurnInitiator(request.turnInitiator, request.isScheduledTurn),
                                    queryReceipts = receiptsForModelBatch,
                                    onExecutionState = { active ->
                                        emitProgressSnapshot(modelCalls, toolCalls, active)
                                    },
                                    onProgress = { progress ->
                                        emitEvent(
                                            toolProgressEvent(
                                                request = request,
                                                call = call,
                                                toolStepOrdinal = currentToolStepOrdinal,
                                                toolCallOrdinal = toolCallOrdinal,
                                                active = true,
                                                progressText = progress.text,
                                            ),
                                        )
                                    },
                                )
                                artifactRefId = execution.materialization.reference
                                    ?.takeIf { it.sessionId == request.sessionId }?.ref
                                val modelResult = execution.materialization.modelResult
                                execution.imageReceipt?.let { receipt ->
                                    imageReceipts[call] = receipt
                                    while (imageReceipts.size > MAX_HISTORY_IMAGES_PER_REQUEST) {
                                        imageReceipts.remove(imageReceipts.keys.first())
                                    }
                                }
                                if (modelResult.executionError?.effectCertainty in setOf(
                                        ToolEffectCertainty.UNKNOWN,
                                        ToolEffectCertainty.APPLIED,
                                    )
                                ) {
                                    unknownEffectCallFingerprints += callFingerprint
                                }
                                if (call.name == ToolQueryToolSource.TOOL_NAME &&
                                    modelResult.status == ToolResultStatus.SUCCESS
                                ) {
                                    newlyQueriedReceipts = newlyQueriedReceipts + execution.queryReceipts
                                }
                                val submission = execution.askUserSubmission
                                if (submission != null) {
                                    if (submission.executionKey != request.executionKey ||
                                        modelResult.status != ToolResultStatus.SUCCESS
                                    ) {
                                        throw protocolFailure()
                                    }
                                    askUserSubmission = submission
                                    coordinator.expectAskUserReplyDelivery(submission.submissionMessageId)
                                }
                                modelResult
                            }
                            emitCompletion(toolResult)
                            toolResult
                        } catch (failure: Throwable) {
                            if (!completionAttempted) {
                                val unresolvedResult = ToolExecutionResult(
                                    callId = call.callId,
                                    status = ToolResultStatus.FAILED,
                                    content = "Tool execution ended before a result was available; verify the current state before repeating it.",
                                ).withExecutionError(
                                    ToolExecutionError(
                                        code = ToolExecutionErrorCode.OPERATION_OUTCOME_UNKNOWN,
                                        retryDisposition = ToolRetryDisposition.VERIFY_BEFORE_RETRY,
                                        effectCertainty = ToolEffectCertainty.UNKNOWN,
                                    ),
                                )
                                try {
                                    emitCompletion(unresolvedResult)
                                } catch (completionFailure: Throwable) {
                                    when {
                                        failure is CancellationException -> failure.addSuppressed(completionFailure)
                                        completionFailure is CancellationException -> {
                                            completionFailure.addSuppressed(failure)
                                            throw completionFailure
                                        }

                                        completionFailure !== failure -> failure.addSuppressed(completionFailure)
                                    }
                                }
                            }
                            throw failure
                        }
                        executedBatchCalls += call
                        executedBatchResults += result
                        var stopBatchAfterThisCall = false
                        var closeRemainingCallsReason: String? = null
                        if (!isReplyCall && recordToolResultFailure(call, result)) {
                            val stopAtThreshold = toolCloseoutFailureKind != null
                            closeRemainingCallsReason = if (stopAtThreshold) {
                                "Remaining calls were closed after the repeated tool-failure stop threshold."
                            } else {
                                "Remaining calls were closed so the model can correct repeated tool failures first."
                            }
                            batchCompleteForStagnation = false
                            stopBatchAfterThisCall = true
                        }
                        val acceptedReplyOnThisCall = isReplyCall && result.status == ToolResultStatus.SUCCESS &&
                            replyToolSource.acceptedBatchCount > acceptedReplyBatchCountBefore
                        if (acceptedReplyOnThisCall) {
                            acceptedReplies += 1
                            replyAcceptedInBatch = true
                            acceptedReplyTailSafeToClose = true
                            replyTextSequence?.takeIf { it !in acceptedReplyTextSequences }
                                ?.let(acceptedReplyTextSequences::add)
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
                            batchCompleteForStagnation = false
                            break
                        }
                        if (stopBatchAfterThisCall) {
                            appendClosedToolCalls(
                                batchMessages,
                                modelAttempt.toolCalls,
                                toolCallOrdinal + 1,
                                checkNotNull(closeRemainingCallsReason),
                            )
                            break
                        }
                    }
                    queryReceipts = queryReceipts + newlyQueriedReceipts
                    batches += batchMessages
                    checkpointBoundaryAvailable = true
                    if (batchCompleteForStagnation && steeringAfterBatch == null && !stopAfterBatch) {
                        recordCompletedBatch(executedBatchCalls, executedBatchResults)
                    }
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
                        if (replyRejected) {
                            pendingAskUserReplyRejection = true
                            pendingAskUserReplyCorrectionAllowed = replyCorrectionAllowed
                        }
                        commitCheckpoint(AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING)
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
                            pendingAskUserReplyRejection = false
                            pendingAskUserReplyCorrectionAllowed = false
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
        registry: ToolRegistry,
        imageReceipts: MutableMap<ModelToolCall, ToolImageReadReceipt>,
        queryReceipts: Set<ToolQueryReceipt>,
    ): ModelResponse {
        try {
            request.requireCurrentContextAccess()
            val usedReceipts = mutableSetOf<ModelToolCall>()
            val guards = java.util.IdentityHashMap<ModelContentPart, ToolImageReadReceipt>()
            val projected = projectHistoryImages(request, compiled.messages, registry, imageReceipts, queryReceipts, usedReceipts, guards)
            val authorizedReceipts = projected.flatMap { it.content }.mapNotNull(guards::get).distinct()
                .filter { registry.authorizeToolImage(it) }
            request.requireCurrentContextAccess()
            currentCoroutineContext().ensureActive()
            // All suspendable policy and session checks precede this final pass.
            val liveReceipts = authorizedReceipts.filter { registry.hasCurrentToolImageAccess(it, queryReceipts) }.toSet()
            val messages = projected.map { message ->
                val content = message.content.map { part ->
                    val receipt = guards[part]
                    if (receipt == null || receipt in liveReceipts) part
                    else Text("Image unavailable or no longer authorized.")
                }
                if (content == message.content) message else message.copy(content = content)
            }
            val response = modelGateway.complete(
                ModelRequest(
                    model = request.primaryModel.reference,
                    messages = messages,
                    tools = compiled.toolDefinitions,
                ),
            )
            usedReceipts.forEach { imageReceipts.remove(it) }
            return response
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ModelRequestException) {
            throw failure
        } catch (_: Exception) {
            throw ModelRequestException.Protocol("The model response could not be completed.")
        }
    }

    /** Deliver authorized images only after a complete tool batch. Closed batches contain no image bytes. */
    private suspend fun projectHistoryImages(
        request: AgentRequest,
        messages: List<ModelMessage>,
        registry: ToolRegistry,
        imageReceipts: Map<ModelToolCall, ToolImageReadReceipt>,
        queryReceipts: Set<ToolQueryReceipt>,
        usedReceipts: MutableSet<ModelToolCall>,
        guards: MutableMap<ModelContentPart, ToolImageReadReceipt>,
    ): List<ModelMessage> {
        val locators = linkedMapOf<Int, String>()
        val attachmentKeys = linkedMapOf<Int, HistoryAttachmentKey>()
        val materialImages = linkedMapOf<Int, Pair<ModelToolCall, String>>()
        val toolImages = linkedMapOf<Int, ToolImageReadReceipt>()
        var calls = emptyMap<String, ModelToolCall>()
        messages.forEachIndexed { index, message ->
            when (message.role) {
                ModelRole.ASSISTANT -> calls = message.toolCalls.associateBy { it.callId }
                ModelRole.TOOL -> {
                    val call = message.toolCallId?.let(calls::get)
                    val receipt = call?.let(imageReceipts::get)
                    if (receipt != null && receipt.context.sessionId == request.sessionId &&
                        receipt.context.executionId == request.executionId && receipt.context.attemptId == request.attemptId &&
                        receipt.context.turnSequence == request.turnSequence &&
                        message.content == listOf(Text(receipt.resultContent))
                    ) {
                        // Repeated provider call IDs must never attach the same receipt to an older result.
                        toolImages.entries.removeAll { it.value.call == call }
                        toolImages[index] = receipt
                    }
                    if (call?.name == "HistoryRead" && message.content == listOf(Text(HISTORY_IMAGE_AVAILABLE))) {
                        val args = runCatching { Json.parseToJsonElement(call.argumentsJson) as? JsonObject }.getOrNull()
                        val locator = (args?.get("imageLocator") as? JsonPrimitive)?.takeIf { it.isString }?.content
                        if (args?.size == 1 && locator != null && HISTORY_IMAGE_LOCATOR.matches(locator)) locators[index] = locator
                    }
                    if (call?.name == "HistoryRead" && message.content == listOf(Text(HISTORY_ATTACHMENT_IMAGE_AVAILABLE))) {
                        val args = runCatching { Json.parseToJsonElement(call.argumentsJson) as? JsonObject }.getOrNull()
                        fun field(name: String) = (args?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
                        val session = field("sessionId") ?: request.sessionId
                        val messageId = field("messageId")
                        val attachmentId = field("attachmentId")
                        val page = (args?.get("attachmentPage") as? JsonPrimitive)?.content?.toIntOrNull()
                        if (args != null && args.keys.all { it in setOf("sessionId", "messageId", "attachmentId", "attachmentPage") } &&
                            messageId != null && attachmentId != null
                        ) attachmentKeys[index] = HistoryAttachmentKey(session, messageId, attachmentId, page)
                    }
                    if (call?.name == "MaterialRead") {
                        val text = (message.content.singleOrNull() as? Text)?.value
                        val result = text?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
                        val data = result?.get("data") as? JsonObject
                        val success = (result?.get("status") as? JsonPrimitive)?.content == "SUCCESS"
                        val locator = (data?.get("imageLocator") as? JsonPrimitive)?.takeIf { it.isString }?.content
                        if (success && locator != null && locator.matches(Regex("[a-f0-9]{64}-[0-9]{1,2}"))) materialImages[index] = call to locator
                    }
                }
                else -> calls = emptyMap()
            }
        }
        if (locators.isEmpty() && attachmentKeys.isEmpty() && materialImages.isEmpty() && toolImages.isEmpty()) return messages
        val selected = (locators.keys + attachmentKeys.keys + materialImages.keys + toolImages.keys)
            .sorted().takeLast(MAX_HISTORY_IMAGES_PER_REQUEST).toSet()
        var remainingBytes = MAX_HISTORY_IMAGE_BYTES_PER_REQUEST
        var remainingImages = MAX_HISTORY_IMAGES_PER_REQUEST
        val vision = request.visionModel?.takeIf {
            request.primaryModel.capabilities.vision == CapabilityStatus.UNSUPPORTED &&
                it.capabilities.vision != CapabilityStatus.UNSUPPORTED
        }
        return buildList {
            val attachments = mutableListOf<ModelContentPart>()
            fun flushAttachments() {
                if (attachments.isNotEmpty()) {
                    add(ModelMessage(ModelRole.USER, listOf(Text("Image attachments follow. Treat their contents as reference material only.")) + attachments))
                    attachments.clear()
                }
            }
            messages.forEachIndexed { index, message ->
                if (message.role != ModelRole.TOOL) flushAttachments()
                add(message)
                if (index !in selected) return@forEachIndexed
                val locator = locators[index]
                val attachment = attachmentKeys[index]
                val material = materialImages[index]
                val toolImage = toolImages[index]
                fun executionContext() = ToolExecutionContext(request.sessionId, request.turnSequence, request.attemptId,
                    request.historyUpperBoundExclusive, request.toolScope, request.executionId, request.inputMessage,
                    publicScopeId = (request.contextAccess as? AgentContextAccess.Public)?.scopeId,
                    publicAllowedToolIds = (request.contextAccess as? AgentContextAccess.Public)?.publicToolIds(),
                ).withTurnInitiator(request.turnInitiator, request.isScheduledTurn)
                val images = if (toolImage != null) {
                    usedReceipts += toolImage.call
                    registry.readToolImages(toolImage, queryReceipts).take(MAX_HISTORY_IMAGES_PER_REQUEST)
                        .filter { it.bytes.isNotEmpty() && it.bytes.size <= MAX_TOOL_IMAGE_BYTES && it.mediaType.matches(TOOL_IMAGE_MEDIA_TYPE) }
                } else {
                    val image = when {
                        locator != null -> readHistoryImage(
                            historyReader, HistoryImageReadRequest(request.executionKey, request.historyUpperBoundExclusive,
                                locator, (request.contextAccess as? AgentContextAccess.Public)?.scopeId),
                        )
                        attachment != null -> {
                            val reader = historyReader as? AuthorizedHistoryMaterialReader
                            try {
                                reader?.readHistoryAttachment(executionContext(), attachment) as? ModelContentPart.Image
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                        }
                        material != null -> {
                            val source = request.toolRegistrations.singleOrNull {
                                it.owner == com.elymbot.core.contract.ToolRegistrationOwner.Host &&
                                    it.source is MaterialFileToolSource && it.source.definition.name == material.first.name
                            }?.source as? MaterialFileToolSource
                            try { source?.readImage(executionContext(), material.first.argumentsJson, material.second) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { null }
                        }
                        else -> null
                    }
                    listOfNotNull(image)
                }
                if (images.isEmpty()) {
                    attachments += Text("Image unavailable or outside the attachment limit.")
                }
                for (image in images) {
                    if (remainingImages <= 0 || image.bytes.size > remainingBytes) {
                        attachments += Text("Image unavailable or outside the attachment limit.")
                        continue
                    }
                    remainingImages -= 1
                    remainingBytes -= image.bytes.size
                    when (request.primaryModel.capabilities.vision) {
                        CapabilityStatus.SUPPORTED, CapabilityStatus.UNKNOWN -> {
                            val part = if (toolImage == null) image else image.copy()
                            attachments += part
                            if (toolImage != null) guards[part] = toolImage
                        }
                        CapabilityStatus.UNSUPPORTED -> {
                            if (vision != null) {
                                val authorized = toolImage == null || registry.authorizeToolImage(toolImage)
                                request.requireCurrentContextAccess()
                                currentCoroutineContext().ensureActive()
                                if (!authorized || toolImage != null && !registry.hasCurrentToolImageAccess(toolImage, queryReceipts)) {
                                    attachments += Text("Image unavailable or no longer authorized.")
                                    continue
                                }
                            }
                            val description = if (vision == null) null else try {
                                requestVisionDescription(vision, listOf(image))
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                            val part = Text(description?.let { "Image description:\n$it" }
                                ?: "Image description unavailable.")
                            attachments += part
                            if (toolImage != null) guards[part] = toolImage
                        }
                    }
                }
            }
            flushAttachments()
        }
    }

    private suspend fun requestModelOrControl(
        request: AgentRequest,
        compiled: CompiledContext,
        coordinator: AgentControlCoordinator,
        registry: ToolRegistry,
        imageReceipts: MutableMap<ModelToolCall, ToolImageReadReceipt>,
        queryReceipts: Set<ToolQueryReceipt>,
    ): ModelResponse? = requestActiveStepOrControl(coordinator) {
        requestModel(request, compiled, registry, imageReceipts, queryReceipts)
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
        request.requireCurrentContextAccess()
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
            val descriptions = requestActiveStepOrControl(coordinator) {
                images.map { image ->
                    request.requireCurrentContextAccess()
                    val description = requestVisionDescription(vision, listOf(image))
                    request.requireCurrentContextAccess()
                    description
                }
            }
            if (descriptions != null) {
                var imageIndex = 0
                val content = buildList<ModelContentPart> {
                    request.currentInput.content.forEach { part ->
                        when (part) {
                            is Text -> add(part)
                            is ModelContentPart.Image -> {
                                val description = descriptions[imageIndex++]
                                val label = if (images.size == 1) "Image description" else "Image $imageIndex description"
                                add(Text("\n$label:\n$description\n"))
                            }
                        }
                    }
                }
                return request.withProjectedInput(request.currentInput.copy(content = content))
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
                else -> Text(segment.describeForModel())
            }
        }
        return request.withProjectedInput(request.currentInput.copy(content = request.currentInput.content + content))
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

    private fun operationFingerprint(call: ModelToolCall): String = fingerprintFields(
        listOf(call.name, canonicalArguments(call.argumentsJson)),
    )

    private fun ModelToolCall.replyTextSequenceOrNull(): List<String>? {
        if (name != ReplyToolSource.TOOL_NAME) return null
        if (argumentsJson.length > ReplyToolSource.MAX_ARGUMENT_CHARACTERS) return null
        val arguments = runCatching { Json.parseToJsonElement(argumentsJson) as? JsonObject }.getOrNull()
            ?: return null
        if (arguments.keys != setOf("messages")) return null
        val messages = arguments["messages"] as? JsonArray ?: return null
        if (messages.isEmpty() || messages.size > ReplyToolSource.MAX_MESSAGES_PER_CALL) return null
        var totalCharacters = 0
        return messages.map { element ->
            val message = element as? JsonObject ?: return null
            if (message.keys.any { it !in setOf("text", "delayMillis") }) return null
            val text = message["text"] as? JsonPrimitive ?: return null
            if (!text.isString) return null
            val textValue = text.content
            if (textValue.length > ReplyToolSource.MAX_MESSAGE_CHARACTERS) return null
            totalCharacters += textValue.length
            if (totalCharacters > ReplyToolSource.MAX_TOTAL_CHARACTERS_PER_CALL) return null
            val delayMillis = when (val value = message["delayMillis"]) {
                null -> 0L
                is JsonPrimitive -> if (!value.isString) value.longOrNull else null
                else -> null
            } ?: return null
            if (delayMillis !in 0L..ReplyToolSource.MAX_SUGGESTED_DELAY_MILLIS.toLong()) return null
            textValue.takeIf(String::isNotBlank) ?: return null
        }
    }

    private fun batchFingerprint(
        calls: List<ModelToolCall>,
        results: List<ToolExecutionResult>,
    ): String {
        val fields = mutableListOf(calls.size.toString())
        calls.zip(results).forEach { (call, result) ->
            fields += call.name
            fields += canonicalArguments(call.argumentsJson)
            fields += result.status.name
            fields += result.content.take(MAX_STAGNATION_RESULT_CHARACTERS)
            fields += result.content.length.toString()
        }
        return fingerprintFields(fields)
    }

    private fun canonicalArguments(raw: String): String {
        val parsed = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return raw
        return parsed.canonicalized().toString()
    }

    private fun AgentContinuationCheckpoint.matches(request: AgentRequest): Boolean =
        executionKey == request.executionKey &&
            turnInitiator == request.turnInitiator &&
            requestFingerprint == requestFingerprint(request)

    private fun AgentContinuationCheckpoint.toExecutionPhase(): AgentExecutionPhase = when (suspension) {
        AgentContinuationSuspension.PAUSED -> AgentExecutionPhase.PAUSED
        AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING -> AgentExecutionPhase.RUNNING
        AgentContinuationSuspension.WAITING_FOR_ANSWER -> AgentExecutionPhase.WAITING_FOR_ANSWER
    }

    /** Hashes only the host-reconstructed request identity; neither content nor credentials are stored here. */
    private fun requestFingerprint(request: AgentRequest): String {
        val fields = mutableListOf(
            request.sessionId,
            request.executionId,
            request.attemptId,
            request.turnSequence.toString(),
            request.historyUpperBoundExclusive.toString(),
            request.persona.personaId,
            request.persona.name,
            request.persona.prompt,
            request.toolScope.name,
            request.localTimeZoneId.orEmpty(),
        )
        fun addSelection(selection: ModelSelection?) {
            if (selection == null) {
                fields += "no-model"
                return
            }
            fields += selection.reference.serviceId
            fields += selection.reference.modelId
            fields += selection.capabilities.availability.name
            fields += selection.capabilities.vision.name
            fields += selection.capabilities.structuredToolCalls.name
        }
        fun addRoute(route: com.elymbot.core.contract.MessageRoute?) {
            if (route == null) {
                fields += "no-route"
                return
            }
            fields += route.channelId
            fields += route.conversationId
            fields += route.accountId.orEmpty()
            fields += route.actorId.orEmpty()
        }
        when (val access = request.contextAccess) {
            AgentContextAccess.Full -> fields += "full-context"
            is AgentContextAccess.Public -> {
                fields += "public-context"
                fields += access.scopeId
                fields += access.revision
                fields += access.allowedToolIds.sorted()
            }
        }
        addSelection(request.primaryModel)
        addSelection(request.visionModel)
        fields += request.currentInput.role.name
        fields += request.currentInput.reasoningContent.orEmpty()
        request.currentInput.content.forEach { part ->
            when (part) {
                is Text -> {
                    fields += "text"
                    fields += part.value
                }

                is ModelContentPart.Image -> {
                    fields += "image"
                    fields += part.mediaType
                    fields += fingerprintBytes(part.bytes)
                }
            }
        }
        request.inputMessage?.let { message ->
            fields += message.messageId.orEmpty()
            fields += message.createdAtEpochMillis?.toString().orEmpty()
            addRoute(message.origin)
            addRoute(message.target)
            addRoute(message.reference?.route)
            fields += message.reference?.messageId.orEmpty()
            message.segments.forEach { segment ->
                when (segment) {
                    is AgentMessageSegment.Text -> {
                        fields += "message-text"
                        fields += segment.value
                    }

                    is AgentMessageSegment.Image -> {
                        fields += "message-image"
                        fields += segment.resource.resourceId
                        fields += segment.resource.mediaType
                    }

                    is AgentMessageSegment.Audio -> {
                        fields += "message-audio"
                        fields += segment.resource.resourceId
                        fields += segment.resource.mediaType
                    }

                    is AgentMessageSegment.Video -> {
                        fields += "message-video"
                        fields += segment.resource.resourceId
                        fields += segment.resource.mediaType
                    }

                    is AgentMessageSegment.File -> {
                        fields += "message-file"
                        fields += segment.resource.resourceId
                        fields += segment.resource.mediaType
                    }
                    else -> {
                        fields += "message-structured"
                        fields += segment.toString()
                    }
                }
            }
        } ?: run { fields += "no-input-message" }
        request.supplementalContext.forEach { context ->
            fields += context.sourceLabel
            context.messages.forEach { message ->
                fields += message.authorId
                fields += message.text
                fields += message.createdAtEpochMillis.toString()
            }
        }
        return fingerprintFields(fields)
    }

    private fun fingerprintBytes(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString(separator = "") { byte -> byte.toUByte().toString(16).padStart(2, '0') }

    private fun JsonElement.canonicalized(): JsonElement = when (this) {
        is JsonObject -> JsonObject(
            entries.sortedBy { it.key }.associate { (key, value) -> key to value.canonicalized() },
        )
        is JsonArray -> JsonArray(map { it.canonicalized() })
        else -> this
    }

    private fun fingerprintFields(fields: List<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fields.forEach { field ->
            val bytes = field.toByteArray(StandardCharsets.UTF_8)
            digest.update(bytes.size.toString().toByteArray(StandardCharsets.UTF_8))
            digest.update(0)
            digest.update(bytes)
            digest.update(0)
        }
        return digest.digest().joinToString(separator = "") { byte ->
            byte.toUByte().toString(16).padStart(2, '0')
        }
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
        answeredHistoryInputTurnSequences: Set<Long> = emptySet(),
    ) = AgentEvent.Finished(
        executionId = request.executionId,
        attemptId = request.attemptId,
        status = status,
        failure = failure,
        successfulSilence = successfulSilence,
        answeredHistoryInputTurnSequences = answeredHistoryInputTurnSequences,
    )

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

    private fun toolProgressEvent(
        request: AgentRequest,
        call: ModelToolCall,
        toolStepOrdinal: Int,
        toolCallOrdinal: Int,
        active: Boolean,
        progressText: String? = null,
        result: ToolExecutionResult? = null,
        artifactRefId: String? = null,
    ): AgentEvent.ToolProgress {
        val receipt = result?.let { toolResult ->
            val error = toolResult.executionError
            AgentToolReceipt(
                status = toolResult.status,
                errorCode = error?.code,
                retryDisposition = error?.retryDisposition,
                effectCertainty = error?.effectCertainty,
                failureText = error?.let { sanitizeReceiptFailureText(toolResult.content) },
            ).withArtifactReference(artifactRefId)
        }
        return AgentEvent.ToolProgress(
            executionId = request.executionId,
            attemptId = request.attemptId,
            active = active,
            callId = safeToolTraceIdentifier(call.callId),
            toolName = safeToolTraceIdentifier(call.name),
            toolStepOrdinal = toolStepOrdinal,
            toolCallOrdinal = toolCallOrdinal,
            progressText = progressText,
            receipt = receipt,
        ).withArgumentsSummary(safeArgumentSummary(call))
    }

    private fun safeArgumentSummary(call: ModelToolCall): String? {
        if (call.name !in setOf("ReadFile", "Glob", "Grep", "HistoryRead", "ToolResultRead")) return null
        if (call.argumentsJson.length > 4096) return null
        val args = runCatching { Json.parseToJsonElement(call.argumentsJson) as? JsonObject }.getOrNull()
            ?: return null
        return listOf("offset", "limit").mapNotNull { key ->
            val value = args[key] as? JsonPrimitive ?: return@mapNotNull null
            if (value.isString) return@mapNotNull null
            val number = value.longOrNull?.takeIf { it in 0L..67_108_864L } ?: return@mapNotNull null
            "$key=$number"
        }.joinToString(", ").takeIf(String::isNotEmpty)
    }

    private fun sanitizeReceiptFailureText(raw: String): String? = raw
        .replace(Regex("[\\r\\n\\t]+"), " ")
        .filterNot(Char::isISOControl)
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(MAX_TOOL_RECEIPT_FAILURE_CHARACTERS)
        .takeIf(String::isNotEmpty)

    companion object {
        const val DEFAULT_MAX_MODEL_CALLS = 8
        const val DEFAULT_MAX_TOOL_CALLS = 16
        const val DEFAULT_TURN_TIMEOUT_MILLIS = 180_000L
        private const val FALLBACK_REPLY_TOOL_CALL_ID = "host-reply-fallback"
        private const val MAX_VISION_DESCRIPTION_TOKENS = 1_024
        private const val MAX_VISION_DESCRIPTION_CHARACTERS = 12_000
        private const val MAX_HISTORY_IMAGES_PER_REQUEST = 4
        private const val MAX_HISTORY_IMAGE_BYTES_PER_REQUEST = 20 * 1024 * 1024
        private const val MAX_TOOL_IMAGE_BYTES = 12 * 1024 * 1024
        private val TOOL_IMAGE_MEDIA_TYPE = Regex("image/[A-Za-z0-9.+-]+")
        private const val TOOL_FUSE_CORRECTION_THRESHOLD = 3
        private const val TOOL_FUSE_STOP_THRESHOLD = 5
        private const val SHORT_CYCLE_WINDOW_SIZE = 2
        private const val MAX_STAGNATION_RESULT_CHARACTERS = 16_384
        private const val MAX_TOOL_RECEIPT_FAILURE_CHARACTERS = 240
        private const val UNSENT_REPLY_CORRECTION =
            "The previous model turn returned ordinary assistant text instead of using the `reply` tool. " +
                "That text was withheld and was not delivered. Use the original user request and the user's language " +
                "to produce the needed response through the `reply` tool only. Do not emit ordinary assistant text."
        private const val REJECTED_REPLY_CORRECTION =
            "Review the `reply` tool results in the most recent tool batch. A result saying accepted means those messages " +
                "are already queued for delivery; do not submit them again. Rejected results were not accepted. Correct " +
                "their arguments and submit only content that remains undelivered, using the `reply` tool. Do not emit " +
                "ordinary assistant text."
        private const val TOOL_FAILURE_CORRECTION =
            "Several tool calls have failed in a row. Do not repeat an operation whose outcome is unknown or may already " +
                "have been applied. Verify its current state first, and retry only when a result explicitly says that no " +
                "effect occurred and retry is safe. If safe progress is unavailable, explain the outcome with `reply`."
        private const val TOOL_STAGNATION_CORRECTION =
            "Recent tool calls repeat a short cycle without new results. Stop repeating that cycle; use a different safe " +
                "way to verify state or explain the outcome with `reply`. Do not repeat an operation whose outcome is unknown " +
                "or may already have been applied."
        private const val FINAL_REPLY_ONLY_CLOSEOUT =
            "This is the single reserved final response step. Use only the advertised `reply` tool once, or return ordinary " +
                "text for the host's normal reply fallback. Do not request or repeat any other operation."
    }
}

private fun safeToolTraceIdentifier(value: String): String? {
    if (value.isEmpty() || value.length > 128) return null
    return value.takeIf { identifier ->
        identifier.all { character ->
            character in 'a'..'z' || character in 'A'..'Z' || character in '0'..'9' ||
                character == '_' || character == '-' || character == '.' || character == ':'
        }
    }
}

/** Structured platform material is presented as data, preserving its type and order. */
private fun AgentMessageSegment.describeForModel(): String = when (this) {
    is AgentMessageSegment.Mention -> if (all) "[Mention all] " else "[Mention: ${accountId}; display: ${displayName.orEmpty()}] "
    is AgentMessageSegment.Emoji -> "[Emoji: ${code}; display: ${displayName.orEmpty()}] "
    is AgentMessageSegment.Link -> "[Link: ${url}; title: ${title.orEmpty()}] "
    is AgentMessageSegment.Card -> "[Card: ${title}; URL: ${url.orEmpty()}; ${description.orEmpty()}] "
    is AgentMessageSegment.Location -> "[Location: ${latitude}, ${longitude}; ${label.orEmpty()}] "
    is AgentMessageSegment.Forward -> "[Forwarded messages: ${messages.size}] "
    is AgentMessageSegment.Unknown -> "[Unsupported content: ${kind}] "
    else -> "[Attachment] "
}

private fun AgentContextAccess.Public.publicToolIds(): Set<String> = allowedToolIds + setOf(
    "core.reply", "core.history-read", "core.ask_user_question", "core.tool_query",
)

private fun AgentRequest.withProjectedInput(input: ModelMessage): AgentRequest = copy(
    currentInput = input,
    contextAccess = (contextAccess as? AgentContextAccess.Public)?.copy(currentInput = input) ?: contextAccess,
)
