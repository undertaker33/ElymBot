package com.elymbot.core.contract

import java.io.OutputStream
import java.util.ArrayList
import java.util.Collections
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** A plugin that owns one host-managed messaging platform connection. */
interface PlatformPluginHandle : PluginHandle {
    val platformId: String

    /** Declared support by scene. An absent scene grants no capability. */
    val capabilities: PlatformCapabilities
        get() = PlatformCapabilities()

    /** Short-lived observable state for the host UI; login challenge data must not be persisted. */
    val state: StateFlow<PlatformRuntimeState>

    /** Prepare and start platform resources only after the host has activated this instance. */
    suspend fun start(runtimeHost: PlatformRuntimeHost, inboundSink: PlatformInboundSink)

    /** Stop live platform resources while keeping this installed handle reusable by a later start. */
    suspend fun stop()

    suspend fun refreshLogin()

    suspend fun reconnect()

    suspend fun logout()

    suspend fun send(request: PlatformOutboundMessage): PlatformDeliveryResult

    /** Copies one plugin-owned media reference into an App-owned destination with a hard byte cap. */
    suspend fun copyMedia(
        reference: MediaResourceReference,
        destination: OutputStream,
        maxBytes: Long,
    ): PlatformMediaReadResult
}

/** Account mode is selected before authentication and validated by the host after login. */
enum class PlatformAccountType { SHARED, BOT }

data class PlatformCapabilities(
    val accountTypes: Set<PlatformAccountType> = emptySet(),
    val scenes: Map<PlatformMessageScene, PlatformSceneCapability> = emptyMap(),
    val identifiesHumanMessages: Boolean = false,
)

data class PlatformSceneCapability(
    val receive: Boolean = false,
    val send: Boolean = false,
    val history: Boolean = false,
    val monitor: Boolean = false,
    val reply: Boolean = false,
    val nestedReply: Boolean = false,
    val segmentTypes: Set<PlatformSegmentType> = emptySet(),
)

enum class PlatformSegmentType { TEXT, IMAGE, AUDIO, VIDEO, FILE, MENTION, EMOJI, LINK, CARD, LOCATION, FORWARD, UNKNOWN }

/** Checks required semantics before sending. A caller must never downgrade a rejected action. */
fun PlatformCapabilities.outboundRejection(request: PlatformOutboundMessage): PlatformDeliveryFailure? {
    val scene = scenes[request.target.scene] ?: return PlatformDeliveryFailure.UNSUPPORTED_SCENE
    if (!scene.send) return PlatformDeliveryFailure.UNSUPPORTED_SCENE
    val reference = request.reference
    if (reference != null) {
        if (!scene.reply) return PlatformDeliveryFailure.UNSUPPORTED_REPLY
        if (reference.parentMessageId != null && !scene.nestedReply) return PlatformDeliveryFailure.UNSUPPORTED_REPLY
        if (reference.route.copy(actorId = null) != request.target.copy(actorId = null)) return PlatformDeliveryFailure.INVALID_TARGET
    }
    if (request.segments.any { it.type !in scene.segmentTypes }) {
        return if (request.segments.any { it is AgentMessageSegment.Mention }) {
            PlatformDeliveryFailure.UNSUPPORTED_MENTION
        } else PlatformDeliveryFailure.UNSUPPORTED_SEGMENT
    }
    return null
}

val AgentMessageSegment.type: PlatformSegmentType
    get() = when (this) {
        is AgentMessageSegment.Text -> PlatformSegmentType.TEXT
        is AgentMessageSegment.Image -> PlatformSegmentType.IMAGE
        is AgentMessageSegment.Audio -> PlatformSegmentType.AUDIO
        is AgentMessageSegment.Video -> PlatformSegmentType.VIDEO
        is AgentMessageSegment.File -> PlatformSegmentType.FILE
        is AgentMessageSegment.Mention -> PlatformSegmentType.MENTION
        is AgentMessageSegment.Emoji -> PlatformSegmentType.EMOJI
        is AgentMessageSegment.Link -> PlatformSegmentType.LINK
        is AgentMessageSegment.Card -> PlatformSegmentType.CARD
        is AgentMessageSegment.Location -> PlatformSegmentType.LOCATION
        is AgentMessageSegment.Forward -> PlatformSegmentType.FORWARD
        is AgentMessageSegment.Unknown -> PlatformSegmentType.UNKNOWN
    }

/** Optional plugin capability for a bounded, host-authorized change check. */
interface PlatformMonitoringHandle : PlatformPluginHandle {
    /** Query only the specified source; the cursor is opaque and scoped to that source. */
    suspend fun check(request: PlatformMonitorCheck): PlatformMonitorResult

    /** Optional cold change signal. Collection must unregister listeners on cancellation. */
    fun observeChanges(request: PlatformMonitorCheck): kotlinx.coroutines.flow.Flow<PlatformMonitorResult>? = null
}

data class PlatformMonitorCheck(
    val source: MessageRoute,
    val cursor: String?,
    val limit: Int,
) {
    init { require(limit in 1..100) }
}

sealed interface PlatformMonitorResult {
    data class Changes(val items: List<PlatformMonitorItem>, val nextCursor: String?) : PlatformMonitorResult
    data object NoChange : PlatformMonitorResult
    data class Rejected(val reason: PlatformDeliveryFailure) : PlatformMonitorResult
}

data class PlatformMonitorItem(
    val content: MessageRoute,
    val contentId: String,
    val createdAtEpochMillis: Long?,
)

/** The App binds this capability to the active plugin's private data directory. */
interface PlatformRuntimeHost {
    suspend fun launchGuest(
        rootfsRelativePath: String,
        guestEntry: String,
    ): PlatformGuestProcess
}

/** Optional host capability. Polling must stop when this returns false. */
interface PlatformCommunityPolicyProvider {
    suspend fun communityPollingEnabled(accountId: String): Boolean
}

/** Optional per-start host signal for recovery from an unavailable default network. */
interface PlatformNetworkRecoveryProvider {
    /**
     * A cold flow that emits only when the default network changes from unavailable to available.
     * Collecting it must observe no initial availability event, and cancellation must unregister
     * any platform listener owned by that collection.
     */
    fun networkRestoredEvents(): Flow<Unit>
}

/** Host-owned process control without exposing Android or java.lang.Process types to a plugin. */
interface PlatformGuestProcess {
    val isAlive: Boolean

    suspend fun awaitExit(timeoutMillis: Long): Int?

    suspend fun stop()
}

fun interface PlatformInboundSink {
    /** The host rechecks active installation identity and route authorization before accepting. */
    suspend fun accept(message: PlatformInboundEnvelope): PlatformInboundResult
}

/** Whether normalized platform input came from a live event or a bounded history pull. */
enum class PlatformInboundSource {
    REAL_TIME,
    BACKFILL,
}

/** Optional source-aware extension; legacy sinks continue to receive live input through [accept]. */
interface PlatformInboundSourceAwareSink : PlatformInboundSink {
    /**
     * The host must recheck the active installation, authenticated account, route grants, and
     * current policy before accepting each item. A BACKFILL revision must match the policy snapshot
     * used to fetch it. BACKFILL is context only and must never trigger an Agent turn.
     *
     * Any plugin media source lease used to resolve references in [message] must remain active
     * until this call returns so the host can copy referenced media into host-owned storage.
     */
    suspend fun accept(
        message: PlatformInboundEnvelope,
        source: PlatformInboundSource,
        policyRevision: String?,
    ): PlatformInboundResult

    /** Existing plugin code keeps the original live-input call shape. */
    override suspend fun accept(message: PlatformInboundEnvelope): PlatformInboundResult =
        accept(message, PlatformInboundSource.REAL_TIME, policyRevision = null)

    /** Explicit history-pull entry point; callers cannot omit the snapshot revision. */
    suspend fun acceptBackfill(
        message: PlatformInboundEnvelope,
        policyRevision: String,
    ): PlatformInboundResult {
        require(policyRevision.isNotBlank()) { "Backfill policy revision must not be blank" }
        require(message.processing == PlatformInboundProcessing.CONTEXT_ONLY) {
            "Backfill input must be context only"
        }
        require(message.historyVisibility != PlatformHistoryVisibility.GROUP_MEMBER) {
            "Backfill input cannot use member-only history visibility"
        }
        return accept(message, PlatformInboundSource.BACKFILL, policyRevision)
    }
}

/** Optional host capability used by plugins that can fetch bounded platform history. */
interface PlatformHistoryScopeProvider {
    /** Returns the authorized scopes for the host-verified account and current policy snapshot. */
    suspend fun historyScopeSnapshot(): PlatformHistoryScopeSnapshot
}

/** A point-in-time view of routes the host currently permits for a history pull. */
data class PlatformHistoryScopeSnapshot(
    /** Verified by the host; plugins must match it to the account authenticated by the platform. */
    val verifiedAccountId: String,
    /** Opaque current binding/policy revision that must accompany each accepted backfill item. */
    val policyRevision: String,
    /** Only explicitly authorized private routes and public-history group routes. */
    val scopes: List<PlatformHistoryScope>,
)

/** One host-authorized route that a platform adapter may query for bounded history. */
data class PlatformHistoryScope(
    /** Canonical host route, not a platform-supplied or plugin-constructed authorization claim. */
    val route: MessageRoute,
    val historyVisibility: PlatformHistoryVisibility,
    /** Owner peer ID for a bound private route; null for public group history. */
    val privatePeerId: String? = null,
    /** Last message ID delivered as a reply by the verified account, if one is known. */
    val lastOwnReplyMessageId: String? = null,
    /** Optional sequence form of [lastOwnReplyMessageId] for APIs that support it. */
    val lastOwnReplyMessageSequence: Long? = null,
)

/** Normalized input plus the platform policy outcome needed by the host's history boundary. */
data class PlatformInboundEnvelope(
    val message: AgentMessage,
    val processing: PlatformInboundProcessing,
    val historyVisibility: PlatformHistoryVisibility,
    /** Adapter observation from the authenticated platform event, rechecked by the host. */
    val authorship: PlatformMessageAuthorship = PlatformMessageAuthorship.UNKNOWN,
) {
    private var storedSegmentDetails: Map<Int, PlatformSegmentDetails> = emptyMap()
    private var storedCommunityHistory: List<AgentMessage> = emptyList()

    /** Ordered public messages from the same verified comment root, preceding this trigger. */
    val communityHistory: List<AgentMessage> get() = storedCommunityHistory

    fun withCommunityHistory(history: List<AgentMessage>): PlatformInboundEnvelope {
        require(history.size <= 100)
        return copy().also {
            it.storedSegmentDetails = storedSegmentDetails
            it.storedCommunityHistory = history.toList()
        }
    }

    /** Optional adapter observations indexed by the original segment position. */
    val segmentDetails: Map<Int, PlatformSegmentDetails>
        get() = storedSegmentDetails

    /**
     * Returns a new envelope with a defensive snapshot of the supplied details.
     * The generated data-class copy retains its original JVM signature and does not
     * carry these optional details. Reapply them after copying when positions still match.
     */
    fun withSegmentDetails(details: Map<Int, PlatformSegmentDetails>): PlatformInboundEnvelope {
        require(details.keys.all { it in message.segments.indices }) { "Invalid segment index" }
        return copy().also { envelope ->
            envelope.storedSegmentDetails = Collections.unmodifiableMap(LinkedHashMap(details))
            envelope.storedCommunityHistory = storedCommunityHistory
        }
    }
}

/** Optional source metadata; an absent detail does not imply a quote or voice message. */
data class PlatformSegmentDetails(
    val inlineQuote: Boolean = false,
    val voice: Boolean = false,
    val transcript: String? = null,
    val durationMillis: Long? = null,
) {
    init {
        require(durationMillis == null || durationMillis >= 0) { "Duration must be non-negative" }
    }
}

/** Never infer human authorship from a display name or from message text. */
enum class PlatformMessageAuthorship {
    OTHER, HUMAN, AGENT_ECHO, SELF_UNCERTAIN, UNKNOWN,
}

enum class PlatformInboundProcessing {
    /** Accepted message starts one host Agent turn after App binding authorization. */
    TRIGGER_AGENT,

    /** Accepted public material is stored as history and never starts an Agent turn. */
    CONTEXT_ONLY,
}

enum class PlatformHistoryVisibility {
    PRIVATE,
    GROUP_MEMBER,
    GROUP_PUBLIC,
}

sealed interface PlatformInboundResult {
    data object Accepted : PlatformInboundResult

    data object Duplicate : PlatformInboundResult

    data class Rejected(val reason: PlatformInboundRejection) : PlatformInboundResult
}

enum class PlatformInboundRejection {
    INACTIVE_INSTANCE,
    UNAUTHORIZED_ROUTE,
    INVALID_MESSAGE,
    PERSISTENCE,
}

data class PlatformOutboundMessage(
    val target: MessageRoute,
    val segments: List<AgentMessageSegment>,
    val reference: MessageReference? = null,
) {
    /** Public context for a community destination, when supplied by the host. */
    var communityContext: CommunityMessageContext? = null
        private set

    fun withCommunityContext(context: CommunityMessageContext?): PlatformOutboundMessage =
        copy().also { it.communityContext = context; it.communityDispatch = communityDispatch }

    private var communityDispatch: CommunityDispatchAuthorization? = null

    fun withCommunityDispatchAuthorization(authorization: CommunityDispatchAuthorization): PlatformOutboundMessage =
        copy().also { it.communityContext = communityContext; it.communityDispatch = authorization }

    fun withCommunityDispatch(context: ToolExecutionContext): PlatformOutboundMessage =
        withCommunityDispatchAuthorization(CommunityDispatchAuthorization { action -> context.dispatchCommunityAction(action) })

    /** Wrap only the final external submission, after all page reads and target checks. */
    suspend fun dispatchCommunityAction(action: suspend () -> Boolean): CommunityDispatchResult =
        communityDispatch?.dispatch(action) ?: CommunityDispatchResult.Rejected
}

fun interface CommunityDispatchAuthorization {
    suspend fun dispatch(action: suspend () -> Boolean): CommunityDispatchResult
}

sealed interface CommunityDispatchResult {
    data object Submitted : CommunityDispatchResult
    data object Rejected : CommunityDispatchResult

    /** No submission was attempted. Release the page before waiting, then prepare and revalidate again. */
    class Busy(val awaitAvailability: suspend () -> Unit) : CommunityDispatchResult
}

/**
 * Host-provided reader valid only during one sendMedia call. The host must recheck
 * authorization and resource scope before copying, and enforce maxBytes while writing.
 * The plugin must not retain the reader or the destination after the call returns.
 */
interface PlatformOutboundMediaReader {
    /** Rechecks the exact resource and destination immediately before the external send. */
    suspend fun isAuthorized(reference: MediaResourceReference): Boolean = false

    suspend fun copyMedia(
        reference: MediaResourceReference,
        output: OutputStream,
        maxBytes: Long,
    ): PlatformMediaReadResult
}

/**
 * Optional capability implemented alongside PlatformPluginHandle. The host checks
 * the original context and scene capabilities before calling; implementations must
 * reject unsupported segments without falling back to a different target or format.
 * Unknown results must be reconciled before any retry.
 */
interface PlatformMediaReplyHandle {
    suspend fun sendMedia(
        request: PlatformOutboundMessage,
        contextMessageId: String,
        reader: PlatformOutboundMediaReader,
    ): PlatformDeliveryResult
}

sealed interface PlatformDeliveryResult {
    data class Delivered(val remoteMessageId: String? = null) : PlatformDeliveryResult

    data class Failed(
        val reason: PlatformDeliveryFailure,
        val retryable: Boolean,
    ) : PlatformDeliveryResult

    /** The remote side may have applied the action; the host must reconcile before retrying. */
    data class Unknown(val reason: PlatformDeliveryFailure) : PlatformDeliveryResult
}

enum class PlatformDeliveryFailure {
    NOT_CONNECTED,
    INVALID_TARGET,
    UNSUPPORTED_MEDIA,
    UNSUPPORTED_SCENE,
    UNSUPPORTED_REPLY,
    UNSUPPORTED_MENTION,
    UNSUPPORTED_SEGMENT,
    MESSAGE_REJECTED,
    RESPONSE_INVALID,
    CONNECTION_LOST,
    INTERNAL,
}

data class PlatformRuntimeState(
    val phase: PlatformRuntimePhase,
    val progressPercent: Int? = null,
    val accountId: String? = null,
    /** UI-only QR modules; implementations must not persist them or write them to logs or model context. */
    val loginChallenge: PlatformLoginChallenge? = null,
    val failure: PlatformRuntimeFailure? = null,
) {
    /** A stable, host-readable startup stage derived from the safe progress range. */
    val startupStage: PlatformStartupStage?
        get() = PlatformStartupStage.from(phase, progressPercent)
}

/** Coarse startup stages; platform-specific progress labels are intentionally not exposed. */
enum class PlatformStartupStage {
    PREPARING_ASSETS,
    EXTRACTING_ROOTFS,
    INITIALIZING_RUNTIME,
    STARTING_LOCAL_SERVICE,
    STARTING_GUEST,
    CONNECTING;

    companion object {
        internal fun from(phase: PlatformRuntimePhase, progressPercent: Int?): PlatformStartupStage? {
            val progress = progressPercent?.takeIf { it in 1..99 } ?: return null
            return when (phase) {
                PlatformRuntimePhase.PREPARING -> when {
                    progress < 15 -> PREPARING_ASSETS
                    progress < 45 -> EXTRACTING_ROOTFS
                    progress < 50 -> INITIALIZING_RUNTIME
                    else -> STARTING_LOCAL_SERVICE
                }

                PlatformRuntimePhase.STARTING -> if (progress < 95) STARTING_GUEST else CONNECTING
                PlatformRuntimePhase.CONNECTING -> CONNECTING
                PlatformRuntimePhase.WAITING_FOR_LOGIN -> CONNECTING
                else -> null
            }
        }
    }
}

data class PlatformLoginChallenge(
    val qrMatrix: PlatformQrMatrix,
    val expiresAtEpochMillis: Long? = null,
)

/** Bounded square row-major QR matrix. `true` identifies a dark module. */
class PlatformQrMatrix private constructor(
    val dimension: Int,
    val darkModules: List<Boolean>,
) {
    override fun equals(other: Any?): Boolean =
        other is PlatformQrMatrix && dimension == other.dimension && darkModules == other.darkModules

    override fun hashCode(): Int = 31 * dimension + darkModules.hashCode()

    companion object {
        const val MAX_DIMENSION = 177

        fun copyOf(dimension: Int, darkModules: List<Boolean>): PlatformQrMatrix {
            require(dimension in 1..MAX_DIMENSION) { "QR dimension is out of bounds" }
            require(darkModules.size == dimension * dimension) { "QR module count does not match its dimension" }
            val immutableModules = Collections.unmodifiableList(ArrayList(darkModules))
            return PlatformQrMatrix(dimension, immutableModules)
        }
    }
}

enum class PlatformRuntimePhase {
    STOPPED,
    PREPARING,
    STARTING,
    WAITING_FOR_LOGIN,
    CONNECTING,
    CONNECTED,
    STOPPING,
    FAILED,
}

data class PlatformRuntimeFailure(
    val reason: PlatformRuntimeFailureReason,
    val retryable: Boolean,
)

enum class PlatformRuntimeFailureReason {
    ASSET_PREPARATION,
    STARTUP,
    AUTHENTICATION,
    CONNECTION,
    PROTOCOL,
    INTERNAL,
}

/** A manual login operation was rejected. Only a known cooldown carries a delay, rounded up. */
class PlatformLoginException(val reason: Reason, val retryAfterSeconds: Long? = null) : Exception() {
    enum class Reason { COOLDOWN, STORAGE, BUSY, NOT_READY, RATE_LIMITED, ACCESS_DENIED, REJECTED, UNKNOWN }
}

sealed interface PlatformMediaReadResult {
    data class Copied(
        val contentType: String,
        val sizeBytes: Long,
        val displayName: String? = null,
    ) : PlatformMediaReadResult

    data object NotFound : PlatformMediaReadResult

    data object TooLarge : PlatformMediaReadResult

    data object Unsupported : PlatformMediaReadResult

    data object Failed : PlatformMediaReadResult
}
