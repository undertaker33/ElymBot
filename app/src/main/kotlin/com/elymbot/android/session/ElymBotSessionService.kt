package com.elymbot.android.session

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.elymbot.android.R
import com.elymbot.android.data.AppGuidePreferences
import com.elymbot.android.data.AttachmentEntity
import com.elymbot.android.data.AssetReferenceLease
import com.elymbot.android.data.CommandNameEntity
import com.elymbot.android.data.CheckpointEntity
import com.elymbot.android.data.ConversationEntity
import com.elymbot.android.data.ConversationSummaryRow
import com.elymbot.android.data.CredentialEntity
import com.elymbot.android.data.CredentialVault
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.TimeAwarenessPreferences
import com.elymbot.android.data.ToolResultFileStore
import com.elymbot.android.data.ToolResultSessionProtectionLease
import com.elymbot.android.data.PendingAppTranscriptDelivery
import com.elymbot.android.data.PendingPlatformDelivery
import com.elymbot.android.data.PlatformCommandReceiptStatus
import com.elymbot.android.data.PlatformConversationBindingEntity
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.android.data.PlatformInboundSegmentEntity
import com.elymbot.android.data.PlatformOwnerBindingEntity
import com.elymbot.android.data.PlatformTurnRouteEntity
import com.elymbot.android.data.PlatformInboundTurnTime
import com.elymbot.android.data.PlatformLaunchSelectionEntity
import com.elymbot.android.data.QqObservedCandidateEntity
import com.elymbot.android.data.ReplyDeliveryEntity
import com.elymbot.android.data.ReplyDeliveryStatus
import com.elymbot.android.data.ReplyDeliveryTargetKind
import com.elymbot.android.data.ReplyDeliveryWithSubmission
import com.elymbot.android.data.ReplyExecutionIdentity
import com.elymbot.android.data.RetiredReplyExecutionEntity
import com.elymbot.android.data.RetiredReplyReceiptEntity
import com.elymbot.android.data.RetirableReplyDelivery
import com.elymbot.android.data.ScheduledTaskRunInboxEntity
import com.elymbot.android.data.ScheduledTaskRunInboxDao
import com.elymbot.android.data.ModelProbeEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.MessageEntity
import com.elymbot.android.data.NewlyProjectedDeliveredHistoryMessage
import com.elymbot.android.data.MESSAGE_CATEGORY_POSITION_ANCHOR
import com.elymbot.android.data.MESSAGE_CATEGORY_PROJECTION_OUTBOX
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PersonaTagEntity
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.SessionContinuationInput
import com.elymbot.android.data.SessionContinuationSummary
import com.elymbot.android.data.SessionHistoryCheckpoint
import com.elymbot.android.data.SessionHistoryAttachment
import com.elymbot.android.data.SessionHistoryMessage
import com.elymbot.android.data.SessionHistoryTranscriptPage
import com.elymbot.android.data.SessionControlIntentEntity
import com.elymbot.android.data.SESSION_CONTROL_ACTION_ANSWER
import com.elymbot.android.data.SESSION_CONTROL_ACTION_PAUSE
import com.elymbot.android.data.SESSION_CONTROL_ACTION_RESUME
import com.elymbot.android.data.SESSION_CONTROL_ACTION_STEER
import com.elymbot.android.data.SESSION_CONTROL_STATUS_ACCEPTED
import com.elymbot.android.data.SESSION_CONTROL_STATUS_OBSERVED
import com.elymbot.android.data.SESSION_CONTROL_STATUS_PERSISTED
import com.elymbot.android.data.SESSION_CONTROL_STATUS_PROJECTED
import com.elymbot.android.data.TurnEntity
import com.elymbot.android.runtime.pluginpackage.AppHostManagementUiService
import com.elymbot.android.runtime.pluginpackage.PluginInstanceAvailability
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.android.runtime.background.PlatformRuntimeObservationSnapshot
import com.elymbot.android.runtime.background.PlatformMessageNotificationEvent
import com.elymbot.android.runtime.background.PlatformMessageNotificationContent
import com.elymbot.android.runtime.background.platformNotificationBodyText
import com.elymbot.android.runtime.background.PlatformNotificationEventOrigin
import com.elymbot.android.runtime.background.PlatformNotificationEventState
import com.elymbot.android.runtime.container.ProotGuestLauncher
import com.elymbot.android.ui.ChatCheckpoint
import com.elymbot.android.ui.ChatCommand
import com.elymbot.android.ui.ChatDeliveryStatus
import com.elymbot.android.ui.ChatDeliveryTarget
import com.elymbot.android.ui.ChatDetachedDeliveryReceipt
import com.elymbot.android.ui.ChatPendingDelivery
import com.elymbot.android.ui.ChatMessage
import com.elymbot.android.ui.PlatformAvailability
import com.elymbot.android.ui.PlatformBatchAction
import com.elymbot.android.ui.PlatformBatchActionOutcome
import com.elymbot.android.ui.PlatformBatchActionResult
import com.elymbot.android.ui.PlatformConnectionState
import com.elymbot.android.ui.PlatformConnectionsState
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.PlatformUiFailure
import com.elymbot.android.ui.QqOwnerBinding
import com.elymbot.android.ui.QqPlatformSettingsUiResult
import com.elymbot.android.ui.QqPlatformSettingsUiState
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ConversationSummary
import com.elymbot.android.ui.ExternalConversationKind
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.AppGuideState
import com.elymbot.android.ui.AppGuideStatus
import com.elymbot.android.ui.AppUpdateInstallFailure
import com.elymbot.android.ui.AppUpdateInstallResult
import com.elymbot.android.ui.AppUpdateState
import com.elymbot.android.ui.AppUpdateUiStatus
import com.elymbot.android.ui.ImagePosition
import com.elymbot.android.ui.ModelChoice
import com.elymbot.android.ui.ModelConfiguration
import com.elymbot.android.ui.ModelProbe
import com.elymbot.android.ui.ModelRole as UiModelRole
import com.elymbot.android.ui.ModelServiceDraft
import com.elymbot.android.ui.MessageStatus
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PluginManagementActionResult
import com.elymbot.android.ui.PluginManagementFailure
import com.elymbot.android.ui.PluginManagementState
import com.elymbot.android.ui.PluginReleaseReference
import com.elymbot.android.ui.ProbeStatus
import com.elymbot.android.ui.UiIssue
import com.elymbot.android.ui.UiServiceException
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.context.ContextCompactionFailureReason
import com.elymbot.core.context.ContextCompactionNoChangeReason
import com.elymbot.core.context.ContextCompactionResult
import com.elymbot.core.context.ContextCompactionUnavailableReason
import com.elymbot.core.context.ContextOperationRequest
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentControlAction
import com.elymbot.core.contract.AgentControlRequest
import com.elymbot.core.contract.AgentControlRejection
import com.elymbot.core.contract.AgentControlResult
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AgentExecutionSnapshot
import com.elymbot.core.contract.AgentRuntimeControl
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.AskUserReplyDeliveryLookup
import com.elymbot.core.contract.AgentSupplementalContext
import com.elymbot.core.contract.AgentSupplementalContextMessage
import com.elymbot.core.contract.AgentFailure
import com.elymbot.core.contract.AgentFailureKind
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentRuntimeContinuation
import com.elymbot.core.contract.AgentContinuationSuspension
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformInboundRejection
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PluginHandle
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.QqPlatformCommandSettings
import com.elymbot.core.contract.QqPlatformCommandSettingsHandle
import com.elymbot.core.contract.QqPlatformCommandSettingsSnapshot
import com.elymbot.core.contract.QqPlatformCommandSettingsUpdateResult
import com.elymbot.core.contract.QqAutoLoginSettingsHandle
import com.elymbot.core.contract.QqAutoLoginSettingsSnapshot
import com.elymbot.core.contract.QqAutoLoginSettingsUpdateResult
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsHandle
import com.elymbot.core.contract.QqPlatformSettingsRejection
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import com.elymbot.core.contract.QqPlatformSettingsUpdateResult
import com.elymbot.core.contract.QqDirectoryEntry
import com.elymbot.core.contract.QqDirectoryFailure
import com.elymbot.core.contract.QqDirectoryResult
import com.elymbot.core.contract.QqInboundCandidateObservation
import com.elymbot.core.contract.QqInboundCandidateObservationSink
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.CommandAction
import com.elymbot.core.contract.CommandNames
import com.elymbot.core.contract.CommandParseResult
import com.elymbot.core.contract.HistorySummaryCandidate
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelMessage
import com.elymbot.core.contract.ModelProbeFailure
import com.elymbot.core.contract.ModelProbeFailureKind
import com.elymbot.core.contract.ModelProbeTarget
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequestException
import com.elymbot.core.contract.ModelRole
import com.elymbot.core.contract.ModelSelection
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.PersonaPrompt
import com.elymbot.core.contract.SlashCommandParser
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ScheduledTaskRunRecord
import com.elymbot.core.contract.ToolSource
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ReplySubmitter
import com.elymbot.core.contract.ScheduledTaskAction
import com.elymbot.core.contract.ScheduledTaskActionResult
import com.elymbot.core.contract.ScheduledTaskRejection
import com.elymbot.core.contract.ScheduledTaskManagementOrigin
import com.elymbot.core.contract.ScheduledTaskSnapshotResult
import com.elymbot.core.contract.ScheduledTaskUiStateResult
import com.elymbot.core.contract.ScheduledTaskRunFailureKind
import com.elymbot.core.contract.ScheduledTaskRunOrigin
import com.elymbot.core.contract.ScheduledTaskRunRequest
import com.elymbot.core.contract.ScheduledTaskRunStatus
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolAccessPolicy
import com.elymbot.core.contract.BuiltInOnlyToolAccessPolicy
import java.io.FileNotFoundException
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

class ElymBotSessionService internal constructor(
    context: Context,
    private val repository: ElymBotDataRepository,
    private val connectionProvider: RoomModelServiceConnectionProvider,
    private val modelGateway: ModelGateway,
    private val agentRuntime: AgentRuntime,
    private val commandParser: SlashCommandParser,
    private val toolSources: () -> List<ToolSource> = { emptyList() },
    private val commandText: CommandTextProvider = AndroidCommandTextProvider(context),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val replyTargetSnapshotProvider: ReplyTargetSnapshotProvider = ReplyTargetSnapshotProvider {
        ReplyTargetSnapshot(
            targets = listOf(
                ReplyDeliveryTarget(
                    targetKey = APP_TRANSCRIPT_TARGET_KEY,
                    kind = ReplyDeliveryTargetKind.APP_TRANSCRIPT,
                ),
            ),
            historyVisibilityTargetKey = APP_TRANSCRIPT_TARGET_KEY,
        )
    },
    private val scheduledTaskHost: ScheduledTaskHost? = null,
    private val appHostManagement: AppHostManagementUiService? = null,
    private val pluginRuntimeManager: PluginRuntimeManager? = null,
    private val platformInboundRuntimeAccess: PlatformInboundRuntimeAccess? = null,
    private val toolRegistrations: () -> List<ToolRegistration> = { emptyList() },
    private val toolAccessPolicy: ToolAccessPolicy = BuiltInOnlyToolAccessPolicy,
    private val toolResultFileStore: ToolResultFileStore = repository.toolResultFileStore,
    private val historyStore: JsonlSessionHistoryStore = repository.historyStore,
    private val afterCheckpointRestoreIntentCommitted: suspend () -> Unit = {},
    private val afterAppTranscriptStateCommitted: suspend () -> Unit = {},
    private val notificationEventSink: (PlatformMessageNotificationEvent) -> Unit = {},
    private val contextCompiler: ContextCompiler? = null,
    private val timeAwarenessPreferences: TimeAwarenessPreferences = TimeAwarenessPreferences(context.applicationContext),
) : ElymBotUiService {
    override val executionSnapshots: Flow<Map<String, AgentExecutionSnapshot>>
        get() = agentExecutionSnapshots.asStateFlow()

    private val appContext = context.applicationContext
    private val prootGuestLauncher = ProotGuestLauncher(appContext)
    private val appGuidePreferences = AppGuidePreferences(appContext)
    private val modelConfigurationService = ElymBotModelConfigurationService(repository, connectionProvider, modelGateway)
    private val statusCommandText = AndroidStatusCommandTextProvider(appContext)
    private val compactCommandText = AndroidCompactCommandTextProvider(appContext)
    private val viewedSessionId = MutableStateFlow<String?>(null)
    internal val viewedConversation: StateFlow<String?> = viewedSessionId.asStateFlow()
    private val viewedConversationGeneration = AtomicLong(0L)
    private val viewedConversationLock = Any()
    private val viewedTranscriptWindow = MutableStateFlow<ViewedTranscriptWindow?>(null)
    private val liveExecutions = MutableStateFlow<Map<String, LiveExecutionState>>(emptyMap())
    private val agentExecutionSnapshots = MutableStateFlow<Map<String, AgentExecutionSnapshot>>(emptyMap())
    private val commandMessages = MutableStateFlow<Map<String, List<CommandMessageGroup>>>(emptyMap())
    private val platformChangeVersion = MutableStateFlow(0L)
    private val activeExecutions = ConcurrentHashMap<String, ActiveExecution>()
    private val suspendedSessionProtections = ConcurrentHashMap<String, ToolResultSessionProtectionLease>()
    private val compactionRegistrationLock = Any()
    private val activeCompactions = MutableStateFlow<Map<String, ActiveCompaction>>(emptyMap())
    private val inboundAssetLeases = ConcurrentHashMap<String, AssetReferenceLease>()
    private val sessionLocks = ConcurrentHashMap<String, Mutex>()
    private val transcriptWindowLock = Mutex()
    private val platformRouteLocks = ConcurrentHashMap<String, Mutex>()
    private val platformOperationLocks = ConcurrentHashMap<String, Mutex>()
    private val platformAccountObservers = ConcurrentHashMap<String, Job>()
    private val platformDeliveryLock = Mutex()
    private val platformDeliveryWake = MutableStateFlow(0L)
    @Volatile private var platformDeliveryTimer: Job? = null
    private val platformRuntimePreferences = appContext.getSharedPreferences(PLATFORM_RUNTIME_PREFERENCES, Context.MODE_PRIVATE)
    private val scheduledServiceReady = CompletableDeferred<Unit>()
    internal val replySubmitter: ReplySubmitter = RoomReplySubmitter(
        database = repository.database,
        targetSnapshotProvider = replyTargetSnapshotProvider,
    )

    init {
        scope.launch {
            try {
                repository.initialize()
                recoverScheduledTaskRuns()
                repository.database.replyDeliveryDao().recoverSendingAsUnknown(System.currentTimeMillis())
                repository.database.platformRouteDao().recoverRunningAsUnknown(System.currentTimeMillis())
                repository.database.platformRouteDao().recoverSendingCommandReceiptsAsUnknown(System.currentTimeMillis())
                initializePlatformRunIntent(appContext, platformRuntimePreferences)
                for (slot in repository.continuationStore.summaries()) {
                    sessionLock(slot.executionKey.sessionId).withLock {
                        if (repository.continuationStore.summary(slot.executionKey.sessionId) == slot) {
                            suspendedSessionProtections[slot.executionKey.sessionId] =
                                toolResultFileStore.acquireSessionProtection(slot.executionKey.sessionId)
                        }
                        restoreContinuationLocked(slot)
                    }
                }
                scheduledServiceReady.complete(Unit)
                scope.launch { startEnabledPlatformsIfRequested() }
                scope.launch { drainAllPlatformInboundQueues() }
                val initialRuns = when (val collection = scheduledTaskHost?.onProcessReady()) {
                    is ScheduledRunCollection.Ready -> collection.requests
                    else -> emptyList()
                }
                enqueueScheduledTaskRuns(initialRuns)
                val deliveries = repository.database.replyDeliveryDao()
                deliveries.observePendingAppTranscript().collectLatest {
                    while (true) {
                        val pending = deliveries.pendingAppTranscriptSnapshot()
                        val sessionHeads = pending.distinctBy(PendingAppTranscriptDelivery::sessionId)
                        if (sessionHeads.isEmpty()) return@collectLatest

                        val now = System.currentTimeMillis()
                        val due = sessionHeads.filter { it.delivery.availableAtEpochMillis <= now }
                        if (due.isNotEmpty()) {
                            due.forEach { item -> releaseDueAppTranscript(item) }
                        } else {
                            val nextDueAt = sessionHeads.minOf { it.delivery.availableAtEpochMillis }
                            delay((nextDueAt - now).coerceAtLeast(1L))
                        }
                    }
                }
            } catch (failure: Throwable) {
                scheduledServiceReady.completeExceptionally(failure)
                throw failure
            }
        }
        scope.launch {
            scheduledServiceReady.await()
            val deliveries = repository.database.replyDeliveryDao()
            val platformRoutes = repository.database.platformRouteDao()
            combine(
                deliveries.observePendingPlatform(),
                platformRoutes.observePendingCommandReceipts(),
                platformDeliveryWake,
            ) { _, _, _ -> Unit }
                .collect {
                    drainPlatformDeliveries()
                    drainPlatformCommandReceipts()
                }
        }
        scope.launch {
            appHostManagement?.pluginManagement?.collect {
                platformDeliveryWake.update { it + 1L }
                if (scheduledServiceReady.isCompleted) {
                    retireInvalidPlatformTargets()
                    drainAllPlatformInboundQueues()
                }
            }
        }
    }

    override val personas: Flow<List<PersonaCard>> = readyFlow { repository.database.personaDao().observeAll() }
        .map { rows -> rows.map { it.toCard() } }

    override val personaTags: Flow<List<String>> = readyFlow { repository.database.personaTagDao().observeAll() }

    override val activePersonaId: Flow<String?> = readyFlow { repository.database.conversationDao().observeMain() }
        .map { it?.personaId }

    override val mainSession: Flow<ConversationSummary?> = combine(
        readyFlow { repository.database.conversationDao().observeMainSummary() },
        readyFlow { repository.database.personaDao().observeAll() },
        historyStore.observeMessages(MAIN_SESSION_ID),
    ) { row, personaRows, history ->
        row?.toMainSummary(personaRows.firstOrNull { it.id == row.personaId }?.name.orEmpty())?.copy(
            preview = history.previewText() ?: row.preview,
        )
    }

    override val models: Flow<ModelConfiguration> = modelConfigurationService.models

    override val pluginManagement: Flow<PluginManagementState> = appHostManagement?.pluginManagement
        ?: flowOf(
            PluginManagementState(
                trustConfigurationStatus = com.elymbot.android.ui.PluginTrustConfigurationStatus.NotConfigured,
                directoryStatus = com.elymbot.android.ui.PluginDistributionStatus.NotConfigured,
            ),
        )

    override val selectedLaunchPlatformIds: Flow<Set<String>> = flow {
        awaitScheduledServiceReady()
        repository.initialize()
        emitAll(
            combine(
                pluginManagement,
                platformChangeVersion,
                repository.database.platformLaunchSelectionDao().observe(),
            ) { state, _, selection -> state to selection }
                .mapLatest { (state, selection) ->
                    val available = installedPlatformPluginIds(state)
                    resolveSelectedLaunchPlatformIds(selection?.pluginIds, available)
                }
                .distinctUntilChanged(),
        )
    }.flowOn(Dispatchers.IO)

    override val appUpdate: Flow<AppUpdateState> = appHostManagement?.appUpdate
        ?: flowOf(AppUpdateState(status = AppUpdateUiStatus.IncompatibleInstallation))

    override val appGuide: Flow<AppGuideState> = flow {
        repository.initialize()
        emit(AppGuideState(AppGuideStatus.Unknown, ProbeStatus.Unknown))
        emitAll(
            combine(models, mainSession, appGuidePreferences.skipped) { configuration, main, skipped ->
                Triple(configuration, main, skipped)
            }.flatMapLatest { (configuration, main, skipped) ->
                val choice = configuration.text
                val service = choice?.let { selected ->
                    configuration.services.firstOrNull { it.id == selected.serviceId }
                }
                val noProbe = flowOf(AppGuideState(
                    status = if (skipped) AppGuideStatus.Skipped else AppGuideStatus.NeedsSetup,
                    structuredToolCalls = ProbeStatus.Unknown,
                ))
                if (choice == null || service == null || choice.modelId.isBlank()) {
                    noProbe
                } else {
                    repository.database.modelConfigurationDao()
                        .observeProbes(service.id, choice.modelId, service.baseUrl)
                        .map { probes ->
                            val capability = probes.firstOrNull {
                                it.target == ModelProbeTarget.STRUCTURED_TOOL_CALLS.name
                            }?.status?.let { status ->
                                when (status) {
                                    CapabilityStatus.SUPPORTED.name -> ProbeStatus.Supported
                                    CapabilityStatus.UNSUPPORTED.name -> ProbeStatus.Unsupported
                                    else -> ProbeStatus.Unknown
                                }
                            } ?: ProbeStatus.Unknown
                            val ready = main != null && capability == ProbeStatus.Supported
                            AppGuideState(
                                status = when {
                                    ready -> AppGuideStatus.Ready
                                    skipped -> AppGuideStatus.Skipped
                                    else -> AppGuideStatus.NeedsSetup
                                },
                                structuredToolCalls = capability,
                            )
                        }
                }
            },
        )
    }.flowOn(Dispatchers.IO)

    override val timeAwarenessEnabled: Flow<Boolean> = timeAwarenessPreferences.enabled

    override val commandNames: Flow<Map<ChatCommand, String>> = readyFlow {
        repository.database.commandNameDao().observeAll()
    }.map { rows ->
        val names = rows.associate { it.behaviorId to it.name }
        ChatCommand.entries.associateWith { command -> names[command.name] ?: command.defaultName }
    }

    override fun sessions(personaId: String): Flow<List<ConversationSummary>> = readyFlow {
        repository.database.conversationDao().observeDedicatedSummaries(personaId)
    }.flatMapLatest { rows ->
        if (rows.isEmpty()) {
            flowOf(emptyList())
        } else {
            rows.forEach { row -> ensureSessionHistoryReady(row.id) }
            combine(rows.map { row -> historyStore.observeMessages(row.id) }) { histories ->
                rows.mapIndexed { index, row ->
                    row.toSummary(appContext.getString(R.string.elym_new_chat_title)).copy(
                        preview = histories[index].previewText() ?: row.preview,
                    )
                }
            }
        }
    }

    override fun conversation(sessionId: String): Flow<Conversation> = flow {
        ensureSessionHistoryReady(sessionId)
        val deliveryState = combine(
            repository.database.replyDeliveryDao().observeForSession(sessionId),
            repository.database.retiredReplyDao().observeReceiptsForSession(sessionId),
        ) { deliveries, receipts -> SessionDeliveryState(deliveries, receipts) }
        val platformState = combine(
            repository.database.platformRouteDao().observeForSession(sessionId),
            repository.database.platformRouteDao().observeGroupContextForSession(sessionId),
            repository.database.platformRouteDao().observeTriggeredTurnTimes(sessionId),
        ) { binding, contextMessages, triggerTimes ->
            PlatformConversationState(binding, contextMessages, triggerTimes)
        }
        val transcriptSource = combine(
            observeConversationHistory(sessionId),
            repository.database.turnDao().observeForSession(sessionId),
            deliveryState,
            liveExecutions,
            commandMessages,
        ) { history, turns, delivery, live, commands ->
            ConversationTranscriptSource(history, turns, delivery, live, commands)
        }
        val transcript = combine(
            transcriptSource,
            platformState,
            agentExecutionSnapshots,
            repository.database.sessionControlIntentDao().observeForSession(sessionId),
            activeCompactions,
        ) { source, routeState, executionSnapshots, controlIntents, compactions ->
            val messages = source.history.messages
            val turns = source.turns
            val delivery = source.delivery
            val live = source.live
            val firstHistoryTurn = source.history.firstTurnSequence
            val commands = source.commands[sessionId].orEmpty().filter { group ->
                (firstHistoryTurn == null || group.beforeTurnSequence >= firstHistoryTurn) &&
                    !(group.beforeTurnSequence == firstHistoryTurn &&
                        (source.history.firstMessageIndex ?: 0) > 0)
            }
            val latestTurn = turns.lastOrNull()
            val active = live[sessionId]
            val activeExecution = activeExecutions[sessionId]
            val deliveriesByMessage = delivery.deliveries.groupBy { it.delivery.messageId }
            val visibleMessages = messages.filter { message ->
                (message.category != MESSAGE_CATEGORY_SCHEDULED_TASK || message.role != MESSAGE_ROLE_USER) &&
                    message.isVisibleInTranscript(deliveriesByMessage[message.id].orEmpty())
            }
            val displayed = mergeCommandMessages(visibleMessages, commands).map { message ->
                message.copy(
                    deliveryTargets = deliveriesByMessage[message.id].orEmpty().map { it.delivery.toChatDeliveryTarget() },
                )
            }.toMutableList()
            val displayedIds = displayed.map(ChatMessage::id).toSet()
            val binding = routeState.binding
            val externalKind = binding?.externalConversationKind()
            val phaseControlPending = activeExecution?.let { execution ->
                controlIntents.any { intent ->
                    intent.status == SESSION_CONTROL_STATUS_ACCEPTED &&
                        intent.executionId == execution.executionId &&
                        intent.attemptId == execution.attemptId &&
                        intent.turnSequence == execution.turnSequence &&
                        intent.action in setOf(SESSION_CONTROL_ACTION_PAUSE, SESSION_CONTROL_ACTION_RESUME)
                }
            } == true
            val formalTimeline = externalConversationTimeline(
                displayed = displayed,
                storedMessages = messages,
                turns = turns,
                delivery = delivery,
                commandGroups = commands,
                triggerTimes = routeState.triggerTimes,
            )
            val pageStart = formalTimeline.minOfOrNull(ExternalConversationTimelineItem::occurredAtEpochMillis)
            val groupPublicTimeline = if (externalKind == ExternalConversationKind.GROUP) {
                routeState.groupMessages.mapIndexedNotNull { index, item ->
                    if (pageStart != null && item.receivedAtEpochMillis < pageStart) return@mapIndexedNotNull null
                    ExternalConversationTimelineItem(
                        message = ChatMessage(
                            id = "platform-context:${item.id}",
                            text = item.text,
                            assistant = false,
                            author = item.actorId,
                            timestampEpochMillis = item.receivedAtEpochMillis,
                        ),
                        occurredAtEpochMillis = item.receivedAtEpochMillis,
                        eventPriority = EXTERNAL_TIMELINE_GROUP_PRIORITY,
                        turnSequence = null,
                        messageIndex = index,
                        stableId = item.id,
                    )
                }
            } else {
                emptyList()
            }
            val pendingDeliveries = mutableListOf<ChatPendingDelivery>()
            for (item in delivery.deliveries) {
                if (item.delivery.messageId in displayedIds ||
                    item.delivery.status == ReplyDeliveryStatus.DELIVERED.name ||
                    (item.delivery.targetKind == ReplyDeliveryTargetKind.APP_TRANSCRIPT.name &&
                        item.delivery.status == ReplyDeliveryStatus.CANCELLED.name)
                ) {
                    continue
                }
                if (isDeliveryWithinConversationWindow(item, source.history)) {
                    pendingDeliveries += item.delivery.toChatPendingDelivery()
                }
            }
            Conversation(
                messages = if (externalKind == ExternalConversationKind.GROUP) {
                    mergeExternalConversationTimeline(formalTimeline, groupPublicTimeline)
                } else {
                    displayed
                },
                hasOlderMessages = source.history.hasOlderMessages,
                generating = active?.running == true || latestTurn?.status == TURN_STATUS_RUNNING,
                issue = active?.issue ?: latestTurn?.let(::turnIssue),
                canRetry = latestTurn?.let { turn ->
                    turn.retryable && turn.status != TURN_STATUS_RUNNING &&
                        delivery.deliveries.none { it.turnSequence == turn.sequence && it.blocksWholeTurnRetry() }
                } == true && binding == null,
                toolProgressActive = active?.toolProgressActive == true,
                detachedDeliveryReceipts = delivery.receipts.map { it.toChatDetachedDeliveryReceipt() },
                pendingDeliveries = pendingDeliveries,
                readOnly = binding != null,
                canAnswerAskUser = activeExecution?.let { execution ->
                    execution.canAnswerAskUser(
                        snapshot = executionSnapshots[sessionId],
                        currentTurn = latestTurn,
                        originalInput = messages.firstOrNull { it.id == execution.userMessageId },
                        writable = binding == null,
                    )
                } == true,
                canPauseTurn = activeExecution?.canControlAppTurn(
                    snapshot = executionSnapshots[sessionId],
                    currentTurn = latestTurn,
                    writable = binding == null,
                    pendingPhaseControl = phaseControlPending,
                    requiredPhase = AgentExecutionPhase.RUNNING,
                ) == true,
                canResumeTurn = activeExecution?.canControlAppTurn(
                    snapshot = executionSnapshots[sessionId],
                    currentTurn = latestTurn,
                    writable = binding == null,
                    pendingPhaseControl = phaseControlPending,
                    requiredPhase = AgentExecutionPhase.PAUSED,
                ) == true,
                canSteerTurn = activeExecution?.canSteerAppTurn(
                    snapshot = executionSnapshots[sessionId],
                    currentTurn = latestTurn,
                    writable = binding == null,
                    pendingPhaseControl = phaseControlPending,
                ) == true,
                compacting = compactions[sessionId]?.admitted == true,
                canStopCompaction = compactions[sessionId]?.admitted == true,
                platformChannelId = binding?.channelId,
                externalConversationId = binding?.conversationId,
                externalConversationKind = externalKind,
            )
        }
        emitAll(transcript)
    }.flowOn(Dispatchers.IO)

    override fun checkpoints(sessionId: String): Flow<List<ChatCheckpoint>> = flow {
        ensureSessionHistoryReady(sessionId)
        emitAll(
            combine(
                repository.database.conversationDao().observeCurrentCheckpointId(sessionId),
                historyStore.observeCheckpoints(sessionId),
                historyStore.observeMessages(sessionId),
            ) { currentCheckpointId, checkpoints, messages ->
                checkpoints.map { checkpoint ->
                    ChatCheckpoint(
                        id = checkpoint.id,
                        displayNumber = checkpoint.displayNumber,
                        current = checkpoint.id == currentCheckpointId,
                        retainedMessageCount = messages.count { message ->
                            message.category == MESSAGE_CATEGORY_HISTORY && message.historyVisible &&
                                message.role in setOf(MESSAGE_ROLE_USER, MESSAGE_ROLE_ASSISTANT) &&
                                message.turnSequence <= checkpoint.boundaryTurnSequence
                        },
                    )
                }
            },
        )
    }.flowOn(Dispatchers.IO)

    override suspend fun saveCheckpoint(sessionId: String) {
        repository.initialize()
        requireWritableConversation(sessionId)
        sessionLock(sessionId).withLock {
            ensureNoActiveCompactionLocked(sessionId)
            if (createCheckpoint(sessionId) == null) fail(UiIssue.NoCheckpointBoundary)
        }
    }

    override suspend fun restoreCheckpoint(sessionId: String, displayNumber: Int, expectedCheckpointId: String) {
        repository.initialize()
        requireWritableConversation(sessionId)
        sessionLock(sessionId).withLock {
            ensureNoActiveCompactionLocked(sessionId)
            val checkpoint = restoreCheckpointState(sessionId, displayNumber, expectedCheckpointId)
            recordCommand(
                sessionId = sessionId,
                commandInput = null,
                receipt = commandText.checkpointRestored(checkpoint.displayNumber),
            )
        }
    }

    override suspend fun setViewedConversation(sessionId: String?) {
        val generation = publishViewedConversation(sessionId)
        if (sessionId == null) return

        repository.initialize()
        if (!isCurrentViewedConversation(generation, sessionId)) return
        ensureSessionHistoryReady(sessionId)
        if (!isCurrentViewedConversation(generation, sessionId)) return
        if (viewedTranscriptWindowFor(generation, sessionId) == null) {
            val initialPage = historyStore.tailTranscriptPage(sessionId, CHAT_HISTORY_PAGE_SIZE)
            updateViewedTranscriptWindow(
                generation = generation,
                sessionId = sessionId,
                expected = null,
                next = ViewedTranscriptWindow(
                    firstMessageId = initialPage.messages.firstOrNull()?.id,
                    hasOlderMessages = initialPage.hasMore,
                ),
            )
        }
        repository.database.withTransaction {
            if (isCurrentViewedConversation(generation, sessionId) &&
                repository.database.conversationDao().get(sessionId) != null &&
                isCurrentViewedConversation(generation, sessionId)
            ) {
                repository.database.conversationDao().setUnread(sessionId, false)
            }
        }
    }

    override suspend fun loadOlderMessages(sessionId: String) {
        val generation = viewedConversationGenerationFor(sessionId) ?: return
        repository.initialize()
        ensureSessionHistoryReady(sessionId)
        transcriptWindowLock.withLock {
            if (!isCurrentViewedConversation(generation, sessionId)) return@withLock
            val window = viewedTranscriptWindowFor(generation, sessionId) ?: run {
                val tail = historyStore.tailTranscriptPage(sessionId, CHAT_HISTORY_PAGE_SIZE)
                val initialWindow = ViewedTranscriptWindow(
                    firstMessageId = tail.messages.firstOrNull()?.id,
                    hasOlderMessages = tail.hasMore,
                )
                if (!updateViewedTranscriptWindow(generation, sessionId, expected = null, next = initialWindow)) {
                    return@withLock
                }
                initialWindow
            }
            if (!window.hasOlderMessages) return@withLock
            val anchorId = window.firstMessageId
            if (anchorId == null) {
                updateViewedTranscriptWindow(
                    generation = generation,
                    sessionId = sessionId,
                    expected = window,
                    next = window.copy(hasOlderMessages = false),
                )
                return@withLock
            }

            val older = historyStore.transcriptPageBefore(
                sessionId = sessionId,
                beforeMessageId = anchorId,
                pageSize = CHAT_HISTORY_PAGE_SIZE,
            )
            if (!isCurrentViewedConversation(generation, sessionId)) return@withLock
            if (!older.anchorFound) {
                val tail = historyStore.tailTranscriptPage(sessionId, CHAT_HISTORY_PAGE_SIZE)
                updateViewedTranscriptWindow(
                    generation = generation,
                    sessionId = sessionId,
                    expected = window,
                    next = ViewedTranscriptWindow(
                        firstMessageId = tail.messages.firstOrNull()?.id,
                        hasOlderMessages = tail.hasMore,
                    ),
                )
                return@withLock
            }
            val firstOlderId = older.messages.firstOrNull()?.id
            if (firstOlderId == null || firstOlderId == anchorId) {
                updateViewedTranscriptWindow(
                    generation = generation,
                    sessionId = sessionId,
                    expected = window,
                    next = window.copy(hasOlderMessages = false),
                )
                return@withLock
            }
            updateViewedTranscriptWindow(
                generation = generation,
                sessionId = sessionId,
                expected = window,
                next = ViewedTranscriptWindow(
                    firstMessageId = firstOlderId,
                    hasOlderMessages = older.hasMore,
                ),
            )
        }
    }

    private fun observeConversationHistory(sessionId: String): Flow<ConversationHistoryWindow> = flow {
        emitAll(
            combine(viewedSessionId, viewedTranscriptWindow) { _, _ -> viewedTranscriptSnapshot() }
                .map { state -> state.takeIf { it.sessionId == sessionId } }
                .distinctUntilChanged()
                .flatMapLatest { state ->
                    val window = state?.window
                    if (window?.firstMessageId == null) {
                        historyStore.observeTailTranscriptPage(sessionId, CHAT_HISTORY_PAGE_SIZE).map { page ->
                            if (state != null && page.messages.isNotEmpty()) {
                                updateViewedTranscriptWindow(
                                    generation = state.generation,
                                    sessionId = sessionId,
                                    expected = window,
                                    next = ViewedTranscriptWindow(
                                        firstMessageId = page.messages.first().id,
                                        hasOlderMessages = page.hasMore,
                                    ),
                                )
                            }
                            page.toConversationHistoryWindow(allowPaging = state != null)
                        }
                    } else {
                        historyStore.observeTranscriptFrom(
                            sessionId,
                            window.firstMessageId,
                            CHAT_HISTORY_PAGE_SIZE,
                        ).map { page ->
                            if (page.anchorFound) {
                                if (state != null && window.hasOlderMessages != page.hasMore) {
                                    updateViewedTranscriptWindow(
                                        generation = state.generation,
                                        sessionId = sessionId,
                                        expected = window,
                                        next = window.copy(hasOlderMessages = page.hasMore),
                                    )
                                }
                                page.toConversationHistoryWindow()
                            } else {
                                val repairedWindow = ViewedTranscriptWindow(
                                    firstMessageId = page.messages.firstOrNull()?.id,
                                    hasOlderMessages = page.hasMore,
                                )
                                if (state != null) {
                                    updateViewedTranscriptWindow(
                                        generation = state.generation,
                                        sessionId = sessionId,
                                        expected = window,
                                        next = repairedWindow,
                                    )
                                }
                                page.toConversationHistoryWindow(allowPaging = state != null)
                            }
                        }
                    }
                },
        )
    }

    private fun publishViewedConversation(sessionId: String?): Long {
        return synchronized(viewedConversationLock) {
            if (viewedSessionId.value == sessionId) {
                return@synchronized viewedConversationGeneration.get()
            }
            val generation = viewedConversationGeneration.incrementAndGet()
            viewedSessionId.value = sessionId
            viewedTranscriptWindow.value = null
            generation
        }
    }

    private fun clearViewedConversationIfRemoved(sessionIds: Set<String>) {
        synchronized(viewedConversationLock) {
            if (viewedSessionId.value in sessionIds) {
                viewedConversationGeneration.incrementAndGet()
                viewedSessionId.value = null
                viewedTranscriptWindow.value = null
            }
        }
    }

    private fun isCurrentViewedConversation(generation: Long, sessionId: String): Boolean =
        synchronized(viewedConversationLock) {
            viewedConversationGeneration.get() == generation && viewedSessionId.value == sessionId
        }

    private fun viewedConversationGenerationFor(sessionId: String): Long? = synchronized(viewedConversationLock) {
        viewedConversationGeneration.get().takeIf { viewedSessionId.value == sessionId }
    }

    private fun viewedTranscriptWindowFor(generation: Long, sessionId: String): ViewedTranscriptWindow? =
        synchronized(viewedConversationLock) {
            if (viewedConversationGeneration.get() == generation && viewedSessionId.value == sessionId) {
                viewedTranscriptWindow.value
            } else {
                null
            }
        }

    private fun viewedTranscriptSnapshot(): ViewedTranscriptState = synchronized(viewedConversationLock) {
        ViewedTranscriptState(
            sessionId = viewedSessionId.value,
            generation = viewedConversationGeneration.get(),
            window = viewedTranscriptWindow.value,
        )
    }

    private fun updateViewedTranscriptWindow(
        generation: Long,
        sessionId: String,
        expected: ViewedTranscriptWindow?,
        next: ViewedTranscriptWindow?,
    ): Boolean = synchronized(viewedConversationLock) {
        val current = ViewedTranscriptState(
            sessionId = viewedSessionId.value,
            generation = viewedConversationGeneration.get(),
            window = viewedTranscriptWindow.value,
        )
        val sameWindow = if (expected == null) {
            current.window == null
        } else {
            current.window?.firstMessageId == expected.firstMessageId
        }
        if (current.generation != generation || current.sessionId != sessionId || !sameWindow) {
            return@synchronized false
        }
        viewedTranscriptWindow.value = next
        true
    }

    override suspend fun newSession(personaId: String): String {
        repository.initialize()
        val id = UUID.randomUUID().toString()
        val checkpointId = emptyCheckpointId(id)
        val timestamp = System.currentTimeMillis()
        repository.database.withTransaction {
            if (repository.database.personaDao().get(personaId) == null) fail(UiIssue.InvalidInput)
            repository.database.conversationDao().insert(
                ConversationEntity(
                    id = id,
                    kind = SESSION_KIND_DEDICATED,
                    personaId = personaId,
                    title = null,
                    mainKey = null,
                    currentCheckpointId = checkpointId,
                    nextTurnSequence = 1,
                    unread = false,
                    createdAt = timestamp,
                    lastActivityAt = timestamp,
                ),
            )
            repository.database.checkpointDao().insert(
                CheckpointEntity(
                    id = checkpointId,
                    sessionId = id,
                    displayNumber = 1,
                    boundaryTurnSequence = 0,
                    creationOrder = 1,
                    createdAt = timestamp,
                ),
            )
        }
        historyStore.appendCheckpoint(SessionHistoryCheckpoint(checkpointId, id, 1, 0, 1, timestamp))
        return id
    }

    override suspend fun resolveSessionOwner(sessionId: String): String? {
        repository.initialize()
        val conversations = repository.database.conversationDao()
        val session = conversations.get(sessionId) ?: return null
        val isAccessible = when (session.kind) {
            SESSION_KIND_MAIN -> {
                val main = conversations.getMain()
                conversations.countMain() == 1 && sessionId == MAIN_SESSION_ID &&
                    session.id == MAIN_SESSION_ID && session.mainKey == MAIN_SESSION_ID &&
                    main?.id == session.id && main.kind == SESSION_KIND_MAIN
            }
            SESSION_KIND_DEDICATED -> session.mainKey == null
            else -> false
        }
        if (!isAccessible) return null
        return repository.database.personaDao().get(session.personaId)?.id
    }

    override suspend fun activatePersona(personaId: String) {
        repository.initialize()
        sessionLock(MAIN_SESSION_ID).withLock {
            ensureNoActiveCompactionLocked(MAIN_SESSION_ID)
            repository.database.withTransaction {
                val persona = repository.database.personaDao().get(personaId) ?: fail(UiIssue.InvalidInput)
                val main = repository.database.conversationDao().getMain() ?: fail(UiIssue.Failed)
                if (repository.database.turnDao().isRunning(main.id)) fail(UiIssue.Busy)
                if (persona.id != main.personaId) repository.database.conversationDao().setActivePersona(persona.id)
            }
        }
    }

    override suspend fun savePersona(persona: PersonaCard, makeGlobal: Boolean, createMissingTags: Boolean): String {
        repository.initialize()
        val name = persona.name.trim()
        if (name.isEmpty()) fail(UiIssue.InvalidInput)
        val tagNames = if (createMissingTags) persona.tags.map(String::trim) else persona.tags
        val tagsValue = tagNames.filter(String::isNotEmpty).distinct().joinToString(TAG_SEPARATOR)
        val catalogTagNames = tagsValue.split(TAG_SEPARATOR).filter(String::isNotEmpty).distinct()
        val id = persona.id.ifBlank { UUID.randomUUID().toString() }
        var importedPath: String? = null
        var importedLease: AssetReferenceLease? = null
        val importedCoverPath = when (val uri = persona.cover) {
            null -> null
            else -> {
                val existingPath = repository.assets.relativePath(uri)
                if (existingPath != null) existingPath
                else if (uri.scheme == "content") {
                    repository.assets.import(uri).also {
                        importedPath = it.relativePath
                        importedLease = it.referenceLease
                    }.relativePath
                } else {
                    fail(UiIssue.InvalidInput)
                }
            }
        }
        var previousCoverPath: String? = null
        var savedCoverPath: String? = null
        var initialCheckpoint: SessionHistoryCheckpoint? = null
        try {
            sessionLock(MAIN_SESSION_ID).withLock {
                repository.database.withTransaction {
                    val personas = repository.database.personaDao()
                    val conversations = repository.database.conversationDao()
                    val main = conversations.getMain()
                    if (main != null && isCompactionActive(main.id) &&
                        (makeGlobal || main.personaId == id)
                    ) {
                        fail(UiIssue.Busy)
                    }
                    if (makeGlobal && main != null && repository.database.turnDao().isRunning(main.id)) {
                        fail(UiIssue.Busy)
                    }

                    val existing = personas.get(id)
                    previousCoverPath = existing?.coverPath
                    val coverPath = if (persona.cover == null) existing?.coverPath else importedCoverPath
                    val order = existing?.sortOrder ?: personas.nextSortOrder()
                    val savedTags = if (createMissingTags || catalogTagNames.isEmpty()) {
                        tagsValue
                    } else {
                        val availableTags = repository.database.personaTagDao().getAll().toSet()
                        catalogTagNames.filter { it in availableTags }.joinToString(TAG_SEPARATOR)
                    }
                    val item = PersonaEntity(
                        id = id,
                        name = name,
                        description = persona.description.trim(),
                        tagsValue = savedTags,
                        prompt = persona.prompt,
                        favorite = persona.favorite,
                        coverPath = coverPath,
                        atlasTile = 0,
                        coverX = persona.coverPosition.x.coerceIn(0f, 1f),
                        coverY = persona.coverPosition.y.coerceIn(0f, 1f),
                        avatarX = persona.avatarPosition.x.coerceIn(0f, 1f),
                        avatarY = persona.avatarPosition.y.coerceIn(0f, 1f),
                        sortOrder = order,
                    )
                    if (existing == null) personas.insert(item)
                    else personas.update(item)
                    if (createMissingTags) catalogTagNames.forEach { ensurePersonaTagExists(it) }
                    savedCoverPath = coverPath

                    val activePersonaId = if (makeGlobal) {
                        id
                    } else {
                        main?.let { personas.get(it.personaId) }?.id ?: personas.getAll().firstOrNull()?.id
                    }
                    if (main == null && activePersonaId != null) {
                        val timestamp = System.currentTimeMillis()
                        val checkpointId = emptyCheckpointId(MAIN_SESSION_ID)
                        conversations.insert(
                            ConversationEntity(
                                id = MAIN_SESSION_ID,
                                kind = SESSION_KIND_MAIN,
                                personaId = activePersonaId,
                                title = null,
                                mainKey = MAIN_SESSION_ID,
                                currentCheckpointId = checkpointId,
                                nextTurnSequence = 1,
                                unread = false,
                                createdAt = timestamp,
                                lastActivityAt = timestamp,
                            ),
                        )
                        val checkpoint = SessionHistoryCheckpoint(checkpointId, MAIN_SESSION_ID, 1, 0, 1, timestamp)
                        repository.database.checkpointDao().insert(
                            CheckpointEntity(
                                id = checkpoint.id,
                                sessionId = checkpoint.sessionId,
                                displayNumber = checkpoint.displayNumber,
                                boundaryTurnSequence = checkpoint.boundaryTurnSequence,
                                creationOrder = checkpoint.creationOrder,
                                createdAt = checkpoint.createdAtEpochMillis,
                            ),
                        )
                        initialCheckpoint = checkpoint
                    } else if (main != null && activePersonaId != null && main.personaId != activePersonaId) {
                        conversations.setActivePersona(activePersonaId)
                    }
                }
            }
            initialCheckpoint?.let { historyStore.appendCheckpoint(it) }
        } catch (failure: Throwable) {
            importedPath?.let { candidate ->
                try {
                    withContext(NonCancellable) {
                        importedLease?.close()
                        repository.cleanupUnreferencedAssets(listOf(candidate))
                    }
                } catch (cleanupFailure: Throwable) {
                    if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
                }
            }
            throw failure
        }
        importedLease?.close()
        val replacedCoverPath = previousCoverPath?.takeIf { it != savedCoverPath }
        repository.cleanupUnreferencedAssets(listOfNotNull(replacedCoverPath))
        return id
    }

    override suspend fun createPersonaTag(tag: String) {
        val normalizedTag = tag.trim()
        if (normalizedTag.isEmpty() || '\u001f' in normalizedTag) fail(UiIssue.InvalidInput)

        repository.initialize()
        repository.database.withTransaction {
            ensurePersonaTagExists(normalizedTag)
        }
    }

    override suspend fun deletePersonaTag(tag: String) {
        if (tag.isEmpty() || TAG_SEPARATOR in tag) fail(UiIssue.InvalidInput)

        repository.initialize()
        val database = repository.database
        database.withTransaction {
            val personas = database.personaDao()
            personas.getWithTag(tag, TAG_SEPARATOR).forEach { persona ->
                val remaining = persona.tagsValue.split(TAG_SEPARATOR).filterNot { it == tag }
                personas.update(persona.copy(tagsValue = remaining.joinToString(TAG_SEPARATOR)))
            }
            database.personaTagDao().delete(tag)
        }
    }

    private suspend fun ensurePersonaTagExists(tag: String) {
        val tags = repository.database.personaTagDao()
        if (tags.get(tag) == null) {
            tags.insert(
                PersonaTagEntity(
                    name = tag,
                    sortOrder = tags.nextSortOrder(),
                ),
            )
        }
    }

    override suspend fun deletePersona(personaId: String) {
        repository.initialize()
        var deletedDraftIds = emptyList<String>()
        val oldCover = sessionLock(MAIN_SESSION_ID).withLock {
            toolResultFileStore.withDeletedSessions {
                ensureNoActiveCompactionLocked(MAIN_SESSION_ID)
                repository.database.withTransaction {
                    val persona = repository.database.personaDao().get(personaId) ?: fail(UiIssue.InvalidInput)
                    if (repository.database.personaDao().count() <= 1) fail(UiIssue.InvalidInput)
                    val drafts = repository.database.conversationDao().emptyDraftIds(personaId)
                    if (drafts.any(::isCompactionActive)) fail(UiIssue.Busy)
                    deletedDraftIds = drafts
                    if (drafts.isNotEmpty()) repository.database.conversationDao().delete(drafts)
                    if (repository.database.conversationDao().dedicatedCount(personaId) > 0) fail(UiIssue.OwnedSessions)
                    val main = repository.database.conversationDao().getMain() ?: fail(UiIssue.Failed)
                    if (main.personaId == personaId) {
                        if (repository.database.turnDao().isRunning(main.id)) fail(UiIssue.Busy)
                        val replacement = repository.database.personaDao().getAll().first { it.id != personaId }
                        repository.database.conversationDao().setActivePersona(replacement.id)
                    }
                    repository.database.personaDao().delete(persona.id)
                    persona.coverPath to drafts
                }
            }
        }
        val removedHistoryPaths = mutableListOf<String>()
        for (sessionId in deletedDraftIds) {
            try {
                removedHistoryPaths += historyStore.deleteSession(sessionId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed history read keeps its assets protected by the cleanup scan.
            }
        }
        repository.cleanupUnreferencedAssets(listOfNotNull(oldCover) + removedHistoryPaths)
    }

    override suspend fun renameSession(sessionId: String, title: String) {
        repository.initialize()
        requireWritableConversation(sessionId)
        val normalized = title.trim().take(60)
        if (normalized.isEmpty()) fail(UiIssue.InvalidInput)
        val updated = repository.database.conversationDao().renameDedicated(
            id = sessionId,
            title = normalized,
            lastActivityAt = System.currentTimeMillis(),
        )
        if (updated != 1) fail(UiIssue.InvalidInput)
    }

    override suspend fun deleteSessions(personaId: String, sessionIds: Set<String>) {
        repository.initialize()
        if (sessionIds.isEmpty()) return
        val ids = sessionIds.toList()
        withSessionLocks(ids) {
            ids.forEach(::ensureNoActiveCompactionLocked)
            val sessions = ids.map { id -> repository.database.conversationDao().get(id) ?: fail(UiIssue.InvalidInput) }
            if (sessions.any { it.kind != SESSION_KIND_DEDICATED || it.personaId != personaId }) fail(UiIssue.InvalidInput)
            if (ids.any { repository.database.platformRouteDao().getForSession(it) != null }) {
                fail(UiIssue.ReadOnlyConversation)
            }
            if (sessions.any { repository.database.turnDao().isRunning(it.id) }) fail(UiIssue.Busy)
            val removedAssetPaths = toolResultFileStore.withDeletedSessions {
                repository.database.withTransaction {
                    val current = ids.map { repository.database.conversationDao().get(it) ?: fail(UiIssue.InvalidInput) }
                    if (current.any { it.kind != SESSION_KIND_DEDICATED || it.personaId != personaId }) {
                        fail(UiIssue.InvalidInput)
                    }
                    if (ids.any { repository.database.platformRouteDao().getForSession(it) != null }) {
                        fail(UiIssue.ReadOnlyConversation)
                    }
                    if (current.any { repository.database.turnDao().isRunning(it.id) }) fail(UiIssue.Busy)
                    repository.database.conversationDao().delete(ids)
                    repository.database.retiredReplyDao().deleteExecutionsForSessions(ids)
                    repository.database.retiredReplyDao().deleteReceiptsForSessions(ids)
                    emptyList<String>() to ids
                }
            }
            val historyAssetPaths = mutableListOf<String>()
            for (id in ids) {
                try {
                    historyAssetPaths += historyStore.deleteSession(id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A failed history read keeps its assets protected by the cleanup scan.
                }
            }
            clearViewedConversationIfRemoved(sessionIds)
            commandMessages.update { current -> current - sessionIds }
            repository.cleanupUnreferencedAssets(removedAssetPaths + historyAssetPaths)
        }
    }

    override suspend fun send(sessionId: String, text: String, image: Uri?) {
        repository.initialize()
        val parsedSlashCommand = if (image == null && text.trimStart().startsWith('/')) {
            val names = commandNamesForSession()
            names to commandParser.parse(text, names)
        } else {
            null
        }
        if (parsedSlashCommand?.second == CommandParseResult.Action(CommandAction.Status)) {
            requireWritableStatusConversation(sessionId)
            recordCommand(sessionId, text, statusCommandText.render(statusReport(sessionId)))
            return
        }
        if (parsedSlashCommand?.second == CommandParseResult.Action(CommandAction.Compact)) {
            executeCompactCommand(sessionId, text)
            return
        }

        requireWritableConversation(sessionId)
        if (text.isBlank() && image == null) fail(UiIssue.InvalidInput)
        parsedSlashCommand?.let { (names, result) ->
            when (result) {
                CommandParseResult.NotCommand -> Unit
                is CommandParseResult.Invalid -> {
                    sessionLock(sessionId).withLock {
                        recordCommand(sessionId, text, commandText.invalidCommand(names.help))
                    }
                    return
                }
                is CommandParseResult.Action -> {
                    sessionLock(sessionId).withLock { executeCommand(sessionId, text, result.action) }
                    return
                }
            }
        }
        startTurn(sessionId, text, image)
    }

    private suspend fun executeCompactCommand(sessionId: String, commandInput: String) {
        val completion = CompletableDeferred<String>()
        lateinit var active: ActiveCompaction
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = compactHistory(sessionId, active)
                completion.complete(compactCommandText.result(result))
            } catch (cancelled: CancellationException) {
                completion.complete(compactCommandText.cancelled())
            } catch (failure: Exception) {
                completion.completeExceptionally(failure)
            } finally {
                val wasAdmitted = activeCompactions.value[sessionId]?.let {
                    it.job === active.job && it.admitted
                } == true
                removeActiveCompaction(sessionId, active)
                if (wasAdmitted) {
                    if (sessionId == MAIN_SESSION_ID) scope.launch { drainScheduledTaskRuns() }
                    scope.launch { drainPlatformInboundQueue(sessionId) }
                }
            }
        }
        active = ActiveCompaction(job)
        job.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                completion.complete(compactCommandText.cancelled())
            } else if (cause != null) {
                completion.completeExceptionally(cause)
            }
            removeActiveCompaction(sessionId, active)
        }
        val registered = synchronized(compactionRegistrationLock) {
            if (activeCompactions.value.containsKey(sessionId)) {
                false
            } else {
                activeCompactions.update { it + (sessionId to active) }
                true
            }
        }
        if (!registered) {
            job.cancel()
            fail(UiIssue.Busy)
        }
        job.start()
        try {
            val receipt = completion.await()
            job.join()
            recordCommand(sessionId, commandInput, receipt)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { job.cancelAndJoin() }
            throw cancelled
        } catch (failure: Exception) {
            withContext(NonCancellable) { job.join() }
            throw failure
        }
    }

    private fun markCompactionAdmitted(sessionId: String, active: ActiveCompaction) {
        activeCompactions.update { current ->
            val registered = current[sessionId]
            if (registered?.job === active.job) {
                current + (sessionId to registered.copy(admitted = true))
            } else {
                current
            }
        }
    }

    private fun removeActiveCompaction(sessionId: String, active: ActiveCompaction) {
        activeCompactions.update { current ->
            if (current[sessionId]?.job === active.job) current - sessionId else current
        }
    }

    private suspend fun compactHistory(sessionId: String, active: ActiveCompaction): ContextCompactionResult {
        ensureSessionHistoryReady(sessionId)
        val request = sessionLock(sessionId).withLock {
            val session = repository.database.conversationDao().get(sessionId) ?: fail(UiIssue.InvalidInput)
            if (repository.database.platformRouteDao().getForSession(sessionId) != null) {
                fail(UiIssue.ReadOnlyConversation)
            }
            if (activeCompactions.value[sessionId]?.job !== active.job) fail(UiIssue.Busy)
            if (activeExecutions[sessionId] != null || repository.database.turnDao().isRunning(sessionId)) {
                fail(UiIssue.Busy)
            }
            if (repository.database.replySubmissionDao().hasIneligibleHistoryMessages(
                    sessionId,
                    0,
                    (session.nextTurnSequence - 1).coerceAtLeast(0),
                )
            ) {
                fail(UiIssue.Busy)
            }
            val persona = repository.database.personaDao().get(session.personaId)
                ?: return@withLock null
            val assignment = repository.database.modelConfigurationDao().getAssignment(UiModelRole.Text.name)
            markCompactionAdmitted(sessionId, active)
            ContextOperationRequest(
                sessionId = sessionId,
                historyUpperBoundExclusive = session.nextTurnSequence,
                model = assignment?.let { ModelReference(it.serviceId, it.modelId) },
                persona = PersonaPrompt(persona.id, persona.name, persona.prompt),
            )
        } ?: return ContextCompactionResult.Unavailable(ContextCompactionUnavailableReason.CONTEXT_UNAVAILABLE)
        val compiler = contextCompiler
            ?: return ContextCompactionResult.Unavailable(ContextCompactionUnavailableReason.CONTEXT_UNAVAILABLE)
        return compiler.compactHistory(request)
    }

    override suspend fun stop(sessionId: String) {
        repository.initialize()
        val observedCompaction = activeCompactions.value[sessionId]
        val execution = if (observedCompaction != null) {
            val executionBeforeCancellation = activeExecutions[sessionId]
            observedCompaction.job.cancel()
            observedCompaction.job.join()
            executionBeforeCancellation?.takeIf { activeExecutions[sessionId] === it } ?: return
        } else {
            activeExecutions[sessionId]
                ?: sessionLock(sessionId).withLock {
                    val current = activeExecutions[sessionId]
                    if (current == null) {
                        withContext(NonCancellable) {
                            repository.continuationStore.summary(sessionId)?.let {
                                retireContinuationLocked(it, stopped = true)
                            }
                            repository.database.withTransaction {
                                val now = System.currentTimeMillis()
                                repository.database.replyDeliveryDao().cancelPendingForSession(sessionId, now)
                                repository.database.replyDeliveryDao().markSendingUnknownForSession(sessionId, now)
                            }
                        }
                    }
                    current
                }
                ?: return
        }
        val notEntered = synchronized(execution.startupLock) {
            execution.stopRequested = true
            !execution.runBodyEntered
        }
        val job = execution.job
        job?.cancel()
        if (notEntered) {
            withContext(NonCancellable) {
                finalizeExecution(
                    execution = execution,
                    status = TURN_STATUS_STOPPED,
                    failureKind = null,
                    retryable = false,
                    issue = null,
                )
            }
        }
        job?.join()
        withContext(NonCancellable) {
            sessionLock(sessionId).withLock {
                repository.continuationStore.summary(sessionId)?.takeIf {
                    it.executionKey == execution.executionKey()
                }?.let { retireContinuationLocked(it, stopped = true) }
            }
            repository.database.withTransaction {
                repository.database.replyDeliveryDao().cancelPendingForAttempt(
                    sessionId = execution.sessionId,
                    executionId = execution.executionId,
                    attemptId = execution.attemptId,
                    now = System.currentTimeMillis(),
                )
                repository.database.replyDeliveryDao().markSendingUnknownForAttempt(
                    sessionId = execution.sessionId,
                    executionId = execution.executionId,
                    attemptId = execution.attemptId,
                    now = System.currentTimeMillis(),
                )
            }
        }
    }

    override suspend fun pauseTurn(sessionId: String) {
        repository.initialize()
        requireWritableConversation(sessionId)
        sessionLock(sessionId).withLock {
            reconcileControlIntentsLocked(sessionId)
            val execution = activeExecutions[sessionId] ?: fail(UiIssue.Busy)
            submitAppTurnControlLocked(execution, SESSION_CONTROL_ACTION_PAUSE)
        }
    }

    override suspend fun resumeTurn(sessionId: String) {
        repository.initialize()
        requireWritableConversation(sessionId)
        sessionLock(sessionId).withLock {
            reconcileControlIntentsLocked(sessionId)
            val execution = activeExecutions[sessionId] ?: fail(UiIssue.Busy)
            submitAppTurnControlLocked(execution, SESSION_CONTROL_ACTION_RESUME)
        }
    }

    override suspend fun steerTurn(sessionId: String, text: String) {
        repository.initialize()
        requireWritableConversation(sessionId)
        if (text.isBlank()) fail(UiIssue.InvalidInput)
        sessionLock(sessionId).withLock {
            reconcileControlIntentsLocked(sessionId)
            val execution = activeExecutions[sessionId] ?: fail(UiIssue.Busy)
            submitAppTurnControlLocked(execution, SESSION_CONTROL_ACTION_STEER, text)
        }
    }

    override suspend fun retry(sessionId: String) {
        repository.initialize()
        requireWritableConversation(sessionId)
        sessionLock(sessionId).withLock {
            ensureNoActiveCompactionLocked(sessionId)
            repository.reconcileHistoryProjectionOutbox(sessionId)
            repository.reconcileDeliveredHistoryMessages(sessionId)
            reconcileControlIntentsLocked(sessionId)
            val session = repository.database.conversationDao().get(sessionId) ?: fail(UiIssue.InvalidInput)
            if (repository.database.turnDao().isRunning(sessionId)) fail(UiIssue.Busy)
            val previous = repository.database.turnDao().latest(sessionId) ?: fail(UiIssue.InvalidInput)
            if (!previous.retryable || previous.status == TURN_STATUS_RUNNING) fail(UiIssue.InvalidInput)
            if (repository.database.replyDeliveryDao().hasVisibleOrPossibleEffectInTurn(sessionId, previous.sequence)) {
                fail(UiIssue.InvalidInput)
            }
            val snapshot = runSnapshot(session, previous)
            val executionId = UUID.randomUUID().toString()
            val attemptId = UUID.randomUUID().toString()
            val userMessage = historyStore.messages(sessionId).firstOrNull {
                it.turnSequence == previous.sequence && it.role == MESSAGE_ROLE_USER &&
                    it.category == MESSAGE_CATEGORY_HISTORY
            } ?: run {
                snapshot.close()
                fail(UiIssue.InvalidInput)
            }
            var persistedTurn: TurnEntity? = null
            val updated = try {
                val result = repository.database.withTransaction {
                    val turn = repository.database.turnDao().get(sessionId, previous.sequence) ?: fail(UiIssue.InvalidInput)
                    val latest = repository.database.turnDao().latest(sessionId)
                    if (latest?.sequence != turn.sequence || !turn.retryable || turn.status == TURN_STATUS_RUNNING) {
                        fail(UiIssue.InvalidInput)
                    }
                    val deliveries = repository.database.replyDeliveryDao()
                    if (deliveries.hasVisibleOrPossibleEffectInTurn(sessionId, turn.sequence)) {
                        fail(UiIssue.InvalidInput)
                    }
                    val now = System.currentTimeMillis()
                    deliveries.cancelPendingForTurn(sessionId, turn.sequence, now)
                    deliveries.markSendingUnknownForTurn(sessionId, turn.sequence, now)
                    repository.database.retiredReplyDao().retireExecutions(
                        listOf(
                            RetiredReplyExecutionEntity(
                                sessionId = turn.sessionId,
                                executionId = turn.executionId,
                                attemptId = turn.attemptId,
                                turnSequence = turn.sequence,
                                retiredAtEpochMillis = now,
                            ),
                        ),
                    )
                    val retryTurn = turn.copy(
                        executionId = executionId,
                        attemptId = attemptId,
                        status = TURN_STATUS_RUNNING,
                        startedAt = maxOf(now + 1L, turn.startedAt + 1L),
                        finishedAt = null,
                        primaryServiceId = snapshot.primary.persistedServiceId,
                        primaryModelId = snapshot.primary.modelId,
                        visionServiceId = snapshot.vision?.persistedServiceId,
                        visionModelId = snapshot.vision?.modelId,
                        failureKind = null,
                        retryable = false,
                        successfulSilence = false,
                    )
                    repository.database.turnDao().update(retryTurn)
                    val localMessage = repository.database.messageDao().get(userMessage.id)
                    val main = repository.database.conversationDao().getMain()
                    val isLocalInput = (session.kind == SESSION_KIND_DEDICATED ||
                        sessionId == MAIN_SESSION_ID && session.kind == SESSION_KIND_MAIN &&
                        session.mainKey == MAIN_SESSION_ID && main != null && main.id == sessionId &&
                        main.kind == SESSION_KIND_MAIN && repository.database.conversationDao().countMain() == 1) &&
                        localMessage != null && localMessage.sessionId == sessionId && localMessage.turnSequence == turn.sequence &&
                        (localMessage.role == MESSAGE_ROLE_USER && localMessage.category == MESSAGE_CATEGORY_HISTORY ||
                            localMessage.role == "ANCHOR" && localMessage.category == "POSITION_ANCHOR") &&
                        userMessage.author == null && userMessage.scheduledTaskId == null &&
                        repository.database.platformRouteDao().getTurnRoute(sessionId, turn.sequence) == null
                    val initiator = if (isLocalInput) {
                        AgentTurnInitiator(MessageRoute(APP_CHANNEL_ID, sessionId, actorId = APP_USER_ID), userMessage.id)
                            .withHostScheduledTaskManagementOrigin(
                                ScheduledTaskManagementOrigin.APP_MAIN.takeIf { session.kind == SESSION_KIND_MAIN },
                            )
                    } else {
                        null
                    }
                    Triple(retryTurn, userMessage.id, initiator)
                }
                persistedTurn = result.first
                repository.reconcileRetiredReplyHistory(sessionId)
                historyStore.appendTurnState(sessionId, result.first.sequence, TURN_STATUS_RUNNING)
                result
            } catch (failure: Throwable) {
                persistedTurn?.let { markUnlaunchedTurnInterrupted(it) }
                snapshot.close()
                throw failure
            }
            launchExecution(session, updated.first, updated.second, snapshot, turnInitiator = updated.third)
        }
    }

    override suspend fun retryDelivery(messageId: String, deliveryId: String) {
        repository.initialize()
        val deliveries = repository.database.replyDeliveryDao()
        val current = deliveries.get(deliveryId) ?: fail(UiIssue.InvalidInput)
        if (current.messageId != messageId || current.status != ReplyDeliveryStatus.FAILED.name ||
            current.failureCode?.substringAfterLast('|') == "false"
        ) fail(UiIssue.InvalidInput)
        val sessionId = repository.database.replySubmissionDao().sessionForMessage(messageId)
            ?: fail(UiIssue.InvalidInput)
        requireWritableConversation(sessionId)
        val changed = sessionLock(sessionId).withLock {
            ensureNoActiveCompactionLocked(sessionId)
            deliveries.retryConfirmedFailure(
                messageId = messageId,
                deliveryId = deliveryId,
                now = System.currentTimeMillis(),
            )
        }
        if (changed != 1) fail(UiIssue.InvalidInput)
        drainPlatformOutbox()
    }

    override suspend fun skipAppGuide() {
        appGuidePreferences.skip()
    }

    override suspend fun setTimeAwarenessEnabled(enabled: Boolean) {
        timeAwarenessPreferences.setEnabled(enabled)
    }

    override suspend fun scheduledTasksSnapshot(
        sessionId: String,
        taskId: String?,
    ): ScheduledTaskSnapshotResult {
        awaitScheduledServiceReady()
        return scheduledTaskHost?.snapshotMain(sessionId, taskId)
            ?: ScheduledTaskSnapshotResult.Rejected(ScheduledTaskRejection.INACTIVE_INSTALLATION)
    }

    override fun scheduledTaskUiState(
        sessionId: String,
        taskId: String?,
    ): Flow<ScheduledTaskUiStateResult> = flow {
        try {
            awaitScheduledServiceReady()
            val host = scheduledTaskHost
            if (host == null) {
                emit(ScheduledTaskUiStateResult.Rejected(ScheduledTaskRejection.INACTIVE_INSTALLATION))
            } else {
                emitAll(host.observeMainUiState(sessionId, taskId))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emit(ScheduledTaskUiStateResult.Rejected(ScheduledTaskRejection.STORE_UNAVAILABLE))
        }
    }.flowOn(Dispatchers.IO)

    override fun scheduledTasksAvailable(sessionId: String): Flow<Boolean> = flow {
        awaitScheduledServiceReady()
        emitAll(
            combine(mainSession, pluginManagement) { main, state ->
                val mainIsUnique = repository.database.conversationDao().countMain() == 1
                mainIsUnique && main?.id == sessionId && sessionId == MAIN_SESSION_ID &&
                    state.restorationComplete && state.installed.any {
                        it.pluginId == SCHEDULED_TASKS_PLUGIN_ID && it.enabled &&
                            it.availability == com.elymbot.android.ui.PluginRuntimeAvailability.Active
                    }
            }.distinctUntilChanged(),
        )
    }.flowOn(Dispatchers.IO)

    override suspend fun skipScheduledTaskGuide(sessionId: String): ScheduledTaskUiStateResult {
        awaitScheduledServiceReady()
        return scheduledTaskHost?.skipFirstTaskGuideMain(sessionId)
            ?: ScheduledTaskUiStateResult.Rejected(ScheduledTaskRejection.INACTIVE_INSTALLATION)
    }

    override suspend fun requestScheduledTaskAction(
        sessionId: String,
        requestId: String,
        action: ScheduledTaskAction,
    ): ScheduledTaskActionResult {
        awaitScheduledServiceReady()
        val result = scheduledTaskHost?.requestMainAction(sessionId, requestId, action)
            ?: return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.INACTIVE_INSTALLATION)
        if (result is ScheduledTaskActionResult.RunQueued) enqueueScheduledTaskRuns(listOf(result.run))
        return result
    }

    override suspend fun confirmScheduledTaskAction(
        sessionId: String,
        confirmationId: String,
        initiatingExecutionId: String,
        approved: Boolean,
    ): ScheduledTaskActionResult {
        awaitScheduledServiceReady()
        val result = scheduledTaskHost?.confirmMainAction(
            sessionId = sessionId,
            confirmationId = confirmationId,
            initiatingExecutionId = initiatingExecutionId,
            approved = approved,
        ) ?: return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.INACTIVE_INSTALLATION)
        if (result is ScheduledTaskActionResult.RunQueued) enqueueScheduledTaskRuns(listOf(result.run))
        return result
    }

    override suspend fun refreshPluginDirectory() {
        appHostManagement?.refreshPluginDirectory()
    }

    override suspend fun installPlugin(reference: PluginReleaseReference): PluginManagementActionResult =
        appHostManagement?.installPlugin(reference)?.also { result ->
            if (reference.pluginId == QQ_PLATFORM_ID && result.changedPluginRuntime()) {
                clearQqObservedCandidates()
            }
            if (reference.pluginId == SCHEDULED_TASKS_PLUGIN_ID && result.changedPluginRuntime()) {
                refreshScheduledTasksAfterPluginRuntimeChange(SCHEDULED_TASKS_PLUGIN_ID)
            }
        } ?: PluginManagementActionResult.Rejected(PluginManagementFailure.TrustNotConfigured)

    override suspend fun enablePlugin(pluginId: String): PluginManagementActionResult =
        appHostManagement?.enablePlugin(pluginId)?.also { result ->
            if (pluginId == QQ_PLATFORM_ID && result.changedPluginRuntime()) clearQqObservedCandidates()
            if (pluginId == SCHEDULED_TASKS_PLUGIN_ID && result.changedPluginRuntime()) {
                refreshScheduledTasksAfterPluginRuntimeChange(pluginId)
            }
        } ?: PluginManagementActionResult.Rejected(PluginManagementFailure.RuntimeUnavailable)

    override suspend fun disablePlugin(pluginId: String): PluginManagementActionResult =
        appHostManagement?.disablePlugin(pluginId)?.also { result ->
            if (pluginId == QQ_PLATFORM_ID && result.changedPluginRuntime()) clearQqObservedCandidates()
            if (pluginId == SCHEDULED_TASKS_PLUGIN_ID && result.changedPluginRuntime()) {
                refreshScheduledTasksAfterPluginRuntimeChange(pluginId)
            }
        } ?: PluginManagementActionResult.Rejected(PluginManagementFailure.RuntimeUnavailable)

    override suspend fun uninstallPlugin(
        pluginId: String,
        deleteData: Boolean,
    ): PluginManagementActionResult = appHostManagement?.uninstallPlugin(pluginId, deleteData)?.also { result ->
        if (pluginId == QQ_PLATFORM_ID && result.changedPluginRuntime()) clearQqObservedCandidates()
        if (pluginId == SCHEDULED_TASKS_PLUGIN_ID && result.changedPluginRuntime()) {
            refreshScheduledTasksAfterPluginRuntimeChange(pluginId)
        }
    } ?: PluginManagementActionResult.Rejected(PluginManagementFailure.RuntimeUnavailable)

    private suspend fun clearQqObservedCandidates() {
        repository.database.qqObservedCandidateDao().deleteForPlugin(QQ_PLATFORM_ID)
    }

    override suspend fun checkForAppUpdate(forceRefresh: Boolean) {
        appHostManagement?.checkForAppUpdate(forceRefresh)
    }

    override fun canRequestAppUpdateInstall(): Boolean = appHostManagement?.canRequestAppUpdateInstall() ?: false

    override fun appUpdatePermissionSettingsIntent(): android.content.Intent =
        appHostManagement?.appUpdatePermissionSettingsIntent()
            ?: android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)

    override suspend fun prepareAppUpdateInstall(offerId: String): AppUpdateInstallResult =
        appHostManagement?.prepareAppUpdateInstall(offerId)
            ?: AppUpdateInstallResult.Rejected(AppUpdateInstallFailure.OfferExpired)

    override suspend fun finishAppUpdateInstall(ticketId: String) {
        appHostManagement?.finishAppUpdateInstall(ticketId)
    }

    override suspend fun setSelectedLaunchPlatformIds(
        sessionId: String,
        pluginIds: Set<String>,
    ): PlatformUiActionResult {
        if (!isAuthorizedMainSession(sessionId)) {
            return PlatformUiActionResult.Rejected(PlatformUiFailure.UnauthorizedSession)
        }
        awaitScheduledServiceReady()
        val currentPlatforms = installedPlatformPluginIds(pluginManagement.first())
        if (!currentPlatforms.containsAll(pluginIds)) {
            return PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
        }
        repository.database.platformLaunchSelectionDao().replace(
            PlatformLaunchSelectionEntity(pluginIds = pluginIds.encodePluginIdSet()),
        )
        signalPlatformChanged()
        return PlatformUiActionResult.Completed
    }

    override suspend fun startSelectedPlatforms(sessionId: String): PlatformBatchActionResult =
        actOnSelectedPlatforms(sessionId, PlatformBatchAction.Start)

    override suspend fun stopSelectedPlatforms(sessionId: String): PlatformBatchActionResult =
        actOnSelectedPlatforms(sessionId, PlatformBatchAction.Stop)

    private suspend fun actOnSelectedPlatforms(
        sessionId: String,
        action: PlatformBatchAction,
    ): PlatformBatchActionResult {
        if (!isAuthorizedMainSession(sessionId)) {
            return PlatformBatchActionResult(
                action,
                listOf(PlatformBatchActionOutcome.Failed(null, PlatformUiFailure.UnauthorizedSession)),
            )
        }
        awaitScheduledServiceReady()
        val currentPlatforms = installedPlatformPluginIds(pluginManagement.first())
        val selected = selectedLaunchPlatformIds.first().intersect(currentPlatforms)
        return runPlatformBatchActions(
            action = action,
            availablePluginIds = currentPlatforms,
            selectedPluginIds = selected,
        ) { pluginId ->
            when (action) {
                PlatformBatchAction.Start -> startPlatform(sessionId, pluginId)
                PlatformBatchAction.Stop -> stopPlatform(sessionId, pluginId)
            }
        }
    }

    override fun platformConnections(sessionId: String): Flow<PlatformConnectionsState> = flow {
        awaitScheduledServiceReady()
        repository.initialize()
        val ownerBindings = repository.database.platformRouteDao().observeOwnerBinding(QQ_PLATFORM_ID)
            .map { binding -> binding?.takeIf(PlatformOwnerBindingEntity::ownerBound) }
        emitAll(
            combine(pluginManagement, platformChangeVersion, ownerBindings) { state, _, binding -> state to binding }
                .flatMapLatest { (state, binding) ->
                    if (!isAuthorizedMainSession(sessionId)) {
                        flowOf(PlatformConnectionsState(authorized = false, restorationComplete = state.restorationComplete))
                    } else {
                        observePlatformRuntimeProjection(state, binding).map { snapshot ->
                            PlatformConnectionsState(
                                authorized = true,
                                restorationComplete = snapshot.restorationComplete,
                                connections = snapshot.connections,
                            )
                        }
                    }
                },
        )
    }.flowOn(Dispatchers.IO)

    /** Process-owned platform lifecycle facts for service and diagnostic observers. */
    internal fun observePlatformRuntime(): Flow<PlatformRuntimeObservationSnapshot> = flow {
        awaitScheduledServiceReady()
        repository.initialize()
        emitAll(
            combine(pluginManagement, platformChangeVersion) { state, _ -> state }
                .flatMapLatest { state ->
                    observePlatformRuntimeProjection(state, ownerBinding = null)
                },
        )
    }.flowOn(Dispatchers.IO)

    private suspend fun observePlatformRuntimeProjection(
        state: PluginManagementState,
        ownerBinding: PlatformOwnerBindingEntity?,
    ): Flow<PlatformRuntimeObservationSnapshot> {
        val installed = state.installed.associateBy { it.pluginId }
        val statuses = pluginRuntimeManager?.statusSnapshot().orEmpty().associateBy { it.pluginId }
        val projections = buildList<PlatformConnectionProjection> {
            for (pluginId in platformConnectionPluginIds(state).sorted()) {
                val plugin = installed[pluginId]
                val status = statuses[pluginId]
                val identity = status?.takeIf {
                    it.enabled && it.availability == PluginInstanceAvailability.ACTIVE
                }?.installationIdentity
                val runtimeState = identity?.let { activePlatformState(it) }
                val availability = when {
                    plugin == null -> PlatformAvailability.NotInstalled
                    !plugin.enabled -> PlatformAvailability.Disabled
                    !state.restorationComplete -> PlatformAvailability.Restoring
                    plugin.availability == com.elymbot.android.ui.PluginRuntimeAvailability.Active &&
                        runtimeState != null -> PlatformAvailability.Active
                    else -> PlatformAvailability.Unavailable
                }
                val ownerUi = if (pluginId == QQ_PLATFORM_ID) {
                    ownerBinding?.let { owner ->
                        owner.toQqOwnerBinding(
                            active = identity != null && owner.installationInstanceId == identity.instanceId,
                        )
                    }
                } else {
                    null
                }
                add(
                    PlatformConnectionProjection(
                        pluginId = pluginId,
                        enabled = plugin?.enabled == true,
                        availability = availability,
                        runtime = runtimeState ?: flowOf(PlatformRuntimeState(PlatformRuntimePhase.STOPPED)),
                        ownerBinding = ownerUi,
                    ),
                )
            }
        }
        val runtimeFlows = projections.map(PlatformConnectionProjection::runtime)
        val runtimeUpdates = if (runtimeFlows.isEmpty()) {
            flowOf(emptyList())
        } else {
            combine(runtimeFlows) { runtimes -> runtimes.toList() }
        }
        return runtimeUpdates.map { runtimes ->
            PlatformRuntimeObservationSnapshot(
                restorationComplete = state.restorationComplete,
                connections = projections.mapIndexed { index, projection ->
                    PlatformConnectionState(
                        pluginId = projection.pluginId,
                        enabled = projection.enabled,
                        availability = projection.availability,
                        runtime = runtimes[index],
                        ownerBinding = projection.ownerBinding,
                    )
                },
            )
        }
    }

    override fun qqPlatformSettings(sessionId: String): Flow<QqPlatformSettingsUiState> = flow {
        awaitScheduledServiceReady()
        repository.initialize()
        val ownerBindings = repository.database.platformRouteDao().observeOwnerBinding(QQ_PLATFORM_ID)
            .map { binding -> binding?.takeIf(PlatformOwnerBindingEntity::ownerBound) }
        emitAll(
            combine(pluginManagement, platformChangeVersion, ownerBindings) { state, _, binding -> state to binding }
                .flatMapLatest { (state, binding) ->
                    if (!isAuthorizedMainSession(sessionId)) {
                        flowOf(QqPlatformSettingsUiState())
                    } else {
                        val status = pluginRuntimeManager?.statusSnapshot()?.singleOrNull { it.pluginId == QQ_PLATFORM_ID }
                        val identity = status?.takeIf {
                            it.enabled && it.availability == PluginInstanceAvailability.ACTIVE
                        }?.installationIdentity
                        val settingsFlows = if (identity == null) null else activeQqSettings(identity)
                        if (identity == null || settingsFlows == null) {
                            flowOf(
                                QqPlatformSettingsUiState(
                                    available = false,
                                    ownerBinding = binding?.toQqOwnerBinding(active = false),
                                ),
                            )
                        } else {
                            val (settings, commandSettings, autoLoginSettings) = settingsFlows
                            projectQqPlatformSettings(
                                identity = identity,
                                available = state.restorationComplete,
                                ownerBinding = binding?.toQqOwnerBinding(
                                    active = binding.installationInstanceId == identity.instanceId,
                                ),
                                settings = settings,
                                commands = commandSettings ?: flowOf(null),
                                autoLogin = autoLoginSettings ?: flowOf(null),
                            )
                        }
                    }
                },
        )
    }.flowOn(Dispatchers.IO)

    override suspend fun listQqFriends(sessionId: String): QqDirectoryResult =
        queryObservedQqCandidates(sessionId, QQ_CANDIDATE_PRIVATE)

    override suspend fun listQqGroups(sessionId: String): QqDirectoryResult =
        queryObservedQqCandidates(sessionId, QQ_CANDIDATE_GROUP)

    override suspend fun listQqGroupMembers(sessionId: String, groupId: String): QqDirectoryResult =
        queryObservedQqCandidates(sessionId, QQ_CANDIDATE_GROUP_MEMBER, groupId.trim())

    private suspend fun queryObservedQqCandidates(
        sessionId: String,
        candidateKind: String,
        scopeId: String = EMPTY_QQ_CANDIDATE_SCOPE,
    ): QqDirectoryResult {
        if (!isAuthorizedMainSession(sessionId)) {
            return QqDirectoryResult.Failed(QqDirectoryFailure.NOT_CONNECTED)
        }
        val identity = activePlatformIdentity(QQ_PLATFORM_ID)
            ?: return QqDirectoryResult.Failed(QqDirectoryFailure.NOT_CONNECTED)
        val manager = pluginRuntimeManager
            ?: return QqDirectoryResult.Failed(QqDirectoryFailure.NOT_CONNECTED)
        return manager.withActivePluginHandle(
            pluginId = QQ_PLATFORM_ID,
            installationIdentity = identity,
            handleType = PlatformPluginHandle::class.java,
        ) { platform ->
            if (!isAuthorizedMainSession(sessionId)) {
                return@withActivePluginHandle QqDirectoryResult.Failed(QqDirectoryFailure.NOT_CONNECTED)
            }
            if (platform.platformId != QQ_PLATFORM_ID) {
                return@withActivePluginHandle QqDirectoryResult.Failed(QqDirectoryFailure.NOT_CONNECTED)
            }
            val initialState = platform.state.value
            val accountId = initialState.accountId?.trim()?.takeIf(String::isNotEmpty)
            if (accountId == null || !isCurrentQqObservedCandidateScope(
                    identity = identity,
                    expectedPluginId = QQ_PLATFORM_ID,
                    installationIsActive = manager.isActive(identity),
                    runtimePlatformId = platform.platformId,
                    runtimeState = initialState,
                    accountId = accountId,
                )
            ) {
                return@withActivePluginHandle QqDirectoryResult.Failed(QqDirectoryFailure.NOT_CONNECTED)
            }
            try {
                val rows = repository.database.qqObservedCandidateDao().observed(
                    pluginId = QQ_PLATFORM_ID,
                    channelId = QQ_PLATFORM_ID,
                    accountId = accountId,
                    installationInstanceId = identity.instanceId,
                    candidateKind = candidateKind,
                    scopeId = scopeId,
                )
                val currentState = platform.state.value
                if (!isAuthorizedMainSession(sessionId) ||
                    !isCurrentQqObservedCandidateScope(
                        identity = identity,
                        expectedPluginId = QQ_PLATFORM_ID,
                        installationIsActive = manager.isActive(identity),
                        runtimePlatformId = platform.platformId,
                        runtimeState = currentState,
                        accountId = accountId,
                    )
                ) {
                    QqDirectoryResult.Failed(QqDirectoryFailure.NOT_CONNECTED)
                } else {
                    QqDirectoryResult.Available(rows.map { QqDirectoryEntry(it.candidateId, it.displayName) })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                QqDirectoryResult.Failed(QqDirectoryFailure.QUERY_FAILED)
            }
        } ?: QqDirectoryResult.Failed(QqDirectoryFailure.NOT_CONNECTED)
    }

    override suspend fun startPlatform(sessionId: String, pluginId: String): PlatformUiActionResult {
        if (!isAuthorizedMainSession(sessionId)) return PlatformUiActionResult.Rejected(PlatformUiFailure.UnauthorizedSession)
        awaitScheduledServiceReady()
        val result = startActivePlatform(pluginId)
        if (result != PlatformUiActionResult.Completed) return result
        signalPlatformChanged()
        drainAllPlatformInboundQueues()
        drainPlatformOutbox()
        return PlatformUiActionResult.Completed
    }

    override suspend fun stopPlatform(sessionId: String, pluginId: String): PlatformUiActionResult {
        if (!isAuthorizedMainSession(sessionId)) return PlatformUiActionResult.Rejected(PlatformUiFailure.UnauthorizedSession)
        awaitScheduledServiceReady()
        return try {
            val stopped = platformOperationLocks.computeIfAbsent(pluginId) { Mutex() }.withLock {
                withContext(NonCancellable) {
                    val saved = savePlatformRunIntent(pluginId, null)
                    val handled = withActivePlatformHandle(pluginId) { handle ->
                        if (handle.state.value.phase != PlatformRuntimePhase.STOPPED) handle.stop()
                        true
                    }
                    signalPlatformChanged()
                    if (!saved) false else handled
                }
            } ?: return PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
            if (!stopped) return PlatformUiActionResult.Rejected(PlatformUiFailure.RuntimeFailure)
            signalPlatformChanged()
            PlatformUiActionResult.Completed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            signalPlatformChanged()
            PlatformUiActionResult.Rejected(PlatformUiFailure.RuntimeFailure)
        }
    }

    override suspend fun refreshPlatformLogin(sessionId: String, pluginId: String): PlatformUiActionResult =
        platformAction(sessionId, pluginId) { it.refreshLogin() }

    override suspend fun reconnectPlatform(sessionId: String, pluginId: String): PlatformUiActionResult {
        awaitScheduledServiceReady()
        val result = platformAction(sessionId, pluginId, markRunning = true) { it.reconnect() }
        if (result == PlatformUiActionResult.Completed) {
            signalPlatformChanged()
            drainPlatformOutbox()
        }
        return result
    }

    override suspend fun logoutPlatform(sessionId: String, pluginId: String): PlatformUiActionResult =
        platformAction(sessionId, pluginId) { it.logout() }

    override suspend fun bindQqOwnerPrivate(
        sessionId: String,
        accountId: String,
        userId: String,
    ): PlatformUiActionResult {
        if (!isAuthorizedMainSession(sessionId)) return PlatformUiActionResult.Rejected(PlatformUiFailure.UnauthorizedSession)
        val normalizedAccount = accountId.trim()
        val normalizedUser = userId.trim()
        if (normalizedAccount.isEmpty() || normalizedUser.isEmpty() || normalizedUser.any(Char::isWhitespace)) {
            return PlatformUiActionResult.Rejected(PlatformUiFailure.InvalidBinding)
        }
        val manager = pluginRuntimeManager ?: return PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
        val identity = activePlatformIdentity(QQ_PLATFORM_ID)
            ?: return PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
        val saved = manager.withActivePluginHandle(
            pluginId = QQ_PLATFORM_ID,
            installationIdentity = identity,
            handleType = PlatformPluginHandle::class.java,
        ) { handle ->
            if (handle.platformId != QQ_PLATFORM_ID) return@withActivePluginHandle false
            val settings = handle as? QqPlatformSettingsHandle ?: return@withActivePluginHandle false
            if (handle.state.value.accountId != normalizedAccount) return@withActivePluginHandle false
            persistOwnerBinding(identity, normalizedAccount, normalizedUser, settings)
        } ?: false
        if (!saved) return PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
        signalPlatformChanged()
        return PlatformUiActionResult.Completed
    }

    override suspend fun unbindQqOwnerPrivate(sessionId: String): PlatformUiActionResult {
        if (!isAuthorizedMainSession(sessionId)) return PlatformUiActionResult.Rejected(PlatformUiFailure.UnauthorizedSession)
        val binding = repository.database.platformRouteDao().getOwnerBinding(QQ_PLATFORM_ID)
            ?.takeIf(PlatformOwnerBindingEntity::ownerBound)
            ?: return PlatformUiActionResult.Rejected(PlatformUiFailure.InvalidBinding)
        val manager = pluginRuntimeManager ?: return PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
        val currentIdentity = activePlatformIdentity(QQ_PLATFORM_ID)
        if (currentIdentity != null) {
            val unbound = manager.withActivePluginHandle(
                pluginId = QQ_PLATFORM_ID,
                installationIdentity = currentIdentity,
                handleType = PlatformPluginHandle::class.java,
            ) { handle ->
                val settings = handle as? QqPlatformSettingsHandle
                if (settings == null || handle.platformId != QQ_PLATFORM_ID) return@withActivePluginHandle false
                val liveBinding = repository.database.platformRouteDao().getOwnerBinding(QQ_PLATFORM_ID)
                    ?: return@withActivePluginHandle false
                if (liveBinding != binding) return@withActivePluginHandle false
                if (binding.autoGrantedPrivatePermission) {
                    if (!removeAutomaticOwnerGrant(binding, settings)) {
                        return@withActivePluginHandle false
                    }
                }
                repository.database.withTransaction {
                    repository.database.platformRouteDao().deleteOwnerBinding(QQ_PLATFORM_ID)
                }
                true
            } ?: false
            if (!unbound) return PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
        } else if (binding.autoGrantedPrivatePermission) {
            repository.database.platformRouteDao().markOwnerUnbound(
                QQ_PLATFORM_ID,
                autoGrantedPrivatePermission = true,
                now = System.currentTimeMillis(),
            )
        } else {
            repository.database.platformRouteDao().deleteOwnerBinding(QQ_PLATFORM_ID)
        }
        signalPlatformChanged()
        platformDeliveryWake.update { it + 1L }
        return PlatformUiActionResult.Completed
    }

    internal suspend fun persistOwnerBinding(
        identity: ToolInstallationIdentity,
        accountId: String,
        userId: String,
        settingsHandle: QqPlatformSettingsHandle,
    ): Boolean {
        val routes = repository.database.platformRouteDao()
        val previous = routes.getOwnerBinding(QQ_PLATFORM_ID)
        val sameBinding = previous?.ownerBound == true &&
            previous.installationInstanceId == identity.instanceId && previous.accountId == accountId &&
            previous.actorId == userId
        var current = settingsHandle.settings.value
        if (previous != null && !sameBinding) {
            if (previous.autoGrantedPrivatePermission && !removeAutomaticOwnerGrant(previous, settingsHandle)) {
                return false
            }
            routes.deleteOwnerBinding(QQ_PLATFORM_ID)
            current = settingsHandle.settings.value
        }

        val alreadyExplicitlyAllowed = userId in current.settings.allowedPrivateUserIds ||
            userId in current.settings.allowedUserIds
        val autoGrant = when {
            sameBinding -> previous?.autoGrantedPrivatePermission == true
            else -> !alreadyExplicitlyAllowed
        }
        val nextAllowedPrivate = current.settings.allowedPrivateUserIds + userId
        val nextSettings = if (autoGrant) {
            current.settings.copy(allowedPrivateUserIds = nextAllowedPrivate)
        } else {
            current.settings
        }
        val now = System.currentTimeMillis()
        val pendingBinding = PlatformOwnerBindingEntity(
            pluginId = QQ_PLATFORM_ID,
            installationInstanceId = identity.instanceId,
            channelId = QQ_PLATFORM_ID,
            accountId = accountId,
            conversationId = "private:$userId",
            actorId = userId,
            ownerBound = false,
            autoGrantedPrivatePermission = autoGrant,
            updatedAtEpochMillis = now,
        )
        repository.database.withTransaction { routes.upsertOwnerBinding(pendingBinding) }

        try {
            if (nextSettings != current.settings) {
                when (val result = settingsHandle.updateSettings(current.revision, nextSettings)) {
                    is QqPlatformSettingsUpdateResult.Saved -> Unit
                    else -> {
                        routes.deleteOwnerBinding(QQ_PLATFORM_ID)
                        return false
                    }
                }
            }
            repository.database.withTransaction {
                routes.upsertOwnerBinding(
                    pendingBinding.copy(ownerBound = true, updatedAtEpochMillis = System.currentTimeMillis()),
                )
            }
            return true
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                compensateOwnerBindingSettings(settingsHandle, current.settings, pendingBinding)
            }
            throw cancelled
        } catch (_: Exception) {
            withContext(NonCancellable) {
                compensateOwnerBindingSettings(settingsHandle, current.settings, pendingBinding)
            }
            return false
        }
    }

    internal suspend fun compensateOwnerBindingSettings(
        settingsHandle: QqPlatformSettingsHandle,
        originalSettings: QqPlatformSettings,
        pendingBinding: PlatformOwnerBindingEntity,
    ) {
        val ownerAlreadyExplicit = pendingBinding.actorId in originalSettings.allowedPrivateUserIds ||
            pendingBinding.actorId in originalSettings.allowedUserIds
        var safeToRemovePending = !pendingBinding.autoGrantedPrivatePermission || ownerAlreadyExplicit
        if (!safeToRemovePending) {
            var live = settingsHandle.settings.value
            var attempts = 0
            while (attempts < OWNER_GRANT_COMPENSATION_ATTEMPTS) {
                if (pendingBinding.actorId !in live.settings.allowedPrivateUserIds) {
                    safeToRemovePending = true
                    break
                }
                val result = try {
                    settingsHandle.updateSettings(
                        live.revision,
                        live.settings.copy(
                            allowedPrivateUserIds = live.settings.allowedPrivateUserIds - pendingBinding.actorId,
                        ),
                    )
                } catch (_: Exception) {
                    break
                }
                when (result) {
                    is QqPlatformSettingsUpdateResult.Saved -> {
                        safeToRemovePending = pendingBinding.actorId !in result.snapshot.settings.allowedPrivateUserIds
                        break
                    }
                    is QqPlatformSettingsUpdateResult.Conflict -> live = result.current
                    is QqPlatformSettingsUpdateResult.Rejected -> break
                }
                attempts += 1
            }
            if (!safeToRemovePending) {
                safeToRemovePending = pendingBinding.actorId !in settingsHandle.settings.value.settings.allowedPrivateUserIds
            }
        }
        if (safeToRemovePending) {
            repository.database.withTransaction {
                val current = repository.database.platformRouteDao().getOwnerBinding(QQ_PLATFORM_ID)
                if (current?.ownerBound == false && current.installationInstanceId == pendingBinding.installationInstanceId &&
                    current.actorId == pendingBinding.actorId
                ) {
                    repository.database.platformRouteDao().deleteOwnerBinding(QQ_PLATFORM_ID)
                }
            }
        }
    }

    private suspend fun removeAutomaticOwnerGrant(
        binding: PlatformOwnerBindingEntity,
        settingsHandle: QqPlatformSettingsHandle,
    ): Boolean {
        if (!binding.autoGrantedPrivatePermission) return true
        val current = settingsHandle.settings.value
        if (binding.actorId !in current.settings.allowedPrivateUserIds) return true
        val result = settingsHandle.updateSettings(
            current.revision,
            current.settings.copy(allowedPrivateUserIds = current.settings.allowedPrivateUserIds - binding.actorId),
        )
        return result is QqPlatformSettingsUpdateResult.Saved
    }

    override suspend fun updateQqPlatformSettings(
        sessionId: String,
        expectedRevision: Long,
        settings: QqPlatformSettings,
    ): QqPlatformSettingsUiResult {
        if (!isAuthorizedMainSession(sessionId)) {
            return QqPlatformSettingsUiResult.Rejected(PlatformUiFailure.UnauthorizedSession)
        }
        val identity = activePlatformIdentity(QQ_PLATFORM_ID)
            ?: return QqPlatformSettingsUiResult.Rejected(PlatformUiFailure.PluginUnavailable)
        val result = pluginRuntimeManager?.withActivePluginHandle(
            pluginId = QQ_PLATFORM_ID,
            installationIdentity = identity,
            handleType = QqPlatformSettingsHandle::class.java,
        ) { handle -> handle.updateSettings(expectedRevision, settings) }
            ?: return QqPlatformSettingsUiResult.Rejected(PlatformUiFailure.PluginUnavailable)
        if (result is QqPlatformSettingsUpdateResult.Saved) {
            val owner = repository.database.platformRouteDao().getOwnerBinding(QQ_PLATFORM_ID)
            if (owner?.ownerBound == true && owner.autoGrantedPrivatePermission &&
                owner.actorId !in result.snapshot.settings.allowedPrivateUserIds &&
                owner.actorId !in result.snapshot.settings.allowedUserIds
            ) {
                repository.database.platformRouteDao().markOwnerUnbound(
                    QQ_PLATFORM_ID,
                    autoGrantedPrivatePermission = false,
                    now = System.currentTimeMillis(),
                )
            }
        }
        signalPlatformChanged()
        return when (result) {
            is QqPlatformSettingsUpdateResult.Saved -> QqPlatformSettingsUiResult.Saved(result.snapshot)
            is QqPlatformSettingsUpdateResult.Conflict -> QqPlatformSettingsUiResult.Conflict(result.current)
            is QqPlatformSettingsUpdateResult.Rejected -> QqPlatformSettingsUiResult.Rejected(
                reason = when (result.reason) {
                    QqPlatformSettingsRejection.INVALID_SETTINGS,
                    QqPlatformSettingsRejection.INVALID_KEYWORD_PATTERN,
                    QqPlatformSettingsRejection.INVALID_COMMAND_ALIAS,
                    QqPlatformSettingsRejection.INVALID_RATE_LIMIT -> PlatformUiFailure.InvalidBinding
                    QqPlatformSettingsRejection.STORE_UNAVAILABLE -> PlatformUiFailure.SettingsUnavailable
                },
                rejection = result.reason,
            )
        }
    }

    override suspend fun updateQqPlatformCommandSettings(
        sessionId: String,
        expectedInstallation: ToolInstallationIdentity,
        expectedRevision: Long,
        settings: QqPlatformCommandSettings,
    ): PlatformUiActionResult {
        if (!isAuthorizedMainSession(sessionId)) {
            return PlatformUiActionResult.Rejected(PlatformUiFailure.UnauthorizedSession)
        }
        return pluginRuntimeManager?.withActivePluginHandle(
            pluginId = QQ_PLATFORM_ID,
            installationIdentity = expectedInstallation,
            handleType = QqPlatformCommandSettingsHandle::class.java,
        ) { handle ->
            if (!isAuthorizedMainSession(sessionId)) {
                return@withActivePluginHandle PlatformUiActionResult.Rejected(PlatformUiFailure.UnauthorizedSession)
            }
            when (handle.updateCommandSettings(expectedRevision, settings)) {
                is QqPlatformCommandSettingsUpdateResult.Saved -> PlatformUiActionResult.Completed
                is QqPlatformCommandSettingsUpdateResult.Conflict ->
                    PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
                QqPlatformCommandSettingsUpdateResult.Rejected ->
                    PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
            }
        } ?: PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
    }

    override suspend fun updateQqAutoLoginSettings(
        sessionId: String,
        expectedInstallation: ToolInstallationIdentity,
        expectedRevision: Long,
        enabled: Boolean,
    ): PlatformUiActionResult {
        if (!isAuthorizedMainSession(sessionId)) {
            return PlatformUiActionResult.Rejected(PlatformUiFailure.UnauthorizedSession)
        }
        val result = pluginRuntimeManager?.withActivePluginHandle(
            pluginId = QQ_PLATFORM_ID,
            installationIdentity = expectedInstallation,
            handleType = QqAutoLoginSettingsHandle::class.java,
        ) { handle ->
            if (!isAuthorizedMainSession(sessionId)) {
                return@withActivePluginHandle PlatformUiActionResult.Rejected(PlatformUiFailure.UnauthorizedSession)
            }
            handle.updateAutoLogin(enabled, expectedRevision).toPlatformUiActionResult()
        } ?: return PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
        signalPlatformChanged()
        return result
    }

    internal suspend fun processScheduledTaskWake(): Boolean {
        awaitScheduledServiceReady()
        val host = scheduledTaskHost ?: return false
        return when (val collection = host.collectPendingRuns(fromWorker = true)) {
            ScheduledRunCollection.Deferred -> false
            is ScheduledRunCollection.Ready -> {
                flushPendingScheduledTaskReceipts()
                enqueueScheduledTaskRuns(collection.requests)
                true
            }
        }
    }

    /** Rebinds the OS wake and replays plugin-owned queued work after task-plugin activation changes. */
    internal suspend fun refreshScheduledTasksAfterPluginRuntimeChange(pluginId: String) {
        if (pluginId != SCHEDULED_TASKS_PLUGIN_ID) return
        awaitScheduledServiceReady()
        val host = scheduledTaskHost ?: return
        host.refreshSchedule()
        when (val collection = host.collectPendingRuns()) {
            ScheduledRunCollection.Deferred -> Unit
            is ScheduledRunCollection.Ready -> {
                flushPendingScheduledTaskReceipts()
                enqueueScheduledTaskRuns(collection.requests)
            }
        }
        drainScheduledTaskRuns()
    }

    private suspend fun enqueueScheduledTaskRuns(requests: List<ScheduledTaskRunRequest>) {
        if (requests.isEmpty()) {
            drainScheduledTaskRuns()
            return
        }
        repository.database.withTransaction {
            val dao = repository.database.scheduledTaskRunInboxDao()
            for (request in requests) {
                require(request.taskId.isNotBlank() && request.runId.isNotBlank())
                require(request.installationIdentity.pluginId == SCHEDULED_TASKS_PLUGIN_ID)
                val item = request.toInboxEntity(System.currentTimeMillis())
                val inserted = dao.insertIfAbsent(item)
                if (inserted == -1L) {
                    val existing = dao.get(request.runId) ?: error("Scheduled run disappeared")
                    val contentMatches = existing.title.isEmpty() && existing.prompt.isEmpty() ||
                        existing.title == request.title && existing.prompt == request.prompt
                    check(
                        existing.taskId == request.taskId && existing.occurrenceId == request.occurrenceId &&
                            existing.scheduleRevision == request.scheduleRevision &&
                            existing.installationPluginId == request.installationIdentity.pluginId &&
                            existing.installationInstanceId == request.installationIdentity.instanceId &&
                            existing.origin == request.origin.name && contentMatches,
                    ) { "Scheduled run identity conflicts with a persisted inbox row" }
                }
            }
        }
        drainScheduledTaskRuns()
    }

    private suspend fun recoverScheduledTaskRuns() {
        if (scheduledTaskHost == null) return
        repository.database.withTransaction {
            val dao = repository.database.scheduledTaskRunInboxDao()
            val now = System.currentTimeMillis()
            for (item in dao.running()) {
                val slot = item.sessionId?.let { repository.continuationStore.summary(it) }
                if (slot != null && slot.executionKey.turnSequence == item.turnSequence) continue
                dao.finish(
                    runId = item.runId,
                    status = SCHEDULED_RUN_STATUS_FAILED,
                    failureKind = ScheduledTaskRunFailureKind.UNKNOWN.name,
                    receiptPending = true,
                    now = now,
                )
            }
            for (item in dao.claimPending().filter { it.status == SCHEDULED_RUN_STATUS_CLAIMING }) {
                dao.finishBeforeStart(
                    runId = item.runId,
                    status = SCHEDULED_RUN_STATUS_FAILED,
                    failureKind = ScheduledTaskRunFailureKind.UNKNOWN.name,
                    receiptPending = true,
                    now = now,
                )
            }
        }
        flushPendingScheduledTaskReceipts()
    }

    private suspend fun startEnabledPlatformsIfRequested() {
        awaitScheduledServiceReady()
        platformIdsToRestore(platformRuntimePreferences.all)
            .forEach { startActivePlatform(it, restoring = true) }
    }

    private suspend fun startActivePlatform(pluginId: String, restoring: Boolean = false): PlatformUiActionResult {
        var failure = PlatformUiFailure.PluginUnavailable
        val started = platformOperationLocks.computeIfAbsent(pluginId) { Mutex() }.withPlatformStart(
            restoring = restoring,
            isRunRequested = { !platformRuntimePreferences.getBoolean(platformStoppedKey(pluginId), true) },
            start = start@{
                val manager = pluginRuntimeManager ?: return@start false
                val identity = activePlatformIdentity(pluginId) ?: return@start false
                if (restoring &&
                    platformRuntimePreferences.getString(platformInstallationKey(pluginId), null) != identity.instanceId
                ) return@start false
                var runtimeState: StateFlow<PlatformRuntimeState>? = null
                var startedHere = false
                var saveAttempted = false
                val hadRunIntent = !platformRuntimePreferences.getBoolean(platformStoppedKey(pluginId), true) &&
                    platformRuntimePreferences.getString(platformInstallationKey(pluginId), null) == identity.instanceId
                try {
                    val started = manager.withActivePluginHandle(
                        pluginId = pluginId,
                        installationIdentity = identity,
                        handleType = PlatformPluginHandle::class.java,
                    ) { handle ->
                        if (handle.platformId.isBlank()) return@withActivePluginHandle false
                        failure = PlatformUiFailure.RuntimeFailure
                        if (pluginId == QQ_PLATFORM_ID) {
                            if (handle.platformId != QQ_PLATFORM_ID) return@withActivePluginHandle false
                            val settings = handle as? QqPlatformSettingsHandle
                                ?: return@withActivePluginHandle false
                            if (!reconcileOwnerBinding(identity, handle.state.value.accountId, settings)) {
                                return@withActivePluginHandle false
                            }
                        }
                        runtimeState = handle.state
                        failure = PlatformUiFailure.RuntimeFailure
                        if (handle.state.value.phase !in PLATFORM_START_IN_PROGRESS_PHASES) {
                            handle.start(
                                runtimeHost = AppPlatformRuntimeHost(
                                    identity,
                                    manager,
                                    prootGuestLauncher,
                                    networkRecoveryContext = appContext,
                                ),
                                inboundSink = HostPlatformInboundSink(identity, handle.platformId, handle.state),
                            )
                            startedHere = true
                        }
                        true
                    } ?: false
                    if (started) {
                        saveAttempted = true
                        if (!savePlatformRunIntent(pluginId, identity)) {
                            withContext(NonCancellable) {
                                savePlatformRunIntent(pluginId, identity.takeIf { hadRunIntent })
                                if (startedHere) {
                                    try {
                                        manager.withActivePluginHandle(
                                            pluginId = pluginId,
                                            installationIdentity = identity,
                                            handleType = PlatformPluginHandle::class.java,
                                        ) { handle -> handle.stop() }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        // Keep observing the actual runtime if rollback could not stop it.
                                    }
                                }
                            }
                            return@start false
                        }
                    }
                    started
                } catch (cancelled: CancellationException) {
                    if (startedHere || saveAttempted) {
                        withContext(NonCancellable) {
                            if (saveAttempted) savePlatformRunIntent(pluginId, identity.takeIf { hadRunIntent })
                            if (startedHere) {
                                try {
                                    manager.withActivePluginHandle(
                                        pluginId = pluginId,
                                        installationIdentity = identity,
                                        handleType = PlatformPluginHandle::class.java,
                                    ) { handle -> handle.stop() }
                                } catch (_: Exception) {
                                    // The state observer continues to report the actual runtime.
                                }
                            }
                        }
                    }
                    throw cancelled
                } catch (_: Exception) {
                    failure = PlatformUiFailure.RuntimeFailure
                    false
                } finally {
                    runtimeState?.let { observePlatformAccount(identity, it) }
                    signalPlatformChanged()
                }
            },
        )
        return if (started) PlatformUiActionResult.Completed else PlatformUiActionResult.Rejected(failure)
    }

    internal fun observePlatformAccount(identity: ToolInstallationIdentity, state: StateFlow<PlatformRuntimeState>) {
        val watcher = scope.launch {
            state.map { it.accountId }.distinctUntilChanged().collect { observedAccountId ->
                val accountId = observedAccountId ?: return@collect
                if (!isInboundPlatformInstanceActive(identity)) {
                    return@collect
                }
                withActiveInboundPlatformHandle(identity) { handle ->
                    (handle as? QqPlatformSettingsHandle)?.let { reconcileOwnerBinding(identity, accountId, it) }
                }
                signalPlatformChanged()
                platformDeliveryWake.update { it + 1L }
                scope.launch { drainAllPlatformInboundQueues() }
            }
        }
        platformAccountObservers.put(identity.pluginId, watcher)?.cancel()
    }

    private suspend fun reconcileOwnerBinding(
        identity: ToolInstallationIdentity,
        accountId: String?,
        settingsHandle: QqPlatformSettingsHandle,
    ): Boolean {
        val routes = repository.database.platformRouteDao()
        val binding = routes.getOwnerBinding(identity.pluginId) ?: return true
        if (binding.ownerBound && binding.installationInstanceId == identity.instanceId &&
            (accountId == null || binding.accountId == accountId)
        ) return true
        if (accountId == null && binding.ownerBound && binding.installationInstanceId == identity.instanceId) return true
        if (binding.autoGrantedPrivatePermission &&
            !removeAutomaticOwnerGrant(binding, settingsHandle)
        ) return false
        repository.database.withTransaction {
            routes.deleteOwnerBinding(identity.pluginId)
        }
        return true
    }

    private suspend fun <Result> platformAction(
        sessionId: String,
        pluginId: String,
        markRunning: Boolean = false,
        action: suspend (PlatformPluginHandle) -> Result,
    ): PlatformUiActionResult {
        if (!isAuthorizedMainSession(sessionId)) {
            return PlatformUiActionResult.Rejected(PlatformUiFailure.UnauthorizedSession)
        }
        val manager = pluginRuntimeManager ?: return PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
        val identity = activePlatformIdentity(pluginId)
            ?: return PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
        return try {
            platformOperationLocks.computeIfAbsent(pluginId) { Mutex() }.withLock {
                manager.withActivePluginHandle(
                    pluginId = pluginId,
                    installationIdentity = identity,
                    handleType = PlatformPluginHandle::class.java,
                ) { handle ->
                    if (handle.platformId.isBlank()) {
                        return@withActivePluginHandle PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
                    }
                    val needsStart = handle.state.value.phase !in PLATFORM_START_IN_PROGRESS_PHASES
                    val hadRunIntent = !platformRuntimePreferences.getBoolean(platformStoppedKey(pluginId), true) &&
                        platformRuntimePreferences.getString(platformInstallationKey(pluginId), null) == identity.instanceId
                    var actionCompleted = false
                    suspend fun rollbackReconnect() = withContext(NonCancellable) {
                        savePlatformRunIntent(pluginId, identity.takeIf { hadRunIntent })
                        if (needsStart) {
                            try {
                                handle.stop()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // Report the actual runtime through the existing state projection.
                            }
                        }
                        Unit
                    }
                    try {
                        action(handle)
                        actionCompleted = true
                        if (markRunning && !savePlatformRunIntent(pluginId, identity)) {
                            rollbackReconnect()
                            PlatformUiActionResult.Rejected(PlatformUiFailure.RuntimeFailure)
                        } else {
                            PlatformUiActionResult.Completed
                        }
                    } catch (cancelled: CancellationException) {
                        if (markRunning && actionCompleted) rollbackReconnect()
                        throw cancelled
                    } finally {
                        if (markRunning) observePlatformAccount(identity, handle.state)
                        signalPlatformChanged()
                    }
                } ?: PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            signalPlatformChanged()
            PlatformUiActionResult.Rejected(PlatformUiFailure.RuntimeFailure)
        }
    }

    private suspend fun withActivePlatformHandle(
        pluginId: String,
        action: suspend (PlatformPluginHandle) -> Boolean,
    ): Boolean? {
        val manager = pluginRuntimeManager ?: return null
        val identity = activePlatformIdentity(pluginId) ?: return null
        return manager.withActivePluginHandle(
            pluginId = pluginId,
            installationIdentity = identity,
            handleType = PlatformPluginHandle::class.java,
            action = action,
        )
    }

    private suspend fun installedPlatformPluginIds(state: PluginManagementState): Set<String> {
        val installedIds = state.installed.mapTo(linkedSetOf()) { it.pluginId }
        val platformIds = linkedSetOf<String>()
        if (QQ_PLATFORM_ID in installedIds) platformIds += QQ_PLATFORM_ID
        val manager = pluginRuntimeManager ?: return platformIds
        for (status in manager.statusSnapshot()) {
            if (status.pluginId !in installedIds || !status.enabled ||
                status.availability != PluginInstanceAvailability.ACTIVE
            ) {
                continue
            }
            val isPlatform = manager.withActivePluginHandle<PluginHandle, Boolean>(
                pluginId = status.pluginId,
                installationIdentity = status.installationIdentity,
                handleType = PluginHandle::class.java,
            ) { handle ->
                val platform = handle as? PlatformPluginHandle
                platform?.platformId?.isNotBlank() == true
            } == true
            if (isPlatform) platformIds += status.pluginId
        }
        return platformIds
    }

    private suspend fun platformConnectionPluginIds(state: PluginManagementState): Set<String> =
        installedPlatformPluginIds(state) + QQ_PLATFORM_ID

    private suspend fun activePlatformIdentity(pluginId: String): ToolInstallationIdentity? =
        pluginRuntimeManager?.statusSnapshot()?.singleOrNull {
            it.pluginId == pluginId && it.enabled && it.availability == PluginInstanceAvailability.ACTIVE
        }?.installationIdentity

    private suspend fun activePlatformState(
        identity: ToolInstallationIdentity,
    ): StateFlow<PlatformRuntimeState>? = pluginRuntimeManager?.withActivePluginHandle(
        pluginId = identity.pluginId,
        installationIdentity = identity,
        handleType = PlatformPluginHandle::class.java,
    ) { handle -> handle.state.takeIf { handle.platformId.isNotBlank() } }

    private suspend fun activeQqSettings(
        identity: ToolInstallationIdentity,
    ): Triple<
        StateFlow<QqPlatformSettingsSnapshot>,
        StateFlow<QqPlatformCommandSettingsSnapshot>?,
        StateFlow<QqAutoLoginSettingsSnapshot>?,
    >? =
        pluginRuntimeManager?.withActivePluginHandle(
            pluginId = QQ_PLATFORM_ID,
            installationIdentity = identity,
            handleType = QqPlatformSettingsHandle::class.java,
        ) { handle ->
            Triple(
                handle.settings,
                (handle as? QqPlatformCommandSettingsHandle)?.commandSettings,
                (handle as? QqAutoLoginSettingsHandle)?.autoLoginSettings,
            )
        }

    private suspend fun isAuthorizedMainSession(sessionId: String): Boolean {
        repository.initialize()
        val conversations = repository.database.conversationDao()
        val main = conversations.getMain() ?: return false
        return conversations.countMain() == 1 && sessionId == main.id &&
            main.id == MAIN_SESSION_ID && main.kind == SESSION_KIND_MAIN && main.mainKey == MAIN_SESSION_ID
    }

    private fun signalPlatformChanged() {
        platformChangeVersion.update { it + 1 }
    }

    private fun platformStoppedKey(pluginId: String) = "stopped:$pluginId"

    private fun platformInstallationKey(pluginId: String) = "running-installation:$pluginId"

    private suspend fun savePlatformRunIntent(pluginId: String, identity: ToolInstallationIdentity?): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val edit = platformRuntimePreferences.edit().putBoolean(platformStoppedKey(pluginId), identity == null)
                if (identity == null) edit.remove(platformInstallationKey(pluginId))
                else edit.putString(platformInstallationKey(pluginId), identity.instanceId)
                edit.commit()
            } catch (_: Exception) {
                false
            }
        }

    private fun PlatformOwnerBindingEntity.toQqOwnerBinding(active: Boolean) = QqOwnerBinding(
        accountId = accountId,
        userId = actorId,
        activeInstallation = active,
    )

    private fun PlatformConversationBindingEntity.externalConversationKind(): ExternalConversationKind? =
        when (historyVisibility) {
            PlatformHistoryVisibility.PRIVATE.name -> ExternalConversationKind.PRIVATE
            PlatformHistoryVisibility.GROUP_MEMBER.name, PlatformHistoryVisibility.GROUP_PUBLIC.name ->
                ExternalConversationKind.GROUP
            else -> when {
                conversationId.startsWith("private:") -> ExternalConversationKind.PRIVATE
                conversationId.startsWith("group:") -> ExternalConversationKind.GROUP
                else -> null
            }
        }

    private fun String?.toExternalConversationKind(): ExternalConversationKind? = when (this) {
        "PRIVATE" -> ExternalConversationKind.PRIVATE
        "GROUP" -> ExternalConversationKind.GROUP
        else -> null
    }

    private suspend fun flushPendingScheduledTaskReceipts() {
        val host = scheduledTaskHost ?: return
        val dao = repository.database.scheduledTaskRunInboxDao()
        for (item in dao.pendingReceipts()) {
            val status = runCatching { ScheduledTaskRunStatus.valueOf(item.status) }.getOrNull()
                ?: ScheduledTaskRunStatus.FAILED
            val failure = item.failureKind?.let { runCatching { ScheduledTaskRunFailureKind.valueOf(it) }.getOrNull() }
            if (host.settleRunReceipt(item.toRunRequest(), status, failure)) {
                dao.acknowledgeReceipt(item.runId, System.currentTimeMillis())
            }
        }
    }

    private suspend fun drainScheduledTaskRuns() {
        awaitScheduledServiceReady()
        val host = scheduledTaskHost ?: return
        repository.continuationStore.summary(MAIN_SESSION_ID)?.let { slot ->
            sessionLock(MAIN_SESSION_ID).withLock { restoreContinuationLocked(slot) }
        }
        ensureSessionHistoryReady(MAIN_SESSION_ID)
        sessionLock(MAIN_SESSION_ID).withLock {
            if (isCompactionActive(MAIN_SESSION_ID)) return
            val session = repository.database.conversationDao().getMain() ?: return
            if (repository.database.turnDao().isRunning(session.id)) return
            val dao = repository.database.scheduledTaskRunInboxDao()
            val pending = dao.queued() + dao.claimPending().filter { it.status == SCHEDULED_RUN_STATUS_CLAIMED }
            for (item in pending.distinctBy(ScheduledTaskRunInboxEntity::runId)) {
                if (repository.database.turnDao().isRunning(session.id)) return
                repository.reconcileHistoryProjectionOutbox(session.id)
                repository.reconcileDeliveredHistoryMessages(session.id)
                val request = item.toRunRequest()
                val snapshot = try {
                    runSnapshot(session)
                } catch (_: Exception) {
                    return
                }
                val newlyClaiming = item.status == SCHEDULED_RUN_STATUS_QUEUED
                if (newlyClaiming && dao.markClaiming(item.runId, System.currentTimeMillis()) != 1) {
                    snapshot.close()
                    continue
                }
                val claim = if (newlyClaiming) host.claimRun(request) else host.resumeClaimedRun(request)
                when (claim) {
                    ScheduledRunClaimResult.Deferred -> {
                        if (newlyClaiming) dao.requeueClaiming(item.runId, System.currentTimeMillis())
                        snapshot.close()
                        return
                    }
                    ScheduledRunClaimResult.Stale -> {
                        dao.finishBeforeStart(
                            item.runId,
                            SCHEDULED_RUN_STATUS_STALE,
                            ScheduledTaskRunFailureKind.TASK_CHANGED.name,
                            receiptPending = false,
                            now = System.currentTimeMillis(),
                        )
                        snapshot.close()
                        continue
                    }
                    ScheduledRunClaimResult.Lost -> {
                        dao.finishBeforeStart(
                            item.runId,
                            SCHEDULED_RUN_STATUS_FAILED,
                            ScheduledTaskRunFailureKind.UNKNOWN.name,
                            receiptPending = true,
                            now = System.currentTimeMillis(),
                        )
                        snapshot.close()
                        if (host.settleRunReceipt(request, ScheduledTaskRunStatus.FAILED, ScheduledTaskRunFailureKind.UNKNOWN)) {
                            dao.acknowledgeReceipt(item.runId, System.currentTimeMillis())
                        }
                        continue
                    }
                    ScheduledRunClaimResult.Claimed -> Unit
                }

                val prepared = try {
                    repository.database.withTransaction {
                        val current = repository.database.conversationDao().getMain() ?: return@withTransaction null
                        if (repository.database.turnDao().isRunning(current.id)) return@withTransaction null
                        if (newlyClaiming && dao.finishClaim(item.runId, System.currentTimeMillis()) != 1) {
                            return@withTransaction null
                        }
                        val persona = repository.database.personaDao().get(current.personaId)
                            ?: return@withTransaction null
                        val sequence = current.nextTurnSequence
                        val executionId = UUID.randomUUID().toString()
                        val attemptId = UUID.randomUUID().toString()
                        val userMessageId = stableHistoryMessageId("scheduled:${item.runId}")
                        val now = System.currentTimeMillis()
                        val turn = TurnEntity(
                            sessionId = current.id,
                            sequence = sequence,
                            executionId = executionId,
                            attemptId = attemptId,
                            status = TURN_STATUS_RUNNING,
                            startedAt = now,
                            finishedAt = null,
                            personaId = persona.id,
                            personaName = persona.name,
                            personaPrompt = persona.prompt,
                            primaryServiceId = snapshot.primary.persistedServiceId,
                            primaryModelId = snapshot.primary.modelId,
                            visionServiceId = snapshot.vision?.persistedServiceId,
                            visionModelId = snapshot.vision?.modelId,
                            failureKind = null,
                            retryable = false,
                        )
                        repository.database.turnDao().insert(turn)
                        repository.database.messageDao().insert(
                            MessageEntity(
                                id = userMessageId,
                                sessionId = current.id,
                                turnSequence = sequence,
                                messageIndex = repository.database.messageDao().nextIndex(current.id, sequence),
                                role = MESSAGE_ROLE_USER,
                                text = request.prompt,
                                category = MESSAGE_CATEGORY_OUTBOX,
                                status = null,
                                author = null,
                                scheduledTaskId = request.taskId,
                            ),
                        )
                        repository.database.conversationDao().update(
                            current.copy(nextTurnSequence = sequence + 1, lastActivityAt = now),
                        )
                        check(dao.markRunning(item.runId, current.id, sequence, now) == 1)
                        StartTurn(turn, userMessageId, PersonaPrompt(persona.id, persona.name, persona.prompt), current.kind)
                    }
                } catch (failure: Throwable) {
                    snapshot.close()
                    dao.finishBeforeStart(
                        item.runId,
                        SCHEDULED_RUN_STATUS_FAILED,
                        ScheduledTaskRunFailureKind.HOST_REJECTED.name,
                        receiptPending = true,
                        now = System.currentTimeMillis(),
                    )
                    if (host.settleRunReceipt(request, ScheduledTaskRunStatus.FAILED, ScheduledTaskRunFailureKind.HOST_REJECTED)) {
                        dao.acknowledgeReceipt(item.runId, System.currentTimeMillis())
                    }
                    throw failure
                }
                if (prepared == null) {
                    snapshot.close()
                    return
                }
                try {
                    repository.reconcileHistoryProjectionOutbox(prepared.turn.sessionId)
                    check(historyStore.message(prepared.turn.sessionId, prepared.userMessageId) != null) {
                        "Scheduled task input could not be projected into session history."
                    }
                } catch (cancelled: CancellationException) {
                    settleUnlaunchedScheduledRun(request, prepared.turn, host, dao)
                    snapshot.close()
                    throw cancelled
                } catch (_: Exception) {
                    settleUnlaunchedScheduledRun(request, prepared.turn, host, dao)
                    snapshot.close()
                    return
                }
                launchExecution(
                    session = session,
                    turn = prepared.turn,
                    userMessageId = prepared.userMessageId,
                    snapshot = snapshot,
                    persona = prepared.persona,
                    sessionKind = prepared.kind,
                    scheduledRun = request,
                )
                return
            }
        }
    }

    private suspend fun settleUnlaunchedScheduledRun(
        request: ScheduledTaskRunRequest,
        turn: TurnEntity,
        host: ScheduledTaskHost,
        dao: ScheduledTaskRunInboxDao,
    ) {
        withContext(NonCancellable) {
            markUnlaunchedTurnInterrupted(turn)
            val now = System.currentTimeMillis()
            runCatching {
                repository.database.withTransaction {
                    dao.finish(
                        runId = request.runId,
                        status = SCHEDULED_RUN_STATUS_FAILED,
                        failureKind = ScheduledTaskRunFailureKind.UNKNOWN.name,
                        receiptPending = true,
                        now = now,
                    )
                }
            }
            try {
                if (host.settleRunReceipt(
                        request,
                        ScheduledTaskRunStatus.FAILED,
                        ScheduledTaskRunFailureKind.UNKNOWN,
                    )
                ) {
                    dao.acknowledgeReceipt(request.runId, System.currentTimeMillis())
                }
            } catch (_: Exception) {
                // The durable receipt remains pending for the next reconciliation pass.
            }
        }
    }

    private suspend fun awaitScheduledServiceReady() {
        scheduledServiceReady.await()
    }

    override suspend fun saveModelService(service: ModelServiceDraft) =
        modelConfigurationService.saveModelService(service)

    override suspend fun deleteModelService(serviceId: String) =
        modelConfigurationService.deleteModelService(serviceId)

    override suspend fun fetchModels(service: ModelServiceDraft): List<String> =
        modelConfigurationService.fetchModels(service)

    override fun probeModel(service: ModelServiceDraft): Flow<ModelProbe> =
        modelConfigurationService.probeModel(service)

    override suspend fun setModel(role: UiModelRole, model: ModelChoice?) {
        modelConfigurationService.setModel(role, model)
        if (role == UiModelRole.Text) {
            drainScheduledTaskRuns()
            drainAllPlatformInboundQueues()
        }
    }

    override suspend fun saveCommandNames(names: Map<ChatCommand, String>) {
        repository.initialize()
        val updated = ChatCommand.entries.associateWith { command ->
            names[command]?.trim()?.removePrefix("/") ?: command.defaultName
        }
        val values = updated.values.toList()
        if (values.any { it.isEmpty() || it.any(Char::isWhitespace) || it.contains('/') } ||
            values.map(String::lowercase).distinct().size != values.size
        ) {
            fail(UiIssue.InvalidInput)
        }
        repository.database.commandNameDao().upsertAll(
            updated.map { (command, name) -> CommandNameEntity(command.name, name) },
        )
    }

    internal inner class HostPlatformInboundSink(
        private val identity: ToolInstallationIdentity,
        private val runtimePlatformId: String,
        private val runtimeState: StateFlow<PlatformRuntimeState>,
    ) : PlatformInboundSink, QqInboundCandidateObservationSink {
        override suspend fun accept(message: PlatformInboundEnvelope): PlatformInboundResult =
            acceptPlatformInbound(identity, message)

        override suspend fun observe(observation: QqInboundCandidateObservation) {
            persistQqInboundCandidateObservation(identity, runtimePlatformId, runtimeState, observation)
        }
    }

    private suspend fun persistQqInboundCandidateObservation(
        identity: ToolInstallationIdentity,
        runtimePlatformId: String,
        runtimeState: StateFlow<PlatformRuntimeState>,
        observation: QqInboundCandidateObservation,
    ) {
        val manager = pluginRuntimeManager ?: return
        val accountId = observation.accountId.trim().takeIf(String::isNotEmpty) ?: return
        fun isCurrentScope(): Boolean = isCurrentQqObservedCandidateScope(
            identity = identity,
            expectedPluginId = QQ_PLATFORM_ID,
            installationIsActive = manager.isActive(identity),
            runtimePlatformId = runtimePlatformId,
            runtimeState = runtimeState.value,
            accountId = accountId,
        )
        if (!isCurrentScope()) return
        val senderId = observation.sender.id.trim().takeIf(String::isNotEmpty) ?: return
        val groupId = observation.group?.id?.trim()?.takeIf(String::isNotEmpty)
        if (observation.group != null && groupId == null) return
        val dao = repository.database.qqObservedCandidateDao()
        val observedGroup = observation.group
        val candidates = if (groupId == null) {
            listOf(
                QqObservedCandidateEntity(
                    pluginId = QQ_PLATFORM_ID,
                    channelId = QQ_PLATFORM_ID,
                    accountId = accountId,
                    installationInstanceId = identity.instanceId,
                    candidateKind = QQ_CANDIDATE_PRIVATE,
                    scopeId = EMPTY_QQ_CANDIDATE_SCOPE,
                    candidateId = senderId,
                    displayName = observation.sender.name?.trim()?.takeIf(String::isNotEmpty),
                ),
            )
        } else {
            val group = observedGroup ?: return
            listOf(
                QqObservedCandidateEntity(
                    pluginId = QQ_PLATFORM_ID,
                    channelId = QQ_PLATFORM_ID,
                    accountId = accountId,
                    installationInstanceId = identity.instanceId,
                    candidateKind = QQ_CANDIDATE_GROUP,
                    scopeId = EMPTY_QQ_CANDIDATE_SCOPE,
                    candidateId = groupId,
                    displayName = group.name?.trim()?.takeIf(String::isNotEmpty),
                ),
                QqObservedCandidateEntity(
                    pluginId = QQ_PLATFORM_ID,
                    channelId = QQ_PLATFORM_ID,
                    accountId = accountId,
                    installationInstanceId = identity.instanceId,
                    candidateKind = QQ_CANDIDATE_GROUP_MEMBER,
                    scopeId = groupId,
                    candidateId = senderId,
                    displayName = observation.sender.name?.trim()?.takeIf(String::isNotEmpty),
                ),
            )
        }
        repository.database.withTransaction {
            if (!isCurrentScope()) return@withTransaction
            for (candidate in candidates) {
                val inserted = dao.insertIfMissing(candidate)
                if (inserted == -1L) {
                    dao.updateObservedName(
                        pluginId = candidate.pluginId,
                        channelId = candidate.channelId,
                        accountId = candidate.accountId,
                        installationInstanceId = candidate.installationInstanceId,
                        candidateKind = candidate.candidateKind,
                        scopeId = candidate.scopeId,
                        candidateId = candidate.candidateId,
                        displayName = candidate.displayName,
                    )
                }
            }
        }
        if (!isCurrentScope()) return
    }

    private suspend fun acceptPlatformInbound(
        identity: ToolInstallationIdentity,
        envelope: PlatformInboundEnvelope,
    ): PlatformInboundResult {
        if (!isInboundPlatformInstanceActive(identity) || identity.pluginId != QQ_PLATFORM_ID) {
            return PlatformInboundResult.Rejected(PlatformInboundRejection.INACTIVE_INSTANCE)
        }
        val message = envelope.message
        val messageId = message.messageId?.takeIf(String::isNotBlank)
            ?: return PlatformInboundResult.Rejected(PlatformInboundRejection.INVALID_MESSAGE)
        val origin = message.origin
        val target = message.target
        val accountId = origin.accountId?.trim().orEmpty()
        val actorId = origin.actorId?.trim().orEmpty()
        if (origin.channelId != QQ_PLATFORM_ID || accountId.isEmpty() || actorId.isEmpty() ||
            origin.conversationId.isBlank() || message.segments.isEmpty() ||
            message.segments.size > MAX_PLATFORM_INBOUND_SEGMENTS
        ) {
            return PlatformInboundResult.Rejected(PlatformInboundRejection.INVALID_MESSAGE)
        }
        val text = message.segments.filterIsInstance<AgentMessageSegment.Text>().joinToString("") { it.value }
        if ((text.isBlank() && message.segments.all { it is AgentMessageSegment.Text }) ||
            text.length > MAX_PLATFORM_TEXT_CHARS || message.segments.any { segment ->
                val resource = segment.mediaResourceOrNull()
                resource != null && (resource.resourceId.isBlank() || resource.resourceId.length > MAX_PLATFORM_RESOURCE_ID_CHARS ||
                    resource.mediaType.isBlank() || resource.mediaType.length > MAX_PLATFORM_MEDIA_TYPE_CHARS ||
                    resource.sizeBytes?.let { it < 0 } == true)
            }
        ) {
            return PlatformInboundResult.Rejected(PlatformInboundRejection.INVALID_MESSAGE)
        }
        val messageReference = message.reference
        val contextOnlyRoute = if (envelope.processing == PlatformInboundProcessing.CONTEXT_ONLY &&
            envelope.historyVisibility == PlatformHistoryVisibility.GROUP_PUBLIC
        ) origin else null
        if (!messageReferenceMatchesTarget(messageReference, target, contextOnlyRoute)) {
            return PlatformInboundResult.Rejected(PlatformInboundRejection.INVALID_MESSAGE)
        }
        if (!validPlatformEnvelope(envelope)) {
            return PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE)
        }

        val lockKey = listOf(identity.pluginId, origin.channelId, accountId, origin.conversationId).joinToString("\u001f")
        val result = platformRouteLocks.computeIfAbsent(lockKey) { Mutex() }.withLock {
            withActiveInboundPlatformHandle(identity) { handle ->
                if (handle.platformId != QQ_PLATFORM_ID) {
                    InboundAcceptResult(PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE))
                } else {
                    val settingsHandle = handle as? QqPlatformSettingsHandle
                        ?: return@withActiveInboundPlatformHandle InboundAcceptResult(
                            PlatformInboundResult.Rejected(PlatformInboundRejection.PERSISTENCE),
                        )
                    val accountAtAuthorization = handle.state.value.accountId
                    val settingsAtAuthorization = settingsHandle.settings.value
                    val revision = settingsAtAuthorization.revision
                    if (accountAtAuthorization != accountId) {
                        return@withActiveInboundPlatformHandle InboundAcceptResult(
                            PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE),
                        )
                    }
                    suspend fun stillAuthorized(): Boolean {
                        val settingsBeforeRouteCheck = settingsHandle.settings.value
                        if (!isInboundPlatformInstanceActive(identity) || handle.state.value.accountId != accountAtAuthorization ||
                            settingsBeforeRouteCheck.revision != revision
                        ) {
                            return false
                        }
                        val routeAuthorized = platformInboundAuthorizedBeforeRead(
                            identity,
                            envelope,
                            settingsBeforeRouteCheck.settings,
                        )
                        val activeAfterRouteCheck = isInboundPlatformInstanceActive(identity)
                        val accountAfterRouteCheck = handle.state.value.accountId
                        val settingsAfterRouteCheck = settingsHandle.settings.value
                        return routeAuthorized && activeAfterRouteCheck && accountAfterRouteCheck == accountAtAuthorization &&
                            settingsAfterRouteCheck.revision == revision
                    }
                    val routes = repository.database.platformRouteDao()
                    val duplicate = routes.getInbound(
                        pluginId = identity.pluginId,
                        channelId = origin.channelId,
                        accountId = accountId,
                        conversationId = origin.conversationId,
                        messageId = messageId,
                    )
                    if (!stillAuthorized()) {
                        return@withActiveInboundPlatformHandle InboundAcceptResult(
                            PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE),
                        )
                    }
                    if (duplicate != null) {
                        return@withActiveInboundPlatformHandle InboundAcceptResult(PlatformInboundResult.Duplicate)
                    }

                    val stagedSegments = mutableListOf<PlatformInboundSegmentEntity>()
                    val stagedAssetPaths = mutableListOf<String>()
                    val stagedAssetLeases = linkedMapOf<String, AssetReferenceLease>()
                    val mediaReader = PlatformInboundMediaReader(repository.assets)
                    var copiedImageBytes = 0L
                    try {
                        message.segments.forEachIndexed { index, segment ->
                            stagedSegments += when (segment) {
                                is AgentMessageSegment.Text -> PlatformInboundSegmentEntity(
                                    inboxId = messageId,
                                    segmentIndex = index,
                                    kind = INBOUND_SEGMENT_TEXT,
                                    textValue = segment.value,
                                    resourceId = null,
                                    mediaType = null,
                                    displayName = null,
                                    declaredSizeBytes = null,
                                    privatePath = null,
                                    byteSize = null,
                                    projectionStatus = INBOUND_SEGMENT_TEXT_READY,
                                )
                                is AgentMessageSegment.Image -> {
                                    val resource = segment.resource
                                    val canCopyImage = envelope.processing == PlatformInboundProcessing.TRIGGER_AGENT &&
                                        resource.mediaType.startsWith("image/", ignoreCase = true) &&
                                        resource.sizeBytes?.let { it > MAX_PLATFORM_IMAGE_BYTES } != true &&
                                        copiedImageBytes < MAX_PLATFORM_TOTAL_IMAGE_BYTES
                                    if (!canCopyImage) {
                                        val copyStatus = when {
                                            envelope.processing != PlatformInboundProcessing.TRIGGER_AGENT -> INBOUND_SEGMENT_NOT_PROJECTED
                                            !resource.mediaType.startsWith("image/", ignoreCase = true) -> INBOUND_SEGMENT_UNSUPPORTED
                                            resource.sizeBytes?.let { it > MAX_PLATFORM_IMAGE_BYTES } == true ||
                                                copiedImageBytes >= MAX_PLATFORM_TOTAL_IMAGE_BYTES -> INBOUND_SEGMENT_TOO_LARGE
                                            else -> INBOUND_SEGMENT_NOT_PROJECTED
                                        }
                                        platformInboundMediaEntity(index, INBOUND_SEGMENT_IMAGE, resource, status = copyStatus)
                                    } else {
                                        val remainingBytes = MAX_PLATFORM_TOTAL_IMAGE_BYTES - copiedImageBytes
                                        val perImageLimit = minOf(MAX_PLATFORM_IMAGE_BYTES, remainingBytes)
                                        val imported = mediaReader.copyImage(
                                            handle = handle,
                                            reference = resource,
                                            maxBytes = perImageLimit,
                                            stillAuthorized = { stillAuthorized() },
                                        )
                                        when (imported) {
                                            PlatformInboundImageResult.Unauthorized -> return@withActiveInboundPlatformHandle InboundAcceptResult(
                                                PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE),
                                            )
                                            is PlatformInboundImageResult.Stored -> {
                                                stagedAssetPaths += imported.asset.relativePath
                                                imported.asset.referenceLease?.let { lease ->
                                                    stagedAssetLeases[imported.asset.relativePath] = lease
                                                }
                                                copiedImageBytes += imported.asset.byteSize
                                                PlatformInboundSegmentEntity(
                                                    inboxId = messageId,
                                                    segmentIndex = index,
                                                    kind = INBOUND_SEGMENT_IMAGE,
                                                    textValue = null,
                                                    resourceId = resource.resourceId,
                                                    mediaType = imported.mediaType,
                                                    displayName = resource.displayName,
                                                    declaredSizeBytes = resource.sizeBytes,
                                                    privatePath = imported.asset.relativePath,
                                                    byteSize = imported.asset.byteSize,
                                                    projectionStatus = INBOUND_SEGMENT_IMAGE_READY,
                                                )
                                            }
                                            is PlatformInboundImageResult.Rejected -> platformInboundMediaEntity(
                                                index,
                                                INBOUND_SEGMENT_IMAGE,
                                                resource,
                                                status = when (imported.status) {
                                                    PlatformInboundImageResult.Status.TOO_LARGE -> INBOUND_SEGMENT_TOO_LARGE
                                                    PlatformInboundImageResult.Status.UNSUPPORTED -> INBOUND_SEGMENT_UNSUPPORTED
                                                    PlatformInboundImageResult.Status.UNAVAILABLE -> INBOUND_SEGMENT_UNAVAILABLE
                                                },
                                            )
                                        }
                                    }
                                }
                                is AgentMessageSegment.Audio -> platformInboundMediaEntity(
                                    index, INBOUND_SEGMENT_AUDIO, segment.resource,
                                    status = mediaMetadataStatus(segment.resource),
                                )
                                is AgentMessageSegment.Video -> platformInboundMediaEntity(
                                    index, INBOUND_SEGMENT_VIDEO, segment.resource,
                                    status = mediaMetadataStatus(segment.resource),
                                )
                                is AgentMessageSegment.File -> platformInboundMediaEntity(
                                    index, INBOUND_SEGMENT_FILE, segment.resource,
                                    status = mediaMetadataStatus(segment.resource),
                                )
                            }
                        }
                        if (!stillAuthorized()) {
                            return@withActiveInboundPlatformHandle InboundAcceptResult(
                                PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE),
                            )
                        }
                        val persisted = persistPlatformInbound(identity, envelope, text, revision, stagedSegments)
                        if (persisted.result == PlatformInboundResult.Accepted && persisted.inboxId != null) {
                            stagedAssetLeases.forEach { (path, lease) -> inboundAssetLeases[path] = lease }
                            stagedAssetLeases.clear()
                            stagedAssetPaths.clear()
                        }
                        persisted
                    } finally {
                        withContext(NonCancellable) {
                            stagedAssetLeases.values.forEach(AssetReferenceLease::close)
                            if (stagedAssetLeases.isNotEmpty() || stagedAssetPaths.isNotEmpty()) {
                                repository.cleanupUnreferencedAssets(stagedAssetPaths)
                            }
                        }
                    }
                }
            } ?: return@withLock InboundAcceptResult(
                PlatformInboundResult.Rejected(PlatformInboundRejection.INACTIVE_INSTANCE),
            )
        }
        emitCommittedLiveInboundNotification(
            identity = identity,
            result = result.result,
            sessionId = result.sessionId,
            inboxId = result.inboxId,
            envelope = envelope,
        )
        if (result.result == PlatformInboundResult.Accepted && result.sessionId != null &&
            envelope.processing == PlatformInboundProcessing.TRIGGER_AGENT
        ) {
            drainPlatformInboundQueue(result.sessionId)
        }
        signalPlatformChanged()
        return result.result
    }

    private fun isInboundPlatformInstanceActive(identity: ToolInstallationIdentity): Boolean =
        platformInboundRuntimeAccess?.isActive(identity) ?: pluginRuntimeManager?.isActive(identity) ?: false

    private suspend fun <Result> withActiveInboundPlatformHandle(
        identity: ToolInstallationIdentity,
        action: suspend (PlatformPluginHandle) -> Result,
    ): Result? {
        val access = platformInboundRuntimeAccess
        if (access != null) return access.withActivePlatformHandle(identity, action)
        val manager = pluginRuntimeManager ?: return null
        return manager.withActivePluginHandle<PlatformPluginHandle, Result>(
            pluginId = identity.pluginId,
            installationIdentity = identity,
            handleType = PlatformPluginHandle::class.java,
            action = action,
        )
    }

    private fun platformInboundMediaEntity(
        index: Int,
        kind: String,
        resource: MediaResourceReference,
        status: String,
    ) = PlatformInboundSegmentEntity(
        inboxId = "",
        segmentIndex = index,
        kind = kind,
        textValue = null,
        resourceId = resource.resourceId,
        mediaType = resource.mediaType,
        displayName = resource.displayName,
        declaredSizeBytes = resource.sizeBytes,
        privatePath = null,
        byteSize = null,
        projectionStatus = status,
    )

    private fun mediaMetadataStatus(resource: MediaResourceReference): String =
        if (resource.sizeBytes?.let { it > MAX_PLATFORM_UNPROJECTED_MEDIA_BYTES } == true) {
            INBOUND_SEGMENT_TOO_LARGE
        } else {
            INBOUND_SEGMENT_NOT_PROJECTED
        }

    private fun emitNotificationEvent(event: PlatformMessageNotificationEvent) {
        try {
            notificationEventSink(event)
        } catch (_: Exception) {
            // Notification observation cannot change an already committed platform result.
        }
    }

    private suspend fun committedLiveInboundNotificationEvent(
        identity: ToolInstallationIdentity,
        result: PlatformInboundResult,
        sessionId: String?,
        inboxId: String?,
        envelope: PlatformInboundEnvelope,
    ): PlatformMessageNotificationEvent? {
        if (result != PlatformInboundResult.Accepted ||
            envelope.processing != PlatformInboundProcessing.TRIGGER_AGENT ||
            envelope.historyVisibility == PlatformHistoryVisibility.GROUP_PUBLIC ||
            envelope.message.origin.channelId != QQ_PLATFORM_ID || envelope.message.target == null
        ) {
            return null
        }
        val resolvedSessionId = sessionId?.takeIf(String::isNotBlank) ?: return null
        val resolvedInboxId = inboxId?.takeIf(String::isNotBlank) ?: return null
        val message = envelope.message
        val pureTextCommand = message.segments.isNotEmpty() &&
            message.segments.all { it is AgentMessageSegment.Text } &&
            message.segments.filterIsInstance<AgentMessageSegment.Text>()
                .joinToString(separator = "") { it.value }
                .trimStart()
                .startsWith('/')
        if (pureTextCommand) return null
        val sourceRoute = message.origin.toPlatformNotificationSourceRoute(identity) ?: return null
        val content = platformNotificationContent(
            sessionId = resolvedSessionId,
            body = platformNotificationBody(message.segments),
            sourceRoute = sourceRoute,
            createdAtEpochMillis = message.createdAtEpochMillis ?: System.currentTimeMillis(),
        )
        return PlatformMessageNotificationEvent(
            eventId = resolvedInboxId,
            sessionId = resolvedSessionId,
            origin = PlatformNotificationEventOrigin.LIVE_INBOUND,
            state = PlatformNotificationEventState.COMMITTED,
            content = content,
        )
    }

    private suspend fun emitCommittedLiveInboundNotification(
        identity: ToolInstallationIdentity,
        result: PlatformInboundResult,
        sessionId: String?,
        inboxId: String?,
        envelope: PlatformInboundEnvelope,
    ): PlatformMessageNotificationEvent? = committedLiveInboundNotificationEvent(
        identity = identity,
        result = result,
        sessionId = sessionId,
        inboxId = inboxId,
        envelope = envelope,
    )?.also(::emitNotificationEvent)

    private suspend fun platformInboundAuthorizedBeforeRead(
        identity: ToolInstallationIdentity,
        envelope: PlatformInboundEnvelope,
        settings: QqPlatformSettings,
    ): Boolean {
        val message = envelope.message
        val origin = message.origin
        val accountId = origin.accountId ?: return false
        val actorId = origin.actorId ?: return false
        if (!isInboundPlatformInstanceActive(identity) || identity.pluginId != QQ_PLATFORM_ID ||
            !validPlatformEnvelope(envelope) ||
            !inboundPolicyAllows(origin.conversationId, actorId, envelope.historyVisibility.name, settings)
        ) {
            return false
        }

        val routes = repository.database.platformRouteDao()
        val owner = if (envelope.historyVisibility == PlatformHistoryVisibility.PRIVATE) {
            routes.getOwnerBinding(identity.pluginId)
        } else {
            null
        }
        if (owner != null && owner.autoGrantedPrivatePermission && owner.actorId == actorId &&
            (!owner.ownerBound || owner.installationInstanceId != identity.instanceId ||
                owner.accountId != accountId || owner.conversationId != origin.conversationId)
        ) {
            return false
        }
        val ownerMatches = owner?.ownerBound == true && owner.installationInstanceId == identity.instanceId &&
            owner.channelId == origin.channelId && owner.accountId == accountId &&
            owner.conversationId == origin.conversationId && owner.actorId == actorId
        if (ownerMatches) {
            val main = repository.database.conversationDao().getMain() ?: return false
            return repository.database.conversationDao().countMain() == 1 &&
                main.id == MAIN_SESSION_ID && main.kind == SESSION_KIND_MAIN
        }

        val existing = routes.getBinding(
            pluginId = identity.pluginId,
            channelId = origin.channelId,
            accountId = accountId,
            conversationId = origin.conversationId,
        )
        val sharedGroup = envelope.historyVisibility == PlatformHistoryVisibility.GROUP_PUBLIC
        if (existing != null && !sharedGroup && existing.actorId != actorId) return false
        val existingSession = existing?.let { repository.database.conversationDao().get(it.sessionId) }
        return existing == null || existingSession?.kind == SESSION_KIND_DEDICATED
    }

    private fun platformSegmentToAgentMessageSegment(segment: PlatformInboundSegmentEntity): AgentMessageSegment? =
        when (segment.kind) {
            INBOUND_SEGMENT_TEXT -> segment.textValue?.let { AgentMessageSegment.Text(it) }
            INBOUND_SEGMENT_IMAGE -> AgentMessageSegment.Image(segment.toMediaReference())
            INBOUND_SEGMENT_AUDIO -> AgentMessageSegment.Audio(segment.toMediaReference())
            INBOUND_SEGMENT_VIDEO -> AgentMessageSegment.Video(segment.toMediaReference())
            INBOUND_SEGMENT_FILE -> AgentMessageSegment.File(segment.toMediaReference())
            else -> null
        }

    private fun PlatformInboundSegmentEntity.toMediaReference() = MediaResourceReference(
        resourceId = resourceId ?: "$inboxId:$segmentIndex",
        mediaType = mediaType ?: "application/octet-stream",
        displayName = displayName,
        sizeBytes = byteSize ?: declaredSizeBytes,
    )

    private fun validPlatformEnvelope(envelope: PlatformInboundEnvelope): Boolean {
        val message = envelope.message
        val origin = message.origin
        val target = message.target
        return when (envelope.processing) {
            PlatformInboundProcessing.CONTEXT_ONLY ->
                envelope.historyVisibility == PlatformHistoryVisibility.GROUP_PUBLIC && target == null &&
                    origin.conversationId.startsWith("group:") && ":member:" !in origin.conversationId
            PlatformInboundProcessing.TRIGGER_AGENT -> when (envelope.historyVisibility) {
                PlatformHistoryVisibility.PRIVATE -> target != null &&
                    origin.conversationId.startsWith("private:") && target.channelId == origin.channelId &&
                    target.accountId == origin.accountId && target.conversationId == origin.conversationId &&
                    origin.conversationId.removePrefix("private:") == origin.actorId
                PlatformHistoryVisibility.GROUP_MEMBER -> {
                    val marker = ":member:"
                    val markerIndex = origin.conversationId.indexOf(marker)
                    val groupId = if (origin.conversationId.startsWith("group:") && markerIndex > 6) {
                        origin.conversationId.substring(6, markerIndex)
                    } else {
                        ""
                    }
                    target != null && groupId.isNotEmpty() && target.channelId == origin.channelId &&
                        target.accountId == origin.accountId && target.conversationId == "group:$groupId" &&
                        origin.conversationId.substring(markerIndex + marker.length) == origin.actorId
                }
                PlatformHistoryVisibility.GROUP_PUBLIC -> false
            }
        }
    }

    private suspend fun persistPlatformInbound(
        identity: ToolInstallationIdentity,
        envelope: PlatformInboundEnvelope,
        text: String,
        policyRevision: Long,
        segments: List<PlatformInboundSegmentEntity>,
    ): InboundAcceptResult {
        val origin = envelope.message.origin
        val accountId = origin.accountId.orEmpty()
        val actorId = origin.actorId.orEmpty()
        val now = System.currentTimeMillis()
        val result = try {
            repository.database.withTransaction {
                val routes = repository.database.platformRouteDao()
                val messageId = requireNotNull(envelope.message.messageId)
                val previous = routes.getInbound(
                    pluginId = identity.pluginId,
                    channelId = origin.channelId,
                    accountId = accountId,
                    conversationId = origin.conversationId,
                    messageId = messageId,
                )
                if (previous != null) return@withTransaction InboundAcceptResult(PlatformInboundResult.Duplicate)

                val conversations = repository.database.conversationDao()
                val owner = if (envelope.historyVisibility == PlatformHistoryVisibility.PRIVATE) {
                    routes.getOwnerBinding(identity.pluginId)
                } else {
                    null
                }
                if (owner != null && owner.autoGrantedPrivatePermission && owner.actorId == actorId &&
                    envelope.historyVisibility == PlatformHistoryVisibility.PRIVATE &&
                    (!owner.ownerBound || owner.installationInstanceId != identity.instanceId ||
                        owner.accountId != accountId || owner.conversationId != origin.conversationId)
                ) {
                    return@withTransaction InboundAcceptResult(
                        PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE),
                    )
                }
                val ownerMatches = owner?.ownerBound == true && owner.installationInstanceId == identity.instanceId &&
                    owner.channelId == origin.channelId && owner.accountId == accountId &&
                    owner.conversationId == origin.conversationId && owner.actorId == actorId
                val sessionId: String
                if (ownerMatches) {
                    val main = conversations.getMain()
                        ?: return@withTransaction InboundAcceptResult(
                            PlatformInboundResult.Rejected(PlatformInboundRejection.PERSISTENCE),
                        )
                    if (conversations.countMain() != 1 || main.id != MAIN_SESSION_ID || main.kind != SESSION_KIND_MAIN) {
                        return@withTransaction InboundAcceptResult(
                            PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE),
                        )
                    }
                    sessionId = main.id
                } else {
                    val accountKey = accountId
                    val existing = routes.getBinding(
                        pluginId = identity.pluginId,
                        channelId = origin.channelId,
                        accountId = accountKey,
                        conversationId = origin.conversationId,
                    )
                    val sharedGroup = envelope.historyVisibility == PlatformHistoryVisibility.GROUP_PUBLIC
                    if (existing != null && !sharedGroup && existing.actorId != actorId) {
                        return@withTransaction InboundAcceptResult(
                            PlatformInboundResult.Rejected(PlatformInboundRejection.UNAUTHORIZED_ROUTE),
                        )
                    }
                    val existingSession = existing?.let { conversations.get(it.sessionId) }
                    if (existing != null && (existingSession == null || existingSession.kind != SESSION_KIND_DEDICATED)) {
                        return@withTransaction InboundAcceptResult(
                            PlatformInboundResult.Rejected(PlatformInboundRejection.PERSISTENCE),
                        )
                    }
                    sessionId = existingSession?.id ?: createExternalPlatformSession(
                        personaId = conversations.getMain()?.personaId
                            ?: return@withTransaction InboundAcceptResult(
                                PlatformInboundResult.Rejected(PlatformInboundRejection.PERSISTENCE),
                            ),
                        title = firstTurnTitle(
                            text,
                            hasImage = segments.any { it.kind == INBOUND_SEGMENT_IMAGE && it.projectionStatus == INBOUND_SEGMENT_IMAGE_READY },
                        ),
                        now = now,
                    )
                    val routeBinding = PlatformConversationBindingEntity(
                        pluginId = identity.pluginId,
                        installationInstanceId = identity.instanceId,
                        channelId = origin.channelId,
                        accountId = accountKey,
                        conversationId = origin.conversationId,
                        actorId = if (sharedGroup) "" else actorId,
                        sessionId = sessionId,
                        historyVisibility = envelope.historyVisibility.name,
                        createdAtEpochMillis = existing?.createdAtEpochMillis ?: now,
                        updatedAtEpochMillis = now,
                    )
                    if (existing == null) {
                        val inserted = routes.insertBinding(routeBinding)
                        if (inserted == -1L) {
                            return@withTransaction InboundAcceptResult(
                                PlatformInboundResult.Rejected(PlatformInboundRejection.PERSISTENCE),
                            )
                        }
                    } else {
                        routes.updateBinding(routeBinding)
                    }
                }

                val target = envelope.message.target
                val isContextOnly = envelope.processing == PlatformInboundProcessing.CONTEXT_ONLY
                val inbox = PlatformInboundInboxEntity(
                    id = UUID.randomUUID().toString(),
                    pluginId = identity.pluginId,
                    installationInstanceId = identity.instanceId,
                    channelId = origin.channelId,
                    accountId = accountId,
                    conversationId = origin.conversationId,
                    actorId = actorId,
                    messageId = messageId,
                    sessionId = sessionId,
                    processing = envelope.processing.name,
                    historyVisibility = envelope.historyVisibility.name,
                    policyRevision = policyRevision,
                    status = if (isContextOnly) INBOUND_STATUS_STORED_CONTEXT else INBOUND_STATUS_QUEUED,
                    text = text,
                    targetChannelId = target?.channelId,
                    targetConversationId = target?.conversationId,
                    targetAccountId = target?.accountId,
                    targetActorId = target?.actorId,
                    referenceMessageId = envelope.message.reference?.messageId,
                    turnSequence = null,
                    receivedAtEpochMillis = envelope.message.createdAtEpochMillis?.takeIf { it > 0 } ?: now,
                    updatedAtEpochMillis = now,
                )
                if (routes.insertInbound(inbox) == -1L) {
                    return@withTransaction InboundAcceptResult(PlatformInboundResult.Duplicate)
                }
                if (segments.isNotEmpty()) {
                    routes.insertInboundSegments(segments.map { it.copy(inboxId = inbox.id) })
                }
                conversations.setCompletionState(
                    id = sessionId,
                    unread = viewedSessionId.value != sessionId,
                    lastActivityAt = now,
                )
                InboundAcceptResult(PlatformInboundResult.Accepted, sessionId, inbox.id)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            InboundAcceptResult(PlatformInboundResult.Rejected(PlatformInboundRejection.PERSISTENCE))
        }
        if (result.result == PlatformInboundResult.Accepted && result.sessionId != null) {
            runCatching { repository.reconcileCheckpointProjection(result.sessionId) }
        }
        return result
    }

    private suspend fun createExternalPlatformSession(personaId: String, title: String, now: Long): String {
        val id = UUID.randomUUID().toString()
        val checkpointId = emptyCheckpointId(id)
        repository.database.conversationDao().insert(
            ConversationEntity(
                id = id,
                kind = SESSION_KIND_DEDICATED,
                personaId = personaId,
                title = title,
                mainKey = null,
                currentCheckpointId = checkpointId,
                nextTurnSequence = 1,
                unread = false,
                createdAt = now,
                lastActivityAt = now,
            ),
        )
        repository.database.checkpointDao().insert(
            CheckpointEntity(
                id = checkpointId,
                sessionId = id,
                displayNumber = 1,
                boundaryTurnSequence = 0,
                creationOrder = 1,
                createdAt = now,
            ),
        )
        return id
    }

    private suspend fun drainAllPlatformInboundQueues() {
        repository.initialize()
        for (slot in repository.continuationStore.summaries().filter { it.platformInboxId != null }) {
            sessionLock(slot.executionKey.sessionId).withLock { restoreContinuationLocked(slot) }
        }
        val routes = repository.database.platformRouteDao()
        var before = routes.queuedInboundIds().toSet()
        // Each repeat requires at least one previously queued item to have left the queue.
        // New arrivals receive their own wake and do not extend this pass indefinitely.
        val maxPasses = before.size + 1
        repeat(maxPasses) {
            if (before.isEmpty()) return
            for (sessionId in routes.queuedSessionIds()) {
                drainPlatformInboundQueue(sessionId, wakeOthers = false)
            }
            val after = routes.queuedInboundIds().toSet()
            if (before.none { it !in after }) return
            before = after
        }
    }

    private suspend fun drainPlatformInboundQueue(sessionId: String, wakeOthers: Boolean = true) {
        val routes = repository.database.platformRouteDao()
        var before = emptySet<String>()
        try {
            if (wakeOthers) before = routes.queuedForSession(sessionId).map { it.id }.toSet()
            drainPlatformInboundQueueOnce(sessionId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // The inbound record is already durable. Keep other queues progressing and expose
            // the failure category without logging message content or account identifiers.
            android.util.Log.w("ElymBotSession", "Platform queue dispatch failed: ${failure.javaClass.simpleName}")
        }
        if (wakeOthers && before.isNotEmpty()) {
            val after = routes.queuedForSession(sessionId).map { it.id }.toSet()
            if (before.any { it !in after }) scope.launch { drainAllPlatformInboundQueues() }
        }
    }

    private suspend fun drainPlatformInboundQueueOnce(sessionId: String) {
        val manager = pluginRuntimeManager
        if (manager == null && platformInboundRuntimeAccess == null) return
        ensureSessionHistoryReady(sessionId)
        sessionLock(sessionId).withLock {
            if (isCompactionActive(sessionId)) return
            val routes = repository.database.platformRouteDao()
            if (repository.database.turnDao().isRunning(sessionId)) {
                val active = activeExecutions[sessionId] ?: return
                for (candidate in routes.queuedForSession(sessionId)) {
                    val action = when (agentExecutionSnapshots.value[sessionId]?.phase) {
                        AgentExecutionPhase.WAITING_FOR_ANSWER -> SESSION_CONTROL_ACTION_ANSWER
                        AgentExecutionPhase.RUNNING, AgentExecutionPhase.PAUSED -> SESSION_CONTROL_ACTION_STEER
                        else -> return
                    }
                    if (!isAuthorizedPlatformTurnControl(active, candidate)) continue
                    val segments = routes.inboundSegments(candidate.id)
                    if (candidate.text.isBlank() || candidate.text.trimStart().startsWith('/') ||
                        segments.isEmpty() || segments.any { it.kind != INBOUND_SEGMENT_TEXT }
                    ) continue
                    try {
                        submitAppTurnControlLocked(active, action, candidate.text, candidate)
                    } catch (failure: UiServiceException) {
                        // A state change or rejected control leaves the committed inbound result intact.
                        if (failure.issue != UiIssue.Busy) {
                            android.util.Log.w("ElymBotSession", "Platform control failed: ${failure.issue.name}")
                        }
                    }
                    return
                }
                return
            }
            reconcileControlIntentsLocked(sessionId)
            for (item in routes.queuedForSession(sessionId)) {
                val identity = ToolInstallationIdentity(item.pluginId, item.installationInstanceId)
                when (manager?.instanceAvailability(identity) ?: PluginInstanceAvailability.ACTIVE) {
                    PluginInstanceAvailability.RESTORING,
                    PluginInstanceAvailability.UNAVAILABLE -> return
                    PluginInstanceAvailability.INVALIDATED -> {
                        retireQueuedPlatformInbound(item)
                        continue
                    }
                    PluginInstanceAvailability.ACTIVE -> Unit
                }
                var groupScope: QqGroupExecutionScope? = null
                val authorization = withActiveInboundPlatformHandle(identity) { handle ->
                    when (platformAccountGate(handle.state.value.accountId, item.accountId)) {
                        PlatformAccountGate.WAITING_FOR_ACCOUNT -> QueuedPlatformInboundAuthorization.DEFERRED
                        PlatformAccountGate.ACCOUNT_CHANGED -> QueuedPlatformInboundAuthorization.REJECTED
                        PlatformAccountGate.MATCH -> {
                            val settings = (handle as? QqPlatformSettingsHandle)?.settings?.value
                            if (handle.platformId != QQ_PLATFORM_ID || settings == null || settings.revision != item.policyRevision) {
                                QueuedPlatformInboundAuthorization.REJECTED
                            } else {
                                val owner = if (item.sessionId == MAIN_SESSION_ID) {
                                    routes.getOwnerBinding(QQ_PLATFORM_ID)
                                } else {
                                    null
                                }
                                val binding = if (item.sessionId != MAIN_SESSION_ID) routes.getForSession(item.sessionId) else null
                                if (inboundPolicyAllows(item, settings.settings) &&
                                    (item.sessionId != MAIN_SESSION_ID || owner?.ownerBound == true &&
                                        owner.installationInstanceId == identity.instanceId && owner.accountId == item.accountId &&
                                        owner.conversationId == item.conversationId && owner.actorId == item.actorId) &&
                                    (item.sessionId == MAIN_SESSION_ID || binding?.pluginId == identity.pluginId &&
                                        binding.installationInstanceId == identity.instanceId && binding.channelId == item.channelId &&
                                        binding.accountId == item.accountId && binding.conversationId == item.conversationId &&
                                        binding.historyVisibility == item.historyVisibility &&
                                        (item.historyVisibility == PlatformHistoryVisibility.GROUP_PUBLIC.name || binding.actorId == item.actorId))
                                ) {
                                    groupScope = qqGroupExecutionScope(
                                        item, identity, handle.state.value.accountId,
                                        settings.settings.publicGroupHistoryGroupIds,
                                    )
                                    QueuedPlatformInboundAuthorization.AUTHORIZED
                                } else {
                                    QueuedPlatformInboundAuthorization.REJECTED
                                }
                            }
                        }
                    }
                }
                when (authorization) {
                    null, QueuedPlatformInboundAuthorization.DEFERRED -> return
                    QueuedPlatformInboundAuthorization.REJECTED -> {
                        retireQueuedPlatformInbound(item)
                        continue
                    }
                    QueuedPlatformInboundAuthorization.AUTHORIZED -> Unit
                }
                val scope = groupScope
                if (scope != null && !canStartQqGroupTrigger(
                        item, routes.pendingQqGroupTriggersInReceiptOrder(
                            scope.pluginId, scope.installationInstanceId, scope.channelId,
                            scope.accountId, scope.groupRoute,
                        ),
                    )
                ) return
                val inboundSegments = routes.inboundSegments(item.id)
                val readyImages = inboundSegments.filter {
                    it.kind == INBOUND_SEGMENT_IMAGE && it.projectionStatus == INBOUND_SEGMENT_IMAGE_READY &&
                        it.privatePath != null && it.byteSize != null && it.mediaType != null
                }
                if (item.text.isBlank() && readyImages.isEmpty()) {
                    val candidatePaths = inboundSegments.mapNotNull { it.privatePath }
                    repository.database.withTransaction {
                        routes.clearInboundMediaPaths(item.id)
                        routes.updateInboundStatus(item.id, INBOUND_STATUS_UNSUPPORTED_MEDIA, System.currentTimeMillis())
                    }
                    releaseInboundAssetLeases(candidatePaths)
                    repository.cleanupUnreferencedAssets(candidatePaths)
                    continue
                }
                val pureText = inboundSegments.isNotEmpty() && inboundSegments.all {
                    it.kind == INBOUND_SEGMENT_TEXT && it.projectionStatus == INBOUND_SEGMENT_TEXT_READY
                }
                if (pureText && item.text.trimStart().startsWith('/')) {
                    if (!processPlatformSlashCommand(item, sessionId)) return
                    continue
                }
                val session = repository.database.conversationDao().get(sessionId) ?: run {
                    retireQueuedPlatformInbound(item)
                    continue
                }
                repository.reconcileHistoryProjectionOutbox(sessionId)
                repository.reconcileDeliveredHistoryMessages(sessionId)
                val snapshot = try {
                    runSnapshot(session)
                } catch (_: Exception) {
                    return
                }
                val prepared = try {
                    val executionId = UUID.randomUUID().toString()
                    val attemptId = UUID.randomUUID().toString()
                    withActiveInboundPlatformHandle(identity) { handle ->
                        repository.database.withTransaction {
                            val current = repository.database.conversationDao().get(sessionId) ?: return@withTransaction null
                            if (repository.database.turnDao().isRunning(sessionId)) return@withTransaction null
                            val settings = (handle as? QqPlatformSettingsHandle)?.settings?.value ?: return@withTransaction null
                            if (!isInboundPlatformInstanceActive(identity) || handle.platformId != QQ_PLATFORM_ID ||
                                platformAccountGate(handle.state.value.accountId, item.accountId) != PlatformAccountGate.MATCH ||
                                settings.revision != item.policyRevision || !inboundPolicyAllows(item, settings.settings)
                            ) return@withTransaction null
                            val currentInbox = routes.queuedForSession(sessionId).firstOrNull { it.id == item.id }
                                ?: return@withTransaction null
                            if (scope != null && !canStartQqGroupTrigger(
                                    currentInbox, routes.pendingQqGroupTriggersInReceiptOrder(
                                        scope.pluginId, scope.installationInstanceId, scope.channelId,
                                        scope.accountId, scope.groupRoute,
                                    ),
                                )
                            ) return@withTransaction null
                            val persona = repository.database.personaDao().get(current.personaId)
                                ?: return@withTransaction null
                            val sequence = current.nextTurnSequence
                            val startedAt = System.currentTimeMillis()
                            val queuedMedia = routes.inboundSegments(currentInbox.id)
                            val images = queuedMedia.filter {
                                it.kind == INBOUND_SEGMENT_IMAGE && it.projectionStatus == INBOUND_SEGMENT_IMAGE_READY &&
                                    it.privatePath != null && it.byteSize != null && it.mediaType != null
                            }
                            val userMessageId = stableHistoryMessageId("platform-inbound:${currentInbox.id}")
                            val turn = TurnEntity(
                                sessionId = current.id,
                                sequence = sequence,
                                executionId = executionId,
                                attemptId = attemptId,
                                status = TURN_STATUS_RUNNING,
                                startedAt = startedAt,
                                finishedAt = null,
                                personaId = persona.id,
                                personaName = persona.name,
                                personaPrompt = persona.prompt,
                                primaryServiceId = snapshot.primary.persistedServiceId,
                                primaryModelId = snapshot.primary.modelId,
                                visionServiceId = snapshot.vision?.persistedServiceId,
                                visionModelId = snapshot.vision?.modelId,
                                failureKind = null,
                                retryable = false,
                            )
                            repository.database.turnDao().insert(turn)
                            val messageIndex = repository.database.messageDao().nextIndex(current.id, sequence)
                            repository.database.messageDao().insert(
                                MessageEntity(
                                    id = userMessageId,
                                    sessionId = current.id,
                                    turnSequence = sequence,
                                    messageIndex = messageIndex,
                                    role = MESSAGE_ROLE_USER,
                                    text = currentInbox.text,
                                    category = MESSAGE_CATEGORY_OUTBOX,
                                    status = null,
                                    author = currentInbox.actorId,
                                ),
                            )
                            images.forEach { image ->
                                repository.database.attachmentDao().insert(
                                    AttachmentEntity(
                                        id = "${currentInbox.id}:${image.segmentIndex}",
                                        messageId = userMessageId,
                                        privatePath = requireNotNull(image.privatePath),
                                        mediaType = requireNotNull(image.mediaType),
                                        byteSize = requireNotNull(image.byteSize),
                                    ),
                                )
                            }
                            routes.clearInboundMediaPaths(currentInbox.id)
                            repository.database.platformRouteDao().insertTurnRoute(
                                PlatformTurnRouteEntity(
                                    sessionId = current.id,
                                    turnSequence = sequence,
                                    pluginId = currentInbox.pluginId,
                                    installationInstanceId = currentInbox.installationInstanceId,
                                    channelId = currentInbox.channelId,
                                    accountId = currentInbox.accountId,
                                    conversationId = currentInbox.conversationId,
                                    actorId = currentInbox.actorId,
                                    targetChannelId = currentInbox.targetChannelId.orEmpty(),
                                    targetConversationId = currentInbox.targetConversationId.orEmpty(),
                                    targetAccountId = currentInbox.targetAccountId.orEmpty(),
                                    targetActorId = currentInbox.targetActorId.orEmpty(),
                                    referenceMessageId = currentInbox.referenceMessageId,
                                ),
                            )
                            check(routes.markRunning(item.id, sequence, startedAt) == 1)
                            repository.database.conversationDao().update(
                                current.copy(
                                    title = current.title ?: firstTurnTitle(currentInbox.text, hasImage = images.isNotEmpty()),
                                    nextTurnSequence = sequence + 1,
                                    unread = viewedSessionId.value != sessionId,
                                    lastActivityAt = startedAt,
                                ),
                            )
                            StartTurn(
                                turn,
                                userMessageId,
                                PersonaPrompt(persona.id, persona.name, persona.prompt),
                                current.kind,
                                images.mapNotNull { it.privatePath }.distinct(),
                            )
                        }
                    }
                } catch (cancelled: CancellationException) {
                    snapshot.close()
                    throw cancelled
                } catch (_: Exception) {
                    snapshot.close()
                    return
                }
                if (prepared == null) {
                    snapshot.close()
                    return
                }
                try {
                    repository.reconcileHistoryProjectionOutbox(sessionId)
                    val projected = historyStore.message(sessionId, prepared.userMessageId)
                    check(projected != null &&
                        projected.attachments.map(SessionHistoryAttachment::privatePath).toSet() ==
                            prepared.transferredAssetPaths.toSet()
                    ) { "Platform input could not be projected into session history." }
                } catch (cancelled: CancellationException) {
                    failUnlaunchedPlatformTurn(item.id, prepared.turn)
                    snapshot.close()
                    throw cancelled
                } catch (_: Exception) {
                    failUnlaunchedPlatformTurn(item.id, prepared.turn)
                    snapshot.close()
                    return
                }
                releaseInboundAssetLeases(prepared.transferredAssetPaths)
                launchExecution(
                    session = session,
                    turn = prepared.turn,
                    userMessageId = prepared.userMessageId,
                    snapshot = snapshot,
                    persona = prepared.persona,
                    sessionKind = prepared.kind,
                    platformInboxId = item.id,
                    turnInitiator = AgentTurnInitiator(
                        route = MessageRoute(item.channelId, item.conversationId, item.accountId, item.actorId),
                        messageId = item.messageId,
                    ),
                )
                return
            }
        }
    }

    private suspend fun processPlatformSlashCommand(item: PlatformInboundInboxEntity, sessionId: String): Boolean {
        val manager = pluginRuntimeManager ?: return false
        val identity = ToolInstallationIdentity(item.pluginId, item.installationInstanceId)
        val target = item.commandReceiptTarget()
        if (target == null) {
            retireQueuedPlatformInbound(item)
            return true
        }

        val database = repository.database
        val routes = database.platformRouteDao()
        var outcome: CommandExecutionOutcome? = null
        val handled = manager.withActivePluginHandle<PlatformPluginHandle, Boolean>(
            identity.pluginId,
            identity,
            PlatformPluginHandle::class.java,
        ) { platform ->
            val accountGate = platformAccountGate(platform.state.value.accountId, item.accountId)
            if (accountGate == PlatformAccountGate.WAITING_FOR_ACCOUNT) return@withActivePluginHandle false
            val settings = (platform as? QqPlatformSettingsHandle)?.settings?.value
            if (accountGate != PlatformAccountGate.MATCH || settings?.revision != item.policyRevision ||
                !isPlatformCommandReceiptStillAuthorized(item, identity, target, platform)
            ) {
                retireQueuedPlatformInbound(item)
                return@withActivePluginHandle true
            }

            val platformNames = CommandNames()
            val configuredNames = commandNamesForSession(includeAppCommands = false)
            val input = item.text.trimStart()
            val parsed = commandParser.parse(input, platformNames).let {
                if (it == CommandParseResult.NotCommand && configuredNames != platformNames) {
                    commandParser.parse(input, configuredNames)
                } else {
                    it
                }
            }

            suspend fun commitReceipt(invalidInput: Boolean): Boolean = database.withTransaction {
                val current = routes.getInbound(
                    item.pluginId,
                    item.channelId,
                    item.accountId,
                    item.conversationId,
                    item.messageId,
                )
                if (current?.status != INBOUND_STATUS_QUEUED || current.id != item.id) return@withTransaction true
                if (database.turnDao().isRunning(sessionId)) return@withTransaction false
                if (!isPlatformCommandReceiptStillAuthorized(current, identity, target, platform) ||
                    (platform as? QqPlatformSettingsHandle)?.settings?.value?.revision != current.policyRevision
                ) {
                    routes.updateInboundStatus(item.id, INBOUND_STATUS_STALE, System.currentTimeMillis())
                    return@withTransaction true
                }
                val committed = when {
                    invalidInput || parsed is CommandParseResult.Invalid ->
                        CommandExecutionOutcome(commandText.invalidCommand(platformNames.help))
                    parsed is CommandParseResult.Action ->
                        executeCommandInTransaction(sessionId, parsed.action, platformNames)
                    else -> CommandExecutionOutcome(commandText.unsupportedCommand(platformNames.help))
                }
                check(routes.queueCommandReceipt(item.id, committed.receipt, System.currentTimeMillis()) == 1)
                outcome = committed
                true
            }

            try {
                commitReceipt(invalidInput = false)
            } catch (failure: UiServiceException) {
                if (failure.issue != UiIssue.InvalidInput) throw failure
                commitReceipt(invalidInput = true)
            }
        }

        if (handled == null) {
            if (manager.instanceAvailability(identity) != PluginInstanceAvailability.INVALIDATED) return false
            retireQueuedPlatformInbound(item)
            return true
        }
        outcome?.let { committed ->
            if (committed.clearCommandMessages) commandMessages.update { it - sessionId }
            committed.restoreCheckpointId?.let { completeCheckpointRestore(sessionId, it) }
            committed.checkpointToProject?.let { historyStore.appendCheckpoint(it) }
            if (committed.removedAssetPaths.isNotEmpty()) {
                repository.cleanupUnreferencedAssets(committed.removedAssetPaths)
            }
        }
        return handled
    }

    private fun PlatformInboundInboxEntity.commandReceiptTarget(): MessageRoute? {
        val channel = targetChannelId ?: return null
        val conversation = targetConversationId ?: return null
        val account = targetAccountId ?: return null
        return MessageRoute(channel, conversation, account, targetActorId)
    }

    private fun inboundPolicyAllows(item: PlatformInboundInboxEntity, settings: QqPlatformSettings): Boolean {
        return inboundPolicyAllows(item.conversationId, item.actorId, item.historyVisibility, settings)
    }

    private suspend fun retireQueuedPlatformInbound(item: PlatformInboundInboxEntity) {
        val routes = repository.database.platformRouteDao()
        val candidatePaths = routes.inboundSegments(item.id).mapNotNull { it.privatePath }
        repository.database.withTransaction {
            routes.clearInboundMediaPaths(item.id)
            routes.updateInboundStatus(item.id, INBOUND_STATUS_STALE, System.currentTimeMillis())
        }
        releaseInboundAssetLeases(candidatePaths)
        repository.cleanupUnreferencedAssets(candidatePaths)
    }

    private fun releaseInboundAssetLeases(paths: Collection<String>) {
        paths.toSet().forEach { path -> inboundAssetLeases.remove(path)?.close() }
    }

    private suspend fun failUnlaunchedPlatformTurn(inboxId: String, turn: TurnEntity) {
        withContext(NonCancellable) {
            markUnlaunchedTurnInterrupted(turn)
            runCatching {
                repository.database.withTransaction {
                    repository.database.platformRouteDao().updateInboundStatus(
                        inboxId,
                        INBOUND_STATUS_FAILED,
                        System.currentTimeMillis(),
                    )
                }
            }
        }
    }

    private fun inboundPolicyAllows(
        conversationId: String,
        actorId: String,
        historyVisibility: String,
        settings: QqPlatformSettings,
    ): Boolean {
        if (historyVisibility == PlatformHistoryVisibility.GROUP_PUBLIC.name) {
            val groupId = conversationId.removePrefix("group:").takeIf { it.isNotBlank() }
                ?: return false
            return groupId in settings.publicGroupHistoryGroupIds
        }
        val privateUser = conversationId.removePrefix("private:")
        if (historyVisibility == PlatformHistoryVisibility.PRIVATE.name && privateUser != actorId) return false
        if (!settings.whitelistEnabled) return true
        if (actorId in settings.allowedUserIds) return true
        if (historyVisibility == PlatformHistoryVisibility.PRIVATE.name) {
            return actorId in settings.allowedPrivateUserIds ||
                actorId in settings.adminUserIds && settings.adminPrivateBypassWhitelistEnabled
        }
        if (actorId in settings.adminUserIds && settings.adminGroupBypassWhitelistEnabled) return true
        val groupMarker = ":member:"
        val memberIndex = conversationId.indexOf(groupMarker)
        if (memberIndex < 0) return false
        val groupId = conversationId.substringAfter("group:").substringBefore(groupMarker)
        return groupId in settings.allowedGroupIds ||
            com.elymbot.core.contract.QqGroupMember(actorId, groupId) in settings.allowedGroupMembers
    }

    private suspend fun authorizedGroupContext(route: PlatformTurnRouteEntity): List<AgentSupplementalContext> {
        val marker = ":member:"
        val markerIndex = route.conversationId.indexOf(marker)
        if (route.pluginId != QQ_PLATFORM_ID || route.channelId != QQ_PLATFORM_ID || markerIndex <= 6) return emptyList()
        val groupId = route.conversationId.substring(6, markerIndex)
        val identity = ToolInstallationIdentity(route.pluginId, route.installationInstanceId)
        val manager = pluginRuntimeManager ?: return emptyList()
        if (!manager.isActive(identity)) return emptyList()
        val settings = manager.withActivePluginHandle(
            pluginId = route.pluginId,
            installationIdentity = identity,
            handleType = QqPlatformSettingsHandle::class.java,
        ) { handle -> handle.settings.value.settings } ?: return emptyList()
        if (groupId !in settings.publicGroupHistoryGroupIds) return emptyList()
        val groupConversationId = "group:$groupId"
        val sharedSession = repository.database.platformRouteDao().getBinding(
            pluginId = route.pluginId,
            channelId = route.channelId,
            accountId = route.accountId,
            conversationId = groupConversationId,
        )?.sessionId ?: return emptyList()
        val rows = repository.database.platformRouteDao().recentGroupContext(
            sessionId = sharedSession,
            accountId = route.accountId,
            conversationId = groupConversationId,
            installationInstanceId = route.installationInstanceId,
            limit = MAX_SHARED_GROUP_CONTEXT_MESSAGES,
        ).asReversed()
        if (rows.isEmpty()) return emptyList()
        return listOf(
            AgentSupplementalContext(
                sourceLabel = "QQ group $groupId",
                messages = rows.map { row ->
                    AgentSupplementalContextMessage(
                        authorId = row.actorId,
                        text = row.text,
                        createdAtEpochMillis = row.receivedAtEpochMillis,
                    )
                },
            ),
        )
    }

    private fun PlatformTurnRouteEntity.toOriginRoute() = MessageRoute(
        channelId = channelId,
        conversationId = conversationId,
        accountId = accountId,
        actorId = actorId,
    )

    private fun ReplyDeliveryEntity.toMessageRoute(): MessageRoute? {
        val targetChannel = channelId ?: return null
        val targetConversation = conversationId ?: return null
        return MessageRoute(targetChannel, targetConversation, accountId, actorId)
    }

    private suspend fun startTurn(sessionId: String, text: String, image: Uri?) {
        sessionLock(sessionId).withLock {
            ensureNoActiveCompactionLocked(sessionId)
            repository.reconcileHistoryProjectionOutbox(sessionId)
            repository.reconcileDeliveredHistoryMessages(sessionId)
            reconcileControlIntentsLocked(sessionId)
            val session = repository.database.conversationDao().get(sessionId) ?: fail(UiIssue.InvalidInput)
            val active = activeExecutions[sessionId]
            if (active != null) {
                if (image != null) fail(UiIssue.InvalidInput)
                submitAppAnswerLocked(active, text)
                return@withLock
            }
            if (repository.database.turnDao().isRunning(sessionId)) fail(UiIssue.Busy)
            var importedPath: String? = null
            var importedLease: AssetReferenceLease? = null
            var persistedTurn: TurnEntity? = null
            var unlaunchedTurnFinalized = false
            try {
                val asset = image?.let {
                    repository.assets.import(it).also { copied ->
                        importedPath = copied.relativePath
                        importedLease = copied.referenceLease
                    }
                }
                val executionId = UUID.randomUUID().toString()
                val attemptId = UUID.randomUUID().toString()
                // The input must survive a missing model or a connection failure during preflight.
                val prepared = repository.database.withTransaction {
                    val conversations = repository.database.conversationDao()
                    val current = conversations.get(sessionId) ?: fail(UiIssue.InvalidInput)
                    if (repository.database.turnDao().isRunning(sessionId)) fail(UiIssue.Busy)
                    val main = conversations.getMain()
                    val scheduledTaskManagementOrigin = if (
                        conversations.countMain() == 1 &&
                        current.id == MAIN_SESSION_ID &&
                        current.kind == SESSION_KIND_MAIN &&
                        current.mainKey == MAIN_SESSION_ID &&
                        main != null &&
                        main.id == current.id &&
                        main.kind == SESSION_KIND_MAIN &&
                        main.mainKey == MAIN_SESSION_ID
                    ) {
                        ScheduledTaskManagementOrigin.APP_MAIN
                    } else {
                        null
                    }
                    val persona = repository.database.personaDao().get(current.personaId) ?: fail(UiIssue.InvalidInput)
                    val now = System.currentTimeMillis()
                    repository.database.replyDeliveryDao().cancelPendingForSession(sessionId, now)
                    repository.database.replyDeliveryDao().markSendingUnknownForSession(sessionId, now)
                    val sequence = current.nextTurnSequence
                    val userMessageId = UUID.randomUUID().toString()
                    val turn = TurnEntity(
                        sessionId = current.id,
                        sequence = sequence,
                        executionId = executionId,
                        attemptId = attemptId,
                        status = TURN_STATUS_RUNNING,
                        startedAt = System.currentTimeMillis(),
                        finishedAt = null,
                        personaId = persona.id,
                        personaName = persona.name,
                        personaPrompt = persona.prompt,
                        primaryServiceId = null,
                        primaryModelId = null,
                        visionServiceId = null,
                        visionModelId = null,
                        failureKind = null,
                        retryable = false,
                    )
                    repository.database.turnDao().insert(turn)
                    val messageIndex = repository.database.messageDao().nextIndex(current.id, sequence)
                    repository.database.messageDao().insert(
                        MessageEntity(
                            id = userMessageId,
                            sessionId = current.id,
                            turnSequence = sequence,
                            messageIndex = messageIndex,
                            role = MESSAGE_ROLE_USER,
                            text = text,
                            category = MESSAGE_CATEGORY_OUTBOX,
                            status = null,
                            author = null,
                        ),
                    )
                    asset?.let { stored ->
                        repository.database.attachmentDao().insert(
                            AttachmentEntity(
                                id = UUID.randomUUID().toString(),
                                messageId = userMessageId,
                                privatePath = stored.relativePath,
                                mediaType = stored.mediaType,
                                byteSize = stored.byteSize,
                            ),
                        )
                    }
                    val title = if (current.kind == SESSION_KIND_DEDICATED && current.title == null) {
                        firstTurnTitle(text, image != null)
                    } else {
                        current.title
                    }
                    repository.database.conversationDao().update(
                        current.copy(
                            title = title,
                            nextTurnSequence = sequence + 1,
                            lastActivityAt = System.currentTimeMillis(),
                        ),
                    )
                    StartTurn(
                        turn,
                        userMessageId,
                        PersonaPrompt(persona.id, persona.name, persona.prompt),
                        current.kind,
                        scheduledTaskManagementOrigin = scheduledTaskManagementOrigin,
                    )
                }
                persistedTurn = prepared.turn
                importedLease?.close()
                importedLease = null
                importedPath = null

                try {
                    repository.reconcileHistoryProjectionOutbox(sessionId)
                    check(historyStore.message(sessionId, prepared.userMessageId) != null) {
                        "Turn input could not be projected into session history."
                    }
                } catch (cancelled: CancellationException) {
                    markUnlaunchedTurnInterrupted(prepared.turn)
                    unlaunchedTurnFinalized = true
                    throw cancelled
                } catch (_: Exception) {
                    markUnlaunchedTurnInterrupted(prepared.turn)
                    unlaunchedTurnFinalized = true
                    return@withLock
                }

                var snapshot: RunSnapshot? = null
                try {
                    val preparedSnapshot = runSnapshot(session)
                    snapshot = preparedSnapshot
                    val turnWithModel = repository.database.withTransaction {
                        val current = repository.database.turnDao().get(sessionId, prepared.turn.sequence)
                            ?: return@withTransaction null
                        if (current.executionId != prepared.turn.executionId ||
                            current.attemptId != prepared.turn.attemptId ||
                            current.status != TURN_STATUS_RUNNING
                        ) {
                            return@withTransaction null
                        }
                        val updated = current.copy(
                            primaryServiceId = preparedSnapshot.primary.persistedServiceId,
                            primaryModelId = preparedSnapshot.primary.modelId,
                            visionServiceId = preparedSnapshot.vision?.persistedServiceId,
                            visionModelId = preparedSnapshot.vision?.modelId,
                        )
                        repository.database.turnDao().update(updated)
                        updated
                    }
                    if (turnWithModel == null) {
                        markUnlaunchedTurnInterrupted(prepared.turn)
                        unlaunchedTurnFinalized = true
                        return@withLock
                    }
                    val appTurnInitiator = AgentTurnInitiator(
                        route = MessageRoute(APP_CHANNEL_ID, sessionId, actorId = APP_USER_ID),
                        messageId = prepared.userMessageId,
                    )
                    val authorizedTurnInitiator = prepared.scheduledTaskManagementOrigin?.let { origin ->
                        appTurnInitiator.withHostScheduledTaskManagementOrigin(origin)
                    } ?: appTurnInitiator
                    launchExecution(
                        session,
                        turnWithModel,
                        prepared.userMessageId,
                        preparedSnapshot,
                        prepared.persona,
                        prepared.kind,
                        turnInitiator = authorizedTurnInitiator,
                    )
                    snapshot = null
                } catch (cancelled: CancellationException) {
                    finishUnlaunchedTurn(
                        turn = prepared.turn,
                        status = TURN_STATUS_INTERRUPTED,
                        failureKind = AgentFailureKind.STREAM_INTERRUPTED.name,
                        retryable = true,
                    )
                    unlaunchedTurnFinalized = true
                    throw cancelled
                } catch (failure: UiServiceException) {
                    finishUnlaunchedTurn(
                        turn = prepared.turn,
                        status = TURN_STATUS_FAILED,
                        failureKind = TURN_FAILURE_UI_ISSUE_PREFIX + failure.issue.name,
                        retryable = true,
                    )
                    unlaunchedTurnFinalized = true
                } catch (_: Exception) {
                    markUnlaunchedTurnInterrupted(prepared.turn)
                    unlaunchedTurnFinalized = true
                } finally {
                    snapshot?.close()
                }
            } catch (failure: Throwable) {
                if (failure is CancellationException && unlaunchedTurnFinalized) throw failure
                val savedTurn = persistedTurn
                importedLease?.close()
                if (savedTurn == null) {
                    repository.assets.delete(importedPath)
                } else {
                    if (!unlaunchedTurnFinalized) {
                        markUnlaunchedTurnInterrupted(savedTurn)
                        if (importedPath != null) {
                            repository.cleanupUnreferencedAssets(listOf(importedPath))
                        }
                    }
                }
                if (savedTurn == null || failure is CancellationException || failure !is Exception) throw failure
            }
        }
    }

    /** Requires the session lock. A control is durable before it reaches the runtime mailbox. */
    private suspend fun submitAppAnswerLocked(execution: ActiveExecution, text: String) {
        submitAppTurnControlLocked(execution, SESSION_CONTROL_ACTION_ANSWER, text)
    }

    /** Requires the session lock; no path waits for a Core phase transition while holding it. */
    private suspend fun submitAppTurnControlLocked(
        execution: ActiveExecution,
        actionName: String,
        text: String? = null,
        platformCandidate: PlatformInboundInboxEntity? = null,
    ) {
        ensureNoActiveCompactionLocked(execution.sessionId)
        val control = agentRuntime as? AgentRuntimeControl ?: fail(UiIssue.Busy)
        if (text != null && text.isBlank()) fail(UiIssue.InvalidInput)
        val key = execution.executionKey()
        val principal = if (platformCandidate == null) {
            if (!execution.isAppInitiatedTurn()) fail(UiIssue.Busy)
            if (repository.database.platformRouteDao().getForSession(execution.sessionId) != null) {
                fail(UiIssue.ReadOnlyConversation)
            }
            MessageRoute(APP_CHANNEL_ID, execution.sessionId, actorId = APP_USER_ID)
        } else {
            if (!isAuthorizedPlatformTurnControl(execution, platformCandidate)) fail(UiIssue.Busy)
            MessageRoute(
                platformCandidate.channelId, platformCandidate.conversationId,
                platformCandidate.accountId, platformCandidate.actorId,
            )
        }
        val initialSnapshot = agentExecutionSnapshots.value[execution.sessionId]
        val initialTurn = repository.database.turnDao().get(execution.sessionId, execution.turnSequence)
        if (!execution.isControlPhaseAllowed(actionName, initialSnapshot?.phase) ||
            activeExecutions[execution.sessionId] !== execution ||
            initialSnapshot?.executionKey != key ||
            initialTurn?.matches(key) != true
        ) {
            fail(UiIssue.Busy)
        }

        val controlId = UUID.randomUUID().toString()
        val createdAt = System.currentTimeMillis()
        val intent = SessionControlIntentEntity(
            controlId = controlId,
            sessionId = key.sessionId,
            executionId = key.executionId,
            attemptId = key.attemptId,
            turnSequence = key.turnSequence,
            principalChannelId = principal.channelId,
            principalConversationId = principal.conversationId,
            principalAccountId = principal.accountId,
            principalActorId = principal.actorId,
            action = actionName,
            messageText = text,
            createdAtEpochMillis = createdAt,
            status = SESSION_CONTROL_STATUS_PERSISTED,
            resultCode = null,
            updatedAtEpochMillis = createdAt,
        )
        repository.database.withTransaction {
            val currentTurn = repository.database.turnDao().get(key.sessionId, key.turnSequence)
            val currentSnapshot = agentExecutionSnapshots.value[key.sessionId]
            if (platformCandidate == null && repository.database.platformRouteDao().getForSession(key.sessionId) != null) {
                fail(UiIssue.ReadOnlyConversation)
            }
            if (activeExecutions[key.sessionId] !== execution ||
                currentSnapshot == null ||
                currentSnapshot.executionKey != key ||
                !execution.isControlPhaseAllowed(actionName, currentSnapshot.phase) ||
                currentTurn?.matches(key) != true
            ) {
                fail(UiIssue.Busy)
            }
            if (actionName in setOf(SESSION_CONTROL_ACTION_PAUSE, SESSION_CONTROL_ACTION_RESUME) &&
                repository.database.sessionControlIntentDao().forSession(key.sessionId).any { existing ->
                    existing.status == SESSION_CONTROL_STATUS_ACCEPTED &&
                        existing.executionId == key.executionId &&
                        existing.attemptId == key.attemptId &&
                        existing.action in setOf(SESSION_CONTROL_ACTION_PAUSE, SESSION_CONTROL_ACTION_RESUME)
                }
            ) {
                fail(UiIssue.Busy)
            }
            repository.database.sessionControlIntentDao().insert(intent)
            if (platformCandidate != null) {
                val routes = repository.database.platformRouteDao()
                val current = routes.inboundById(platformCandidate.id)
                if (current?.status != INBOUND_STATUS_QUEUED || current != platformCandidate) fail(UiIssue.Busy)
                routes.updateInboundStatus(platformCandidate.id, "CONTROL_PENDING", createdAt)
            }
            if (text != null) {
                repository.database.messageDao().insert(
                    MessageEntity(
                        id = controlId,
                        sessionId = key.sessionId,
                        turnSequence = key.turnSequence,
                        messageIndex = repository.database.messageDao().nextIndex(key.sessionId, key.turnSequence),
                        role = "ANCHOR",
                        text = "",
                        category = MESSAGE_CATEGORY_POSITION_ANCHOR,
                        status = null,
                        author = null,
                    ),
                )
            }
        }

        val controlCurrent = if (platformCandidate == null) {
            isAppTurnControlCurrent(execution, actionName)
        } else {
            isPlatformTurnControlCurrent(execution, actionName, platformCandidate)
        }
        if (!controlCurrent) {
            withContext(NonCancellable) {
                repository.database.withTransaction {
                    repository.database.sessionControlIntentDao().markRejected(
                        controlId, AgentControlRejection.INVALID_STATE.name, System.currentTimeMillis(),
                    )
                    platformCandidate?.let {
                        repository.database.platformRouteDao().updateInboundStatus(it.id, INBOUND_STATUS_QUEUED, System.currentTimeMillis())
                    }
                }
            }
            fail(UiIssue.Busy)
        }

        val message = text?.let {
            AgentMessage(
                messageId = controlId,
                createdAtEpochMillis = createdAt,
                origin = principal,
                segments = listOf(AgentMessageSegment.Text(it)),
            )
        }
        val coreAction = when (actionName) {
            SESSION_CONTROL_ACTION_ANSWER -> AgentControlAction.Answer(checkNotNull(message))
            SESSION_CONTROL_ACTION_PAUSE -> AgentControlAction.Pause
            SESSION_CONTROL_ACTION_RESUME -> AgentControlAction.Resume
            SESSION_CONTROL_ACTION_STEER -> AgentControlAction.Steer(checkNotNull(message))
            else -> error("Unsupported App session control action.")
        }
        val result = try {
            control.control(
                AgentControlRequest(
                    executionKey = key,
                    controlId = controlId,
                    principal = principal,
                    action = coreAction,
                ),
            )
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                markControlUnknown(controlId, platformCandidate, "CONTROL_CANCELLED")
            }
            throw cancelled
        } catch (_: Exception) {
            withContext(NonCancellable) {
                markControlUnknown(controlId, platformCandidate, "CONTROL_RESULT_UNKNOWN")
            }
            fail(UiIssue.Failed)
        }

        when (result) {
            AgentControlResult.Accepted -> {
                withContext(NonCancellable) {
                    repository.database.withTransaction {
                        val changed = repository.database.sessionControlIntentDao().markAccepted(
                            controlId,
                            System.currentTimeMillis(),
                        )
                        if (changed != 1) error("Accepted control intent could not be durably acknowledged.")
                        platformCandidate?.let {
                            repository.database.platformRouteDao().updateInboundStatus(it.id, "CONTROLLED", System.currentTimeMillis())
                        }
                        if (text != null) promoteTextControlPositionToProjectionOutbox(controlId, text)
                    }
                }
                if (text != null) {
                    var projectionFailed = false
                    // JSONL projection is part of successful steering; an accepted outbox is never replayed to Core.
                    withContext(NonCancellable) {
                        try {
                            projectAcceptedControlIntentLocked(controlId)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            projectionFailed = true
                        }
                    }
                    if (projectionFailed && actionName == SESSION_CONTROL_ACTION_STEER) fail(UiIssue.Failed)
                }
            }

            is AgentControlResult.Rejected -> {
                withContext(NonCancellable) {
                    repository.database.withTransaction {
                        repository.database.sessionControlIntentDao().markRejected(
                            controlId, result.reason.name, System.currentTimeMillis(),
                        )
                        platformCandidate?.let {
                            repository.database.platformRouteDao().updateInboundStatus(it.id, INBOUND_STATUS_QUEUED, System.currentTimeMillis())
                        }
                    }
                }
                fail(UiIssue.Busy)
            }
        }
    }

    private suspend fun markControlUnknown(
        controlId: String,
        candidate: PlatformInboundInboxEntity?,
        reason: String,
    ) {
        repository.database.withTransaction {
            repository.database.sessionControlIntentDao().markUnknown(controlId, reason, System.currentTimeMillis())
            candidate?.let {
                repository.database.platformRouteDao().updateInboundStatus(it.id, INBOUND_STATUS_FAILED_UNKNOWN, System.currentTimeMillis())
            }
        }
    }

    /** Rechecks the live handle, policy and both member bindings before any control reaches Core. */
    private suspend fun isAuthorizedPlatformTurnControl(
        execution: ActiveExecution,
        candidate: PlatformInboundInboxEntity,
        pending: Boolean = false,
    ): Boolean {
        val inboxId = execution.platformInboxId ?: return false
        if (execution.scheduledRun != null) return false
        val identity = ToolInstallationIdentity(candidate.pluginId, candidate.installationInstanceId)
        if (!isInboundPlatformInstanceActive(identity)) return false
        return withActiveInboundPlatformHandle(identity) { handle ->
            val settings = (handle as? QqPlatformSettingsHandle)?.settings?.value ?: return@withActiveInboundPlatformHandle false
            val account = handle.state.value.accountId
            if (handle.platformId != QQ_PLATFORM_ID || settings.revision != candidate.policyRevision ||
                platformAccountGate(account, candidate.accountId) != PlatformAccountGate.MATCH
            ) return@withActiveInboundPlatformHandle false
            val routes = repository.database.platformRouteDao()
            val running = routes.inboundById(inboxId) ?: return@withActiveInboundPlatformHandle false
            val current = routes.inboundById(candidate.id) ?: return@withActiveInboundPlatformHandle false
            val expected = if (pending) candidate.copy(status = "CONTROL_PENDING", updatedAtEpochMillis = current.updatedAtEpochMillis) else candidate
            if (current != expected || running.turnSequence != execution.turnSequence ||
                !inboundPolicyAllows(running, settings.settings) || !inboundPolicyAllows(current, settings.settings) ||
                !isAuthorizedQqMemberTurnControl(
                    running, if (pending) current.copy(status = INBOUND_STATUS_QUEUED) else current,
                    execution.turnInitiator, identity, account,
                )
            ) return@withActiveInboundPlatformHandle false
            val binding = routes.getForSession(execution.sessionId) ?: return@withActiveInboundPlatformHandle false
            binding.pluginId == identity.pluginId && binding.installationInstanceId == identity.instanceId &&
                binding.channelId == running.channelId && binding.accountId == running.accountId &&
                binding.conversationId == running.conversationId && binding.actorId == running.actorId &&
                binding.historyVisibility == running.historyVisibility
        } ?: false
    }

    private suspend fun isPlatformTurnControlCurrent(
        execution: ActiveExecution,
        actionName: String,
        candidate: PlatformInboundInboxEntity,
    ): Boolean {
        val key = execution.executionKey()
        val turn = repository.database.turnDao().get(key.sessionId, key.turnSequence)
        val snapshot = agentExecutionSnapshots.value[key.sessionId]
        return activeExecutions[key.sessionId] === execution && snapshot?.executionKey == key &&
            execution.isControlPhaseAllowed(actionName, snapshot.phase) && turn?.matches(key) == true &&
            isAuthorizedPlatformTurnControl(execution, candidate, pending = true)
    }

    private suspend fun isAppTurnControlCurrent(execution: ActiveExecution, actionName: String): Boolean {
        val key = execution.executionKey()
        val turn = repository.database.turnDao().get(key.sessionId, key.turnSequence)
        val snapshot = agentExecutionSnapshots.value[key.sessionId]
        return activeExecutions[key.sessionId] === execution &&
            repository.database.platformRouteDao().getForSession(key.sessionId) == null &&
            snapshot != null && snapshot.executionKey == key &&
            execution.isControlPhaseAllowed(actionName, snapshot.phase) &&
            turn?.matches(key) == true &&
            execution.isAppInitiatedTurn()
    }

    /** Requires the session lock. PERSISTED controls are never replayed without a Core checkpoint. */
    private suspend fun reconcileControlIntentsLocked(sessionId: String) {
        val dao = repository.database.sessionControlIntentDao()
        dao.markPersistedUnknownForSession(sessionId, System.currentTimeMillis())
        for (intent in dao.acceptedForSession(sessionId)) {
            val turn = repository.database.turnDao().get(intent.sessionId, intent.turnSequence)
            val expectedPrincipal = MessageRoute(APP_CHANNEL_ID, intent.sessionId, actorId = APP_USER_ID)
            val principalMatches = intent.principalChannelId == expectedPrincipal.channelId &&
                intent.principalConversationId == expectedPrincipal.conversationId &&
                intent.principalAccountId == expectedPrincipal.accountId &&
                intent.principalActorId == expectedPrincipal.actorId
            val platformRoute = if (!principalMatches) {
                repository.database.platformRouteDao().getTurnRoute(intent.sessionId, intent.turnSequence)
            } else null
            val platformPrincipalMatches = platformRoute != null && platformRoute.pluginId == QQ_PLATFORM_ID &&
                platformRoute.channelId == intent.principalChannelId &&
                platformRoute.conversationId == intent.principalConversationId &&
                platformRoute.accountId == intent.principalAccountId && platformRoute.actorId == intent.principalActorId &&
                intent.action in setOf(SESSION_CONTROL_ACTION_ANSWER, SESSION_CONTROL_ACTION_STEER)
            val sameTurn = turn != null && turn.status != TURN_STATUS_RETIRED &&
                turn.executionId == intent.executionId && turn.attemptId == intent.attemptId
            if ((!principalMatches && !platformPrincipalMatches) || !sameTurn) {
                withContext(NonCancellable) {
                    dao.markAcceptedUnknown(intent.controlId, "EXECUTION_UNAVAILABLE", System.currentTimeMillis())
                }
                continue
            }
            when (intent.action) {
                SESSION_CONTROL_ACTION_ANSWER, SESSION_CONTROL_ACTION_STEER -> {
                    if (intent.messageText.isNullOrBlank()) {
                        withContext(NonCancellable) {
                            dao.markAcceptedUnknown(intent.controlId, "CONTROL_TEXT_UNAVAILABLE", System.currentTimeMillis())
                        }
                    } else {
                        projectAcceptedControlIntentLocked(intent.controlId)
                    }
                }

                SESSION_CONTROL_ACTION_PAUSE, SESSION_CONTROL_ACTION_RESUME -> {
                    val active = activeExecutions[sessionId]
                    val key = AgentExecutionKey(sessionId, intent.executionId, intent.attemptId, intent.turnSequence)
                    val snapshot = agentExecutionSnapshots.value[sessionId]
                    if (active == null || active.executionKey() != key || !active.isAppInitiatedTurn() || turn?.matches(key) != true) {
                        withContext(NonCancellable) {
                            dao.markAcceptedUnknown(intent.controlId, "EXECUTION_NOT_LIVE", System.currentTimeMillis())
                        }
                    } else {
                        val expectedPhase = when (intent.action) {
                            SESSION_CONTROL_ACTION_PAUSE -> AgentExecutionPhase.PAUSED
                            else -> AgentExecutionPhase.RUNNING
                        }
                        val sourcePhase = when (intent.action) {
                            SESSION_CONTROL_ACTION_PAUSE -> AgentExecutionPhase.RUNNING
                            else -> AgentExecutionPhase.PAUSED
                        }
                        when (snapshot?.takeIf { it.executionKey == key }?.phase) {
                            expectedPhase -> dao.markPhaseObserved(
                                sessionId = sessionId,
                                executionId = key.executionId,
                                attemptId = key.attemptId,
                                turnSequence = key.turnSequence,
                                action = intent.action,
                                updatedAt = System.currentTimeMillis(),
                            )

                            sourcePhase -> Unit
                            else -> withContext(NonCancellable) {
                                dao.markAcceptedUnknown(intent.controlId, "PHASE_TRANSITION_UNRESOLVED", System.currentTimeMillis())
                            }
                        }
                    }
                }

                else -> withContext(NonCancellable) {
                    dao.markAcceptedUnknown(intent.controlId, "UNSUPPORTED_CONTROL_ACTION", System.currentTimeMillis())
                }
            }
        }
    }

    /** Requires the session lock; successful projection is idempotent by the stable control ID. */
    private suspend fun projectAcceptedControlIntentLocked(controlId: String) {
        val dao = repository.database.sessionControlIntentDao()
        val intent = dao.get(controlId) ?: return
        if (intent.status != SESSION_CONTROL_STATUS_ACCEPTED) return
        val text = intent.messageText ?: error("Accepted control intent has no recoverable text.")
        val turn = repository.database.turnDao().get(intent.sessionId, intent.turnSequence)
            ?: error("Accepted control intent turn is unavailable.")
        check(turn.status != TURN_STATUS_RETIRED && turn.executionId == intent.executionId && turn.attemptId == intent.attemptId) {
            "Accepted control intent no longer belongs to the current turn attempt."
        }

        val existingHistory = historyStore.message(intent.sessionId, controlId)
        if (existingHistory != null) {
            val row = repository.database.messageDao().get(controlId)
                ?: error("Accepted control position reservation is unavailable.")
            check(
                existingHistory == SessionHistoryMessage(
                    id = controlId,
                    sessionId = intent.sessionId,
                    turnSequence = intent.turnSequence,
                    messageIndex = row.messageIndex,
                    role = MESSAGE_ROLE_USER,
                    text = text,
                    category = MESSAGE_CATEGORY_HISTORY,
                    createdAtEpochMillis = intent.createdAtEpochMillis,
                ),
            ) { "JSONL history disagrees with the accepted control intent or its reserved position." }
            check(row.sessionId == intent.sessionId && row.turnSequence == intent.turnSequence) {
                "Accepted control position belongs to a different session turn."
            }

            repository.database.withTransaction {
                val latestIntent = dao.get(controlId)
                    ?: error("Accepted control intent disappeared before projection finalization.")
                check(latestIntent.status == SESSION_CONTROL_STATUS_ACCEPTED &&
                    latestIntent.action in setOf(SESSION_CONTROL_ACTION_ANSWER, SESSION_CONTROL_ACTION_STEER) &&
                    latestIntent.sessionId == intent.sessionId &&
                    latestIntent.turnSequence == intent.turnSequence &&
                    latestIntent.executionId == intent.executionId &&
                    latestIntent.attemptId == intent.attemptId &&
                    latestIntent.messageText == text &&
                    latestIntent.createdAtEpochMillis == intent.createdAtEpochMillis
                ) { "Accepted control intent changed before projection finalization." }
                val latestTurn = repository.database.turnDao().get(intent.sessionId, intent.turnSequence)
                check(latestTurn?.status != TURN_STATUS_RETIRED &&
                    latestTurn?.executionId == intent.executionId &&
                    latestTurn.attemptId == intent.attemptId
                ) { "Accepted control intent no longer belongs to the current turn attempt." }
                val current = repository.database.messageDao().get(controlId)
                    ?: error("Accepted control position reservation disappeared before projection finalization.")
                check(current.sessionId == intent.sessionId && current.turnSequence == intent.turnSequence &&
                    current.messageIndex == existingHistory.messageIndex
                ) { "Accepted control position changed before projection finalization." }
                when (current.category) {
                    MESSAGE_CATEGORY_POSITION_ANCHOR -> check(current.role == "ANCHOR" && current.text.isEmpty() &&
                        current.status == null && current.author == null && current.scheduledTaskId == null
                    ) { "Accepted control position anchor is not empty." }

                    MESSAGE_CATEGORY_PROJECTION_OUTBOX -> check(current.role == MESSAGE_ROLE_USER &&
                        current.text == text && current.status == null && current.author == null &&
                        current.scheduledTaskId == null
                    ) { "Accepted control projection outbox disagrees with its durable intent." }

                    else -> error("Accepted control has no reusable history position reservation.")
                }
                repository.database.messageDao().update(
                    current.copy(
                        role = "ANCHOR",
                        text = "",
                        category = MESSAGE_CATEGORY_POSITION_ANCHOR,
                        status = null,
                        author = null,
                        scheduledTaskId = null,
                    ),
                )
                repository.database.attachmentDao().deleteForMessage(controlId)
                check(dao.markProjected(controlId, System.currentTimeMillis()) == 1) {
                    "Projected control intent could not be durably acknowledged."
                }
            }
            return
        }

        repository.database.withTransaction {
            promoteTextControlPositionToProjectionOutbox(controlId, text)
        }
        repository.appendHistoryMessage(
            SessionHistoryMessage(
                id = intent.controlId,
                sessionId = intent.sessionId,
                turnSequence = intent.turnSequence,
                messageIndex = 0,
                role = MESSAGE_ROLE_USER,
                text = text,
                category = MESSAGE_CATEGORY_HISTORY,
                createdAtEpochMillis = intent.createdAtEpochMillis,
            ),
        )
        withContext(NonCancellable) {
            val changed = dao.markProjected(controlId, System.currentTimeMillis())
            if (changed != 1 && dao.get(controlId)?.status != SESSION_CONTROL_STATUS_PROJECTED) {
                error("Projected control intent could not be durably acknowledged.")
            }
        }
    }

    private suspend fun promoteTextControlPositionToProjectionOutbox(controlId: String, text: String) {
        val intent = repository.database.sessionControlIntentDao().get(controlId)
            ?: error("Accepted control intent is unavailable.")
        val row = repository.database.messageDao().get(controlId)
            ?: error("Accepted control position reservation is unavailable.")
        check(row.sessionId == intent.sessionId && row.turnSequence == intent.turnSequence) {
            "Accepted control position belongs to a different session turn."
        }
        when (row.category) {
            MESSAGE_CATEGORY_POSITION_ANCHOR -> {
                check(row.role == "ANCHOR" && row.text.isEmpty()) {
                    "Accepted control position reservation is not an empty anchor."
                }
                repository.database.messageDao().update(
                    row.copy(
                        role = MESSAGE_ROLE_USER,
                        text = text,
                        category = MESSAGE_CATEGORY_PROJECTION_OUTBOX,
                        status = null,
                        author = null,
                        scheduledTaskId = null,
                    ),
                )
            }

            MESSAGE_CATEGORY_PROJECTION_OUTBOX -> check(row.role == MESSAGE_ROLE_USER && row.text == text) {
                "Accepted control projection outbox disagrees with its durable intent."
            }

            else -> error("Accepted control has no reusable history position reservation.")
        }
    }

    private fun ActiveExecution.isAppInitiatedTurn(): Boolean {
        return scheduledRun == null && platformInboxId == null &&
            hasExactTurnInitiator(
                turnInitiator = turnInitiator,
                expectedRoute = MessageRoute(APP_CHANNEL_ID, sessionId, actorId = APP_USER_ID),
                expectedMessageId = userMessageId,
            )
    }

    private fun ActiveExecution.isControlPhaseAllowed(actionName: String, phase: AgentExecutionPhase?): Boolean = when (actionName) {
        SESSION_CONTROL_ACTION_ANSWER -> phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        SESSION_CONTROL_ACTION_PAUSE -> phase == AgentExecutionPhase.RUNNING
        SESSION_CONTROL_ACTION_RESUME -> phase == AgentExecutionPhase.PAUSED
        SESSION_CONTROL_ACTION_STEER -> phase == AgentExecutionPhase.RUNNING || phase == AgentExecutionPhase.PAUSED
        else -> false
    }

    private fun ActiveExecution.canUseAppTurnControls(
        snapshot: AgentExecutionSnapshot?,
        currentTurn: TurnEntity?,
        writable: Boolean,
        pendingPhaseControl: Boolean,
    ): Boolean = writable && !pendingPhaseControl &&
        activeExecutions[sessionId] === this &&
        snapshot?.executionKey == executionKey() &&
        currentTurn?.matches(executionKey()) == true &&
        isAppInitiatedTurn()

    private fun ActiveExecution.canControlAppTurn(
        snapshot: AgentExecutionSnapshot?,
        currentTurn: TurnEntity?,
        writable: Boolean,
        pendingPhaseControl: Boolean,
        requiredPhase: AgentExecutionPhase,
    ): Boolean = canUseAppTurnControls(snapshot, currentTurn, writable, pendingPhaseControl) &&
        snapshot?.phase == requiredPhase

    private fun ActiveExecution.canSteerAppTurn(
        snapshot: AgentExecutionSnapshot?,
        currentTurn: TurnEntity?,
        writable: Boolean,
        pendingPhaseControl: Boolean,
    ): Boolean = canUseAppTurnControls(snapshot, currentTurn, writable, pendingPhaseControl) &&
        (snapshot?.phase == AgentExecutionPhase.RUNNING || snapshot?.phase == AgentExecutionPhase.PAUSED)

    private fun ActiveExecution.canAnswerAskUser(
        snapshot: AgentExecutionSnapshot?,
        currentTurn: TurnEntity?,
        originalInput: SessionHistoryMessage?,
        writable: Boolean,
    ): Boolean {
        val key = executionKey()
        return writable &&
            activeExecutions[sessionId] === this &&
            snapshot?.executionKey == key &&
            snapshot.phase == AgentExecutionPhase.WAITING_FOR_ANSWER &&
            currentTurn?.matches(key) == true &&
            originalInput?.let { message ->
                message.id == userMessageId &&
                    message.sessionId == sessionId &&
                    message.turnSequence == turnSequence &&
                    message.role == MESSAGE_ROLE_USER &&
                    message.historyVisible
            } == true &&
            isAppInitiatedTurn()
    }

    private fun TurnEntity.matches(key: AgentExecutionKey): Boolean =
        sessionId == key.sessionId && sequence == key.turnSequence &&
            executionId == key.executionId && attemptId == key.attemptId && status == TURN_STATUS_RUNNING

    /** Rebuilds a suspended execution only from its exact durable turn and source records. */
    private suspend fun restoreContinuationLocked(slot: SessionContinuationSummary) {
        val key = slot.executionKey
        if (activeExecutions.containsKey(key.sessionId) ||
            repository.continuationStore.summary(key.sessionId) != slot
        ) return
        try {
            check(agentRuntime is AgentRuntimeContinuation)
            check(slot.suspension in setOf(
                AgentContinuationSuspension.PAUSED,
                AgentContinuationSuspension.WAITING_FOR_ANSWER,
                AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING,
            ))
            val turn = repository.database.turnDao().get(key.sessionId, key.turnSequence)
            check(turn?.matches(key) == true)
            val currentTurn = requireNotNull(turn)
            check(currentTurn.primaryServiceId != null && currentTurn.primaryModelId != null)
            val session = requireNotNull(repository.database.conversationDao().get(key.sessionId))
            val checkpoint = requireNotNull(repository.continuationStore.read(key))
            val input = requireNotNull(repository.continuationStore.readInput(key, slot.checkpointId))
            val persona = PersonaPrompt(currentTurn.personaId, currentTurn.personaName, currentTurn.personaPrompt)
            check(input.persona == persona && input.historyUpperBoundExclusive == key.turnSequence)
            check(input.toolScope == if (session.kind == SESSION_KIND_MAIN) ToolScope.MAIN_SESSION else ToolScope.PERSONA_SESSION)
            check((input.visionModel != null) == (currentTurn.visionServiceId != null && currentTurn.visionModelId != null))
            val message = requireNotNull(input.inputMessage)
            val userId = requireNotNull(message.messageId)
            val user = requireNotNull(historyStore.message(key.sessionId, userId))
            check(user.turnSequence == key.turnSequence && user.role == MESSAGE_ROLE_USER)
            check(input.inputParts.filterIsInstance<com.elymbot.android.data.SessionContinuationInputPart.Image>()
                .map { it.resourceId } == user.attachments.map { it.privatePath })
            val scheduled = repository.database.scheduledTaskRunInboxDao().getForTurn(key.sessionId, key.turnSequence)
            var scheduledRun: ScheduledTaskRunRequest? = null
            val initiator: AgentTurnInitiator?
            if (slot.platformInboxId != null) {
                check(scheduled == null)
                val routes = repository.database.platformRouteDao()
                val inbound = requireNotNull(routes.inboundById(slot.platformInboxId))
                val route = requireNotNull(routes.getTurnRoute(key.sessionId, key.turnSequence))
                check(inbound.sessionId == key.sessionId && inbound.turnSequence == key.turnSequence &&
                    inbound.status == INBOUND_STATUS_RUNNING && inbound.processing == "TRIGGER_AGENT" &&
                    inbound.pluginId == route.pluginId && inbound.installationInstanceId == route.installationInstanceId &&
                    inbound.channelId == route.channelId && inbound.accountId == route.accountId &&
                    inbound.conversationId == route.conversationId && inbound.actorId == route.actorId &&
                    userId == stableHistoryMessageId("platform-inbound:${inbound.id}"))
                val expected = AgentTurnInitiator(route.toOriginRoute(), inbound.messageId)
                check(checkpoint.turnInitiator == expected && message.origin == expected.route &&
                    message.target == route.toPlatformTargetRoute() && message.reference == route.toPlatformReplyReference())
                val identity = ToolInstallationIdentity(inbound.pluginId, inbound.installationInstanceId)
                when (pluginRuntimeManager?.instanceAvailability(identity) ?: PluginInstanceAvailability.ACTIVE) {
                    PluginInstanceAvailability.RESTORING, PluginInstanceAvailability.UNAVAILABLE -> return
                    PluginInstanceAvailability.INVALIDATED -> error("Platform installation is unavailable")
                    PluginInstanceAvailability.ACTIVE -> Unit
                }
                if (!isInboundPlatformInstanceActive(identity)) return
                val allowed = withActiveInboundPlatformHandle(identity) { handle ->
                    val settings = (handle as? QqPlatformSettingsHandle)?.settings?.value
                        ?: return@withActiveInboundPlatformHandle false
                    when (platformAccountGate(handle.state.value.accountId, inbound.accountId)) {
                        PlatformAccountGate.WAITING_FOR_ACCOUNT -> null
                        PlatformAccountGate.ACCOUNT_CHANGED -> false
                        PlatformAccountGate.MATCH -> {
                            val bound = if (key.sessionId == MAIN_SESSION_ID) {
                                val owner = routes.getOwnerBinding(QQ_PLATFORM_ID)
                                owner != null && owner.ownerBound && owner.installationInstanceId == identity.instanceId &&
                                    owner.accountId == inbound.accountId && owner.conversationId == inbound.conversationId &&
                                    owner.actorId == inbound.actorId
                            } else {
                                val conversation = routes.getForSession(key.sessionId)
                                conversation != null && conversation.pluginId == identity.pluginId &&
                                    conversation.installationInstanceId == identity.instanceId &&
                                    conversation.channelId == inbound.channelId && conversation.accountId == inbound.accountId &&
                                    conversation.conversationId == inbound.conversationId &&
                                    conversation.historyVisibility == inbound.historyVisibility &&
                                    (inbound.historyVisibility == PlatformHistoryVisibility.GROUP_PUBLIC.name || conversation.actorId == inbound.actorId)
                            }
                            handle.platformId == QQ_PLATFORM_ID && settings.revision == inbound.policyRevision &&
                                inboundPolicyAllows(inbound, settings.settings) && bound
                        }
                    }
                } ?: return
                check(allowed)
                if (input.supplementalContext.isNotEmpty()) {
                    val authorizedLabels = authorizedGroupContext(route).map { it.sourceLabel }.toSet()
                    check(input.supplementalContext.all { it.sourceLabel in authorizedLabels })
                }
                initiator = expected
            } else if (scheduled != null) {
                check(scheduled.status == SCHEDULED_RUN_STATUS_RUNNING &&
                    userId == stableHistoryMessageId("scheduled:${scheduled.runId}") &&
                    checkpoint.turnInitiator == null &&
                    message.origin == MessageRoute(SCHEDULED_TASK_CHANNEL_ID, scheduled.runId, actorId = SCHEDULED_TASK_ACTOR_ID))
                val host = requireNotNull(scheduledTaskHost)
                scheduledRun = scheduled.toRunRequest()
                when (host.resumeClaimedRun(scheduledRun)) {
                    ScheduledRunClaimResult.Deferred -> return
                    ScheduledRunClaimResult.Claimed -> Unit
                    else -> error("Scheduled task installation is unavailable")
                }
                initiator = null
            } else {
                val expected = AgentTurnInitiator(MessageRoute(APP_CHANNEL_ID, key.sessionId, actorId = APP_USER_ID), userId)
                check(checkpoint.turnInitiator == expected && message.origin == expected.route &&
                    message.target == null && message.reference == null && input.supplementalContext.isEmpty())
                val main = repository.database.conversationDao().getMain()
                val trustedMain = repository.database.conversationDao().countMain() == 1 &&
                    key.sessionId == MAIN_SESSION_ID && session.kind == SESSION_KIND_MAIN && session.mainKey == MAIN_SESSION_ID &&
                    main != null && main.id == session.id && main.kind == SESSION_KIND_MAIN && main.mainKey == MAIN_SESSION_ID
                initiator = expected.withHostScheduledTaskManagementOrigin(
                    ScheduledTaskManagementOrigin.APP_MAIN.takeIf { trustedMain },
                )
            }
            val snapshot = runSnapshot(session, currentTurn, input)
            try {
                launchExecution(
                    session, currentTurn, userId, snapshot, persona, session.kind,
                    scheduledRun, slot.platformInboxId, initiator, input,
                )
            } catch (failure: Throwable) {
                snapshot.close()
                throw failure
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            retireContinuationLocked(slot, stopped = false)
        }
    }

    private suspend fun retireContinuationLocked(slot: SessionContinuationSummary, stopped: Boolean) {
        val key = slot.executionKey
        val retired = repository.database.withTransaction {
            val turn = repository.database.turnDao().get(key.sessionId, key.turnSequence)
            if (turn?.matches(key) == true &&
                repository.continuationStore.discard(key, slot.checkpointId)
            ) {
                val now = System.currentTimeMillis()
                repository.database.replyDeliveryDao().cancelPendingForAttempt(key.sessionId, key.executionId, key.attemptId, now)
                repository.database.turnDao().update(requireNotNull(turn).copy(
                    status = if (stopped) TURN_STATUS_STOPPED else TURN_STATUS_INTERRUPTED,
                    finishedAt = now, failureKind = if (stopped) null else AgentFailureKind.STREAM_INTERRUPTED.name,
                    retryable = !stopped,
                ))
                slot.platformInboxId?.let {
                    repository.database.platformRouteDao().updateInboundStatus(
                        it, if (stopped) INBOUND_STATUS_STOPPED else INBOUND_STATUS_FAILED_UNKNOWN, now,
                    )
                }
                repository.database.scheduledTaskRunInboxDao().getForTurn(key.sessionId, key.turnSequence)?.let {
                    repository.database.scheduledTaskRunInboxDao().finish(
                        it.runId, if (stopped) SCHEDULED_RUN_STATUS_CANCELLED else SCHEDULED_RUN_STATUS_FAILED,
                        if (stopped) ScheduledTaskRunFailureKind.USER_CANCELLED.name else ScheduledTaskRunFailureKind.UNKNOWN.name,
                        receiptPending = true, now = now,
                    )
                }
                true
            } else {
                false
            }
        }
        if (retired) {
            suspendedSessionProtections.remove(key.sessionId)?.release()
            historyStore.appendTurnState(
                key.sessionId, key.turnSequence, if (stopped) TURN_STATUS_STOPPED else TURN_STATUS_INTERRUPTED,
            )
        }
    }

    private suspend fun launchExecution(
        session: ConversationEntity,
        turn: TurnEntity,
        userMessageId: String,
        snapshot: RunSnapshot,
        persona: PersonaPrompt = PersonaPrompt(turn.personaId, turn.personaName, turn.personaPrompt),
        sessionKind: String = session.kind,
        scheduledRun: ScheduledTaskRunRequest? = null,
        platformInboxId: String? = null,
        turnInitiator: AgentTurnInitiator? = null,
        restoredInput: SessionContinuationInput? = null,
    ) {
        val sessionProtection = toolResultFileStore.acquireSessionProtection(session.id)
        suspendedSessionProtections.remove(session.id)?.release()
        try {
            val execution = ActiveExecution(
                sessionId = session.id,
                turnSequence = turn.sequence,
                executionId = turn.executionId,
                attemptId = turn.attemptId,
                userMessageId = userMessageId,
                persona = persona,
                sessionKind = sessionKind,
                snapshot = snapshot,
                scheduledRun = scheduledRun,
                platformInboxId = platformInboxId,
                turnInitiator = turnInitiator,
                restoredInput = restoredInput,
                toolResultSessionProtection = sessionProtection,
            )
            val startup = TurnStartup()
            synchronized(execution.startupLock) {
                activeExecutions[session.id] = execution
                publishLive(
                    session.id,
                    LiveExecutionState(
                        executionId = turn.executionId,
                        attemptId = turn.attemptId,
                        issue = null,
                        running = true,
                    ),
                )
                execution.job = startup.launch(
                    scope = scope,
                    run = {
                        val shouldRun = synchronized(execution.startupLock) {
                            if (execution.stopRequested) false
                            else {
                                execution.runBodyEntered = true
                                true
                            }
                        }
                        if (shouldRun) runTurn(execution)
                    },
                    onExit = {
                        if (!execution.finalizationStarted.get()) {
                            finalizeFailedStartup(execution, sessionLockHeld = false)
                        }
                    },
                )
            }
            if (execution.job == null) finalizeFailedStartup(execution, sessionLockHeld = true)
            else startup.start()
        } catch (failure: Throwable) {
            sessionProtection.release()
            throw failure
        }
    }

    private suspend fun finalizeFailedStartup(execution: ActiveExecution, sessionLockHeld: Boolean) {
        withContext(NonCancellable) {
            val suspended = execution.restoredInput != null && hasSuspendedContinuation(execution)
            val stopped = execution.stopRequested
            val interrupted = !stopped && !suspended
            finalizeExecution(
                execution = execution,
                status = when {
                    stopped -> TURN_STATUS_STOPPED
                    suspended -> null
                    else -> TURN_STATUS_INTERRUPTED
                },
                failureKind = if (interrupted) AgentFailureKind.STREAM_INTERRUPTED.name else null,
                retryable = interrupted,
                issue = if (interrupted) UiIssue.Connection else null,
                sessionLockHeld = sessionLockHeld,
                preserveContinuation = suspended && !stopped,
            )
        }
    }

    private suspend fun hasSuspendedContinuation(execution: ActiveExecution): Boolean =
        repository.continuationStore.summary(execution.sessionId)?.let {
            it.executionKey == execution.executionKey() && it.suspension in setOf(
                AgentContinuationSuspension.PAUSED,
                AgentContinuationSuspension.WAITING_FOR_ANSWER,
                AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING,
            )
        } == true

    private suspend fun runTurn(execution: ActiveExecution) {
        var terminalStatus: String? = null
        var failureKind: String? = null
        var retryable = false
        var successfulSilence = false
        var uiIssue: UiIssue? = null
        var cancelledWithoutStop = false
        try {
            ensureSessionHistoryReady(execution.sessionId)
            execution.platformInboxId?.let { inboxId ->
                repository.database.withTransaction {
                    repository.database.platformRouteDao().clearInboundMediaPaths(inboxId)
                }
            }
            val user = historyStore.message(execution.sessionId, execution.userMessageId)
                ?: throw IllegalStateException("Turn input is unavailable")
            if (user.attachments.any { !it.mediaType.startsWith("image/") }) {
                throw IllegalArgumentException("Unsupported attachment type")
            }
            val (primary, vision) = if (execution.restoredInput != null || user.attachments.isEmpty()) {
                execution.snapshot.primary to execution.snapshot.vision
            } else {
                resolveVisionModels(execution)
            }
            val content = buildList {
                if (user.text.isNotEmpty()) add(ModelContentPart.Text(user.text))
                user.attachments.forEach { attachment ->
                    val bytes = repository.assets.file(attachment.privatePath).readBytes()
                    add(ModelContentPart.Image(bytes, attachment.mediaType))
                }
                if (isEmpty()) add(ModelContentPart.Text(user.text))
            }
            val platformRoute = repository.database.platformRouteDao().getTurnRoute(
                execution.sessionId,
                execution.turnSequence,
            )
            val registeredTools = toolRegistrations()
            val timeAwarenessForTurn = timeAwarenessPreferences.enabled.value
            val modelPluginRegistrations = if (timeAwarenessForTurn) {
                registeredTools
            } else {
                registeredTools.filterNot(::isScheduledTaskRegistration)
            }
            val requestToolRegistrations = observeScheduledTaskMutations(modelPluginRegistrations).toMutableList()
            if (timeAwarenessForTurn) requestToolRegistrations += ToolRegistration(CurrentTimeToolSource())
            val normalizedPlatformSegments = execution.platformInboxId
                ?.let { repository.database.platformRouteDao().inboundSegments(it) }
                .orEmpty()
            val supplementalContext: List<AgentSupplementalContext> =
                if (platformRoute == null) emptyList() else authorizedGroupContext(platformRoute)
            val request = AgentRequest(
                sessionId = execution.sessionId,
                executionId = execution.executionId,
                attemptId = execution.attemptId,
                turnSequence = execution.turnSequence,
                historyUpperBoundExclusive = execution.turnSequence,
                persona = execution.persona,
                primaryModel = primary.selection,
                visionModel = vision?.selection,
                currentInput = execution.restoredInput?.restoreCurrentInput { path ->
                    repository.assets.file(path).readBytes()
                } ?: execution.scheduledRun?.let { scheduledRun ->
                    scheduledTaskCurrentInput(scheduledRun.origin, content)
                } ?: ModelMessage(ModelRole.USER, content),
                toolScope = if (execution.sessionKind == SESSION_KIND_MAIN) ToolScope.MAIN_SESSION else ToolScope.PERSONA_SESSION,
                toolSources = toolSources(),
                toolRegistrations = requestToolRegistrations,
                toolAccessPolicy = toolAccessPolicy,
                inputMessage = execution.restoredInput?.inputMessage ?: AgentMessage(
                    messageId = user.id,
                    origin = platformRoute?.let { it.toOriginRoute() } ?: MessageRoute(
                        channelId = if (execution.scheduledRun == null) APP_CHANNEL_ID else SCHEDULED_TASK_CHANNEL_ID,
                        conversationId = if (execution.scheduledRun == null) execution.sessionId else execution.scheduledRun.runId,
                        actorId = if (execution.scheduledRun == null) APP_USER_ID else SCHEDULED_TASK_ACTOR_ID,
                    ),
                    target = platformRoute?.toPlatformTargetRoute(),
                    reference = platformRoute?.toPlatformReplyReference(),
                    segments = normalizedPlatformSegments.takeIf { it.isNotEmpty() }
                        ?.mapNotNull { platformSegmentToAgentMessageSegment(it) }
                        ?: buildList {
                            if (user.text.isNotEmpty()) add(AgentMessageSegment.Text(user.text))
                            user.attachments.forEach { attachment ->
                                add(
                                    AgentMessageSegment.Image(
                                        MediaResourceReference(
                                            resourceId = attachment.id,
                                            mediaType = attachment.mediaType,
                                            sizeBytes = attachment.byteSize,
                                        ),
                                    ),
                                )
                            }
                        },
                ),
                replySubmitter = askUserScopedReplySubmitter(
                    delegate = replySubmitter,
                    turnInitiator = execution.turnInitiator,
                    expectedAppRoute = MessageRoute(APP_CHANNEL_ID, execution.sessionId, actorId = APP_USER_ID),
                    expectedMessageId = execution.userMessageId,
                    isScheduledTurn = execution.scheduledRun != null,
                    isPlatformTurn = execution.platformInboxId != null,
                ),
                supplementalContext = execution.restoredInput?.supplementalContext ?: supplementalContext,
                localTimeZoneId = if (execution.restoredInput != null) execution.restoredInput.localTimeZoneId
                    else if (timeAwarenessForTurn) ZoneId.systemDefault().id else null,
                toolResultStore = toolResultFileStore,
                turnInitiator = execution.turnInitiator,
            )
            var finished: AgentEvent.Finished? = null
            val imagePaths = execution.restoredInput?.inputParts
                ?.filterIsInstance<com.elymbot.android.data.SessionContinuationInputPart.Image>()
                ?.map { it.resourceId } ?: user.attachments.map { it.privatePath }
            repository.continuationStore.register(request, imagePaths, execution.platformInboxId)
            val events = if (execution.restoredInput != null) {
                (agentRuntime as? AgentRuntimeContinuation)?.resume(request)
                    ?: throw IllegalStateException("Continuation runtime is unavailable")
            } else agentRuntime.run(request)
            events.takeWhile { event ->
                if (!event.belongsTo(execution)) {
                    return@takeWhile true
                }
                if (event is AgentEvent.Finished) {
                    finished = event
                    execution.answeredHistoryInputTurnSequences = if (
                        event.status == AgentTerminalStatus.COMPLETED && !event.successfulSilence
                    ) {
                        event.answeredHistoryInputTurnSequences
                    } else {
                        emptySet()
                    }
                    false
                } else {
                    true
                }
            }.collect { event ->
                if (!event.belongsTo(execution)) return@collect
                if (!isCurrentAttempt(execution)) return@collect
                when (event) {
                    is AgentEvent.AssistantFeedback -> persistAssistantFeedback(execution, event.text)
                    is AgentEvent.Snapshot -> publishExecutionSnapshot(execution, event.value)
                    is AgentEvent.ToolProgress -> publishToolProgress(execution, event.active)
                    is AgentEvent.Finished -> Unit
                }
            }
            val ended = finished
            if (ended == null) {
                terminalStatus = TURN_STATUS_INTERRUPTED
                failureKind = AgentFailureKind.STREAM_INTERRUPTED.name
                retryable = true
                uiIssue = UiIssue.Connection
            } else {
                terminalStatus = ended.status.toTurnStatus()
                failureKind = ended.failure?.kind?.name
                retryable = ended.failure?.retryable ?: (ended.status != AgentTerminalStatus.COMPLETED)
                successfulSilence = ended.successfulSilence
                uiIssue = ended.failure?.kind?.toUiIssue()
            }
        } catch (cancelled: CancellationException) {
            if (execution.stopRequested) {
                terminalStatus = TURN_STATUS_STOPPED
                retryable = false
            } else {
                cancelledWithoutStop = true
                terminalStatus = TURN_STATUS_INTERRUPTED
                failureKind = AgentFailureKind.STREAM_INTERRUPTED.name
                retryable = true
                uiIssue = UiIssue.Connection
                throw cancelled
            }
        } catch (failure: CapabilityProbeException) {
            val requestFailure = failure.requestFailure
            terminalStatus = requestFailure.toTurnStatus()
            failureKind = requestFailure.toStoredFailureKind()
            retryable = failure.retryable
            uiIssue = requestFailure.toUiIssue()
        } catch (failure: Throwable) {
            terminalStatus = failure.toTurnStatus()
            failureKind = failure.toStoredFailureKind()
            retryable = true
            uiIssue = failure.toUiIssue()
        } finally {
            withContext(NonCancellable) {
                val preserve = cancelledWithoutStop && !execution.stopRequested && hasSuspendedContinuation(execution)
                repository.continuationStore.unregister(execution.executionKey())
                finalizeExecution(
                    execution = execution,
                    status = if (preserve) null else terminalStatus,
                    failureKind = failureKind,
                    retryable = retryable,
                    issue = uiIssue,
                    successfulSilence = successfulSilence,
                    preserveContinuation = preserve,
                )
            }
        }
    }

    private suspend fun resolveVisionModels(execution: ActiveExecution): Pair<RunModel, RunModel?> {
        var primary = execution.snapshot.primary
        var vision = execution.snapshot.vision
        if (primary.selection.capabilities.vision == CapabilityStatus.UNKNOWN) {
            primary = probeVision(primary)
        }
        if (primary.selection.capabilities.vision == CapabilityStatus.UNSUPPORTED) {
            val configuredVision = vision ?: return primary to null
            if (configuredVision.selection.reference == primary.selection.reference) {
                vision = primary
            } else if (configuredVision.selection.capabilities.vision == CapabilityStatus.UNKNOWN) {
                vision = probeVision(configuredVision)
            }
        }
        return primary to vision
    }

    private suspend fun probeVision(model: RunModel): RunModel {
        val report = modelGateway.probeVision(model.selection.reference)
        val failure = report.failuresByTarget[ModelProbeTarget.VISION]
        if (report.vision == CapabilityStatus.UNKNOWN && failure != null) {
            throw CapabilityProbeException(failure.toModelRequestException(), failure.retryable)
        }
        saveVisionProbeIfCurrent(model, report, failure)
        val currentCapabilities = model.selection.capabilities
        val failures = currentCapabilities.failuresByTarget - ModelProbeTarget.VISION
        val updatedFailures = failure?.let { failures + (ModelProbeTarget.VISION to it) } ?: failures
        return model.copy(
            selection = model.selection.copy(
                capabilities = currentCapabilities.copy(
                    vision = report.vision,
                    failuresByTarget = updatedFailures,
                ),
            ),
        )
    }

    private suspend fun saveVisionProbeIfCurrent(
        model: RunModel,
        report: ModelCapabilityReport,
        failure: ModelProbeFailure?,
    ) {
        if (report.vision == CapabilityStatus.UNKNOWN) return
        try {
            connectionProvider.withSavedIdentity(model.connectionServiceId, model.persistedServiceId) { service ->
                val dao = repository.database.modelConfigurationDao()
                dao.upsertProbe(
                    ModelProbeEntity(
                        serviceId = model.persistedServiceId,
                        modelId = model.modelId,
                        baseUrl = service.baseUrl,
                        target = ModelProbeTarget.VISION.name,
                        status = report.vision.name,
                        failureKind = failure?.kind?.name,
                        httpStatusCode = failure?.httpStatusCode,
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A cache write must not fail the run using its captured connection.
        }
    }

    private suspend fun appendSessionHistoryMessage(message: SessionHistoryMessage): SessionHistoryMessage {
        return repository.appendHistoryMessage(message)
    }

    private fun stableHistoryMessageId(value: String): String =
        UUID.nameUUIDFromBytes("elymbot-history:$value".toByteArray(Charsets.UTF_8)).toString()

    private suspend fun persistAssistantFeedback(execution: ActiveExecution, text: String) {
        if (!isCurrentAttempt(execution)) return
        appendSessionHistoryMessage(
            SessionHistoryMessage(
                id = UUID.randomUUID().toString(),
                sessionId = execution.sessionId,
                turnSequence = execution.turnSequence,
                messageIndex = 0,
                role = MESSAGE_ROLE_ASSISTANT,
                text = text,
                category = MESSAGE_CATEGORY_FEEDBACK,
                createdAtEpochMillis = System.currentTimeMillis(),
                author = execution.persona.name,
            ),
        )
    }

    private suspend fun finishTurn(
        execution: ActiveExecution,
        status: String,
        failureKind: String?,
        retryable: Boolean,
        issue: UiIssue?,
        successfulSilence: Boolean = false,
    ) {
        sessionLock(execution.sessionId).withLock {
            finishTurnLocked(execution, status, failureKind, retryable, issue, successfulSilence)
        }
    }

    private suspend fun finishTurnLocked(
        execution: ActiveExecution,
        status: String,
        failureKind: String?,
        retryable: Boolean,
        issue: UiIssue?,
        successfulSilence: Boolean = false,
    ) {
        val finished = repository.database.withTransaction {
            val turn = repository.database.turnDao().get(execution.sessionId, execution.turnSequence)
                ?: return@withTransaction false
            if (turn.status != TURN_STATUS_RUNNING || turn.executionId != execution.executionId || turn.attemptId != execution.attemptId) {
                return@withTransaction false
            }
            repository.continuationStore.summary(execution.sessionId)?.takeIf {
                it.executionKey == execution.executionKey()
            }?.let { repository.continuationStore.discard(it.executionKey, it.checkpointId) }
            repository.database.turnDao().update(
                turn.copy(
                    status = status,
                    finishedAt = System.currentTimeMillis(),
                    failureKind = failureKind,
                    retryable = retryable,
                    successfulSilence = status == TURN_STATUS_COMPLETED && successfulSilence,
                ),
            )
            repository.database.sessionControlIntentDao().markAcceptedPhaseControlsUnknown(
                sessionId = execution.sessionId,
                executionId = execution.executionId,
                attemptId = execution.attemptId,
                turnSequence = execution.turnSequence,
                updatedAt = System.currentTimeMillis(),
            )
            execution.platformInboxId?.let { inboxId ->
                repository.database.platformRouteDao().updateInboundStatus(
                    id = inboxId,
                    status = when (status) {
                        TURN_STATUS_COMPLETED -> INBOUND_STATUS_COMPLETED
                        TURN_STATUS_STOPPED -> INBOUND_STATUS_STOPPED
                        else -> INBOUND_STATUS_FAILED
                    },
                    now = System.currentTimeMillis(),
                )
            }
            repository.database.conversationDao().setCompletionState(
                id = execution.sessionId,
                unread = viewedSessionId.value != execution.sessionId,
                lastActivityAt = System.currentTimeMillis(),
            )
            true
        }
        if (finished) {
            historyStore.appendTurnState(
                sessionId = execution.sessionId,
                turnSequence = execution.turnSequence,
                status = status,
                successfulSilence = successfulSilence,
                answeredInputTurnSequences = execution.answeredHistoryInputTurnSequences.takeIf {
                    status == TURN_STATUS_COMPLETED && !successfulSilence
                }.orEmpty(),
            )
        }
        if (finished && issue != null && activeExecutions[execution.sessionId] === execution) {
            publishLive(
                execution.sessionId,
                LiveExecutionState(
                    executionId = execution.executionId,
                    attemptId = execution.attemptId,
                    issue = issue,
                    running = false,
                ),
            )
        }
    }

    private suspend fun finalizeExecution(
        execution: ActiveExecution,
        status: String?,
        failureKind: String?,
        retryable: Boolean,
        issue: UiIssue?,
        sessionLockHeld: Boolean = false,
        successfulSilence: Boolean = false,
        preserveContinuation: Boolean = false,
    ) {
        if (!execution.finalizationStarted.compareAndSet(false, true)) return
        var finishFailure: Throwable? = null
        try {
            if (status != null) {
                try {
                    if (sessionLockHeld) finishTurnLocked(execution, status, failureKind, retryable, issue, successfulSilence)
                    else finishTurn(execution, status, failureKind, retryable, issue, successfulSilence)
                } catch (failure: Throwable) {
                    try {
                        if (sessionLockHeld) recoverInterruptedTurnLocked(execution)
                        else recoverInterruptedTurn(execution)
                        if (failure !is CancellationException) {
                            android.util.Log.w("ElymBotSession", "Turn finalization failed: ${failure.javaClass.simpleName}")
                        }
                    } catch (recoveryFailure: Throwable) {
                        failure.addSuppressed(recoveryFailure)
                        finishFailure = failure
                    }
                }
            }
            if (!preserveContinuation && execution.scheduledRun != null) {
                try {
                    finishScheduledRun(execution)
                } catch (failure: Throwable) {
                    finishFailure = finishFailure?.also { it.addSuppressed(failure) } ?: failure
                }
            }
        } finally {
            try {
                execution.snapshot.close()
            } finally {
                activeExecutions.remove(execution.sessionId, execution)
                try {
                    if (preserveContinuation) {
                        suspendedSessionProtections[execution.sessionId] = execution.toolResultSessionProtection
                    } else {
                        execution.toolResultSessionProtection.release()
                    }
                } finally {
                    clearExecutionSnapshot(execution)
                    liveExecutions.update { current ->
                        val state = current[execution.sessionId]
                        if (state?.belongsTo(execution) == true) current - execution.sessionId else current
                    }
                    if (!preserveContinuation && execution.sessionId == MAIN_SESSION_ID) {
                        scope.launch { drainScheduledTaskRuns() }
                    }
                    if (!preserveContinuation && execution.platformInboxId != null) {
                        scope.launch { drainAllPlatformInboundQueues() }
                    }
                }
            }
        }
        finishFailure?.let { throw it }
    }

    private suspend fun recoverInterruptedTurn(execution: ActiveExecution) {
        sessionLock(execution.sessionId).withLock {
            recoverInterruptedTurnLocked(execution)
        }
    }

    private suspend fun recoverInterruptedTurnLocked(execution: ActiveExecution) {
        val changed = repository.database.withTransaction {
            val turn = repository.database.turnDao().get(execution.sessionId, execution.turnSequence)
                ?: return@withTransaction false
            if (turn.executionId != execution.executionId || turn.attemptId != execution.attemptId ||
                turn.status != TURN_STATUS_RUNNING
            ) {
                return@withTransaction false
            }
            repository.database.turnDao().update(
                turn.copy(
                    status = TURN_STATUS_INTERRUPTED,
                    finishedAt = System.currentTimeMillis(),
                    failureKind = AgentFailureKind.INTERNAL.name,
                    retryable = true,
                ),
            )
            execution.platformInboxId?.let { inboxId ->
                val routes = repository.database.platformRouteDao()
                val inbox = routes.inboundById(inboxId)
                if (inbox?.sessionId == execution.sessionId && inbox.turnSequence == execution.turnSequence &&
                    inbox.status == INBOUND_STATUS_RUNNING
                ) {
                    routes.updateInboundStatus(inboxId, INBOUND_STATUS_FAILED_UNKNOWN, System.currentTimeMillis())
                }
            }
            repository.database.conversationDao().setCompletionState(
                id = execution.sessionId,
                unread = viewedSessionId.value != execution.sessionId,
                lastActivityAt = System.currentTimeMillis(),
            )
            true
        }
        if (changed) {
            val assistant = historyStore.messages(execution.sessionId).firstOrNull {
                it.turnSequence == execution.turnSequence && it.role == MESSAGE_ROLE_ASSISTANT &&
                    it.category == MESSAGE_CATEGORY_HISTORY
            }
            if (assistant != null && !repository.database.replyDeliveryDao().isCanonicalReply(assistant.id)) {
                historyStore.updateMessage(assistant.copy(status = TURN_STATUS_INTERRUPTED))
            }
            historyStore.appendTurnState(execution.sessionId, execution.turnSequence, TURN_STATUS_INTERRUPTED)
        }
    }

    private suspend fun markUnlaunchedTurnInterrupted(turn: TurnEntity) {
        finishUnlaunchedTurn(
            turn = turn,
            status = TURN_STATUS_INTERRUPTED,
            failureKind = AgentFailureKind.INTERNAL.name,
            retryable = true,
        )
    }

    private suspend fun finishUnlaunchedTurn(
        turn: TurnEntity,
        status: String,
        failureKind: String,
        retryable: Boolean,
    ) {
        withContext(NonCancellable) {
            val finishedAt = System.currentTimeMillis()
            val changed = repository.database.withTransaction {
                val current = repository.database.turnDao().get(turn.sessionId, turn.sequence)
                    ?: return@withTransaction false
                if (current.executionId != turn.executionId || current.attemptId != turn.attemptId ||
                    current.status != TURN_STATUS_RUNNING
                ) {
                    return@withTransaction false
                }
                repository.database.replyDeliveryDao().cancelPendingForAttempt(
                    sessionId = turn.sessionId,
                    executionId = turn.executionId,
                    attemptId = turn.attemptId,
                    now = finishedAt,
                )
                repository.database.replyDeliveryDao().markSendingUnknownForAttempt(
                    sessionId = turn.sessionId,
                    executionId = turn.executionId,
                    attemptId = turn.attemptId,
                    now = finishedAt,
                )
                repository.database.turnDao().update(
                    current.copy(
                        status = status,
                        finishedAt = finishedAt,
                        failureKind = failureKind,
                        retryable = retryable,
                    ),
                )
                repository.database.conversationDao().setCompletionState(
                    id = turn.sessionId,
                    unread = viewedSessionId.value != turn.sessionId,
                    lastActivityAt = finishedAt,
                )
                true
            }
            if (changed) {
                runCatching {
                    historyStore.appendTurnState(turn.sessionId, turn.sequence, status)
                }
            }
        }
    }

    private suspend fun isCurrentAttempt(execution: ActiveExecution): Boolean {
        if (activeExecutions[execution.sessionId] !== execution) return false
        val turn = repository.database.turnDao().get(execution.sessionId, execution.turnSequence) ?: return false
        return turn.status == TURN_STATUS_RUNNING && turn.executionId == execution.executionId && turn.attemptId == execution.attemptId
    }

    private suspend fun releaseDueAppTranscript(item: PendingAppTranscriptDelivery) {
        while (true) {
            awaitCompactionFinished(item.sessionId)
            var retryAfterCompaction = false
            sessionLock(item.sessionId).withLock {
                if (isCompactionActive(item.sessionId)) {
                    retryAfterCompaction = true
                    return@withLock
                }
                withContext(NonCancellable) {
                    val released = repository.database.withTransaction {
                        val deliveries = repository.database.replyDeliveryDao()
                        val currentHead = deliveries.pendingAppTranscriptSnapshot()
                            .firstOrNull { it.sessionId == item.sessionId }
                            ?: return@withTransaction false
                        if (currentHead.delivery.id != item.delivery.id) return@withTransaction false

                        val now = System.currentTimeMillis()
                        if (item.delivery.availableAtEpochMillis > now) return@withTransaction false
                        if (deliveries.releaseDueAppTranscript(item.delivery.id, now) != 1) return@withTransaction false

                        repository.database.conversationDao().setCompletionState(
                            id = item.sessionId,
                            unread = viewedSessionId.value != item.sessionId,
                            lastActivityAt = now,
                        )
                        true
                    }
                    if (released && item.delivery.historyVisibilityGate) {
                        afterAppTranscriptStateCommitted()
                        if (repository.projectDeliveredHistoryMessageWithNotification(
                                item.sessionId,
                                item.delivery.messageId,
                            ) { projection ->
                                emitDeliveredReplyNotification(projection)
                            }
                        ) {
                            notifyAskUserReplyDelivered(item.delivery.messageId)
                        }
                    }
                }
            }
            if (!retryAfterCompaction) return
        }
    }

    private suspend fun drainPlatformCommandReceipts() {
        if (pluginRuntimeManager == null) return
        platformDeliveryLock.withLock {
            val routes = repository.database.platformRouteDao()
            while (true) {
                val pending = routes.pendingCommandReceipts()
                if (pending.isEmpty()) return
                var progressed = false
                for (item in pending) {
                    when (dispatchPlatformCommandReceipt(item)) {
                        PlatformDispatchOutcome.PROCESSED -> progressed = true
                        PlatformDispatchOutcome.DEFERRED,
                        PlatformDispatchOutcome.NO_CHANGE -> Unit
                    }
                }
                if (!progressed) return
            }
        }
    }

    private suspend fun dispatchPlatformCommandReceipt(
        item: PlatformInboundInboxEntity,
    ): PlatformDispatchOutcome {
        val routes = repository.database.platformRouteDao()
        val pluginId = item.pluginId
        val instanceId = item.installationInstanceId
        if (pluginId != QQ_PLATFORM_ID || item.commandReceiptText == null) {
            return if (routes.failPendingCommandReceipt(item.id, System.currentTimeMillis()) == 1) {
                PlatformDispatchOutcome.PROCESSED
            } else {
                PlatformDispatchOutcome.NO_CHANGE
            }
        }
        val identity = ToolInstallationIdentity(pluginId, instanceId)
        when (pluginRuntimeManager?.instanceAvailability(identity)) {
            PluginInstanceAvailability.RESTORING,
            PluginInstanceAvailability.UNAVAILABLE -> return PlatformDispatchOutcome.DEFERRED
            PluginInstanceAvailability.INVALIDATED -> {
                return if (routes.failPendingCommandReceipt(item.id, System.currentTimeMillis()) == 1) {
                    PlatformDispatchOutcome.PROCESSED
                } else {
                    PlatformDispatchOutcome.NO_CHANGE
                }
            }
            PluginInstanceAvailability.ACTIVE,
            null -> Unit
        }

        val target = item.commandReceiptTarget() ?: return failPendingCommandReceipt(item)
        if (target.accountId != item.accountId) {
            return failPendingCommandReceipt(item)
        }

        var outcome = PlatformDispatchOutcome.NO_CHANGE
        val manager = pluginRuntimeManager ?: return PlatformDispatchOutcome.DEFERRED
        val handled = manager.withActivePluginHandle<PlatformPluginHandle, Boolean>(
            pluginId = identity.pluginId,
            installationIdentity = identity,
            handleType = PlatformPluginHandle::class.java,
        ) { platform ->
            when (platformAccountGate(platform.state.value.accountId, item.accountId)) {
                PlatformAccountGate.WAITING_FOR_ACCOUNT -> {
                    outcome = PlatformDispatchOutcome.DEFERRED
                    false
                }
                PlatformAccountGate.ACCOUNT_CHANGED -> {
                    outcome = failPendingCommandReceipt(item)
                    true
                }
                PlatformAccountGate.MATCH -> {
                    if (!isPlatformCommandReceiptStillAuthorized(item, identity, target, platform)) {
                        outcome = failPendingCommandReceipt(item)
                        return@withActivePluginHandle true
                    }
                    val claimed = routes.markCommandReceiptSending(item.id, System.currentTimeMillis()) == 1
                    if (!claimed) return@withActivePluginHandle false
                    if (!isPlatformCommandReceiptStillAuthorized(item, identity, target, platform)) {
                        routes.finishCommandReceipt(
                            item.id,
                            PlatformCommandReceiptStatus.FAILED,
                            System.currentTimeMillis(),
                        )
                        outcome = PlatformDispatchOutcome.PROCESSED
                        return@withActivePluginHandle true
                    }
                    val reference = item.referenceMessageId?.let { MessageReference(target, it) }
                    val result = try {
                        platform.send(
                            PlatformOutboundMessage(
                                target = target,
                                segments = listOf(AgentMessageSegment.Text(item.commandReceiptText)),
                                reference = reference,
                            ),
                        )
                    } catch (cancelled: CancellationException) {
                        withContext(NonCancellable) {
                            routes.finishCommandReceipt(
                                item.id,
                                PlatformCommandReceiptStatus.UNKNOWN,
                                System.currentTimeMillis(),
                            )
                        }
                        throw cancelled
                    } catch (_: Exception) {
                        PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.INTERNAL)
                    }
                    withContext(NonCancellable) {
                        val status = when (result) {
                            is PlatformDeliveryResult.Delivered -> PlatformCommandReceiptStatus.DELIVERED
                            is PlatformDeliveryResult.Failed -> PlatformCommandReceiptStatus.FAILED
                            is PlatformDeliveryResult.Unknown -> PlatformCommandReceiptStatus.UNKNOWN
                        }
                        routes.finishCommandReceipt(item.id, status, System.currentTimeMillis())
                    }
                    outcome = PlatformDispatchOutcome.PROCESSED
                    true
                }
            }
        }
        if (handled == null) {
            return when (manager.instanceAvailability(identity)) {
                PluginInstanceAvailability.INVALIDATED -> failPendingCommandReceipt(item)
                PluginInstanceAvailability.RESTORING,
                PluginInstanceAvailability.UNAVAILABLE,
                PluginInstanceAvailability.ACTIVE -> PlatformDispatchOutcome.DEFERRED
            }
        }
        return outcome
    }

    private suspend fun isPlatformCommandReceiptStillAuthorized(
        item: PlatformInboundInboxEntity,
        identity: ToolInstallationIdentity,
        target: MessageRoute,
        platform: PlatformPluginHandle,
    ): Boolean {
        val settingsHandle = platform as? QqPlatformSettingsHandle ?: return false
        val settings = settingsHandle.settings.value
        if (platform.platformId != QQ_PLATFORM_ID || item.pluginId != identity.pluginId ||
            item.installationInstanceId != identity.instanceId || item.channelId != QQ_PLATFORM_ID ||
            item.processing != PlatformInboundProcessing.TRIGGER_AGENT.name ||
            item.historyVisibility == PlatformHistoryVisibility.GROUP_PUBLIC.name ||
            platform.state.value.accountId != item.accountId || target.accountId != item.accountId ||
            target.channelId != item.targetChannelId || target.conversationId != item.targetConversationId ||
            target.actorId != item.targetActorId || !inboundPolicyAllows(item, settings.settings)
        ) return false
        val origin = MessageRoute(item.channelId, item.conversationId, item.accountId, item.actorId)
        if (!isAuthorizedQqReplyRoute(origin, target, settings.settings)) return false
        if (item.sessionId == MAIN_SESSION_ID) {
            val owner = repository.database.platformRouteDao().getOwnerBinding(identity.pluginId) ?: return false
            return owner.ownerBound && owner.installationInstanceId == identity.instanceId &&
                owner.channelId == item.channelId && owner.accountId == item.accountId &&
                owner.conversationId == item.conversationId && owner.actorId == item.actorId
        }
        val binding = repository.database.platformRouteDao().getBinding(
            item.pluginId,
            item.channelId,
            item.accountId,
            item.conversationId,
        ) ?: return false
        return binding.sessionId == item.sessionId && binding.installationInstanceId == identity.instanceId &&
            binding.historyVisibility == item.historyVisibility
    }

    private suspend fun failPendingCommandReceipt(
        item: PlatformInboundInboxEntity,
    ): PlatformDispatchOutcome =
        if (repository.database.platformRouteDao()
                .failPendingCommandReceipt(item.id, System.currentTimeMillis()) == 1
        ) {
            PlatformDispatchOutcome.PROCESSED
        } else {
            PlatformDispatchOutcome.NO_CHANGE
        }

    private suspend fun drainPlatformDeliveries() {
        if (pluginRuntimeManager == null) return
        platformDeliveryLock.withLock {
            val deliveries = repository.database.replyDeliveryDao()
            while (true) {
                val pending = deliveries.pendingPlatformSnapshot()
                if (pending.isEmpty()) {
                    schedulePlatformDeliveryWake(null)
                    return
                }
                val heads = pending.groupBy { it.delivery.targetKey }.values.map { queue ->
                    queue.minWithOrNull(
                        compareBy<PendingPlatformDelivery> { it.acceptedAtEpochMillis }
                            .thenBy { it.sessionId }
                            .thenBy { it.turnSequence }
                            .thenBy { it.messageIndex },
                    )
                }.filterNotNull()
                val now = System.currentTimeMillis()
                val due = heads.filter { it.delivery.availableAtEpochMillis <= now }
                if (due.isEmpty()) {
                    schedulePlatformDeliveryWake(heads.minOfOrNull { it.delivery.availableAtEpochMillis })
                    return
                }

                var progressed = false
                var deferred = false
                for (item in due) {
                    when (dispatchPlatformDelivery(item)) {
                        PlatformDispatchOutcome.PROCESSED -> progressed = true
                        PlatformDispatchOutcome.DEFERRED -> deferred = true
                        PlatformDispatchOutcome.NO_CHANGE -> Unit
                    }
                }
                if (!progressed) {
                    schedulePlatformDeliveryWake(if (deferred) null else heads.minOfOrNull { it.delivery.availableAtEpochMillis })
                    return
                }
            }
        }
    }

    private suspend fun drainPlatformOutbox() {
        if (!scheduledServiceReady.isCompleted) return
        platformDeliveryWake.update { it + 1L }
        drainPlatformDeliveries()
        drainPlatformCommandReceipts()
    }

    private suspend fun dispatchPlatformDelivery(item: PendingPlatformDelivery): PlatformDispatchOutcome {
        val manager = pluginRuntimeManager ?: return PlatformDispatchOutcome.DEFERRED
        val pluginId = item.delivery.pluginId ?: return markPlatformDeliveryStale(item, "missing-plugin")
        val instanceId = item.delivery.installationInstanceId ?: return markPlatformDeliveryStale(item, "missing-instance")
        val identity = ToolInstallationIdentity(pluginId, instanceId)
        when (manager.instanceAvailability(identity)) {
            PluginInstanceAvailability.RESTORING,
            PluginInstanceAvailability.UNAVAILABLE -> return PlatformDispatchOutcome.DEFERRED
            PluginInstanceAvailability.INVALIDATED -> return markPlatformDeliveryStale(item, "inactive-installation")
            PluginInstanceAvailability.ACTIVE -> Unit
        }

        var outcome = PlatformDispatchOutcome.NO_CHANGE
        val deliveredThroughActiveHandle = manager.withActivePluginHandle(
            pluginId = identity.pluginId,
            installationIdentity = identity,
            handleType = PlatformPluginHandle::class.java,
        ) { platform ->
            val route = item.delivery.toMessageRoute() ?: return@withActivePluginHandle false
            val accountAuthorization = route.accountId?.let { platformAccountGate(platform.state.value.accountId, it) }
                ?: PlatformAccountGate.ACCOUNT_CHANGED
            if (accountAuthorization == PlatformAccountGate.WAITING_FOR_ACCOUNT) {
                outcome = PlatformDispatchOutcome.DEFERRED
                return@withActivePluginHandle false
            }
            val authorized = platform.platformId == QQ_PLATFORM_ID && route.channelId == QQ_PLATFORM_ID &&
                accountAuthorization == PlatformAccountGate.MATCH &&
                isPlatformDeliveryStillAuthorized(item, identity, route, platform)
            if (!authorized) {
                markPlatformDeliveryStale(item, "authorization-revoked")
                outcome = PlatformDispatchOutcome.PROCESSED
                return@withActivePluginHandle true
            }

            val claimAt = System.currentTimeMillis()
            val claimed = repository.database.withTransaction {
                val currentHead = repository.database.replyDeliveryDao().pendingPlatformSnapshot()
                    .firstOrNull { it.delivery.targetKey == item.delivery.targetKey }
                currentHead?.delivery?.id == item.delivery.id &&
                    repository.database.replyDeliveryDao().markPlatformSendingIfDue(item.delivery.id, claimAt) == 1
            }
            if (!claimed) return@withActivePluginHandle false

            val reference = repository.database.platformRouteDao()
                .getTurnRoute(item.sessionId, item.turnSequence)
                ?.toPlatformReplyReference()
            val result = try {
                platform.send(
                    PlatformOutboundMessage(
                        target = route,
                        segments = listOf(AgentMessageSegment.Text(item.text)),
                        reference = reference,
                    ),
                )
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    repository.database.replyDeliveryDao().resolveAttempt(
                        item.delivery.id,
                        ReplyDeliveryStatus.UNKNOWN.name,
                        null,
                        PlatformDeliveryFailure.CONNECTION_LOST.name,
                        System.currentTimeMillis(),
                    )
                }
                throw cancelled
            } catch (_: Exception) {
                PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.INTERNAL)
            }
            withContext(NonCancellable) {
                val resolvedAt = System.currentTimeMillis()
                val (status, remoteId, failureCode) = when (result) {
                    is PlatformDeliveryResult.Delivered -> Triple(ReplyDeliveryStatus.DELIVERED, result.remoteMessageId, null)
                    is PlatformDeliveryResult.Failed -> Triple(
                        ReplyDeliveryStatus.FAILED,
                        null,
                        "${result.reason.name}|${result.retryable}",
                    )
                    is PlatformDeliveryResult.Unknown -> Triple(
                        ReplyDeliveryStatus.UNKNOWN,
                        null,
                        result.reason.name,
                    )
                }
                suspend fun resolveDelivery() = repository.database.replyDeliveryDao().resolveAttempt(
                    item.delivery.id,
                    status.name,
                    remoteId,
                    failureCode,
                    resolvedAt,
                )
                if (status == ReplyDeliveryStatus.DELIVERED && item.delivery.historyVisibilityGate) {
                    var projected = false
                    while (!projected) {
                        awaitCompactionFinished(item.sessionId)
                        sessionLock(item.sessionId).withLock {
                            if (isCompactionActive(item.sessionId)) {
                                return@withLock
                            }
                            if (resolveDelivery() == 1) {
                                if (repository.projectDeliveredHistoryMessageWithNotification(
                                        item.sessionId,
                                        item.delivery.messageId,
                                    ) { projection ->
                                        emitDeliveredReplyNotification(projection)
                                    }
                                ) {
                                    notifyAskUserReplyDelivered(item.delivery.messageId)
                                }
                            }
                            projected = true
                        }
                    }
                } else {
                    resolveDelivery()
                }
            }
            outcome = PlatformDispatchOutcome.PROCESSED
            true
        }

        if (deliveredThroughActiveHandle == null) {
            return when (manager.instanceAvailability(identity)) {
                PluginInstanceAvailability.INVALIDATED -> markPlatformDeliveryStale(item, "inactive-installation")
                PluginInstanceAvailability.ACTIVE -> PlatformDispatchOutcome.DEFERRED
                PluginInstanceAvailability.RESTORING,
                PluginInstanceAvailability.UNAVAILABLE -> PlatformDispatchOutcome.DEFERRED
            }
        }
        return if (!deliveredThroughActiveHandle && outcome == PlatformDispatchOutcome.NO_CHANGE) {
            PlatformDispatchOutcome.NO_CHANGE
        } else {
            outcome
        }
    }

    private suspend fun emitDeliveredReplyNotification(projection: NewlyProjectedDeliveredHistoryMessage) {
        val sourceRoute = projection.platformTurnRoute?.toPlatformNotificationSourceRoute()
        val identity = platformNotificationIdentity(projection.sessionId, sourceRoute)
        val origin = if (projection.isScheduledResult) {
            PlatformNotificationEventOrigin.SCHEDULED_RESULT
        } else {
            PlatformNotificationEventOrigin.REPLY_DELIVERY
        }
        emitNotificationEvent(
            PlatformMessageNotificationEvent(
                eventId = projection.messageId,
                sessionId = projection.sessionId,
                origin = origin,
                state = PlatformNotificationEventState.DELIVERED,
                content = PlatformMessageNotificationContent(
                    personaName = identity.personaName,
                    conversationName = identity.conversationName,
                    senderName = projection.author ?: identity.personaName,
                    body = projection.text,
                    createdAtEpochMillis = projection.deliveredAtEpochMillis,
                    isGroupConversation = identity.isGroupConversation,
                    scheduledTaskName = if (projection.isScheduledResult) {
                        appContext.getString(R.string.platform_message_notification_scheduled_result)
                    } else {
                        projection.scheduledTaskName
                    },
                ),
            ),
        )
    }

    private suspend fun platformNotificationContent(
        sessionId: String,
        body: String,
        sourceRoute: PlatformNotificationSourceRoute,
        createdAtEpochMillis: Long,
    ): PlatformMessageNotificationContent {
        val identity = try {
            platformNotificationIdentity(sessionId, sourceRoute, includeInboundSenderName = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PlatformNotificationConversationIdentity(null, null, null, false)
        }
        return PlatformMessageNotificationContent(
            personaName = identity.personaName,
            conversationName = identity.conversationName,
            senderName = identity.senderName,
            body = body,
            createdAtEpochMillis = createdAtEpochMillis,
            isGroupConversation = identity.isGroupConversation,
        )
    }

    private suspend fun platformNotificationIdentity(
        sessionId: String,
        sourceRoute: PlatformNotificationSourceRoute?,
        includeInboundSenderName: Boolean = false,
    ): PlatformNotificationConversationIdentity {
        val database = repository.database
        val conversation = database.conversationDao().get(sessionId)
        val personaName = conversation?.let { database.personaDao().get(it.personaId)?.name }
        val platformRoutes = database.platformRouteDao()
        val target = if (sessionId == MAIN_SESSION_ID) {
            val source = sourceRoute ?: return PlatformNotificationConversationIdentity(personaName, null, null, false)
            if (source.pluginId != QQ_PLATFORM_ID || source.channelId != QQ_PLATFORM_ID) {
                return PlatformNotificationConversationIdentity(personaName, null, null, false)
            }
            val owner = platformRoutes.getOwnerBinding(QQ_PLATFORM_ID)
                ?.takeIf {
                    it.ownerBound && it.pluginId == source.pluginId &&
                        it.installationInstanceId == source.installationInstanceId &&
                        it.channelId == source.channelId && it.accountId == source.accountId &&
                        it.conversationId == source.conversationId && it.actorId == source.actorId
                }
                ?: return PlatformNotificationConversationIdentity(personaName, null, null, false)
            PlatformNotificationTargetIdentity(
                accountId = owner.accountId,
                installationInstanceId = owner.installationInstanceId,
                conversationId = owner.conversationId,
                actorId = owner.actorId,
            )
        } else {
            val binding = platformRoutes.getForSession(sessionId)
                ?.takeIf { binding ->
                    binding.pluginId == QQ_PLATFORM_ID && binding.channelId == QQ_PLATFORM_ID &&
                        (sourceRoute == null || binding.matchesNotificationSource(sourceRoute))
                }
                ?: return PlatformNotificationConversationIdentity(personaName, null, null, false)
            PlatformNotificationTargetIdentity(
                accountId = binding.accountId,
                installationInstanceId = binding.installationInstanceId,
                conversationId = binding.conversationId,
                actorId = sourceRoute?.actorId ?: binding.actorId,
            )
        }
        val groupId = target.conversationId.takeIf { it.startsWith("group:") }
            ?.removePrefix("group:")
            ?.substringBefore(":member:")
            ?.takeIf(String::isNotBlank)
        val isGroup = groupId != null
        val candidates = database.qqObservedCandidateDao()
        val conversationName = if (isGroup) {
            candidates.observed(
                pluginId = QQ_PLATFORM_ID,
                channelId = QQ_PLATFORM_ID,
                accountId = target.accountId,
                installationInstanceId = target.installationInstanceId,
                candidateKind = QQ_CANDIDATE_GROUP,
                scopeId = EMPTY_QQ_CANDIDATE_SCOPE,
            ).firstOrNull { it.candidateId == groupId }?.displayName
        } else {
            candidates.observed(
                pluginId = QQ_PLATFORM_ID,
                channelId = QQ_PLATFORM_ID,
                accountId = target.accountId,
                installationInstanceId = target.installationInstanceId,
                candidateKind = QQ_CANDIDATE_PRIVATE,
                scopeId = EMPTY_QQ_CANDIDATE_SCOPE,
            ).firstOrNull { it.candidateId == target.actorId }?.displayName
        }
        val senderName = target.actorId.takeIf { includeInboundSenderName && sourceRoute != null }?.let { actorId ->
            val kind = if (isGroup) QQ_CANDIDATE_GROUP_MEMBER else QQ_CANDIDATE_PRIVATE
            val scope = groupId ?: EMPTY_QQ_CANDIDATE_SCOPE
            candidates.observed(
                pluginId = QQ_PLATFORM_ID,
                channelId = QQ_PLATFORM_ID,
                accountId = target.accountId,
                installationInstanceId = target.installationInstanceId,
                candidateKind = kind,
                scopeId = scope,
            ).firstOrNull { it.candidateId == actorId }?.displayName
        }
        return PlatformNotificationConversationIdentity(
            personaName = personaName,
            conversationName = conversationName,
            senderName = senderName,
            isGroupConversation = isGroup,
        )
    }

    private data class PlatformNotificationSourceRoute(
        val pluginId: String,
        val installationInstanceId: String,
        val channelId: String,
        val accountId: String,
        val conversationId: String,
        val actorId: String,
    )

    private data class PlatformNotificationTargetIdentity(
        val accountId: String,
        val installationInstanceId: String,
        val conversationId: String,
        val actorId: String,
    )

    private fun MessageRoute.toPlatformNotificationSourceRoute(
        identity: ToolInstallationIdentity,
    ): PlatformNotificationSourceRoute? {
        val resolvedAccountId = accountId ?: return null
        val resolvedActorId = actorId ?: return null
        return PlatformNotificationSourceRoute(
            pluginId = identity.pluginId,
            installationInstanceId = identity.instanceId,
            channelId = channelId,
            accountId = resolvedAccountId,
            conversationId = conversationId,
            actorId = resolvedActorId,
        )
    }

    private fun PlatformTurnRouteEntity.toPlatformNotificationSourceRoute(): PlatformNotificationSourceRoute =
        PlatformNotificationSourceRoute(
            pluginId = pluginId,
            installationInstanceId = installationInstanceId,
            channelId = channelId,
            accountId = accountId,
            conversationId = conversationId,
            actorId = actorId,
        )

    private fun PlatformConversationBindingEntity.matchesNotificationSource(
        source: PlatformNotificationSourceRoute,
    ): Boolean = pluginId == source.pluginId && installationInstanceId == source.installationInstanceId &&
        channelId == source.channelId && accountId == source.accountId &&
        conversationId == source.conversationId && actorId == source.actorId

    private fun platformNotificationBody(segments: List<AgentMessageSegment>): String {
        val text = segments.filterIsInstance<AgentMessageSegment.Text>()
            .joinToString(separator = "") { it.value }
            .trim()
        val attachments = segments.mapNotNull { segment ->
            when (segment) {
                is AgentMessageSegment.Text -> null
                is AgentMessageSegment.Image -> appContext.getString(R.string.platform_message_notification_attachment_image)
                is AgentMessageSegment.Audio -> appContext.getString(R.string.platform_message_notification_attachment_audio)
                is AgentMessageSegment.Video -> appContext.getString(R.string.platform_message_notification_attachment_video)
                is AgentMessageSegment.File -> appContext.getString(R.string.platform_message_notification_attachment_file)
            }
        }
        return platformNotificationBodyText(
            text = text,
            attachmentLabels = attachments,
            fallback = appContext.getString(R.string.platform_message_notification_new_message),
        )
    }

    private data class PlatformNotificationConversationIdentity(
        val personaName: String?,
        val conversationName: String?,
        val senderName: String?,
        val isGroupConversation: Boolean,
    )

    private suspend fun isPlatformDeliveryStillAuthorized(
        item: PendingPlatformDelivery,
        identity: ToolInstallationIdentity,
        target: MessageRoute,
        platform: PlatformPluginHandle,
    ): Boolean {
        val settings = (platform as? QqPlatformSettingsHandle)?.settings?.value?.settings ?: return false
        val route = repository.database.platformRouteDao().getTurnRoute(item.sessionId, item.turnSequence)
        if (route != null) {
            if (route.pluginId != identity.pluginId || route.installationInstanceId != identity.instanceId ||
                route.targetChannelId != target.channelId || route.targetConversationId != target.conversationId ||
                route.targetAccountId != target.accountId || route.targetActorId != target.actorId
            ) return false
            val inbound = repository.database.platformRouteDao()
                .getTriggeredInboundForTurn(item.sessionId, item.turnSequence) ?: return false
            if (inbound.pluginId != identity.pluginId || inbound.installationInstanceId != identity.instanceId ||
                inbound.sessionId != item.sessionId || inbound.turnSequence != item.turnSequence ||
                inboundPolicyAllows(inbound, settings).not()
            ) return false
            val origin = MessageRoute(inbound.channelId, inbound.conversationId, inbound.accountId, inbound.actorId)
            val inboundTarget = MessageRoute(
                inbound.targetChannelId ?: return false,
                inbound.targetConversationId ?: return false,
                inbound.targetAccountId,
                inbound.targetActorId,
            )
            if (inboundTarget != target || !isAuthorizedQqReplyRoute(origin, inboundTarget, settings)) return false
            if (inbound.historyVisibility == PlatformHistoryVisibility.PRIVATE.name) {
                val owner = repository.database.platformRouteDao().getOwnerBinding(identity.pluginId)
                if (owner?.autoGrantedPrivatePermission == true && owner.actorId == inbound.actorId &&
                    (!owner.ownerBound || owner.installationInstanceId != identity.instanceId ||
                        owner.channelId != inbound.channelId || owner.accountId != inbound.accountId ||
                        owner.conversationId != inbound.conversationId)
                ) return false
            }
            return true
        }

        val scheduled = repository.database.scheduledTaskRunInboxDao().getForTurn(item.sessionId, item.turnSequence)
            ?: return false
        if (scheduled.sessionId != item.sessionId || scheduled.turnSequence != item.turnSequence) return false
        val owner = repository.database.platformRouteDao().getOwnerBinding(identity.pluginId) ?: return false
        return owner.ownerBound && owner.installationInstanceId == identity.instanceId && owner.channelId == target.channelId &&
            owner.accountId == target.accountId && owner.conversationId == target.conversationId &&
            owner.actorId == target.actorId && isAuthorizedPrivateQqRoute(target, settings)
    }

    private fun isAuthorizedPrivateQqRoute(route: MessageRoute, settings: QqPlatformSettings): Boolean {
        if (!route.conversationId.startsWith("private:") || route.actorId.isNullOrBlank() ||
            route.conversationId.removePrefix("private:") != route.actorId
        ) return false
        val userId = route.actorId
        return !settings.whitelistEnabled || userId in settings.allowedUserIds ||
            userId in settings.allowedPrivateUserIds ||
            userId in settings.adminUserIds && settings.adminPrivateBypassWhitelistEnabled
    }

    private suspend fun markPlatformDeliveryStale(
        item: PendingPlatformDelivery,
        reason: String,
    ): PlatformDispatchOutcome {
        val changed = repository.database.replyDeliveryDao().markPendingStale(
            item.delivery.id,
            reason,
            System.currentTimeMillis(),
        )
        return if (changed == 1) PlatformDispatchOutcome.PROCESSED else PlatformDispatchOutcome.NO_CHANGE
    }

    private suspend fun retireInvalidPlatformTargets() {
        val manager = pluginRuntimeManager ?: return
        val now = System.currentTimeMillis()
        for (item in repository.database.replyDeliveryDao().pendingPlatformSnapshot()) {
            val pluginId = item.delivery.pluginId ?: continue
            val instanceId = item.delivery.installationInstanceId ?: continue
            if (manager.instanceAvailability(ToolInstallationIdentity(pluginId, instanceId)) ==
                PluginInstanceAvailability.INVALIDATED
            ) {
                repository.database.replyDeliveryDao().markPendingStale(item.delivery.id, "inactive-installation", now)
            }
        }
    }

    private fun schedulePlatformDeliveryWake(nextAtEpochMillis: Long?) {
        platformDeliveryTimer?.cancel()
        platformDeliveryTimer = null
        if (nextAtEpochMillis == null) return
        platformDeliveryTimer = scope.launch {
            delay((nextAtEpochMillis - System.currentTimeMillis()).coerceAtLeast(1L))
            platformDeliveryWake.update { it + 1L }
        }
    }

    private suspend fun finishScheduledRun(execution: ActiveExecution) {
        val request = execution.scheduledRun ?: return
        val turn = repository.database.turnDao().get(execution.sessionId, execution.turnSequence) ?: return
        if (turn.status == TURN_STATUS_RUNNING) return
        val status = when (turn.status) {
            TURN_STATUS_COMPLETED -> ScheduledTaskRunStatus.SUCCEEDED
            TURN_STATUS_STOPPED -> ScheduledTaskRunStatus.CANCELLED
            else -> ScheduledTaskRunStatus.FAILED
        }
        val failureKind = when {
            status == ScheduledTaskRunStatus.CANCELLED -> ScheduledTaskRunFailureKind.USER_CANCELLED
            status == ScheduledTaskRunStatus.FAILED -> ScheduledTaskRunFailureKind.AGENT_FAILED
            else -> null
        }
        val dao = repository.database.scheduledTaskRunInboxDao()
        dao.finish(
            runId = request.runId,
            status = status.name,
            failureKind = failureKind?.name,
            receiptPending = true,
            now = System.currentTimeMillis(),
        )
        if (scheduledTaskHost?.settleRunReceipt(request, status, failureKind) == true) {
            dao.acknowledgeReceipt(request.runId, System.currentTimeMillis())
        }
    }

    private suspend fun publishToolProgress(execution: ActiveExecution, active: Boolean) {
        if (!isCurrentAttempt(execution)) return
        liveExecutions.update { current ->
            val state = current[execution.sessionId]
            if (state?.belongsTo(execution) != true) current
            else current + (execution.sessionId to state.copy(toolProgressActive = active))
        }
    }

    private suspend fun runSnapshot(
        session: ConversationEntity,
        retry: TurnEntity? = null,
        restoredInput: SessionContinuationInput? = null,
    ): RunSnapshot {
        val persona = retry?.let { PersonaPrompt(it.personaId, it.personaName, it.personaPrompt) }
            ?: repository.database.personaDao().get(session.personaId)?.let { PersonaPrompt(it.id, it.name, it.prompt) }
            ?: fail(UiIssue.InvalidInput)
        val configuredModels = repository.database.withTransaction {
            val dao = repository.database.modelConfigurationDao()
            // A retry with no original model snapshot can use a model configured after that input arrived.
            val useCurrentAssignments = retry == null ||
                (retry.primaryServiceId == null && retry.primaryModelId == null)
            val primaryAssignment = if (useCurrentAssignments) dao.getAssignment(UiModelRole.Text.name) else null
            val visionAssignment = if (useCurrentAssignments) dao.getAssignment(UiModelRole.Vision.name) else null

            suspend fun configuredModel(serviceId: String?, modelId: String?): ConfiguredModel? {
                if (serviceId == null || modelId.isNullOrBlank()) return null
                val service = dao.getService(serviceId) ?: return null
                val rows = dao.getProbes(serviceId, modelId, service.baseUrl)
                val statuses = rows.associate { it.target to it.status }
                val failures = rows.mapNotNull { row ->
                    row.failureKind?.let { kind ->
                        val target = runCatching { ModelProbeTarget.valueOf(row.target) }.getOrNull() ?: return@let null
                        target to ModelProbeFailure(
                            kind = runCatching { ModelProbeFailureKind.valueOf(kind) }.getOrNull() ?: ModelProbeFailureKind.PROTOCOL,
                            httpStatusCode = row.httpStatusCode,
                            retryable = kind in setOf("NETWORK", "HTTP", "TIMED_OUT"),
                        )
                    }
                }.toMap()
                val reference = ModelReference(serviceId, modelId)
                val capabilities = ModelCapabilityReport(
                    model = reference,
                    availability = statuses.status(ModelProbeTarget.AVAILABILITY),
                    vision = statuses.status(ModelProbeTarget.VISION),
                    structuredToolCalls = statuses.status(ModelProbeTarget.STRUCTURED_TOOL_CALLS),
                    failuresByTarget = failures,
                )
                val credential = repository.database.credentialDao().get(serviceId)
                return ConfiguredModel(service, modelId, capabilities, credential)
            }

            val primary = if (useCurrentAssignments) {
                primaryAssignment?.let { configuredModel(it.serviceId, it.modelId) }
            } else {
                val pinnedTurn = requireNotNull(retry)
                configuredModel(pinnedTurn.primaryServiceId, pinnedTurn.primaryModelId)
            }
            val vision = if (useCurrentAssignments) {
                visionAssignment?.let { configuredModel(it.serviceId, it.modelId) }
            } else {
                val pinnedTurn = requireNotNull(retry)
                configuredModel(pinnedTurn.visionServiceId, pinnedTurn.visionModelId)
            }
            primary to vision
        }
        val primary = configuredModels.first ?: fail(UiIssue.MainModelMissing)
        val vision = configuredModels.second
        if (retry != null && (retry.visionServiceId != null || retry.visionModelId != null) && vision == null) {
            fail(UiIssue.MainModelMissing)
        }
        val leases = linkedMapOf<String, com.elymbot.android.data.ModelConnectionLease>()
        return try {
            suspend fun selection(configured: ConfiguredModel, frozen: ModelSelection?): RunModel {
                if (restoredInput != null) {
                    require(frozen != null && frozen.reference.modelId == configured.modelId)
                }
                val lease = leases[configured.service.id] ?: try {
                    if (frozen == null) {
                        connectionProvider.snapshot(configured.service.id, configured.service.baseUrl, configured.credential)
                    } else {
                        connectionProvider.restoreSnapshot(
                            configured.service.id, configured.service.baseUrl, configured.credential,
                            frozen.reference.serviceId,
                        )
                    }
                } catch (_: CredentialVault.CredentialUnavailableException) {
                    fail(UiIssue.Authentication)
                }?.also { leases[configured.service.id] = it } ?: run {
                    val current = repository.database.modelConfigurationDao().getService(configured.service.id)
                    fail(if (current == null) UiIssue.MainModelMissing else UiIssue.Connection)
                }
                val reference = ModelReference(lease.serviceId, configured.modelId)
                require(frozen == null || frozen.reference == reference)
                return RunModel(
                    persistedServiceId = configured.service.id,
                    modelId = configured.modelId,
                    connectionServiceId = lease.serviceId,
                    selection = frozen ?: ModelSelection(reference, configured.capabilities.copy(model = reference)),
                )
            }
            RunSnapshot(
                persona = persona,
                primary = selection(primary, restoredInput?.primaryModel),
                vision = vision?.let { selection(it, restoredInput?.visionModel) },
                leases = leases.values.toMutableList(),
            )
        } catch (failure: Throwable) {
            leases.values.forEach { it.close() }
            throw failure
        }
    }

    private suspend fun executeCommand(sessionId: String, commandInput: String, action: CommandAction) {
        ensureNoActiveCompactionLocked(sessionId)
        val outcome = repository.database.withTransaction {
            executeCommandInTransaction(sessionId, action, commandNamesForSession())
        }
        finishCommandExecution(sessionId, commandInput, outcome)
    }

    private suspend fun executeCommandInTransaction(
        sessionId: String,
        action: CommandAction,
        names: CommandNames,
    ): CommandExecutionOutcome {
        val session = repository.database.conversationDao().get(sessionId) ?: fail(UiIssue.InvalidInput)
        return when (action) {
            CommandAction.Help -> CommandExecutionOutcome(
                commandText.help(
                    mainSession = session.kind == SESSION_KIND_MAIN,
                    names = names,
                    qqCommandsAvailable = activePlatformIdentity(QQ_PLATFORM_ID) != null,
                ),
            )
            is CommandAction.Persona -> {
                if (session.kind != SESSION_KIND_MAIN) {
                    CommandExecutionOutcome(commandText.invalidCommand(names.help))
                } else if (action.index == null) {
                    val personas = repository.database.personaDao().getAll()
                    CommandExecutionOutcome(
                        personas.mapIndexed { index, persona ->
                            commandText.personaEntry(index + 1, persona.name, persona.id == session.personaId)
                        }.joinToString("\n"),
                    )
                } else {
                    val index = action.index
                    val persona = index?.takeIf { it > 0 }
                        ?.let { repository.database.personaDao().getAll().getOrNull(it - 1) }
                    if (persona == null) {
                        CommandExecutionOutcome(commandText.invalidCommand(names.help))
                    } else {
                        val current = repository.database.conversationDao().get(sessionId)
                            ?: fail(UiIssue.InvalidInput)
                        if (current.kind != SESSION_KIND_MAIN ||
                            repository.database.turnDao().isRunning(sessionId)
                        ) {
                            fail(UiIssue.Busy)
                        }
                        repository.database.conversationDao().setActivePersona(persona.id)
                        CommandExecutionOutcome(commandText.personaSwitched(persona.name))
                    }
                }
            }
            is CommandAction.Checkpoint -> {
                val number = action.number
                if (number == null) {
                    CommandExecutionOutcome(checkpointList(sessionId))
                } else {
                    val restored = restoreCheckpointStateInTransaction(sessionId, number)
                    CommandExecutionOutcome(
                        commandText.checkpointRestored(restored.checkpoint.displayNumber),
                        restoreCheckpointId = restored.checkpoint.id,
                        clearCommandMessages = true,
                    )
                }
            }
            CommandAction.Reset -> {
                val current = repository.database.conversationDao().get(sessionId)
                    ?: fail(UiIssue.InvalidInput)
                val checkpoint = historyStore.checkpoints(sessionId)
                    .firstOrNull { it.id == current.currentCheckpointId } ?: fail(UiIssue.InvalidInput)
                val restored = restoreCheckpointStateInTransaction(sessionId, checkpoint.displayNumber)
                CommandExecutionOutcome(
                    commandText.checkpointRestored(restored.checkpoint.displayNumber),
                    restoreCheckpointId = restored.checkpoint.id,
                    clearCommandMessages = true,
                )
            }
            CommandAction.Mark -> {
                val checkpoint = createCheckpointInTransaction(sessionId)
                if (checkpoint == null) {
                    CommandExecutionOutcome(commandText.noMarkBoundary())
                } else {
                    CommandExecutionOutcome(
                        receipt = commandText.checkpointMarked(checkpoint.displayNumber),
                        checkpointToProject = checkpoint,
                    )
                }
            }
            CommandAction.Status,
            CommandAction.Compact -> CommandExecutionOutcome(commandText.unsupportedCommand(names.help))
        }
    }

    private suspend fun checkpointList(sessionId: String): String {
        val session = repository.database.conversationDao().get(sessionId) ?: fail(UiIssue.InvalidInput)
        val checkpoints = historyStore.checkpoints(sessionId)
        if (checkpoints.isEmpty()) return commandText.noCheckpoints()
        return checkpoints.joinToString("\n") { checkpoint ->
            commandText.checkpointEntry(checkpoint.displayNumber, checkpoint.id == session.currentCheckpointId)
        }
    }

    private suspend fun createCheckpoint(sessionId: String): SessionHistoryCheckpoint? {
        val point = repository.database.withTransaction { createCheckpointInTransaction(sessionId) }
        point?.let { historyStore.appendCheckpoint(it) }
        return point
    }

    private suspend fun createCheckpointInTransaction(sessionId: String): SessionHistoryCheckpoint? {
        val session = repository.database.conversationDao().get(sessionId) ?: fail(UiIssue.InvalidInput)
        if (repository.database.turnDao().isRunning(sessionId)) fail(UiIssue.Busy)
        val latest = repository.database.turnDao().latest(sessionId)
        if (latest?.status != TURN_STATUS_COMPLETED) return null
        val checkpoints = repository.database.checkpointDao().getForSession(sessionId)
        val point = SessionHistoryCheckpoint(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            displayNumber = (checkpoints.maxOfOrNull { it.displayNumber } ?: 0) + 1,
            boundaryTurnSequence = latest.sequence,
            creationOrder = (checkpoints.maxOfOrNull { it.creationOrder } ?: 0L) + 1,
            createdAtEpochMillis = System.currentTimeMillis(),
        )
        repository.database.checkpointDao().insert(
            CheckpointEntity(
                id = point.id,
                sessionId = point.sessionId,
                displayNumber = point.displayNumber,
                boundaryTurnSequence = point.boundaryTurnSequence,
                creationOrder = point.creationOrder,
                createdAt = point.createdAtEpochMillis,
            ),
        )
        repository.database.conversationDao().update(session.copy(currentCheckpointId = point.id))
        return point
    }

    private suspend fun restoreCheckpointState(
        sessionId: String,
        displayNumber: Int,
        expectedCheckpointId: String? = null,
    ): SessionHistoryCheckpoint {
        val restored = repository.database.withTransaction {
            restoreCheckpointStateInTransaction(sessionId, displayNumber, expectedCheckpointId)
        }
        finishCheckpointRestore(sessionId, restored)
        return restored.checkpoint
    }

    private suspend fun restoreCheckpointStateInTransaction(
        sessionId: String,
        displayNumber: Int,
        expectedCheckpointId: String? = null,
    ): CheckpointRestoreResult {
        val session = repository.database.conversationDao().get(sessionId) ?: fail(UiIssue.InvalidInput)
        if (repository.database.turnDao().isRunning(sessionId)) fail(UiIssue.Busy)
        val selected = historyStore.checkpoints(sessionId).firstOrNull { it.displayNumber == displayNumber }
            ?: fail(UiIssue.InvalidInput)
        if (expectedCheckpointId != null && selected.id != expectedCheckpointId) fail(UiIssue.InvalidInput)
        repository.database.checkpointDao().deleteAfter(sessionId, selected.creationOrder)
        val retiredAt = System.currentTimeMillis()
        val removedTurns = repository.database.turnDao().after(sessionId, selected.boundaryTurnSequence)
        repository.database.retiredReplyDao().retireExecutions(
            removedTurns.map { turn ->
                RetiredReplyExecutionEntity(
                    sessionId = turn.sessionId,
                    executionId = turn.executionId,
                    attemptId = turn.attemptId,
                    turnSequence = turn.sequence,
                    retiredAtEpochMillis = retiredAt,
                )
            },
        )
        val detachedReceipts = repository.database.replySubmissionDao()
            .externalEffectsAfter(sessionId, selected.boundaryTurnSequence)
            .mapNotNull { delivery ->
                val channelId = delivery.channelId ?: return@mapNotNull null
                val conversationId = delivery.conversationId ?: return@mapNotNull null
                val pluginId = delivery.pluginId ?: return@mapNotNull null
                val installationInstanceId = delivery.installationInstanceId ?: return@mapNotNull null
                RetiredReplyReceiptEntity(
                    id = UUID.randomUUID().toString(),
                    sessionId = delivery.sessionId,
                    turnSequence = delivery.turnSequence,
                    messageId = delivery.messageId,
                    targetKey = delivery.targetKey,
                    channelId = channelId,
                    conversationId = conversationId,
                    accountId = delivery.accountId,
                    actorId = delivery.actorId,
                    pluginId = pluginId,
                    installationInstanceId = installationInstanceId,
                    status = delivery.status,
                    remoteMessageId = delivery.remoteMessageId,
                    retiredAtEpochMillis = retiredAt,
                )
            }
        repository.database.retiredReplyDao().insertReceipts(detachedReceipts)
        repository.database.retiredReplyDao().deleteDeliveredReceiptsForSession(sessionId)
        repository.database.turnDao().deleteAfter(sessionId, selected.boundaryTurnSequence)
        repository.database.conversationDao().update(
            session.copy(
                currentCheckpointId = selected.id,
                historyRestoreCheckpointId = selected.id,
                unread = false,
                lastActivityAt = System.currentTimeMillis(),
            ),
        )
        return CheckpointRestoreResult(selected)
    }

    private suspend fun finishCheckpointRestore(sessionId: String, restored: CheckpointRestoreResult) {
        completeCheckpointRestore(sessionId, restored.checkpoint.id)
        commandMessages.update { it - sessionId }
    }

    private suspend fun completeCheckpointRestore(sessionId: String, checkpointId: String) {
        val removedPaths = withContext(NonCancellable) {
            afterCheckpointRestoreIntentCommitted()
            val paths = repository.completeCheckpointRestoreIntent(sessionId, checkpointId)
            releaseInboundAssetLeases(paths)
            paths
        }
        repository.cleanupUnreferencedAssets(removedPaths)
    }

    private suspend fun finishCommandExecution(
        sessionId: String,
        commandInput: String,
        outcome: CommandExecutionOutcome,
    ) {
        if (outcome.clearCommandMessages) commandMessages.update { it - sessionId }
        outcome.restoreCheckpointId?.let { checkpointId -> completeCheckpointRestore(sessionId, checkpointId) }
        outcome.checkpointToProject?.let { historyStore.appendCheckpoint(it) }
        if (outcome.removedAssetPaths.isNotEmpty()) {
            repository.cleanupUnreferencedAssets(outcome.removedAssetPaths)
        }
        recordCommand(sessionId, commandInput, outcome.receipt)
    }
    private suspend fun recordCommand(sessionId: String, commandInput: String?, receipt: String) {
        val session = repository.database.conversationDao().get(sessionId) ?: fail(UiIssue.InvalidInput)
        val persona = repository.database.personaDao().get(session.personaId) ?: fail(UiIssue.InvalidInput)
        val messages = buildList {
            commandInput?.let { add(ChatMessage(UUID.randomUUID().toString(), text = it)) }
            add(
                ChatMessage(
                    UUID.randomUUID().toString(),
                    text = receipt,
                    assistant = true,
                    author = persona.name,
                    localReceipt = true,
                ),
            )
        }
        val group = CommandMessageGroup(session.nextTurnSequence, messages)
        commandMessages.update { current -> current + (sessionId to (current[sessionId].orEmpty() + group)) }
    }

    private fun externalConversationTimeline(
        displayed: List<ChatMessage>,
        storedMessages: List<SessionHistoryMessage>,
        turns: List<TurnEntity>,
        delivery: SessionDeliveryState,
        commandGroups: List<CommandMessageGroup>,
        triggerTimes: List<PlatformInboundTurnTime>,
    ): List<ExternalConversationTimelineItem> {
        val messagesById = storedMessages.associateBy(SessionHistoryMessage::id)
        val turnsBySequence = turns.associateBy(TurnEntity::sequence)
        val triggerTimeByMessageId = triggerTimes.associate { item ->
            stableHistoryMessageId("platform-inbound:${item.inboxId}") to item.receivedAtEpochMillis
        }
        val commandTurnByMessageId = commandGroups.flatMap { group ->
            group.messages.map { it.id to group.beforeTurnSequence }
        }.toMap()
        val visibleReplyTimeByMessageId = delivery.deliveries
            .asSequence()
            .filter { item ->
                item.delivery.status == ReplyDeliveryStatus.DELIVERED.name &&
                    (item.delivery.targetKind == ReplyDeliveryTargetKind.APP_TRANSCRIPT.name ||
                        item.delivery.historyVisibilityGate)
            }
            .groupBy { it.delivery.messageId }
            .mapValues { (_, items) -> items.minOf { it.delivery.updatedAtEpochMillis } }

        return displayed.mapIndexed { index, chatMessage ->
            val stored = messagesById[chatMessage.id]
            val requestedTurnSequence = stored?.turnSequence ?: commandTurnByMessageId[chatMessage.id]
            val turn = requestedTurnSequence?.let(turnsBySequence::get)
                ?: requestedTurnSequence?.let { requested -> turns.firstOrNull { it.sequence >= requested } }
                ?: turns.lastOrNull()
            val turnSequence = stored?.turnSequence ?: requestedTurnSequence ?: turn?.sequence
            val occurredAt = when (stored?.role) {
                MESSAGE_ROLE_USER -> triggerTimeByMessageId[chatMessage.id]
                    ?: stored?.createdAtEpochMillis
                MESSAGE_ROLE_ASSISTANT -> visibleReplyTimeByMessageId[chatMessage.id]
                    ?: stored?.displayedAtEpochMillis ?: turn?.finishedAt ?: stored?.createdAtEpochMillis
                else -> stored?.createdAtEpochMillis ?: turn?.finishedAt ?: turn?.startedAt
            } ?: 0L
            val eventPriority = when {
                stored?.role == MESSAGE_ROLE_USER -> EXTERNAL_TIMELINE_FORMAL_INPUT_PRIORITY
                stored?.role == MESSAGE_ROLE_ASSISTANT || chatMessage.assistant -> EXTERNAL_TIMELINE_ASSISTANT_PRIORITY
                else -> EXTERNAL_TIMELINE_GROUP_PRIORITY
            }
            ExternalConversationTimelineItem(
                message = chatMessage,
                occurredAtEpochMillis = occurredAt,
                eventPriority = eventPriority,
                turnSequence = turnSequence,
                messageIndex = stored?.messageIndex ?: index,
            )
        }
    }

    private fun mergeCommandMessages(
        stored: List<SessionHistoryMessage>,
        commandGroups: List<CommandMessageGroup>,
    ): MutableList<ChatMessage> {
        val displayed = mutableListOf<ChatMessage>()
        var commandIndex = 0
        stored.forEach { item ->
            while (commandIndex < commandGroups.size &&
                commandGroups[commandIndex].beforeTurnSequence <= item.turnSequence
            ) {
                displayed += commandGroups[commandIndex].messages
                commandIndex += 1
            }
            displayed += item.toChatMessage()
        }
        while (commandIndex < commandGroups.size) {
            displayed += commandGroups[commandIndex].messages
            commandIndex += 1
        }
        return displayed
    }

    private fun ReplyDeliveryEntity.toChatDeliveryTarget() = ChatDeliveryTarget(
        id = id,
        kind = targetKind,
        channelId = channelId,
        conversationId = conversationId,
        accountId = accountId,
        status = status.toChatDeliveryStatus(),
    )

    private fun RetiredReplyReceiptEntity.toChatDetachedDeliveryReceipt() = ChatDetachedDeliveryReceipt(
        id = id,
        turnSequence = turnSequence,
        messageId = messageId,
        targetKey = targetKey,
        channelId = channelId,
        conversationId = conversationId,
        accountId = accountId,
        pluginId = pluginId,
        status = status.toChatDeliveryStatus(),
        remoteMessageId = remoteMessageId,
    )

    private fun ReplyDeliveryEntity.toChatPendingDelivery() = ChatPendingDelivery(
        id = id,
        messageId = messageId,
        targetKey = targetKey,
        kind = targetKind,
        channelId = channelId,
        conversationId = conversationId,
        accountId = accountId,
        status = status.toChatDeliveryStatus(),
        availableAtEpochMillis = availableAtEpochMillis,
        releasesChatMessage = targetKind == ReplyDeliveryTargetKind.APP_TRANSCRIPT.name || historyVisibilityGate,
    )

    private suspend fun isDeliveryWithinConversationWindow(
        item: ReplyDeliveryWithSubmission,
        window: ConversationHistoryWindow,
    ): Boolean {
        val firstTurnSequence = window.firstTurnSequence ?: return true
        if (item.turnSequence < firstTurnSequence) return false
        if (item.turnSequence > firstTurnSequence) return true

        val firstMessageIndex = window.firstMessageIndex ?: return false
        val message = repository.database.messageDao().get(item.delivery.messageId) ?: return false
        if (message.sessionId != item.sessionId) return false
        return message.turnSequence > firstTurnSequence ||
            (message.turnSequence == firstTurnSequence && message.messageIndex >= firstMessageIndex)
    }

    private fun ReplyDeliveryWithSubmission.blocksWholeTurnRetry(): Boolean = when (delivery.targetKind) {
        ReplyDeliveryTargetKind.APP_TRANSCRIPT.name -> delivery.status == ReplyDeliveryStatus.DELIVERED.name
        ReplyDeliveryTargetKind.PLATFORM.name -> delivery.status in setOf(
            ReplyDeliveryStatus.DELIVERED.name,
            ReplyDeliveryStatus.UNKNOWN.name,
            ReplyDeliveryStatus.SENDING.name,
        )
        else -> false
    }

    private fun String.toChatDeliveryStatus() = when (this) {
        ReplyDeliveryStatus.PENDING.name -> ChatDeliveryStatus.Pending
        ReplyDeliveryStatus.SENDING.name -> ChatDeliveryStatus.Sending
        ReplyDeliveryStatus.DELIVERED.name -> ChatDeliveryStatus.Delivered
        ReplyDeliveryStatus.FAILED.name -> ChatDeliveryStatus.Failed
        ReplyDeliveryStatus.UNKNOWN.name -> ChatDeliveryStatus.Unknown
        ReplyDeliveryStatus.CANCELLED.name -> ChatDeliveryStatus.Cancelled
        else -> ChatDeliveryStatus.Stale
    }

    private fun firstTurnTitle(text: String, hasImage: Boolean): String {
        val normalized = StringBuilder()
        var pendingSpace = false
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                pendingSpace = normalized.isNotEmpty()
            } else {
                if (pendingSpace) normalized.append(' ')
                normalized.appendCodePoint(codePoint)
                pendingSpace = false
            }
            index += Character.charCount(codePoint)
        }
        if (normalized.isEmpty()) {
            return if (hasImage) {
                appContext.getString(R.string.elym_session_image_title)
            } else {
                appContext.getString(R.string.elym_new_chat_title)
            }
        }
        val end = normalized.offsetByCodePoints(0, minOf(26, normalized.codePointCount(0, normalized.length)))
        return normalized.substring(0, end)
    }

    private suspend fun commandNamesForSession(includeAppCommands: Boolean = true): CommandNames {
        val saved = repository.database.commandNameDao().getAll().associate { it.behaviorId to it.name }
        val legacyNames = ChatCommand.entries
            .filterNot { it == ChatCommand.Status || it == ChatCommand.Compact }
            .map { saved[it.name] ?: it.defaultName }
        val statusCandidate = saved[ChatCommand.Status.name] ?: ChatCommand.Status.defaultName
        val compactCandidate = saved[ChatCommand.Compact.name] ?: ChatCommand.Compact.defaultName
        val statusName = statusCandidate.takeIf {
            includeAppCommands && legacyNames.none { legacy -> legacy.equals(it, ignoreCase = true) }
        }
        val compactName = compactCandidate.takeIf {
            includeAppCommands &&
                legacyNames.none { legacy -> legacy.equals(it, ignoreCase = true) } &&
                (statusName == null || !statusName.equals(it, ignoreCase = true))
        }
        return CommandNames(
            help = saved[ChatCommand.Help.name] ?: ChatCommand.Help.defaultName,
            persona = saved[ChatCommand.Persona.name] ?: ChatCommand.Persona.defaultName,
            checkpoint = saved[ChatCommand.Checkpoint.name] ?: ChatCommand.Checkpoint.defaultName,
            reset = saved[ChatCommand.Reset.name] ?: ChatCommand.Reset.defaultName,
            mark = saved[ChatCommand.Mark.name] ?: ChatCommand.Mark.defaultName,
            status = statusName,
            compact = compactName,
        )
    }

    private suspend fun requireWritableStatusConversation(sessionId: String) {
        if (repository.database.conversationDao().get(sessionId) == null) fail(UiIssue.InvalidInput)
        if (repository.database.platformRouteDao().getForSession(sessionId) != null) {
            fail(UiIssue.ReadOnlyConversation)
        }
    }

    private suspend fun statusReport(sessionId: String): AppStatusReport {
        val database = repository.database
        val session = database.conversationDao().get(sessionId) ?: fail(UiIssue.InvalidInput)
        val latestTurn = database.turnDao().latest(sessionId)
        val active = activeExecutions[sessionId]?.takeIf { execution ->
            latestTurn?.matches(execution.executionKey()) == true
        }
        val snapshot = active?.let { execution ->
            agentExecutionSnapshots.value[sessionId]?.takeIf { it.executionKey == execution.executionKey() }
        }
        val phase = when {
            activeCompactions.value[sessionId]?.admitted == true -> AppStatusPhase.COMPACTING
            active != null -> when (snapshot?.phase) {
                AgentExecutionPhase.PAUSED -> AppStatusPhase.PAUSED
                AgentExecutionPhase.WAITING_FOR_ANSWER -> AppStatusPhase.WAITING_FOR_ANSWER
                AgentExecutionPhase.STOPPING -> AppStatusPhase.STOPPING
                AgentExecutionPhase.COMPLETED,
                AgentExecutionPhase.INTERRUPTED,
                AgentExecutionPhase.FAILED,
                AgentExecutionPhase.TIMED_OUT -> AppStatusPhase.FINALIZING
                null -> AppStatusPhase.RUNNING
                AgentExecutionPhase.RUNNING -> AppStatusPhase.RUNNING
            }
            latestTurn?.status == TURN_STATUS_RUNNING -> AppStatusPhase.RECOVERING
            else -> AppStatusPhase.IDLE
        }

        val activeModel = active?.snapshot?.primary
        val selectedModel = activeModel?.selection?.reference
        val modelReference = selectedModel
            ?: database.modelConfigurationDao().getAssignment(UiModelRole.Text.name)?.let { assignment ->
                ModelReference(assignment.serviceId, assignment.modelId)
            }
        val modelName = if (activeModel != null) {
            val service = database.modelConfigurationDao().getService(activeModel.persistedServiceId)
            service?.name?.let { name ->
                appContext.getString(R.string.elym_command_status_model_value, name, activeModel.modelId)
            } ?: activeModel.modelId
        } else {
            modelReference?.let { model ->
                val service = database.modelConfigurationDao().getService(model.serviceId)
                service?.name?.let { name -> appContext.getString(R.string.elym_command_status_model_value, name, model.modelId) }
                    ?: model.modelId
            }
        }
        val persona = active?.persona ?: database.personaDao().get(session.personaId)?.let { entity ->
            PersonaPrompt(entity.id, entity.name, entity.prompt)
        }
        val inspection = contextCompiler?.inspectContext(
            ContextOperationRequest(
                sessionId = sessionId,
                historyUpperBoundExclusive = session.nextTurnSequence,
                model = modelReference,
                persona = persona,
            ),
        )
        val currentCheckpoint = database.checkpointDao().getForSession(sessionId)
            .firstOrNull { it.id == session.currentCheckpointId }
            ?.displayNumber

        return AppStatusReport(
            phase = phase,
            modelName = modelName,
            personaName = persona?.name,
            contextInspection = inspection,
            currentCheckpointNumber = currentCheckpoint,
        )
    }

    private fun sessionLock(sessionId: String): Mutex = sessionLocks.computeIfAbsent(sessionId) { Mutex() }

    private fun isCompactionActive(sessionId: String): Boolean =
        activeCompactions.value[sessionId]?.admitted == true

    private fun ensureNoActiveCompactionLocked(sessionId: String) {
        if (isCompactionActive(sessionId)) fail(UiIssue.Busy)
    }

    private suspend fun awaitCompactionFinished(sessionId: String) {
        activeCompactions.first { it[sessionId]?.admitted != true }
    }

    private suspend fun <T> withSessionLocks(sessionIds: Collection<String>, block: suspend () -> T): T {
        val locks = sessionIds.distinct().sorted().map(::sessionLock)
        var acquired = 0
        try {
            for (lock in locks) {
                lock.lock()
                acquired++
            }
            return block()
        } finally {
            for (index in acquired - 1 downTo 0) {
                locks[index].unlock()
            }
        }
    }

    private suspend fun notifyAskUserReplyDelivered(messageId: String) {
        val control = agentRuntime as? AgentRuntimeControl ?: return
        val submission = repository.database.replySubmissionDao().get(messageId) ?: return
        val executionKey = AgentExecutionKey(
            sessionId = submission.sessionId,
            executionId = submission.executionId,
            attemptId = submission.attemptId,
            turnSequence = submission.turnSequence,
        )
        val deliveryLookup = replySubmitter as? AskUserReplyDeliveryLookup ?: return
        if (!deliveryLookup.isReplyDelivered(executionKey, messageId)) return
        runCatching {
            control.notifyAskUserReplyDelivered(executionKey, messageId)
        }
    }

    private fun publishLive(sessionId: String, state: LiveExecutionState) {
        liveExecutions.update { it + (sessionId to state) }
    }

    private suspend fun publishExecutionSnapshot(execution: ActiveExecution, snapshot: AgentExecutionSnapshot) {
        sessionLock(execution.sessionId).withLock {
            val key = execution.executionKey()
            if (snapshot.executionKey != key || activeExecutions[execution.sessionId] !== execution) return@withLock
            val observedAction = when (snapshot.phase) {
                AgentExecutionPhase.PAUSED -> SESSION_CONTROL_ACTION_PAUSE
                AgentExecutionPhase.RUNNING -> SESSION_CONTROL_ACTION_RESUME
                else -> null
            }
            if (observedAction != null) {
                repository.database.sessionControlIntentDao().markPhaseObserved(
                    sessionId = key.sessionId,
                    executionId = key.executionId,
                    attemptId = key.attemptId,
                    turnSequence = key.turnSequence,
                    action = observedAction,
                    updatedAt = System.currentTimeMillis(),
                )
            }
            agentExecutionSnapshots.update { current -> current + (execution.sessionId to snapshot) }
        }
    }

    private fun clearExecutionSnapshot(execution: ActiveExecution) {
        val key = execution.executionKey()
        agentExecutionSnapshots.update { current ->
            if (current[execution.sessionId]?.executionKey == key) current - execution.sessionId else current
        }
    }

    private fun ActiveExecution.executionKey() =
        AgentExecutionKey(sessionId, executionId, attemptId, turnSequence)

    private fun AgentEvent.belongsTo(execution: ActiveExecution): Boolean = when (this) {
        is AgentEvent.Snapshot -> value.executionKey == execution.executionKey()
        else -> executionId == execution.executionId && attemptId == execution.attemptId
    }

    private fun LiveExecutionState.belongsTo(execution: ActiveExecution): Boolean =
        executionId == execution.executionId && attemptId == execution.attemptId

    private fun <T> readyFlow(source: () -> Flow<T>): Flow<T> = flow {
        repository.initialize()
        emitAll(source())
    }

    private fun Map<String, String>.status(target: ModelProbeTarget): CapabilityStatus =
        this[target.name]?.let { runCatching { CapabilityStatus.valueOf(it) }.getOrNull() } ?: CapabilityStatus.UNKNOWN

    private fun ModelProbeFailure.toModelRequestException(): ModelRequestException = when (kind) {
        ModelProbeFailureKind.NETWORK -> ModelRequestException.Network("The model service could not be reached.")
        ModelProbeFailureKind.AUTHENTICATION -> ModelRequestException.HttpStatus(
            httpStatusCode?.takeIf { it == HttpURLConnection.HTTP_UNAUTHORIZED || it == HttpURLConnection.HTTP_FORBIDDEN }
                ?: HttpURLConnection.HTTP_UNAUTHORIZED,
            "The model service rejected authentication.",
        )
        ModelProbeFailureKind.HTTP -> ModelRequestException.HttpStatus(
            httpStatusCode ?: HttpURLConnection.HTTP_INTERNAL_ERROR,
            "The model service returned an error.",
        )
        ModelProbeFailureKind.API_REJECTED -> ModelRequestException.ApiRejected(
            code = null,
            message = "The model service rejected the capability probe.",
            httpStatusCode = httpStatusCode,
        )
        ModelProbeFailureKind.PROTOCOL -> ModelRequestException.Protocol("The model service returned an invalid capability response.")
        ModelProbeFailureKind.TIMED_OUT -> ModelRequestException.TimedOut("The model capability probe timed out.")
    }

    private fun AgentFailureKind.toUiIssue(): UiIssue = when (this) {
        AgentFailureKind.NETWORK, AgentFailureKind.STREAM_INTERRUPTED -> UiIssue.Connection
        AgentFailureKind.AUTHENTICATION -> UiIssue.Authentication
        AgentFailureKind.MODEL_REJECTED -> UiIssue.ServiceRejected
        AgentFailureKind.PROTOCOL -> UiIssue.ServiceProtocol
        AgentFailureKind.VISION_MODEL_MISSING -> UiIssue.VisionModelMissing
        AgentFailureKind.VISION_CAPABILITY_UNKNOWN -> UiIssue.VisionCapabilityUnknown
        AgentFailureKind.CONTEXT_LIMIT -> UiIssue.InvalidInput
        AgentFailureKind.OUTPUT_LIMIT -> UiIssue.OutputLimit
        AgentFailureKind.TOOL_LIMIT, AgentFailureKind.INTERNAL -> UiIssue.Failed
        AgentFailureKind.EXECUTION_LIMIT -> UiIssue.ExecutionLimit
    }

    private fun Throwable.toAgentFailureKind(): AgentFailureKind = when (this) {
        is ModelRequestException.Network -> AgentFailureKind.NETWORK
        is ModelRequestException.HttpStatus -> if (statusCode == HttpURLConnection.HTTP_UNAUTHORIZED || statusCode == HttpURLConnection.HTTP_FORBIDDEN) AgentFailureKind.AUTHENTICATION else AgentFailureKind.MODEL_REJECTED
        is ModelRequestException.ApiRejected -> if (
            httpStatusCode == HttpURLConnection.HTTP_UNAUTHORIZED || httpStatusCode == HttpURLConnection.HTTP_FORBIDDEN
        ) AgentFailureKind.AUTHENTICATION else AgentFailureKind.MODEL_REJECTED
        is ModelRequestException.Protocol -> AgentFailureKind.PROTOCOL
        is ModelRequestException.ContextLimit -> AgentFailureKind.CONTEXT_LIMIT
        is ModelRequestException.TimedOut -> AgentFailureKind.NETWORK
        is CredentialVault.CredentialUnavailableException -> AgentFailureKind.AUTHENTICATION
        else -> AgentFailureKind.INTERNAL
    }

    private fun Throwable.toStoredFailureKind(): String = when (this) {
        is ModelRequestException.TimedOut -> TURN_STATUS_TIMED_OUT
        is ModelRequestException.ContextLimit -> TURN_STATUS_CONTEXT_LIMIT
        else -> toAgentFailureKind().name
    }

    private fun Throwable.toTurnStatus(): String = when (this) {
        is ModelRequestException.ContextLimit -> TURN_STATUS_CONTEXT_LIMIT
        is ModelRequestException.TimedOut -> TURN_STATUS_TIMED_OUT
        else -> TURN_STATUS_FAILED
    }

    private fun AgentTerminalStatus.toTurnStatus(): String = when (this) {
        AgentTerminalStatus.COMPLETED -> TURN_STATUS_COMPLETED
        AgentTerminalStatus.INTERRUPTED -> TURN_STATUS_INTERRUPTED
        AgentTerminalStatus.FAILED -> TURN_STATUS_FAILED
        AgentTerminalStatus.TIMED_OUT -> TURN_STATUS_TIMED_OUT
        AgentTerminalStatus.CONTEXT_LIMIT -> TURN_STATUS_CONTEXT_LIMIT
        AgentTerminalStatus.OUTPUT_LIMIT -> TURN_STATUS_OUTPUT_LIMIT
    }

    private fun AgentFailureKind.toTurnFailureStatus(): String = when (this) {
        AgentFailureKind.CONTEXT_LIMIT -> TURN_STATUS_CONTEXT_LIMIT
        AgentFailureKind.OUTPUT_LIMIT -> TURN_STATUS_OUTPUT_LIMIT
        AgentFailureKind.STREAM_INTERRUPTED -> TURN_STATUS_INTERRUPTED
        else -> TURN_STATUS_FAILED
    }

    private fun failureKindToIssue(kind: String): UiIssue {
        if (kind.startsWith(TURN_FAILURE_UI_ISSUE_PREFIX)) {
            return runCatching { UiIssue.valueOf(kind.removePrefix(TURN_FAILURE_UI_ISSUE_PREFIX)) }
                .getOrDefault(UiIssue.Failed)
        }
        return runCatching { AgentFailureKind.valueOf(kind).toUiIssue() }
            .getOrElse {
                when (kind) {
                    TURN_STATUS_TIMED_OUT -> UiIssue.TimedOut
                    TURN_STATUS_CONTEXT_LIMIT -> UiIssue.InvalidInput
                    TURN_STATUS_OUTPUT_LIMIT -> UiIssue.OutputLimit
                    TURN_STATUS_INTERRUPTED -> UiIssue.Connection
                    else -> UiIssue.Failed
                }
            }
    }

    private fun turnIssue(turn: TurnEntity): UiIssue? = turn.failureKind?.let(::failureKindToIssue)
        ?: when (turn.status) {
            TURN_STATUS_FAILED -> UiIssue.Failed
            TURN_STATUS_TIMED_OUT -> UiIssue.TimedOut
            TURN_STATUS_CONTEXT_LIMIT -> UiIssue.InvalidInput
            TURN_STATUS_OUTPUT_LIMIT -> UiIssue.OutputLimit
            TURN_STATUS_INTERRUPTED -> UiIssue.Connection
            else -> null
        }

    private fun PersonaEntity.toCard() = PersonaCard(
        id = id,
        name = name,
        description = description,
        tags = tagsValue.split(TAG_SEPARATOR).filter(String::isNotEmpty),
        prompt = prompt,
        favorite = favorite,
        cover = repository.assets.uri(coverPath),
        coverPosition = ImagePosition(coverX, coverY),
        avatarPosition = ImagePosition(avatarX, avatarY),
    )

    private fun ConversationSummaryRow.toSummary(defaultTitle: String) = ConversationSummary(
        id = id,
        personaId = personaId,
        title = title.ifBlank { defaultTitle },
        preview = preview,
        running = running,
        unread = unread,
        readOnly = readOnly,
        platformChannelId = platformChannelId,
        externalConversationId = externalConversationId,
        externalConversationKind = externalConversationKind.toExternalConversationKind(),
    )

    private fun ConversationSummaryRow.toMainSummary(mainPersonaName: String): ConversationSummary =
        copy(title = mainPersonaName).toSummary(mainPersonaName)

    private fun SessionHistoryMessage.previewText(): String? =
        takeIf { category == MESSAGE_CATEGORY_HISTORY && historyVisible && text.isNotEmpty() }?.text

    private fun List<SessionHistoryMessage>.previewText(): String? =
        lastOrNull { it.category == MESSAGE_CATEGORY_HISTORY && it.historyVisible && it.text.isNotEmpty() }?.text

    private fun SessionHistoryMessage.isVisibleInTranscript(deliveries: List<ReplyDeliveryWithSubmission>): Boolean =
        historyVisible && (deliveries.isEmpty() || deliveries.any { item ->
            item.delivery.status == ReplyDeliveryStatus.DELIVERED.name &&
                (item.delivery.targetKind == ReplyDeliveryTargetKind.APP_TRANSCRIPT.name ||
                    item.delivery.historyVisibilityGate)
        })

    private fun SessionHistoryMessage.toChatMessage() = ChatMessage(
        id = id,
        text = text,
        assistant = role == MESSAGE_ROLE_ASSISTANT,
        author = author,
        image = attachments.firstOrNull()?.let { repository.assets.uri(it.privatePath) },
        status = when (status) {
            TURN_STATUS_STOPPED -> MessageStatus.Stopped
            TURN_STATUS_INTERRUPTED, TURN_STATUS_FAILED, TURN_STATUS_TIMED_OUT,
            TURN_STATUS_CONTEXT_LIMIT, TURN_STATUS_OUTPUT_LIMIT -> MessageStatus.Interrupted
            else -> null
        },
        scheduledTaskId = scheduledTaskId,
        timestampEpochMillis = displayedAtEpochMillis ?: createdAtEpochMillis,
    )

    private fun isActiveScheduledTaskRegistration(registration: ToolRegistration): Boolean {
        val owner = registration.owner as? ToolRegistrationOwner.Plugin ?: return false
        return isScheduledTaskRegistration(registration) && pluginRuntimeManager?.isActive(owner.installation) == true
    }

    private fun isScheduledTaskRegistration(registration: ToolRegistration): Boolean {
        val owner = registration.owner as? ToolRegistrationOwner.Plugin ?: return false
        return owner.installation.pluginId == SCHEDULED_TASKS_PLUGIN_ID &&
            registration.source.definition.id == SCHEDULED_TASK_TOOL_ID
    }

    private fun observeScheduledTaskMutations(registrations: List<ToolRegistration>): List<ToolRegistration> {
        val manager = pluginRuntimeManager ?: return registrations
        val host = scheduledTaskHost ?: return registrations
        return registrations.map { registration ->
            if (!isActiveScheduledTaskRegistration(registration)) return@map registration
            val owner = (registration.owner as ToolRegistrationOwner.Plugin).installation
            val source = registration.source
            registration.copy(
                source = object : ReadOnlyToolSource {
                    override val definition = source.definition

                    override fun isReadOnly(call: ModelToolCall): Boolean =
                        call.scheduledTaskAction() == SCHEDULED_TASK_LIST_ACTION

                    override suspend fun execute(
                        call: ModelToolCall,
                        context: ToolExecutionContext,
                        onProgress: suspend (com.elymbot.core.contract.ToolProgress) -> Unit,
                    ): ToolExecutionResult {
                        val result = source.execute(call, context, onProgress)
                        val savedTask = result.savedScheduledTaskOrNull()
                        val persistCreatedTaskCard = savedTask != null &&
                            isAuthorizedMainTaskCreate(owner, call, context) && manager.isActive(owner)
                        val refreshTaskSchedule = result.status == ToolResultStatus.SUCCESS &&
                            call.name == SCHEDULED_TASK_TOOL_NAME &&
                            call.scheduledTaskAction()?.let { it != SCHEDULED_TASK_LIST_ACTION } == true &&
                            context.installationIdentity == owner &&
                            manager.isActive(owner)
                        val collectTaskRuns = refreshTaskSchedule &&
                            call.scheduledTaskAction() == SCHEDULED_TASK_RUN_NOW_ACTION
                        if (persistCreatedTaskCard || refreshTaskSchedule) {
                            withContext(NonCancellable) {
                                if (persistCreatedTaskCard && manager.isActive(owner)) {
                                    try {
                                        persistScheduledTaskCard(owner, context, call, requireNotNull(savedTask))
                                    } catch (_: Exception) {
                                        // Keep the successful tool result so retrying cannot create a second task.
                                    }
                                }
                                if (refreshTaskSchedule && manager.isActive(owner)) {
                                    try {
                                        host.refreshSchedule()
                                    } catch (_: Exception) {
                                        // A committed action cannot be turned into a tool failure by a wake refresh.
                                    }
                                }
                                if (collectTaskRuns && manager.isActive(owner)) {
                                    try {
                                        when (val collection = host.collectPendingRuns()) {
                                            ScheduledRunCollection.Deferred -> Unit
                                            is ScheduledRunCollection.Ready -> {
                                                flushPendingScheduledTaskReceipts()
                                                enqueueScheduledTaskRuns(collection.requests)
                                            }
                                        }
                                    } catch (_: Exception) {
                                        // Keep the committed run pending for the next scheduled wake if transfer fails.
                                    }
                                }
                            }
                        }
                        return result
                    }
                },
            )
        }
    }

    private fun isAuthorizedMainTaskCreate(
        owner: ToolInstallationIdentity,
        call: ModelToolCall,
        context: ToolExecutionContext,
    ): Boolean {
        val route = context.inputMessage?.origin ?: return false
        return context.installationIdentity == owner &&
            owner.pluginId == SCHEDULED_TASKS_PLUGIN_ID &&
            context.scope == ToolScope.MAIN_SESSION &&
            context.sessionId == MAIN_SESSION_ID &&
            call.name == SCHEDULED_TASK_TOOL_NAME &&
            call.scheduledTaskAction() == SCHEDULED_TASK_CREATE_ACTION &&
            route.channelId == APP_CHANNEL_ID &&
            route.conversationId == MAIN_SESSION_ID &&
            route.actorId == APP_USER_ID
    }

    private suspend fun persistScheduledTaskCard(
        owner: ToolInstallationIdentity,
        context: ToolExecutionContext,
        call: ModelToolCall,
        task: SavedScheduledTask,
    ) {
        val messageId = scheduledTaskCardMessageId(owner, context, call, task.id)
        if (repository.database.turnDao().get(context.sessionId, context.turnSequence) == null) return
        appendSessionHistoryMessage(
            SessionHistoryMessage(
                id = messageId,
                sessionId = context.sessionId,
                turnSequence = context.turnSequence,
                messageIndex = 0,
                role = MESSAGE_ROLE_ASSISTANT,
                text = task.title,
                category = MESSAGE_CATEGORY_SCHEDULED_TASK,
                createdAtEpochMillis = System.currentTimeMillis(),
                scheduledTaskId = task.id,
            ),
        )
    }

    private fun scheduledTaskCardMessageId(
        owner: ToolInstallationIdentity,
        context: ToolExecutionContext,
        call: ModelToolCall,
        taskId: String,
    ): String {
        val identity = listOf(
            owner.pluginId,
            owner.instanceId,
            context.sessionId,
            context.turnSequence.toString(),
            context.executionId,
            context.attemptId,
            context.toolStepOrdinal.toString(),
            context.toolCallOrdinal.toString(),
            call.callId,
            taskId,
        ).joinToString("\u001f")
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { byte -> "%02x".format(byte) }
        return "scheduled-task-card:$hex"
    }

    private fun ModelToolCall.scheduledTaskAction(): String? {
        if (argumentsJson.isBlank() || argumentsJson.length > MAX_SCHEDULED_TASK_TOOL_JSON_CHARS) return null
        return runCatching { JSONObject(argumentsJson).optString("action").takeIf(String::isNotBlank) }.getOrNull()
    }

    private fun ToolExecutionResult.savedScheduledTaskOrNull(): SavedScheduledTask? {
        if (status != ToolResultStatus.SUCCESS || content.isBlank() ||
            content.length > MAX_SCHEDULED_TASK_TOOL_JSON_CHARS
        ) return null
        return runCatching {
            val response = JSONObject(content)
            if (response.optString("status") != SCHEDULED_TASK_SAVED_STATUS) return null
            val task = response.optJSONObject("task") ?: return null
            val id = task.opt("id") as? String ?: return null
            val title = task.opt("title") as? String ?: return null
            if (id.isBlank() || id.length > MAX_SCHEDULED_TASK_ID_CHARS ||
                title.isBlank() || title.length > MAX_SCHEDULED_TASK_TITLE_CHARS
            ) return null
            SavedScheduledTask(id, title)
        }.getOrNull()
    }

    private data class SavedScheduledTask(val id: String, val title: String)

    private fun RunSnapshot.close() = leases.forEach { it.close() }

    private fun fail(issue: UiIssue): Nothing = throw UiServiceException(issue)

    private suspend fun ensureSessionHistoryReady(sessionId: String) {
        val removedPaths = sessionLock(sessionId).withLock {
            if (isCompactionActive(sessionId)) {
                emptyList()
            } else {
                val removed = repository.ensureSessionHistoryReady(sessionId)
                reconcileControlIntentsLocked(sessionId)
                removed
            }
        }
        if (removedPaths.isNotEmpty()) {
            withContext(NonCancellable) { releaseInboundAssetLeases(removedPaths) }
            repository.cleanupUnreferencedAssets(removedPaths)
        }
    }

    private suspend fun requireWritableConversation(sessionId: String) {
        ensureSessionHistoryReady(sessionId)
        if (repository.database.platformRouteDao().getForSession(sessionId) != null) {
            fail(UiIssue.ReadOnlyConversation)
        }
    }

    private data class ActiveCompaction(
        val job: Job,
        val admitted: Boolean = false,
    )

    private data class ConfiguredModel(
        val service: ModelServiceEntity,
        val modelId: String,
        val capabilities: ModelCapabilityReport,
        val credential: CredentialEntity?,
    )

    private data class RunModel(
        val persistedServiceId: String,
        val modelId: String,
        val connectionServiceId: String,
        val selection: ModelSelection,
    )

    private class CapabilityProbeException(
        val requestFailure: ModelRequestException,
        val retryable: Boolean,
    ) : Exception(requestFailure.message, requestFailure)

    private data class RunSnapshot(
        val persona: PersonaPrompt,
        val primary: RunModel,
        val vision: RunModel?,
        val leases: MutableList<com.elymbot.android.data.ModelConnectionLease>,
    )

    private data class StartTurn(
        val turn: TurnEntity,
        val userMessageId: String,
        val persona: PersonaPrompt,
        val kind: String,
        val transferredAssetPaths: List<String> = emptyList(),
        val scheduledTaskManagementOrigin: ScheduledTaskManagementOrigin? = null,
    )

    private data class InboundAcceptResult(
        val result: PlatformInboundResult,
        val sessionId: String? = null,
        val inboxId: String? = null,
    )

    private enum class PlatformDispatchOutcome {
        PROCESSED,
        DEFERRED,
        NO_CHANGE,
    }

    private enum class QueuedPlatformInboundAuthorization {
        AUTHORIZED,
        DEFERRED,
        REJECTED,
    }

    private data class LiveExecutionState(
        val executionId: String,
        val attemptId: String,
        val issue: UiIssue?,
        val running: Boolean,
        val toolProgressActive: Boolean = false,
    )

    private data class CommandExecutionOutcome(
        val receipt: String,
        val removedAssetPaths: List<String> = emptyList(),
        val restoreCheckpointId: String? = null,
        val clearCommandMessages: Boolean = false,
        val checkpointToProject: SessionHistoryCheckpoint? = null,
    )

    private data class CheckpointRestoreResult(
        val checkpoint: SessionHistoryCheckpoint,
    )

    private data class CommandMessageGroup(
        val beforeTurnSequence: Long,
        val messages: List<ChatMessage>,
    )

    private data class SessionDeliveryState(
        val deliveries: List<ReplyDeliveryWithSubmission>,
        val receipts: List<RetiredReplyReceiptEntity>,
    )

    private data class PlatformConversationState(
        val binding: PlatformConversationBindingEntity?,
        val groupMessages: List<PlatformInboundInboxEntity>,
        val triggerTimes: List<PlatformInboundTurnTime>,
    )

    private data class ConversationTranscriptSource(
        val history: ConversationHistoryWindow,
        val turns: List<TurnEntity>,
        val delivery: SessionDeliveryState,
        val live: Map<String, LiveExecutionState>,
        val commands: Map<String, List<CommandMessageGroup>>,
    )

    private data class ConversationHistoryWindow(
        val messages: List<SessionHistoryMessage>,
        val hasOlderMessages: Boolean,
        val firstTurnSequence: Long?,
        val firstMessageIndex: Int?,
        val lastTurnSequence: Long?,
    )

    private data class ViewedTranscriptWindow(
        val firstMessageId: String?,
        val hasOlderMessages: Boolean,
    )

    private data class ViewedTranscriptState(
        val sessionId: String?,
        val generation: Long,
        val window: ViewedTranscriptWindow?,
    )

    private fun SessionHistoryTranscriptPage.toConversationHistoryWindow(allowPaging: Boolean = true) =
        ConversationHistoryWindow(
            messages = messages,
            hasOlderMessages = allowPaging && hasMore,
            firstTurnSequence = messages.firstOrNull()?.turnSequence,
            firstMessageIndex = messages.firstOrNull()?.messageIndex,
            lastTurnSequence = messages.lastOrNull()?.turnSequence,
        )

    private data class PlatformConnectionProjection(
        val pluginId: String,
        val enabled: Boolean,
        val availability: PlatformAvailability,
        val runtime: Flow<PlatformRuntimeState>,
        val ownerBinding: QqOwnerBinding?,
    )

    private class ActiveExecution(
        val sessionId: String,
        val turnSequence: Long,
        val executionId: String,
        val attemptId: String,
        val userMessageId: String,
        val persona: PersonaPrompt,
        val sessionKind: String,
        val snapshot: RunSnapshot,
        val scheduledRun: ScheduledTaskRunRequest? = null,
        val platformInboxId: String? = null,
        val turnInitiator: AgentTurnInitiator? = null,
        val restoredInput: SessionContinuationInput? = null,
        val toolResultSessionProtection: ToolResultSessionProtectionLease,
    ) {
        @Volatile var answeredHistoryInputTurnSequences: Set<Long> = emptySet()
        @Volatile var stopRequested = false
        val startupLock = Any()
        @Volatile var runBodyEntered = false
        val finalizationStarted = AtomicBoolean(false)
        @Volatile var job: Job? = null
    }

    private companion object {
        const val MAIN_SESSION_ID = "main"
        const val SESSION_KIND_MAIN = "MAIN"
        const val SESSION_KIND_DEDICATED = "DEDICATED"
        const val TURN_STATUS_RUNNING = "RUNNING"
        const val TURN_STATUS_COMPLETED = "COMPLETED"
        const val TURN_STATUS_STOPPED = "STOPPED"
        const val TURN_STATUS_INTERRUPTED = "INTERRUPTED"
        const val TURN_STATUS_FAILED = "FAILED"
        const val TURN_STATUS_TIMED_OUT = "TIMED_OUT"
        const val TURN_STATUS_RETIRED = "RETIRED"
        const val TURN_STATUS_CONTEXT_LIMIT = "CONTEXT_LIMIT"
        const val TURN_STATUS_OUTPUT_LIMIT = "OUTPUT_LIMIT"
        const val TURN_FAILURE_UI_ISSUE_PREFIX = "UI_ISSUE_"
        const val MESSAGE_ROLE_USER = "USER"
        const val MESSAGE_ROLE_ASSISTANT = "ASSISTANT"
        const val MESSAGE_CATEGORY_OUTBOX = "OUTBOX"
        const val MESSAGE_CATEGORY_HISTORY = "HISTORY"
        const val MESSAGE_CATEGORY_FEEDBACK = "FEEDBACK"
        const val MESSAGE_CATEGORY_COMMAND = "COMMAND"
        const val MESSAGE_CATEGORY_SCHEDULED_TASK = "SCHEDULED_TASK"
        const val SCHEDULED_TASK_TOOL_ID = "elymbot.scheduled-tasks"
        const val SCHEDULED_TASK_TOOL_NAME = "ScheduledTasks"
        const val SCHEDULED_TASK_LIST_ACTION = "list"
        const val SCHEDULED_TASK_CREATE_ACTION = "create"
        const val SCHEDULED_TASK_RUN_NOW_ACTION = "run_now"
        const val SCHEDULED_TASK_SAVED_STATUS = "SAVED"
        const val MAX_SCHEDULED_TASK_TOOL_JSON_CHARS = 32_768
        const val MAX_SCHEDULED_TASK_ID_CHARS = 128
        const val MAX_SCHEDULED_TASK_TITLE_CHARS = 512
        const val APP_CHANNEL_ID = "app"
        const val APP_USER_ID = "local-user"
        const val SCHEDULED_TASK_CHANNEL_ID = "scheduled-task"
        const val SCHEDULED_TASK_ACTOR_ID = "scheduled-task"
        const val QQ_PLATFORM_ID = "qq"
        const val QQ_CANDIDATE_PRIVATE = "PRIVATE"
        const val QQ_CANDIDATE_GROUP = "GROUP"
        const val QQ_CANDIDATE_GROUP_MEMBER = "GROUP_MEMBER"
        const val EMPTY_QQ_CANDIDATE_SCOPE = ""
        const val EXTERNAL_TIMELINE_FORMAL_INPUT_PRIORITY = 0
        const val EXTERNAL_TIMELINE_GROUP_PRIORITY = 1
        const val EXTERNAL_TIMELINE_ASSISTANT_PRIORITY = 2
        const val PLATFORM_RUNTIME_PREFERENCES = "platform_runtime"
        const val MAX_PLATFORM_TEXT_CHARS = 40_000
        const val MAX_PLATFORM_INBOUND_SEGMENTS = 32
        const val MAX_PLATFORM_RESOURCE_ID_CHARS = 512
        const val MAX_PLATFORM_MEDIA_TYPE_CHARS = 128
        const val MAX_PLATFORM_IMAGE_BYTES = 12L * 1024 * 1024
        const val MAX_PLATFORM_TOTAL_IMAGE_BYTES = 24L * 1024 * 1024
        const val MAX_PLATFORM_UNPROJECTED_MEDIA_BYTES = 16L * 1024 * 1024
        const val MAX_SHARED_GROUP_CONTEXT_MESSAGES = 20
        const val CHAT_HISTORY_PAGE_SIZE = 50
        const val OWNER_GRANT_COMPENSATION_ATTEMPTS = 3
        const val INBOUND_STATUS_QUEUED = "QUEUED"
        const val INBOUND_STATUS_RUNNING = "RUNNING"
        const val INBOUND_STATUS_STORED_CONTEXT = "STORED_CONTEXT"
        const val INBOUND_STATUS_COMPLETED = "COMPLETED"
        const val INBOUND_STATUS_STOPPED = "STOPPED"
        const val INBOUND_STATUS_FAILED = "FAILED"
        const val INBOUND_STATUS_FAILED_UNKNOWN = "FAILED_UNKNOWN"
        const val INBOUND_STATUS_STALE = "STALE"
        const val INBOUND_STATUS_UNSUPPORTED_MEDIA = "UNSUPPORTED_MEDIA"
        const val INBOUND_SEGMENT_TEXT = "TEXT"
        const val INBOUND_SEGMENT_IMAGE = "IMAGE"
        const val INBOUND_SEGMENT_AUDIO = "AUDIO"
        const val INBOUND_SEGMENT_VIDEO = "VIDEO"
        const val INBOUND_SEGMENT_FILE = "FILE"
        const val INBOUND_SEGMENT_TEXT_READY = "TEXT_READY"
        const val INBOUND_SEGMENT_IMAGE_READY = "IMAGE_READY"
        const val INBOUND_SEGMENT_NOT_PROJECTED = "NOT_PROJECTED"
        const val INBOUND_SEGMENT_UNSUPPORTED = "UNSUPPORTED"
        const val INBOUND_SEGMENT_TOO_LARGE = "TOO_LARGE"
        const val INBOUND_SEGMENT_UNAVAILABLE = "UNAVAILABLE"
        const val TAG_SEPARATOR = "\u001f"

        private val PLATFORM_START_IN_PROGRESS_PHASES = setOf(
            PlatformRuntimePhase.PREPARING,
            PlatformRuntimePhase.STARTING,
            PlatformRuntimePhase.WAITING_FOR_LOGIN,
            PlatformRuntimePhase.CONNECTING,
            PlatformRuntimePhase.CONNECTED,
        )

        fun emptyCheckpointId(sessionId: String) = "empty:$sessionId"
    }
}

private fun Set<String>.encodePluginIdSet(): String = sorted().joinToString("\u001f")

internal suspend fun detectPlatformImageMimeType(file: java.io.File): String? = withContext(Dispatchers.IO) {
    if (!file.isFile) return@withContext null
    val header = ByteArray(16)
    val count = runCatching {
        file.inputStream().use { input ->
            var read = 0
            while (read < header.size) {
                val count = input.read(header, read, header.size - read)
                if (count < 0) break
                read += count
            }
            read
        }
    }.getOrDefault(-1)
    if (count < 12) return@withContext null
    fun byte(index: Int) = header[index].toInt() and 0xff
    when {
        byte(0) == 0xff && byte(1) == 0xd8 && byte(2) == 0xff -> "image/jpeg"
        byte(0) == 0x89 && byte(1) == 0x50 && byte(2) == 0x4e && byte(3) == 0x47 &&
            byte(4) == 0x0d && byte(5) == 0x0a && byte(6) == 0x1a && byte(7) == 0x0a -> "image/png"
        header.copyOfRange(0, 4).decodeToString() == "GIF8" &&
            (byte(4) == 0x37 || byte(4) == 0x39) && byte(5) == 0x61 -> "image/gif"
        header.copyOfRange(0, 4).decodeToString() == "RIFF" &&
            header.copyOfRange(8, 12).decodeToString() == "WEBP" -> "image/webp"
        byte(0) == 0x42 && byte(1) == 0x4d -> "image/bmp"
        else -> null
    }
}

private fun AgentMessageSegment.mediaResourceOrNull(): MediaResourceReference? = when (this) {
    is AgentMessageSegment.Text -> null
    is AgentMessageSegment.Image -> resource
    is AgentMessageSegment.Audio -> resource
    is AgentMessageSegment.Video -> resource
    is AgentMessageSegment.File -> resource
}

private fun ScheduledTaskRunRequest.toInboxEntity(now: Long) = ScheduledTaskRunInboxEntity(
    runId = runId,
    taskId = taskId,
    occurrenceId = occurrenceId,
    scheduleRevision = scheduleRevision,
    plannedAtEpochMillis = plannedAt?.toEpochMilli(),
    triggeredAtEpochMillis = triggeredAt.toEpochMilli(),
    title = title,
    prompt = prompt,
    timeZoneId = timeZoneId,
    origin = origin.name,
    installationPluginId = installationIdentity.pluginId,
    installationInstanceId = installationIdentity.instanceId,
    status = SCHEDULED_RUN_STATUS_QUEUED,
    updatedAtEpochMillis = now,
)

private fun ScheduledTaskRunInboxEntity.toRunRequest() = ScheduledTaskRunRequest(
    taskId = taskId,
    runId = runId,
    occurrenceId = occurrenceId,
    scheduleRevision = scheduleRevision,
    plannedAt = plannedAtEpochMillis?.let(Instant::ofEpochMilli),
    triggeredAt = Instant.ofEpochMilli(triggeredAtEpochMillis),
    title = title,
    prompt = prompt,
    timeZoneId = timeZoneId,
    origin = runCatching { ScheduledTaskRunOrigin.valueOf(origin) }.getOrDefault(ScheduledTaskRunOrigin.SCHEDULED),
    installationIdentity = ToolInstallationIdentity(installationPluginId, installationInstanceId),
)

private fun PluginManagementActionResult.changedPluginRuntime(): Boolean =
    this == PluginManagementActionResult.Completed ||
        this is PluginManagementActionResult.Rejected &&
        reason == PluginManagementFailure.UninstallCleanupPending

internal fun QqAutoLoginSettingsUpdateResult.toPlatformUiActionResult(): PlatformUiActionResult = when (this) {
    is QqAutoLoginSettingsUpdateResult.Saved -> PlatformUiActionResult.Completed
    is QqAutoLoginSettingsUpdateResult.Conflict ->
        PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
    is QqAutoLoginSettingsUpdateResult.Rejected ->
        PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
}

internal fun scheduledTaskCurrentInput(
    origin: ScheduledTaskRunOrigin,
    promptContent: List<ModelContentPart>,
): ModelMessage {
    val triggerContext = when (origin) {
        ScheduledTaskRunOrigin.MANUAL -> "The user manually requested that an already saved scheduled task be run now."
        ScheduledTaskRunOrigin.SCHEDULED -> "The scheduled time for an already saved task has arrived, so it is being run now."
    }
    val framing = """$triggerContext
Execute the saved task prompt below now. If it is a reminder, deliver the reminder to the user in your reply now.
The trigger itself is for executing the existing task, not for creating, editing, or listing scheduled tasks. Follow the saved prompt below as the task's instruction.

Saved task prompt:
"""
    return ModelMessage(
        role = ModelRole.USER,
        content = listOf(ModelContentPart.Text(framing)) + promptContent,
    )
}

internal fun hasExactTurnInitiator(
    turnInitiator: AgentTurnInitiator?,
    expectedRoute: MessageRoute,
    expectedMessageId: String,
): Boolean = turnInitiator?.route == expectedRoute && turnInitiator.messageId == expectedMessageId

internal fun askUserScopedReplySubmitter(
    delegate: ReplySubmitter,
    turnInitiator: AgentTurnInitiator?,
    expectedAppRoute: MessageRoute,
    expectedMessageId: String,
    isScheduledTurn: Boolean,
    isPlatformTurn: Boolean,
): ReplySubmitter {
    val lookup = delegate as? AskUserReplyDeliveryLookup
    if (lookup == null || isScheduledTurn || isPlatformTurn ||
        !hasExactTurnInitiator(turnInitiator, expectedAppRoute, expectedMessageId)
    ) {
        return object : ReplySubmitter by delegate {}
    }
    return object : ReplySubmitter by delegate, AskUserReplyDeliveryLookup {
        override suspend fun isReplyDelivered(
            executionKey: AgentExecutionKey,
            submissionMessageId: String,
        ): Boolean = lookup.isReplyDelivered(executionKey, submissionMessageId)
    }
}

/** Instrumentation seam for an active fake handle; admission and policy checks remain in the service. */
internal interface PlatformInboundRuntimeAccess {
    fun isActive(identity: ToolInstallationIdentity): Boolean

    suspend fun <Result> withActivePlatformHandle(
        identity: ToolInstallationIdentity,
        action: suspend (PlatformPluginHandle) -> Result,
    ): Result?
}
