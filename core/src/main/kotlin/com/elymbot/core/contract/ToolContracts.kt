package com.elymbot.core.contract

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * A single text action with JSON fields `target` and `text`. The target contains `channelId`,
 * `accountId`, `conversationId`, `scene`, and optional `actorId`, `contentId`, `threadId`.
 * Installation identity is supplied by the host registry.
 */
data class PlatformActionArguments(val target: MessageRoute, val text: String) {
    companion object {
        /** Accept only the documented target and text fields. Unknown fields cannot carry another destination. */
        fun parse(json: String, installation: ToolInstallationIdentity): PlatformActionArguments? = runCatching {
            val root = Json.parseToJsonElement(json).jsonObject
            require(root.keys == setOf("target", "text"))
            val target = root.getValue("target").jsonObject
            require(target.keys.all { it in setOf("channelId", "accountId", "conversationId", "scene", "actorId", "contentId", "threadId") })
            fun field(obj: JsonObject, key: String): String? = obj[key]?.let {
                val value = it as? JsonPrimitive ?: error("Invalid action field")
                require(value.isString && value.content.isNotBlank() && value.content.length <= 1024)
                value.content
            }
            val scene = PlatformMessageScene.valueOf(requireNotNull(field(target, "scene")))
            require(scene != PlatformMessageScene.UNSPECIFIED)
            val text = (root["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.takeIf { it.isNotBlank() && it.length <= 16_384 } ?: return null
            PlatformActionArguments(MessageRoute(
                channelId = requireNotNull(field(target, "channelId")),
                conversationId = requireNotNull(field(target, "conversationId")),
                accountId = requireNotNull(field(target, "accountId")),
                actorId = field(target, "actorId"), installationIdentity = installation, scene = scene,
                contentId = field(target, "contentId"), threadId = field(target, "threadId"),
            ), text)
        }.getOrNull()
    }
}

enum class ToolScope {
    MAIN_SESSION,
    PERSONA_SESSION,
}

data class ToolDefinition(
    val id: String,
    val name: String,
    val description: String,
    val parametersJsonSchema: String,
    val scopes: Set<ToolScope>,
)

/** Installation identity assigned by the trusted host after verifying a plugin package. */
data class ToolInstallationIdentity(
    val pluginId: String,
    val instanceId: String,
) {
    init {
        require(pluginId.isNotBlank())
        require(instanceId.isNotBlank())
    }
}

/** The verified owner of a registered source; plugin code does not provide this value. */
sealed interface ToolRegistrationOwner {
    data object Host : ToolRegistrationOwner

    data class Plugin(val installation: ToolInstallationIdentity) : ToolRegistrationOwner
}

/** Host-created registration that binds a tool implementation to its trusted owner. */
data class ToolRegistration(
    val source: ToolSource,
    val owner: ToolRegistrationOwner = ToolRegistrationOwner.Host,
)

/** Host-provided discovery metadata, which never grants execution authority. */
data class PluginToolDiscovery(
    val definition: ToolDefinition,
    val installationIdentity: ToolInstallationIdentity?,
    val availability: PluginToolAvailability = PluginToolAvailability.AVAILABLE,
    val preconditions: List<String> = emptyList(),
) {
    init {
        require(availability == PluginToolAvailability.UNINSTALLED || installationIdentity != null) {
            "Installed plugin tool discovery metadata requires its verified installation identity."
        }
        require(availability != PluginToolAvailability.UNINSTALLED || installationIdentity == null) {
            "Uninstalled plugin tool discovery metadata cannot carry an active installation identity."
        }
    }
}

/** Availability of a catalog item when it is not backed by this request's active ToolSource. */
enum class PluginToolAvailability {
    AVAILABLE,
    DISABLED,
    UNINSTALLED,
    DENIED,
    INSTALLATION_UNAVAILABLE,
    PRECONDITION_MISSING,
}

/** Identity and request metadata available to the host authorization policy. */
data class ToolAccessContext(
    val scope: ToolScope,
    val sessionId: String? = null,
    val executionId: String? = null,
    val attemptId: String? = null,
    val turnSequence: Long? = null,
    val historyUpperBoundExclusive: Long? = null,
    val inputMessage: AgentMessage? = null,
    val installationIdentity: ToolInstallationIdentity? = null,
    val publicScopeId: String? = null,
    val publicAllowedToolIds: Set<String>? = null,
) {
    /** Parsed from the current call and stamped with the registered installation. It remains untrusted until authorized. */
    val platformAction: PlatformActionArguments? get() = hostPlatformAction
    val isToolInvocation: Boolean get() = hostToolInvocation
    private var hostPlatformAction: PlatformActionArguments? = null
    private var hostToolInvocation: Boolean = false

    internal fun withInvocation(action: PlatformActionArguments?): ToolAccessContext =
        copy().also { it.hostTurnInitiator = hostTurnInitiator; it.hostScheduledTurn = hostScheduledTurn
            it.hostPlatformAction = action; it.hostToolInvocation = true }
    /** Host-attested original turn owner; never reconstructed from later model or channel input. */
    val turnInitiator: AgentTurnInitiator?
        get() = hostTurnInitiator

    val isScheduledTurn: Boolean get() = hostScheduledTurn

    /** Narrow App policy projection; does not expose the initiator route or actor identity. */
    val scheduledTaskManagementOrigin: ScheduledTaskManagementOrigin?
        get() = hostTurnInitiator?.scheduledTaskManagementOrigin

    /** Narrow host-attested route for scheduled-task authorization. */
    val scheduledTaskAuthorizationRoute: MessageRoute?
        get() = hostTurnInitiator?.takeIf {
            it.scheduledTaskManagementOrigin == ScheduledTaskManagementOrigin.BOUND_OWNER_PLATFORM_PRIVATE ||
                it.scheduledTaskManagementOrigin == ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE
        }?.route

    @Volatile
    private var hostTurnInitiator: AgentTurnInitiator? = null
    private var hostScheduledTurn: Boolean = false

    internal fun withTurnInitiator(initiator: AgentTurnInitiator?, scheduled: Boolean = false): ToolAccessContext =
        copy().also { it.hostTurnInitiator = initiator; it.hostScheduledTurn = scheduled }

    internal fun withInstallation(identity: ToolInstallationIdentity?): ToolAccessContext =
        copy(installationIdentity = identity).also {
            it.hostTurnInitiator = hostTurnInitiator
            it.hostScheduledTurn = hostScheduledTurn
        }
}

enum class ToolAccessDenial {
    HOST_AUTHORITY_REQUIRED,
    CAPABILITY_UNDECLARED,
    TOOL_QUERY_REQUIRED,
    TOOL_UNINSTALLED,
    TOOL_DISABLED,
    INSTALLATION_INACTIVE,
    INSTALLATION_REPLACED,
    INSTALLATION_UNAVAILABLE,
    ROUTE_NOT_AUTHORIZED,
    SESSION_NOT_AUTHORIZED,
    /** Installation, session, and source access passed; a declared runtime precondition is missing. */
    PRECONDITION_MISSING,
}

sealed interface ToolAccessDecision {
    data object Allowed : ToolAccessDecision

    /** The host approved this exact parsed action for this invocation. */
    data class PlatformActionAllowed(val action: PlatformActionArguments) : ToolAccessDecision {
        internal var communityRecorder: (suspend (PlatformActionArguments, CommunityActionReceipt) -> Boolean)? = null
            private set
        internal var communityDispatch: CommunityDispatchAuthorization? = null
            private set

        fun withCommunityRecorder(
            recorder: suspend (PlatformActionArguments, CommunityActionReceipt) -> Boolean,
        ): PlatformActionAllowed = copy().also { it.communityRecorder = recorder }

        fun withCommunityDispatch(authorization: CommunityDispatchAuthorization): PlatformActionAllowed =
            copy().also { it.communityRecorder = communityRecorder; it.communityDispatch = authorization }
    }

    data class Rejected(val reason: ToolAccessDenial) : ToolAccessDecision
}

/**
 * Host policy controls both model-visible tool definitions and execution-time
 * access. Authorization is rechecked immediately before invoking a source.
 */
interface ToolAccessPolicy {
    /** Whether the host can provide a plugin catalog even when this request has no active tools. */
    fun supportsPluginToolDiscovery(): Boolean = false

    /**
     * Return host-verified plugin metadata visible to the current request context. Entries are
     * descriptive only; ToolRegistry issues a query receipt only for an exact active registration
     * that also passes current advertisement and execution authorization checks.
     */
    fun discoverPluginTools(context: ToolAccessContext): List<PluginToolDiscovery> = emptyList()

    fun canAdvertise(
        definition: ToolDefinition,
        owner: ToolRegistrationOwner,
        context: ToolAccessContext,
    ): Boolean

    suspend fun authorize(
        definition: ToolDefinition,
        owner: ToolRegistrationOwner,
        context: ToolAccessContext,
    ): ToolAccessDecision
}

/** Optional host policy for binding transient tool images to a live account. */
interface ToolImageAccessPolicy {
    /**
     * Return the current binding without suspending, or null when attachment delivery is denied.
     * Account-dependent tools must return null if no authorized account scope is available.
     * These values are compared only inside the host and never included in model or tool data.
     */
    fun currentToolImageBinding(
        definition: ToolDefinition,
        owner: ToolRegistrationOwner.Plugin,
        context: ToolAccessContext,
    ): ToolImageAccessBinding?
}

sealed interface ToolImageAccessBinding {
    data object Installation : ToolImageAccessBinding

    /**
     * [authorityRevision] is the host's live permission revision. Advance it on revocation or
     * account changes so a later return to the same account cannot reuse previously issued images.
     */
    data class Account(val accountId: String, val authorityRevision: Long = 0L) : ToolImageAccessBinding
}

/** Compatibility policy for existing host-owned tools; plugin registrations fail closed. */
object BuiltInOnlyToolAccessPolicy : ToolAccessPolicy {
    override fun canAdvertise(
        definition: ToolDefinition,
        owner: ToolRegistrationOwner,
        context: ToolAccessContext,
    ): Boolean = owner == ToolRegistrationOwner.Host

    override suspend fun authorize(
        definition: ToolDefinition,
        owner: ToolRegistrationOwner,
        context: ToolAccessContext,
    ): ToolAccessDecision = if (owner == ToolRegistrationOwner.Host) {
        ToolAccessDecision.Allowed
    } else {
        ToolAccessDecision.Rejected(ToolAccessDenial.HOST_AUTHORITY_REQUIRED)
    }
}

data class ToolExecutionContext(
    val sessionId: String,
    val turnSequence: Long,
    val attemptId: String,
    val historyUpperBoundExclusive: Long,
    val scope: ToolScope,
    val executionId: String = "",
    val inputMessage: AgentMessage? = null,
    /** Set by ToolRegistry from the trusted registration, not from model arguments. */
    val installationIdentity: ToolInstallationIdentity? = null,
    /** Host-assigned tool batch position for stable per-step submissions. */
    val toolStepOrdinal: Int = 0,
    /** Host-assigned call position within the tool batch. */
    val toolCallOrdinal: Int = 0,
    val publicScopeId: String? = null,
    val publicAllowedToolIds: Set<String>? = null,
) {
    /** Platform implementations must use this host-authorized target and text for external actions. */
    val authorizedPlatformAction: PlatformActionArguments? get() = hostAuthorizedPlatformAction
    private var hostAuthorizedPlatformAction: PlatformActionArguments? = null
    private var hostCommunityDispatch: CommunityDispatchAuthorization? = null

    internal fun withAuthorizedPlatformAction(
        action: PlatformActionArguments,
        dispatch: CommunityDispatchAuthorization? = null,
    ): ToolExecutionContext =
        copy().also { it.hostTurnInitiator = hostTurnInitiator; it.hostScheduledTurn = hostScheduledTurn
            it.hostAuthorizedPlatformAction = action; it.hostCommunityDispatch = dispatch }

    /** The host rechecks this invocation while dispatching the final external action. */
    suspend fun dispatchCommunityAction(action: suspend () -> Boolean): CommunityDispatchResult =
        hostCommunityDispatch?.dispatch(action) ?: CommunityDispatchResult.Rejected
    /** Host-only access to the original owner; plugin sources do not need this identity. */
    internal val turnInitiator: AgentTurnInitiator?
        get() = hostTurnInitiator

    /** Host-attested scheduled-task authority, without exposing the original route or actor ID. */
    val scheduledTaskManagementOrigin: ScheduledTaskManagementOrigin?
        get() = hostTurnInitiator?.scheduledTaskManagementOrigin

    /** Original verified owner route for scheduled-task grant stamping. */
    val scheduledTaskAuthorizationRoute: MessageRoute?
        get() = hostTurnInitiator?.takeIf {
            it.scheduledTaskManagementOrigin == ScheduledTaskManagementOrigin.BOUND_OWNER_PLATFORM_PRIVATE ||
                it.scheduledTaskManagementOrigin == ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE
        }?.route

    val isScheduledTurn: Boolean get() = hostScheduledTurn

    /** Checks the original host-attested sender without exposing additional route identity. */
    fun matchesHostTurnInitiator(route: MessageRoute, messageId: String?): Boolean {
        val initiator = hostTurnInitiator ?: return false
        return initiator.route == route && initiator.messageId != null && initiator.messageId == messageId
    }

    @Volatile
    private var hostTurnInitiator: AgentTurnInitiator? = null
    private var hostScheduledTurn: Boolean = false

    /** Internal host enrichment that preserves the existing public constructor and plugin ABI. */
    internal fun withTurnInitiator(initiator: AgentTurnInitiator?, scheduled: Boolean = false): ToolExecutionContext =
        copy().also { it.hostTurnInitiator = initiator; it.hostScheduledTurn = scheduled }

    /** Registry copy used to stamp the trusted installation while retaining host attestation. */
    internal fun withInstallation(identity: ToolInstallationIdentity?): ToolExecutionContext =
        copy(installationIdentity = identity).also {
            it.hostTurnInitiator = hostTurnInitiator
            it.hostScheduledTurn = hostScheduledTurn
        }
}

enum class ToolResultStatus {
    SUCCESS,
    REJECTED,
    FAILED,
}

data class ToolExecutionResult(
    val callId: String,
    val status: ToolResultStatus,
    val content: String,
) {
    internal var communityReceipt: CommunityActionReceipt? = null
        private set

    /** Reports a platform-verified effect to the host after an authorized action. */
    fun withCommunityDelivery(
        result: PlatformDeliveryResult,
        context: CommunityMessageContext,
    ): ToolExecutionResult = copyWithHostMetadata().also { it.communityReceipt = CommunityActionReceipt(result, context) }
    /** Structured host-side failure metadata; it is not part of the plugin constructor ABI. */
    internal val executionError: ToolExecutionError?
        get() = hostExecutionError

    private var hostExecutionError: ToolExecutionError? = null

    /** Trusted runtime metadata; it is never serialized into model-visible result content. */
    internal val askUserSubmission: AskUserSubmissionMetadata?
        get() = hostAskUserSubmission

    private var hostAskUserSubmission: AskUserSubmissionMetadata? = null

    internal fun withExecutionError(error: ToolExecutionError): ToolExecutionResult =
        copyWithHostMetadata().also { it.hostExecutionError = error }

    internal fun withAskUserSubmission(metadata: AskUserSubmissionMetadata): ToolExecutionResult =
        copyWithHostMetadata().also { it.hostAskUserSubmission = metadata }

    internal fun withoutAskUserSubmission(): ToolExecutionResult = if (hostAskUserSubmission == null) {
        this
    } else {
        copyWithHostMetadata().also { it.hostAskUserSubmission = null }
    }

    private fun copyWithHostMetadata(): ToolExecutionResult = copy().also {
        it.hostExecutionError = hostExecutionError
        it.hostAskUserSubmission = hostAskUserSubmission
        it.communityReceipt = communityReceipt
    }
}

data class CommunityActionReceipt(val result: PlatformDeliveryResult, val context: CommunityMessageContext)

/** Registry-issued authorization that one named plugin tool was queried in this exact turn. */
internal data class ToolQueryReceipt(
    val toolId: String,
    val toolName: String,
    val installationIdentity: ToolInstallationIdentity,
    val sessionId: String,
    val executionId: String,
    val attemptId: String,
    val turnSequence: Long,
    val scope: ToolScope,
    val inputRoute: MessageRoute?,
    val inputMessageId: String?,
)

/** Exact durable AskUser submission identity carried only from the built-in source to Runtime. */
internal data class AskUserSubmissionMetadata(
    val executionKey: AgentExecutionKey,
    val submissionMessageId: String,
) {
    init {
        require(submissionMessageId.isNotBlank())
    }
}

enum class ToolExecutionErrorCode {
    UNKNOWN_TOOL,
    MISSING_CALL_ID,
    HOST_AUTHORITY_REQUIRED,
    CAPABILITY_UNDECLARED,
    TOOL_QUERY_REQUIRED,
    TOOL_UNINSTALLED,
    TOOL_DISABLED,
    INSTALLATION_INACTIVE,
    INSTALLATION_REPLACED,
    INSTALLATION_UNAVAILABLE,
    ROUTE_NOT_AUTHORIZED,
    SESSION_NOT_AUTHORIZED,
    PRECONDITION_MISSING,
    INVALID_SCHEMA,
    INVALID_ARGUMENTS,
    EXECUTION_TIMED_OUT,
    EXECUTION_FAILED,
    SOURCE_REJECTED,
    RESULT_STORAGE_FAILED,
    OPERATION_OUTCOME_UNKNOWN,
    ASK_USER_SUBMISSION_ID_INVALID,
    REPLY_INVALID_REQUEST,
    REPLY_REJECTED,
    REPLY_OUTCOME_UNKNOWN,
}

enum class ToolRetryDisposition {
    SAFE_TO_RETRY,
    DO_NOT_RETRY,
    VERIFY_BEFORE_RETRY,
}

enum class ToolEffectCertainty {
    NO_EFFECT,
    APPLIED,
    UNKNOWN,
}

internal data class ToolExecutionError(
    val code: ToolExecutionErrorCode,
    val retryDisposition: ToolRetryDisposition,
    val effectCertainty: ToolEffectCertainty,
)

data class ToolProgress(val text: String)

/** One stable tool source. Execution is suspendable and observes caller cancellation. */
interface ToolSource {
    val definition: ToolDefinition

    suspend fun execute(
        call: ModelToolCall,
        context: ToolExecutionContext,
        onProgress: suspend (ToolProgress) -> Unit,
    ): ToolExecutionResult
}

/** Marks calls whose successful execution has no externally visible side effect. */
interface ReadOnlyToolSource : ToolSource {
    fun isReadOnly(call: ModelToolCall): Boolean
}

/**
 * Optional plugin tool capability for images produced by a successful read-only invocation.
 * The host calls this only after rechecking the exact registration, installation, invocation
 * and current authorization. Implementations must bind bounded, transient images to the supplied
 * execution coordinates and call, and return no images when that binding has expired. No path,
 * URL or locator supplied by the model is authority to read an image. Return at most four
 * images, each no larger than 12 MiB. Bind storage to installation, session, attempt and call.
 * Bound storage by count and bytes, expire it proactively, and clear it on close. Reading is
 * optional and expired entries must fail closed. Images are never part of the tool result text.
 */
interface ToolResultImageSource : ReadOnlyToolSource {
    /**
     * Called once after an authorized successful invocation. Return false when this call produced
     * no attachments. Implementations should check transient metadata without reading image bytes.
     */
    fun hasToolImages(call: ModelToolCall, context: ToolExecutionContext): Boolean = true

    suspend fun readToolImages(
        call: ModelToolCall,
        context: ToolExecutionContext,
    ): List<ModelContentPart.Image>
}
