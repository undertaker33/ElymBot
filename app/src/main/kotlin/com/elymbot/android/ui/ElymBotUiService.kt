package com.elymbot.android.ui

import com.elymbot.core.contract.PlatformLoginException.Reason
import com.elymbot.android.data.ToolPermissionCatalogItem
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionAccountScope
import com.elymbot.android.data.ToolPermissionLevel
import android.net.Uri
import android.content.Intent
import com.elymbot.core.contract.AgentExecutionSnapshot
import com.elymbot.core.contract.QqAutoLoginSettingsSnapshot
import com.elymbot.core.contract.QqPlatformCommandSettings
import com.elymbot.core.contract.QqPlatformCommandSettingsSnapshot
import com.elymbot.core.contract.QqDirectoryFailure
import com.elymbot.core.contract.QqDirectoryResult
import com.elymbot.core.contract.QqPlatformSettingsRejection
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.PlatformCapabilities
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.ScheduledTaskMonitor
import com.elymbot.core.contract.PluginConfigurationField
import com.elymbot.android.session.PlatformAccountSettings
import com.elymbot.android.session.PlatformAccountPolicySnapshot
import com.elymbot.core.contract.ScheduledTaskAction
import com.elymbot.core.contract.ScheduledTaskActionResult
import com.elymbot.core.contract.ScheduledTaskSnapshotResult
import com.elymbot.core.contract.ScheduledTaskUiStateResult
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.context.ContextBudget
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** An exact, one-use action awaiting a host user decision. */
data class PlatformActionConfirmation(
    val id: String,
    val sessionId: String,
    val installation: ToolInstallationIdentity,
    val accountId: String,
    val toolId: String,
    val toolName: String,
    val target: MessageRoute,
    val text: String,
    val expiresAtEpochMillis: Long,
)

/** A one-use decision for an exact ordinary material operation. Paths are tree-relative labels. */
data class FileOperationConfirmation(
    val id: String,
    val sessionId: String,
    val operation: com.elymbot.android.data.MaterialOperation,
    val sourcePath: String,
    val destinationPath: String?,
    val contentPreview: String?,
    val contentTruncated: Boolean,
    val expiresAtEpochMillis: Long,
)

interface ElymBotUiService {
    /** Current-tree file operations. Callers supply their own authorization decision. */
    val materialFiles: com.elymbot.android.data.MaterialFiles? get() = null
    val materialArchive: com.elymbot.android.data.MaterialArchive? get() = null
    val mediaSpace: Flow<MediaSpaceUiState> get() = flowOf(MediaSpaceUiState())
    suspend fun setMediaSpace(treeUri: Uri, grantFlags: Int): Boolean = false
    suspend fun clearMediaSpace() = Unit
    suspend fun refreshMediaSpace() = Unit
    val fileOperationConfirmations: StateFlow<List<FileOperationConfirmation>> get() = MutableStateFlow(emptyList())
    suspend fun confirmFileOperation(id: String, approved: Boolean): PlatformUiActionResult =
        PlatformUiActionResult.Rejected(PlatformUiFailure.InvalidBinding)
    val platformActionConfirmations: StateFlow<List<PlatformActionConfirmation>> get() = MutableStateFlow(emptyList())
    suspend fun confirmPlatformAction(id: String, approved: Boolean): PlatformUiActionResult =
        PlatformUiActionResult.Rejected(PlatformUiFailure.InvalidBinding)
    suspend fun queryPluginUsage(sessionId: String, installation: ToolInstallationIdentity): com.elymbot.core.contract.PluginUsageResult =
        com.elymbot.core.contract.PluginUsageResult.Failure(com.elymbot.core.contract.PluginUsageError.UNAVAILABLE)
    suspend fun submitPlatformVerificationCode(sessionId: String, pluginId: String, code: String): PlatformUiActionResult =
        PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
    fun pluginConfiguration(sessionId: String, pluginId: String): Flow<PluginConfigurationUiState?> = flowOf(null)
    suspend fun updatePluginConfiguration(sessionId: String, installation: ToolInstallationIdentity, key: String, value: String): PlatformUiActionResult =
        PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
    fun platformConversationHosting(sessionId: String, messageId: String): Flow<PlatformConversationHostingState?> = flowOf(null)
    suspend fun setPlatformConversationPaused(sessionId: String, messageId: String, paused: Boolean): PlatformUiActionResult =
        PlatformUiActionResult.Rejected(PlatformUiFailure.InvalidBinding)
    fun scheduledTaskMonitorOptions(sessionId: String): Flow<List<PlatformMonitorOption>> = flowOf(emptyList())
    suspend fun validateScheduledTaskMonitor(sessionId: String, monitor: ScheduledTaskMonitor): Boolean = false
    fun manualReplyTarget(sessionId: String, messageId: String): Flow<MessageReference?> = flowOf(null)
    suspend fun sendManualReply(sessionId: String, messageId: String, expectedTarget: MessageReference, text: String): PlatformUiActionResult =
        PlatformUiActionResult.Rejected(PlatformUiFailure.InvalidBinding)
    fun platformAccountSettings(sessionId: String, pluginId: String): Flow<PlatformAccountUiState?> = flowOf(null)
    fun platformObservedDirectory(sessionId: String, pluginId: String): Flow<List<com.elymbot.core.contract.PlatformDirectoryEntry>> = flowOf(emptyList())
    suspend fun botSettingsPresenter(sessionId: String, installation: ToolInstallationIdentity): com.elymbot.core.contract.BotSettingsPresenter? = null
    suspend fun setPlatformAccountHostingPause(
        sessionId: String, installation: ToolInstallationIdentity, accountId: String, minutes: Long?,
    ): PlatformUiActionResult = PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
    suspend fun savePlatformAccountSettings(
        sessionId: String, installation: ToolInstallationIdentity, accountId: String?,
        expectedRevision: Long?, settings: PlatformAccountSettings, confirmPublicFull: Boolean = false,
    ): PlatformUiActionResult = PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
    suspend fun bindPlatformOwner(
        sessionId: String, installation: ToolInstallationIdentity, accountId: String, actorId: String?,
    ): PlatformUiActionResult = PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
    suspend fun resumePlatformHosting(
        sessionId: String, installation: ToolInstallationIdentity, route: MessageRoute,
    ): PlatformUiActionResult = PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
    val toolPermissions: Flow<Map<ToolPermissionKey, ToolPermissionLevel>> get() = flowOf(emptyMap())
    val toolPermissionSourceSnapshots: Flow<Map<String, com.elymbot.android.data.ToolPermissionSourceSnapshot>> get() = flowOf(emptyMap())
    val toolPermissionCatalog: Flow<List<ToolPermissionCatalogItem>> get() = flowOf(emptyList())
    suspend fun setToolPermission(key: ToolPermissionKey, level: ToolPermissionLevel) {
        throw UnsupportedOperationException("Tool permission storage is unavailable")
    }
    /** Saves account-bound permissions against the displayed target account snapshot. */
    suspend fun setPlatformToolPermission(
        key: ToolPermissionKey, level: ToolPermissionLevel, source: com.elymbot.android.data.ToolPermissionSourceSnapshot,
    ) {
        throw UnsupportedOperationException("Platform permission storage is unavailable")
    }
    suspend fun setPlatformToolEnabled(
        sessionId: String, scope: ToolPermissionAccountScope, toolId: String, enabled: Boolean,
    ): PlatformUiActionResult = PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
    val executionSnapshots: Flow<Map<String, AgentExecutionSnapshot>> get() = flowOf(emptyMap())
    val personas: Flow<List<PersonaCard>>
    val personaTags: Flow<List<String>>
    val activePersonaId: Flow<String?>
    val mainSession: Flow<ConversationSummary?>
    val models: Flow<ModelConfiguration>
    val appGuide: Flow<AppGuideState>
    val timeAwarenessEnabled: Flow<Boolean> get() = flowOf(true)
    val commandNames: Flow<Map<ChatCommand, String>>
    val pluginManagement: Flow<PluginManagementState>
    val appUpdate: Flow<AppUpdateState>
    val selectedLaunchPlatformIds: Flow<Set<String>> get() = flowOf(emptySet())

    fun sessions(personaId: String): Flow<List<ConversationSummary>>
    fun conversation(sessionId: String): Flow<Conversation>

    /** Reads a bounded, redacted preview of a retained tool result in this session. */
    suspend fun readToolArtifactPreview(sessionId: String, refId: String): String? = null

    suspend fun loadOlderMessages(sessionId: String) = Unit
    suspend fun loadNewerMessages(sessionId: String) = Unit
    suspend fun loadLatestMessages(sessionId: String) = Unit
    fun checkpoints(sessionId: String): Flow<List<ChatCheckpoint>>
    suspend fun saveCheckpoint(sessionId: String)
    suspend fun restoreCheckpoint(sessionId: String, displayNumber: Int, expectedCheckpointId: String)
    suspend fun setViewedConversation(sessionId: String?)
    /** Opens a retained original message in its own conversation. False means the anchor is unavailable. */
    suspend fun setViewedConversationAtMessage(sessionId: String, messageId: String): Boolean = false
    suspend fun newSession(personaId: String): String
    suspend fun resolveSessionOwner(sessionId: String): String? = null
    suspend fun activatePersona(personaId: String)
    suspend fun savePersona(persona: PersonaCard, makeGlobal: Boolean = false, createMissingTags: Boolean = true): String
    suspend fun createPersonaTag(tag: String)
    suspend fun deletePersonaTag(tag: String)
    suspend fun deletePersona(personaId: String)
    suspend fun renameSession(sessionId: String, title: String)
    suspend fun deleteSessions(personaId: String, sessionIds: Set<String>)
    suspend fun send(sessionId: String, text: String, image: Uri?)
    suspend fun sendParts(sessionId: String, parts: List<ChatInputPart>, replyToMessageId: String? = null) {
        val text = parts.filterIsInstance<ChatInputPart.Text>().joinToString("") { it.text }
        val attachments = parts.filterIsInstance<ChatInputPart.Attachment>()
        require(replyToMessageId == null && attachments.size <= 1 &&
            attachments.all { it.kind == ChatMediaKind.IMAGE })
        send(sessionId, text, attachments.singleOrNull()?.uri)
    }
    suspend fun stop(sessionId: String)
    suspend fun pauseTurn(sessionId: String)
    suspend fun resumeTurn(sessionId: String)
    suspend fun steerTurn(sessionId: String, text: String)
    suspend fun retry(sessionId: String)
    suspend fun retryDelivery(messageId: String, deliveryId: String)
    /** Removes one confirmed failed manual delivery from this conversation's pending actions. */
    suspend fun dismissFailedDelivery(sessionId: String, messageId: String, deliveryId: String)
    suspend fun skipAppGuide()
    suspend fun setTimeAwarenessEnabled(enabled: Boolean) = Unit
    fun scheduledReadingRunCounts(sessionId: String): Flow<Map<String, com.elymbot.core.contract.ScheduledReadingRunCounts>> = flowOf(emptyMap())
    suspend fun scheduledTaskPendingReadingPlan(
        sessionId: String, confirmationId: String,
    ): com.elymbot.core.contract.ScheduledTaskReadingPlan? = null
    fun scheduledTaskReadingPlans(sessionId: String): Flow<Map<String, com.elymbot.core.contract.ScheduledTaskReadingPlan>> = flowOf(emptyMap())
    fun scheduledReadingOptions(sessionId: String): Flow<List<ScheduledReadingOption>> = flowOf(emptyList())
    suspend fun requestScheduledReadingTaskAction(
        sessionId: String, requestId: String, action: ScheduledTaskAction,
        plan: com.elymbot.core.contract.ScheduledTaskReadingPlan,
    ): ScheduledTaskActionResult = ScheduledTaskActionResult.Rejected(com.elymbot.core.contract.ScheduledTaskRejection.UNAUTHORIZED)
    suspend fun scheduledReadingSections(
        sessionId: String, readGrant: com.elymbot.core.contract.ScheduledTaskToolGrant,
    ): com.elymbot.core.contract.ScheduledReadingSections = com.elymbot.core.contract.ScheduledReadingSections(emptyList(), false)

    suspend fun scheduledTasksSnapshot(
        sessionId: String,
        taskId: String? = null,
    ): ScheduledTaskSnapshotResult
    fun scheduledTaskUiState(
        sessionId: String,
        taskId: String? = null,
    ): Flow<ScheduledTaskUiStateResult>
    fun scheduledTasksAvailable(sessionId: String): Flow<Boolean>
    suspend fun skipScheduledTaskGuide(sessionId: String): ScheduledTaskUiStateResult
    suspend fun requestScheduledTaskAction(
        sessionId: String,
        requestId: String,
        action: ScheduledTaskAction,
    ): ScheduledTaskActionResult
    suspend fun confirmScheduledTaskAction(
        sessionId: String,
        confirmationId: String,
        initiatingExecutionId: String,
        approved: Boolean,
    ): ScheduledTaskActionResult
    suspend fun refreshPluginDirectory()
    suspend fun installPlugin(reference: PluginReleaseReference): PluginManagementActionResult
    suspend fun enablePlugin(pluginId: String): PluginManagementActionResult
    suspend fun disablePlugin(pluginId: String): PluginManagementActionResult
    suspend fun uninstallPlugin(pluginId: String, deleteData: Boolean): PluginManagementActionResult
    suspend fun checkForAppUpdate(forceRefresh: Boolean = false)
    fun canRequestAppUpdateInstall(): Boolean
    fun appUpdatePermissionSettingsIntent(): Intent
    suspend fun prepareAppUpdateInstall(offerId: String): AppUpdateInstallResult
    suspend fun finishAppUpdateInstall(ticketId: String)
    suspend fun setSelectedLaunchPlatformIds(
        sessionId: String,
        pluginIds: Set<String>,
    ): PlatformUiActionResult = PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
    suspend fun startSelectedPlatforms(sessionId: String): PlatformBatchActionResult =
        PlatformBatchActionResult(PlatformBatchAction.Start, listOf(PlatformBatchActionOutcome.Skipped(null, PlatformBatchSkipReason.NoSelection)))
    suspend fun stopSelectedPlatforms(sessionId: String): PlatformBatchActionResult =
        PlatformBatchActionResult(PlatformBatchAction.Stop, listOf(PlatformBatchActionOutcome.Skipped(null, PlatformBatchSkipReason.NoSelection)))
    fun platformConnections(sessionId: String): Flow<PlatformConnectionsState> = flowOf(PlatformConnectionsState())
    fun qqPlatformSettings(sessionId: String): Flow<QqPlatformSettingsUiState> = flowOf(QqPlatformSettingsUiState())
    val qqObservedCandidatesVersion: StateFlow<Long> get() = MutableStateFlow(0L)
    suspend fun listQqObservedUsers(sessionId: String): QqDirectoryResult = listQqFriends(sessionId)
    suspend fun listQqFriends(sessionId: String): QqDirectoryResult =
        QqDirectoryResult.Failed(QqDirectoryFailure.UNSUPPORTED)
    suspend fun listQqGroups(sessionId: String): QqDirectoryResult =
        QqDirectoryResult.Failed(QqDirectoryFailure.UNSUPPORTED)
    suspend fun listQqGroupMembers(sessionId: String, groupId: String): QqDirectoryResult =
        QqDirectoryResult.Failed(QqDirectoryFailure.UNSUPPORTED)
    suspend fun startPlatform(sessionId: String, pluginId: String): PlatformUiActionResult =
        PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
    suspend fun stopPlatform(sessionId: String, pluginId: String): PlatformUiActionResult =
        PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
    /** User-initiated login or verification. Web-based platforms require this foreground action. */
    suspend fun refreshPlatformLogin(sessionId: String, pluginId: String): PlatformUiActionResult =
        PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
    suspend fun reconnectPlatform(sessionId: String, pluginId: String): PlatformUiActionResult =
        PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
    suspend fun logoutPlatform(sessionId: String, pluginId: String): PlatformUiActionResult =
        PlatformUiActionResult.Rejected(PlatformUiFailure.PluginUnavailable)
    suspend fun updateQqPlatformSettings(
        sessionId: String,
        expectedRevision: Long,
        settings: QqPlatformSettings,
    ): QqPlatformSettingsUiResult = QqPlatformSettingsUiResult.Rejected(PlatformUiFailure.SettingsUnavailable)
    suspend fun updateQqPlatformCommandSettings(
        sessionId: String,
        expectedInstallation: ToolInstallationIdentity,
        expectedRevision: Long,
        settings: QqPlatformCommandSettings,
    ): PlatformUiActionResult = PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
    suspend fun updateQqAutoLoginSettings(
        sessionId: String,
        expectedInstallation: ToolInstallationIdentity,
        expectedRevision: Long,
        enabled: Boolean,
    ): PlatformUiActionResult = PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
    suspend fun saveModelService(service: ModelServiceDraft)
    suspend fun deleteModelService(serviceId: String)
    suspend fun fetchModels(service: ModelServiceDraft): List<String>
    fun probeModel(service: ModelServiceDraft): Flow<ModelProbe>
    suspend fun setModel(role: ModelRole, model: ModelChoice?)
    suspend fun saveCommandNames(names: Map<ChatCommand, String>)
}

data class PluginConfigurationUiState(
    val installation: ToolInstallationIdentity,
    val fields: List<PluginConfigurationField>,
    val toolIds: List<String> = emptyList(),
    val toolNames: Map<String, String> = emptyMap(),
    val supportsUsage: Boolean = false,
)
data class PlatformConversationHostingState(val pausedUntil: Long?, val firstUnansweredAt: Long?, val settings: com.elymbot.android.session.PlatformHostingSettings)

data class ScheduledReadingOption(
    val platformId: String,
    val readGrant: com.elymbot.core.contract.ScheduledTaskToolGrant,
    val writeGrants: List<com.elymbot.core.contract.ScheduledTaskToolGrant>,
)

data class PlatformMonitorOption(
    val installation: ToolInstallationIdentity,
    val channelId: String,
    val accountId: String,
    val sourceScenes: Set<com.elymbot.core.contract.PlatformMessageScene>,
    val targetScenes: Set<com.elymbot.core.contract.PlatformMessageScene>,
    val checkTools: List<String>,
    val actionTools: List<String>,
)

data class PlatformAccountUiState(
    val installation: ToolInstallationIdentity,
    val accountId: String?,
    val runtime: PlatformRuntimeState,
    val capabilities: PlatformCapabilities,
    val policy: PlatformAccountPolicySnapshot?,
    val ownerActorId: String?,
    val editingAccountId: String? = accountId,
    val hostingPausedUntil: Long? = null,
    val automaticOwner: Boolean = false,
    /** Display hint only. It does not indicate a live session or grant authority. */
    val hasPreviousLogin: Boolean = false,
) {
    val supportedAccountTypes: Set<PlatformAccountType> get() = capabilities.accountTypes
}

data class ImagePosition(val x: Float = 0.5f, val y: Float = 0.5f)

data class PersonaCard(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val tags: List<String> = emptyList(),
    val prompt: String = "",
    val favorite: Boolean = false,
    val cover: Uri? = null,
    val coverPosition: ImagePosition = ImagePosition(),
    val avatarPosition: ImagePosition = ImagePosition(),
)

data class ConversationSummary(
    val id: String,
    val personaId: String,
    val title: String,
    val preview: String? = null,
    val running: Boolean = false,
    val unread: Boolean = false,
    val readOnly: Boolean = false,
    val platformChannelId: String? = null,
    val externalConversationId: String? = null,
    val externalConversationKind: ExternalConversationKind? = null,
)

data class Conversation(
    val messages: List<ChatMessage> = emptyList(),
    val generating: Boolean = false,
    val issue: UiIssue? = null,
    val canRetry: Boolean = false,
    val toolProgressActive: Boolean = false,
    val detachedDeliveryReceipts: List<ChatDetachedDeliveryReceipt> = emptyList(),
    val pendingDeliveries: List<ChatPendingDelivery> = emptyList(),
    val readOnly: Boolean = false,
    val platformChannelId: String? = null,
    val externalConversationId: String? = null,
    val externalConversationKind: ExternalConversationKind? = null,
    val canAnswerAskUser: Boolean = false,
    val canPauseTurn: Boolean = false,
    val canResumeTurn: Boolean = false,
    val canSteerTurn: Boolean = false,
    val compacting: Boolean = false,
    val canStopCompaction: Boolean = false,
    val hasOlderMessages: Boolean = false,
    val hasNewerMessages: Boolean = false,
)

enum class ExternalConversationKind { PRIVATE, GROUP }

data class MediaSpaceUiState(
    val directoryName: String? = null,
    val configured: Boolean = false,
    val available: Boolean = false,
)

enum class ChatMediaKind { IMAGE, VOICE, AUDIO, VIDEO, FILE }

sealed interface ChatInputPart {
    data class Text(val text: String) : ChatInputPart
    data class Attachment(val uri: Uri, val kind: ChatMediaKind) : ChatInputPart
}

sealed interface ChatDisplayPart {
    data class Text(val text: String) : ChatDisplayPart
    data class Attachment(
        val uri: Uri?,
        val kind: ChatMediaKind,
        val name: String? = null,
        val tooLarge: Boolean = false,
        /** Retained attachment identity in this message, including unavailable originals. */
        val recordId: String? = null,
    ) : ChatDisplayPart
    data class Unsupported(val kind: String) : ChatDisplayPart
}

data class ChatMessageReference(
    val messageId: String,
    val author: String? = null,
    val text: String? = null,
    val parts: List<ChatDisplayPart> = emptyList(),
)

data class ChatMessage(
    val id: String,
    val text: String = "",
    val assistant: Boolean = false,
    val author: String? = null,
    val image: Uri? = null,
    val status: MessageStatus? = null,
    val localReceipt: Boolean = false,
    val deliveryTargets: List<ChatDeliveryTarget> = emptyList(),
    val scheduledTaskId: String? = null,
    val timestampEpochMillis: Long? = null,
    val statusReceipt: ChatStatusReceipt? = null,
    val toolTrace: ChatToolTrace? = null,
    val parts: List<ChatDisplayPart> = emptyList(),
    val reference: ChatMessageReference? = null,
)

data class ChatToolTrace(
    val title: String,
    val state: ChatToolTraceState,
    val steps: List<ChatToolTraceStep>,
)

enum class ChatToolTraceState { Running, Paused, Succeeded, Failed }

data class ChatToolTraceStep(
    val id: String,
    val toolName: String,
    val state: ChatToolTraceState,
    val argumentsSummary: String? = null,
    val resultSummary: String? = null,
    val artifactRefId: String? = null,
)

data class ChatDeliveryTarget(
    val id: String,
    val kind: String,
    val channelId: String?,
    val conversationId: String?,
    val accountId: String?,
    val status: ChatDeliveryStatus,
    val manual: Boolean = false,
    val retryable: Boolean = false,
    val scene: PlatformMessageScene = PlatformMessageScene.UNSPECIFIED,
)

data class ChatDetachedDeliveryReceipt(
    val id: String,
    val turnSequence: Long,
    val messageId: String,
    val targetKey: String,
    val channelId: String,
    val conversationId: String,
    val accountId: String?,
    val pluginId: String,
    val status: ChatDeliveryStatus,
    val remoteMessageId: String?,
)

data class ChatPendingDelivery(
    val id: String,
    val messageId: String,
    val targetKey: String,
    val kind: String,
    val channelId: String?,
    val conversationId: String?,
    val accountId: String?,
    val status: ChatDeliveryStatus,
    val availableAtEpochMillis: Long,
    val releasesChatMessage: Boolean = false,
    val scene: PlatformMessageScene = PlatformMessageScene.UNSPECIFIED,
    val manual: Boolean = false,
    val retryable: Boolean = false,
    val manualPreview: String? = null,
)

enum class ChatDeliveryStatus { Pending, Sending, Delivered, Failed, Unknown, Cancelled, Stale }

data class ChatCheckpoint(
    val id: String,
    val displayNumber: Int,
    val current: Boolean,
    val retainedMessageCount: Int,
)

enum class MessageStatus { Waiting, Stopped, Interrupted }

enum class UiIssue {
    MainModelMissing, VisionModelMissing, VisionCapabilityUnknown, Authentication, Connection,
    ServiceResponse, ServiceRejected, ServiceProtocol, TimedOut, Busy, OwnedSessions, InvalidInput,
    OutputLimit, ExecutionLimit, NoCheckpointBoundary, ReadOnlyConversation, Failed,
}

class UiServiceException(val issue: UiIssue) : RuntimeException()

enum class ChatCommand(val defaultName: String) {
    Help("help"), Persona("persona"), Checkpoint("checkpoint"), Reset("reset"), Mark("mark"), Status("status"), Compact("compact"),
}

enum class ModelRole { Text, Vision }

enum class AppGuideStatus { Unknown, NeedsSetup, Skipped, Ready }

data class AppGuideState(
    val status: AppGuideStatus,
    val structuredToolCalls: ProbeStatus,
)

data class PluginReleaseReference(
    val pluginId: String,
    val publisherId: String,
    val version: String,
)

data class PluginReleaseOption(
    val reference: PluginReleaseReference,
    val compatible: Boolean,
    val minHostVersionCode: Long? = null,
    val minHostVersionName: String? = null,
    val requiresHostUpdate: Boolean = false,
    val packageSizeBytes: Long? = null,
)

enum class ArtifactTransferPhase { Downloading, Verifying, Installing }

data class ArtifactTransferProgress(
    val phase: ArtifactTransferPhase,
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val resumed: Boolean = false,
) {
    val percentage: Int?
        get() {
            val total = totalBytes?.takeIf { it > 0 } ?: return null
            return ((downloadedBytes.coerceAtLeast(0).toDouble() / total.toDouble()) * 100)
                .toInt()
                .coerceIn(0, 100)
        }
}

enum class PluginTrustConfigurationStatus { NotConfigured, Ready, Invalid }

enum class PluginTrustConfigurationFailure { EmptyKey, KeyTooLarge, InvalidRsaKey, UnsupportedAbi, ReadFailed }

enum class PluginDistributionStatus { NotConfigured, Loading, Ready, DirectoryMissing, NetworkError, InvalidDirectory }

enum class PluginDistributionFailure { Transfer, InvalidMetadata, PrivateStorage, Internal }

enum class PluginRuntimeAvailability { Restoring, Active, Unavailable, Disabled }

data class InstalledPluginSummary(
    val pluginId: String,
    val publisherId: String,
    val version: String,
    val enabled: Boolean,
    val availability: PluginRuntimeAvailability,
    val cleanupPending: Boolean,
    val availableUpdate: PluginReleaseReference? = null,
    val isActivePlatform: Boolean = false,
)

data class PluginManagementState(
    val trustConfigurationStatus: PluginTrustConfigurationStatus,
    val trustConfigurationFailure: PluginTrustConfigurationFailure? = null,
    val restorationComplete: Boolean = false,
    val directoryStatus: PluginDistributionStatus,
    val directoryFailure: PluginDistributionFailure? = null,
    val usingLastGoodDirectory: Boolean = false,
    val releases: List<PluginReleaseOption> = emptyList(),
    val installed: List<InstalledPluginSummary> = emptyList(),
    val transferProgress: Map<PluginReleaseReference, ArtifactTransferProgress> = emptyMap(),
) {
    val availableUpdateCount: Int get() = installed.count { it.availableUpdate != null }
    val hasAvailableUpdates: Boolean get() = availableUpdateCount > 0
}

enum class PluginManagementFailure {
    TrustNotConfigured,
    DirectoryUnavailable,
    ReleaseNotVerified,
    IncompatibleRelease,
    PluginNotInstalled,
    RuntimeUnavailable,
    InstallFailed,
    UninstallCleanupPending,
}

sealed interface PluginManagementActionResult {
    data object Completed : PluginManagementActionResult

    data class Rejected(val reason: PluginManagementFailure) : PluginManagementActionResult
}

enum class AppUpdateUiStatus {
    Checking,
    UpToDate,
    UpdateAvailable,
    MetadataMissing,
    NetworkError,
    InvalidRelease,
    IncompatiblePackage,
    IncompatibleInstallation,
}

enum class AppUpdateUiFailure { Network, ReleaseMetadata, ReleaseAssetDigest, InstalledPackage }

data class AppUpdateCandidate(
    val id: String,
    val versionCode: Long,
    val versionName: String,
)

data class AppUpdateState(
    val status: AppUpdateUiStatus = AppUpdateUiStatus.Checking,
    val installedVersionCode: Long? = null,
    val installedVersionName: String? = null,
    val availableUpdate: AppUpdateCandidate? = null,
    val failure: AppUpdateUiFailure? = null,
    val transferProgress: ArtifactTransferProgress? = null,
)

data class PlatformConnectionsState(
    val authorized: Boolean = false,
    val restorationComplete: Boolean = false,
    val connections: List<PlatformConnectionState> = emptyList(),
)

data class PlatformConnectionState(
    val pluginId: String,
    val enabled: Boolean,
    val availability: PlatformAvailability,
    val runtime: PlatformRuntimeState? = null,
    val ownerBinding: QqOwnerBinding? = null,
    val verificationRequired: Boolean = false,
)

enum class PlatformAvailability { NotInstalled, Disabled, Restoring, Active, Unavailable }

data class QqOwnerBinding(
    val accountId: String,
    val userId: String,
    val activeInstallation: Boolean,
)

data class QqPlatformSettingsUiState(
    val available: Boolean = false,
    val snapshot: QqPlatformSettingsSnapshot? = null,
    val ownerBinding: QqOwnerBinding? = null,
    val commandSettings: QqPlatformCommandSettingsUiState? = null,
    val autoLoginSettings: QqPlatformAutoLoginSettingsUiState? = null,
)

data class QqPlatformCommandSettingsUiState(
    val installationIdentity: ToolInstallationIdentity,
    val snapshot: QqPlatformCommandSettingsSnapshot,
)

data class QqPlatformAutoLoginSettingsUiState(
    val installationIdentity: ToolInstallationIdentity,
    val snapshot: QqAutoLoginSettingsSnapshot,
)

enum class PlatformUiFailure {
    UnauthorizedSession,
    PluginUnavailable,
    RuntimeFailure,
    LoginFailed,
    InvalidBinding,
    SettingsUnavailable,
    SettingsConflict,
}

sealed interface PlatformUiActionResult {
    data object Completed : PlatformUiActionResult

    data class Rejected(
        val reason: PlatformUiFailure,
        val loginReason: Reason? = null,
        val retryAfterSeconds: Long? = null,
    ) : PlatformUiActionResult
}

enum class PlatformBatchAction { Start, Stop }

enum class PlatformBatchSkipReason { NoSelection, NotSelected, PlatformUnavailable }

sealed interface PlatformBatchActionOutcome {
    data class Succeeded(val pluginId: String) : PlatformBatchActionOutcome
    data class Failed(val pluginId: String?, val reason: PlatformUiFailure) : PlatformBatchActionOutcome
    data class Skipped(val pluginId: String?, val reason: PlatformBatchSkipReason) : PlatformBatchActionOutcome
}

data class PlatformBatchActionResult(
    val action: PlatformBatchAction,
    val outcomes: List<PlatformBatchActionOutcome>,
)

sealed interface QqPlatformSettingsUiResult {
    data class Saved(val snapshot: QqPlatformSettingsSnapshot) : QqPlatformSettingsUiResult

    data class Conflict(val current: QqPlatformSettingsSnapshot) : QqPlatformSettingsUiResult

    data class Rejected(
        val reason: PlatformUiFailure,
        val rejection: QqPlatformSettingsRejection? = null,
    ) : QqPlatformSettingsUiResult
}

data class AppUpdateInstallTicket(
    val id: String,
    val intent: Intent,
    val versionCode: Long,
    val versionName: String,
)

enum class AppUpdateInstallFailure { OfferExpired, InstallerUnavailable, DownloadFailed }

sealed interface AppUpdateInstallResult {
    data class Ready(val ticket: AppUpdateInstallTicket) : AppUpdateInstallResult

    data object InstallerPermissionRequired : AppUpdateInstallResult

    data class Rejected(val reason: AppUpdateInstallFailure) : AppUpdateInstallResult
}

data class ModelChoice(val serviceId: String, val modelId: String)

data class ModelConfiguration(
    val services: List<ModelServiceItem> = emptyList(),
    val text: ModelChoice? = null,
    val vision: ModelChoice? = null,
    val contextBudget: ContextBudget? = null,
)

data class ModelServiceItem(
    val id: String,
    val provider: String,
    val name: String,
    val baseUrl: String,
    val modelId: String,
    val hasKey: Boolean,
    val catalog: List<String> = emptyList(),
)

data class ModelServiceDraft(
    val id: String? = null,
    val provider: String = "",
    val name: String = "",
    val baseUrl: String = "",
    val apiKey: String = "",
    val modelId: String = "",
    val catalog: List<String> = emptyList(),
) {
    override fun toString(): String = "ModelServiceDraft(id=$id, provider=$provider, modelId=$modelId)"
}

enum class ProbeStatus { Waiting, Supported, Unsupported, Unknown }

enum class ProbeTarget { Availability, StructuredToolCalls, Vision }

data class ProbeFailure(val issue: UiIssue, val httpStatusCode: Int? = null)

data class ModelProbe(
    val availability: ProbeStatus = ProbeStatus.Waiting,
    val structuredToolCalls: ProbeStatus = ProbeStatus.Waiting,
    val vision: ProbeStatus = ProbeStatus.Waiting,
    val issue: UiIssue? = null,
    val failuresByTarget: Map<ProbeTarget, ProbeFailure> = emptyMap(),
)
