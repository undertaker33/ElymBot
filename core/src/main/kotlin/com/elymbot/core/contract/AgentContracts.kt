package com.elymbot.core.contract

import kotlinx.coroutines.flow.Flow

data class PersonaPrompt(
    val personaId: String,
    val name: String,
    val prompt: String,
)

data class ModelSelection(
    val reference: ModelReference,
    val capabilities: ModelCapabilityReport,
)

data class AgentRequest(
    val sessionId: String,
    val executionId: String,
    val attemptId: String,
    val turnSequence: Long,
    /** Excludes the current input and any later turn from history reads. */
    val historyUpperBoundExclusive: Long,
    val persona: PersonaPrompt,
    val primaryModel: ModelSelection,
    val visionModel: ModelSelection? = null,
    val currentInput: ModelMessage,
    val toolScope: ToolScope,
    val toolSources: List<ToolSource> = emptyList(),
    /** Host-normalized routing and media metadata; null for legacy T01 callers. */
    val inputMessage: AgentMessage? = null,
    /** Host-attested registrations supplied by the verified plugin loader. */
    val toolRegistrations: List<ToolRegistration> = emptyList(),
    /** Gate shared by tool advertisement and execution-time authorization. */
    val toolAccessPolicy: ToolAccessPolicy = BuiltInOnlyToolAccessPolicy,
    /** App-owned durable queue boundary required for every user-visible assistant reply. */
    val replySubmitter: ReplySubmitter,
    /** App-authorized shared context that must not be folded into per-session summaries. */
    val supplementalContext: List<AgentSupplementalContext> = emptyList(),
    /** Optional local time zone for turn-scoped time context, supplied by capable hosts. */
    val localTimeZoneId: String? = null,
    /** Optional host-owned storage for tool outputs that exceed the model's inline result budget. */
    val toolResultStore: ToolResultStore? = null,
    /** Host-attested identity of the user or trigger that originally started this turn. */
    val turnInitiator: AgentTurnInitiator? = null,
    /** Set by the host only for a verified scheduled run, including restored runs. */
    val isScheduledTurn: Boolean = false,
    /** Rechecked before model requests and tool execution. A changed scope invalidates this run. */
    val contextAccessProvider: AgentContextAccessProvider? = null,
    val contextAccess: AgentContextAccess = AgentContextAccess.Full,
) {
    val executionKey: AgentExecutionKey
        get() = AgentExecutionKey(sessionId, executionId, attemptId, turnSequence)
}

/** Stable coordinates used to isolate controls, observations, and continuation state for one run. */
data class AgentExecutionKey(
    val sessionId: String,
    val executionId: String,
    val attemptId: String,
    val turnSequence: Long,
)

/** Host-normalized original actor route and message ID, retained across same-turn continuation. */
data class AgentTurnInitiator(
    val route: MessageRoute,
    val messageId: String? = null,
) {
    /**
     * Host-only, narrow authority for direct scheduled-task management. The nullable slot is
     * deliberately outside the constructor and data-class components to preserve the existing JVM
     * constructor and copy ABI. A plain construction or generated copy has no authority.
     */
    internal val scheduledTaskManagementOrigin: ScheduledTaskManagementOrigin?
        get() = hostScheduledTaskManagementOrigin

    @Volatile
    private var hostScheduledTaskManagementOrigin: ScheduledTaskManagementOrigin? = null

    /** Call only after the host has authenticated the original turn and main-session binding. */
    fun withHostScheduledTaskManagementOrigin(
        origin: ScheduledTaskManagementOrigin?,
    ): AgentTurnInitiator = copy().also { it.hostScheduledTaskManagementOrigin = origin }
}

/** A host-authorized control request bound to one execution and one idempotency key. */
data class AgentControlRequest(
    val executionKey: AgentExecutionKey,
    val controlId: String,
    val principal: MessageRoute,
    val action: AgentControlAction,
) {
    init {
        require(controlId.isNotBlank())
    }
}

sealed interface AgentControlAction {
    data object Pause : AgentControlAction

    data object Resume : AgentControlAction

    data object Stop : AgentControlAction

    data class Answer(val message: AgentMessage) : AgentControlAction

    data class Steer(val message: AgentMessage) : AgentControlAction
}

enum class AgentControlRejection {
    STALE_EXECUTION,
    DUPLICATE,
    REENTRANT,
    UNAUTHORIZED,
    INVALID_STATE,
    STOPPED,
}

sealed interface AgentControlResult {
    data object Accepted : AgentControlResult

    data class Rejected(val reason: AgentControlRejection) : AgentControlResult
}

enum class AgentTerminalStatus {
    COMPLETED,
    INTERRUPTED,
    FAILED,
    TIMED_OUT,
    CONTEXT_LIMIT,
    OUTPUT_LIMIT,
}

enum class AgentFailureKind {
    NETWORK,
    AUTHENTICATION,
    MODEL_REJECTED,
    PROTOCOL,
    STREAM_INTERRUPTED,
    VISION_MODEL_MISSING,
    VISION_CAPABILITY_UNKNOWN,
    CONTEXT_LIMIT,
    OUTPUT_LIMIT,
    TOOL_LIMIT,
    EXECUTION_LIMIT,
    INTERNAL,
}

data class AgentFailure(
    val kind: AgentFailureKind,
    val retryable: Boolean,
)

sealed interface AgentEvent {
    val executionId: String
    val attemptId: String

    /** Redacted observation of one execution; it does not imply that the run can be resumed. */
    data class Snapshot(
        val value: AgentExecutionSnapshot,
    ) : AgentEvent {
        override val executionId: String = value.executionKey.executionId
        override val attemptId: String = value.executionKey.attemptId
    }

    /** Ordinary assistant text intended for the chat transcript, not model history. */
    data class AssistantFeedback(
        override val executionId: String,
        override val attemptId: String,
        val text: String,
    ) : AgentEvent

    /** Temporary host-generated tool state with bounded, sanitized source progress when available. */
    data class ToolProgress(
        override val executionId: String,
        override val attemptId: String,
        val active: Boolean,
        val callId: String? = null,
        val toolName: String? = null,
        val toolStepOrdinal: Int? = null,
        val toolCallOrdinal: Int? = null,
        val progressText: String? = null,
        val receipt: AgentToolReceipt? = null,
    ) : AgentEvent {
        /** Bounded host-selected numeric fields only. */
        var argumentsSummary: String? = null
            private set

        internal fun withArgumentsSummary(summary: String?): ToolProgress = apply {
            argumentsSummary = summary
        }

        /** Preserves the original JVM constructor used by existing host consumers. */
        constructor(executionId: String, attemptId: String, active: Boolean) : this(
            executionId = executionId,
            attemptId = attemptId,
            active = active,
            callId = null,
            toolName = null,
            toolStepOrdinal = null,
            toolCallOrdinal = null,
            progressText = null,
            receipt = null,
        )

        override fun toString(): String =
            "ToolProgress(executionId=$executionId, attemptId=$attemptId, active=$active)"
    }

    /** Emitted once for controlled termination; caller cancellation propagates. */
    data class Finished(
        override val executionId: String,
        override val attemptId: String,
        val status: AgentTerminalStatus,
        val failure: AgentFailure? = null,
        /** True only when an opted-in turn completed permitted empty STOP without a Reply attempt. */
        val successfulSilence: Boolean = false,
        /** Historical unanswered inputs actually included in a completed, non-silent reply request. */
        val answeredHistoryInputTurnSequences: Set<Long> = emptySet(),
    ) : AgentEvent
}

/** Structured completion receipt; failure text is bounded and sanitized by the tool registry. */
data class AgentToolReceipt(
    val status: ToolResultStatus,
    val errorCode: ToolExecutionErrorCode? = null,
    val retryDisposition: ToolRetryDisposition? = null,
    val effectCertainty: ToolEffectCertainty? = null,
    val failureText: String? = null,
) {
    /** Opaque host-materialized result reference, never extracted from tool text. */
    var artifactRefId: String? = null
        private set

    internal fun withArtifactReference(ref: String?): AgentToolReceipt = apply {
        artifactRefId = ref?.takeIf(ToolResultReferences::isValid)
    }
}

enum class AgentExecutionPhase {
    RUNNING,
    PAUSED,
    WAITING_FOR_ANSWER,
    STOPPING,
    COMPLETED,
    INTERRUPTED,
    FAILED,
    TIMED_OUT,
}

/** Safe, read-only run status. It intentionally excludes message, prompt, and tool content. */
data class AgentExecutionSnapshot(
    val executionKey: AgentExecutionKey,
    val phase: AgentExecutionPhase,
    val modelCallCount: Int = 0,
    val toolCallCount: Int = 0,
    val activeToolCall: Boolean = false,
    val failureKind: AgentFailureKind? = null,
)

/** Durable suspension phase for a continuation that can be claimed by one later runtime instance. */
enum class AgentContinuationSuspension {
    PAUSED,
    /** AskUser submission is not yet transitioned to WAITING; the exact delivery fact may be known. */
    ASK_USER_DELIVERY_PENDING,
    WAITING_FOR_ANSWER,
}

/**
 * Core-owned continuation state at a safe boundary. It contains only closed model/tool messages
 * and bounded run state; current host callbacks, tool authorization receipts and credentials are
 * deliberately reconstructed by the host and current runtime when the continuation is claimed.
 * Closed batches are local conversation/tool data and must use the session store's existing private
 * storage protections; this DTO never carries model-service connection credentials.
 */
data class AgentContinuationCheckpoint(
    val checkpointId: String,
    val executionKey: AgentExecutionKey,
    val turnInitiator: AgentTurnInitiator?,
    /** SHA-256 identity of the original request inputs, excluding runtime callbacks and secrets. */
    val requestFingerprint: String,
    val suspension: AgentContinuationSuspension,
    val closedBatches: List<List<ModelMessage>>,
    val toolBatchSummary: String?,
    val modelCallCount: Int,
    val toolCallCount: Int,
    val maxModelCalls: Int,
    val maxToolCalls: Int,
    val toolStepOrdinal: Int,
    val replyToolAttempted: Boolean,
    val acceptedReplyCount: Int,
    /** Ordered text sequences accepted by Reply, used to prevent duplicate delivery after restore. */
    val acceptedReplyTextSequences: List<List<String>>,
    val acceptedReplyTailSafeToClose: Boolean,
    val unresolvedReplyRejection: Boolean,
    val missingReplyCorrectionUsed: Boolean,
    val repairableReplyCorrectionUsed: Boolean,
    val replyCorrectionInstruction: String?,
    val contextRecoveryUsed: Boolean,
    val closeoutUsed: Boolean,
    val toolCloseoutFailureKind: AgentFailureKind?,
    val consecutiveToolFailures: Int,
    val repeatedBatchCount: Int,
    val failureCorrectionIssued: Boolean,
    val stagnationCorrectionIssued: Boolean,
    val toolLoopCorrectionInstruction: String?,
    val recentBatchFingerprints: List<String>,
    val unknownEffectCallFingerprints: Set<String>,
    /** Accepted control ids are carried so a host inbox replay remains idempotent after restore. */
    val acceptedControlIds: List<String>,
    /** Non-null only while an AskUser prompt is awaiting its exact durable delivery fact. */
    val pendingAskUserSubmissionId: String?,
    /** True only when [pendingAskUserSubmissionId] has its exact durable delivery fact. */
    val pendingAskUserDeliveryConfirmed: Boolean,
    /** Exact durable AskUser prompt that established WAITING_FOR_ANSWER, if any. */
    val lastDeliveredAskUserSubmissionId: String?,
    /** A correctable Reply rejection in the AskUser batch must be settled after the user's answer. */
    val pendingAskUserReplyRejection: Boolean = false,
    /** Whether that pending rejection was explicitly safe to correct. */
    val pendingAskUserReplyCorrectionAllowed: Boolean = false,
) {
    init {
        require(checkpointId.isNotBlank())
        require(requestFingerprint.isNotBlank())
        require(modelCallCount >= 0 && toolCallCount >= 0 && toolStepOrdinal >= 0)
        require(maxModelCalls > 0 && maxToolCalls >= 0)
        require(modelCallCount <= maxModelCalls && toolCallCount <= maxToolCalls)
        require(acceptedReplyCount >= 0 && consecutiveToolFailures >= 0 && repeatedBatchCount >= 0)
        require(acceptedReplyTextSequences.size <= toolCallCount)
        require(acceptedReplyTextSequences.all { sequence -> sequence.isNotEmpty() && sequence.all(String::isNotBlank) })
        require(acceptedControlIds.size <= 128)
        require(acceptedControlIds.all(String::isNotBlank))
        require(acceptedControlIds.toSet().size == acceptedControlIds.size)
        require(recentBatchFingerprints.size <= 4)
        require(pendingAskUserSubmissionId == null || pendingAskUserSubmissionId.isNotBlank())
        require(lastDeliveredAskUserSubmissionId == null || lastDeliveredAskUserSubmissionId.isNotBlank())
        require(!pendingAskUserReplyCorrectionAllowed || pendingAskUserReplyRejection)
        require(
            !pendingAskUserReplyRejection || pendingAskUserSubmissionId != null ||
                (suspension == AgentContinuationSuspension.WAITING_FOR_ANSWER &&
                    lastDeliveredAskUserSubmissionId != null),
        )
        if (suspension == AgentContinuationSuspension.WAITING_FOR_ANSWER) {
            require(pendingAskUserSubmissionId == null)
            require(lastDeliveredAskUserSubmissionId != null)
        }
        if (suspension == AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING) {
            require(pendingAskUserSubmissionId != null)
        }
    }
}

/** Host storage commits each checkpoint atomically per session and consumes it at most once. */
interface AgentContinuationStore {
    /**
     * Atomically replaces the session's restorable continuation. True is the durable acknowledgement
     * required before Core reports a checkpoint-backed PAUSED or WAITING_FOR_ANSWER state; false means
     * no checkpoint committed. A process-local pause inside an open tool batch is not restorable.
     */
    suspend fun commit(checkpoint: AgentContinuationCheckpoint): Boolean

    /** Reads the latest checkpoint without consuming it, so a still-suspended run survives cancellation. */
    suspend fun read(executionKey: AgentExecutionKey): AgentContinuationCheckpoint?

    /** Atomically consumes this exact checkpoint before the run resumes past its safe boundary. */
    suspend fun claim(executionKey: AgentExecutionKey, checkpointId: String): Boolean

    /** Removes only the checkpoint with this exact id; true means it is durably invalidated. */
    suspend fun discard(executionKey: AgentExecutionKey, checkpointId: String): Boolean
}

/** Optional capability for explicitly restoring a host-claimed continuation. */
interface AgentRuntimeContinuation {
    /** Reads on collection; the exact checkpoint is claimed only before a control resumes execution. */
    fun resume(request: AgentRequest): Flow<AgentEvent>
}

/** Runs one session turn. Returned flow preserves the caller's cancellation. */
fun interface AgentRuntime {
    fun run(request: AgentRequest): Flow<AgentEvent>
}

/** Host-issued projection of the materials permitted in this turn. */
sealed interface AgentContextAccess {
    data object Full : AgentContextAccess

    /** Only materials tagged with this exact public scope may be read. */
    data class Public(
        val scopeId: String,
        val revision: String,
        val currentInput: ModelMessage,
        val allowedToolIds: Set<String> = emptySet(),
    ) : AgentContextAccess {
        init { require(scopeId.isNotBlank() && revision.isNotBlank()) }

        /** Ephemeral owner-only material, never part of the platform message or shared history. */
        internal var authorizedOwnerContext: AgentSupplementalContext? = null
            private set

        fun withAuthorizedOwnerContext(context: AgentSupplementalContext?): Public {
            require(context == null || context.visibilityScopeId == scopeId)
            return copy().also { it.authorizedOwnerContext = context }
        }

        internal fun withCurrentInput(input: ModelMessage): Public =
            copy(currentInput = input).also { it.authorizedOwnerContext = authorizedOwnerContext }
    }
}

fun interface AgentContextAccessProvider {
    suspend fun current(executionKey: AgentExecutionKey): AgentContextAccess
}

/** Compare authority, without comparing image byte arrays or transformed input. */
internal fun AgentContextAccess.sameAuthority(other: AgentContextAccess): Boolean = when (this) {
    AgentContextAccess.Full -> other == AgentContextAccess.Full
    is AgentContextAccess.Public -> other is AgentContextAccess.Public &&
        scopeId == other.scopeId && revision == other.revision && allowedToolIds == other.allowedToolIds
}

internal suspend fun AgentRequest.requireCurrentContextAccess() {
    val provider = contextAccessProvider ?: return
    check(contextAccess.sameAuthority(provider.current(executionKey))) { "Context authorization changed" }
}
