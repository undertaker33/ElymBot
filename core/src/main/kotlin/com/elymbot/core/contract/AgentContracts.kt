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

    /** Temporary host-generated tool execution state. It carries no tool-source text. */
    data class ToolProgress(
        override val executionId: String,
        override val attemptId: String,
        val active: Boolean,
    ) : AgentEvent

    /** Emitted once for controlled termination; caller cancellation propagates. */
    data class Finished(
        override val executionId: String,
        override val attemptId: String,
        val status: AgentTerminalStatus,
        val failure: AgentFailure? = null,
        /** True only when an opted-in turn completed permitted empty STOP without a Reply attempt. */
        val successfulSilence: Boolean = false,
    ) : AgentEvent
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

/** Runs one session turn. Returned flow preserves the caller's cancellation. */
fun interface AgentRuntime {
    fun run(request: AgentRequest): Flow<AgentEvent>
}
