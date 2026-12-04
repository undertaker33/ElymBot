package com.elymbot.core.contract

/** Stable selection of a model within a configured service. */
data class ModelReference(
    val serviceId: String,
    val modelId: String,
)

/** Result shared by the three user-visible probes and the internal tool-call probe. */
enum class CapabilityStatus {
    SUPPORTED,
    UNSUPPORTED,
    UNKNOWN,
}

data class ModelCapabilityReport(
    val model: ModelReference,
    val availability: CapabilityStatus,
    val vision: CapabilityStatus,
    val structuredToolCalls: CapabilityStatus,
    /** Failure details are keyed independently so successful probes remain visible. */
    val failuresByTarget: Map<ModelProbeTarget, ModelProbeFailure> = emptyMap(),
)

/** The user-visible probes and the internal structured-tool probe. */
enum class ModelProbeTarget {
    AVAILABILITY,
    VISION,
    STRUCTURED_TOOL_CALLS,
}

enum class ModelProbeFailureKind {
    NETWORK,
    AUTHENTICATION,
    HTTP,
    API_REJECTED,
    PROTOCOL,
    TIMED_OUT,
}

/** Sanitized classification only; raw provider messages and credentials stay private. */
data class ModelProbeFailure(
    val kind: ModelProbeFailureKind,
    val httpStatusCode: Int? = null,
    val retryable: Boolean,
)

enum class ModelRole {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL,
}

sealed interface ModelContentPart {
    data class Text(val value: String) : ModelContentPart

    data class Image(
        val bytes: ByteArray,
        val mediaType: String,
    ) : ModelContentPart
}

data class ModelMessage(
    val role: ModelRole,
    val content: List<ModelContentPart>,
    val toolCallId: String? = null,
    val toolCalls: List<ModelToolCall> = emptyList(),
) {
    private var providerReasoningContent: String? = null

    /** Same-turn provider metadata used only while replaying an assistant tool call. */
    val reasoningContent: String?
        get() = providerReasoningContent

    constructor(
        role: ModelRole,
        content: List<ModelContentPart>,
        toolCallId: String?,
        toolCalls: List<ModelToolCall>,
        reasoningContent: String?,
    ) : this(role, content, toolCallId, toolCalls) {
        providerReasoningContent = reasoningContent
    }
}

data class ModelToolDefinition(
    val name: String,
    val description: String,
    val parametersJsonSchema: String,
)

data class ModelToolCall(
    val callId: String,
    val name: String,
    val argumentsJson: String,
)

data class ModelRequest(
    val model: ModelReference,
    val messages: List<ModelMessage>,
    val tools: List<ModelToolDefinition> = emptyList(),
    val maxOutputTokens: Int? = null,
)

enum class ModelFinishReason {
    STOP,
    TOOL_CALLS,
    OUTPUT_LIMIT,
}

/** Fully validated model output. Text and the complete tool-call batch arrive together. */
data class ModelResponse(
    val text: String,
    val finishReason: ModelFinishReason,
    val toolCalls: List<ModelToolCall> = emptyList(),
) {
    private var providerReasoningContent: String? = null

    /** Provider reasoning kept only for same-turn assistant tool-call history. */
    val reasoningContent: String?
        get() = providerReasoningContent

    constructor(
        text: String,
        finishReason: ModelFinishReason,
        toolCalls: List<ModelToolCall>,
        reasoningContent: String?,
    ) : this(text, finishReason, toolCalls) {
        providerReasoningContent = reasoningContent
    }
}

/**
 * A typed, sanitized failure from a model request. Caller cancellation remains a
 * kotlinx.coroutines CancellationException and must not be converted to this type.
 */
sealed class ModelRequestException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class Network(message: String, cause: Throwable? = null) : ModelRequestException(message, cause)

    class HttpStatus(val statusCode: Int, message: String) : ModelRequestException(message)

    class ApiRejected(
        val code: String?,
        message: String,
        val httpStatusCode: Int? = null,
    ) : ModelRequestException(message)

    class Protocol(message: String, cause: Throwable? = null) : ModelRequestException(message, cause)

    class ContextLimit(
        message: String,
        val httpStatusCode: Int? = null,
    ) : ModelRequestException(message)

    class TimedOut(message: String, cause: Throwable? = null) : ModelRequestException(message, cause)
}

/** Model discovery, capability probes, and cancellable complete text/tool responses. */
interface ModelGateway {
    suspend fun listModels(serviceId: String): List<String>

    suspend fun probe(model: ModelReference): ModelCapabilityReport

    /** Runs only the synthetic vision capability probe when the adapter supports it. */
    suspend fun probeVision(model: ModelReference): ModelCapabilityReport = ModelCapabilityReport(
        model = model,
        availability = CapabilityStatus.UNKNOWN,
        vision = CapabilityStatus.UNKNOWN,
        structuredToolCalls = CapabilityStatus.UNKNOWN,
    )

    /** Returns only after the entire response and any tool-call batch have been validated. */
    suspend fun complete(request: ModelRequest): ModelResponse
}
