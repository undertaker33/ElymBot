package com.elymbot.android.data

import android.content.Context
import androidx.room.withTransaction
import com.elymbot.android.diagnostics.CacheCleanupOwner
import com.elymbot.android.diagnostics.CacheCleanupResult
import com.elymbot.android.diagnostics.CacheOwnerUsage
import com.elymbot.android.diagnostics.DiagnosticComponent
import com.elymbot.android.diagnostics.DiagnosticEventCode
import com.elymbot.android.diagnostics.DiagnosticSeverity
import com.elymbot.android.diagnostics.RuntimeDiagnosticLogStores
import com.elymbot.core.contract.ScheduledTaskRunOrigin
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AgentContinuationSuspension
import com.elymbot.core.contract.ToolResultReferences
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ElymBotDataRepository internal constructor(
    context: Context,
    val database: ElymBotDatabase = ElymBotDatabase.open(context.applicationContext),
    val assets: PrivateAssetStore = PrivateAssetStore(context.applicationContext),
    val credentials: CredentialVault = CredentialVault(database.credentialDao()),
    private val now: () -> Long = System::currentTimeMillis,
    private val beforeInitialize: suspend () -> Unit = {},
    internal val historyStore: JsonlSessionHistoryStore = JsonlSessionHistoryStore(
        File(context.applicationContext.cacheDir, "session-history-${UUID.randomUUID()}"),
    ),
    private val afterHistoryProjectionPersisted: suspend () -> Unit = {},
    private val afterHistoryProjectionReserved: suspend () -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val initializationMutex = Mutex()
    private val historyProjectionLocks = ConcurrentHashMap<String, Mutex>()
    internal val continuationStore = RoomSessionContinuationStore(database)
    internal val toolResultFileStore = ToolResultFileStore(
        rootDirectory = context.applicationContext.filesDir,
        sessionExists = { database.conversationDao().get(it) != null },
        sessionSuspended = { continuationStore.summary(it) != null },
        trustedDataDirectory = context.applicationContext.applicationInfo.dataDir?.let(::File),
    )
    internal val materialArchive: SessionMaterialArchive by lazy {
        SessionMaterialArchive(appContext, historyStore, assets, toolResultFileStore, database)
    }
    @Volatile private var initialized = false

    suspend fun initialize() {
        if (initialized) return
        initializationMutex.withLock {
            if (initialized) return
            beforeInitialize()
            reconcileCheckpointProjection()
            val sessionsWithPendingRestore = database.conversationDao().getAllDedicated()
                .plusNotNull(database.conversationDao().getMain())
                .filter { it.historyRestoreCheckpointId != null }
            for (session in sessionsWithPendingRestore) {
                completePendingCheckpointRestore(session.id, requireNotNull(session.historyRestoreCheckpointId))
            }
            database.withTransaction {
                database.replyDeliveryDao().recoverSendingAsUnknown(now())
                val personas = database.personaDao()
                val availablePersonas = personas.getAll()
                val activePersona = availablePersonas.firstOrNull()
                val conversations = database.conversationDao()
                var main = conversations.getMain()
                if (main == null && activePersona != null) {
                    val sessionId = MAIN_SESSION_ID
                    val checkpointId = emptyCheckpointId(sessionId)
                    val timestamp = now()
                    main = ConversationEntity(
                        id = sessionId,
                        kind = SESSION_KIND_MAIN,
                        personaId = activePersona.id,
                        title = null,
                        mainKey = MAIN_KEY,
                        currentCheckpointId = checkpointId,
                        nextTurnSequence = 1,
                        unread = false,
                        createdAt = timestamp,
                        lastActivityAt = timestamp,
                    )
                    conversations.insert(main)
                    ensureInitialCheckpoint(main)
                } else if (main != null) {
                    if (activePersona != null && personas.get(main.personaId) == null) {
                        conversations.setActivePersona(activePersona.id)
                        main = main.copy(personaId = activePersona.id)
                    }
                    ensureInitialCheckpoint(main)
                }

                val dedicated = conversations.getAllDedicated()
                dedicated.forEach { session -> ensureInitialCheckpoint(session) }

                val names = database.commandNameDao()
                val currentNames = names.getAll().associateBy { it.behaviorId }
                val defaults = defaultCommandNames().filterNot { it.behaviorId in currentNames }
                if (defaults.isNotEmpty()) names.upsertAll(defaults)

                val turns = database.turnDao()
                val continuationDao = database.sessionContinuationDao()
                val resumable = mutableSetOf<AgentExecutionKey>()
                for (slot in continuationDao.summaries()) {
                    val key = AgentExecutionKey(slot.sessionId, slot.executionId, slot.attemptId, slot.turnSequence)
                    val turn = turns.get(slot.sessionId, slot.turnSequence)
                    val valid = turn?.status == "RUNNING" && turn.executionId == key.executionId &&
                        turn.attemptId == key.attemptId &&
                        slot.suspension in setOf(
                            AgentContinuationSuspension.PAUSED.name,
                            AgentContinuationSuspension.WAITING_FOR_ANSWER.name,
                            AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING.name,
                        ) && try {
                        continuationStore.read(key) != null
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                    if (valid) {
                        resumable += key
                    } else {
                        continuationDao.remove(key.sessionId, key.executionId, key.attemptId, key.turnSequence, slot.checkpointId)
                    }
                }
                turns.running().forEach { turn ->
                    if (AgentExecutionKey(turn.sessionId, turn.executionId, turn.attemptId, turn.sequence) in resumable) {
                        return@forEach
                    }
                    database.replyDeliveryDao().cancelPendingForAttempt(
                        sessionId = turn.sessionId,
                        executionId = turn.executionId,
                        attemptId = turn.attemptId,
                        now = now(),
                    )
                    turns.update(
                        turn.copy(
                            status = TURN_STATUS_INTERRUPTED,
                            finishedAt = now(),
                            failureKind = "STREAM_INTERRUPTED",
                            retryable = true,
                        ),
                    )
                }

                dedicated.plusNotNull(conversations.getMain()).forEach { session ->
                    val latest = turns.latest(session.id)
                    val historySequence = historyStore.highestTurnSequence(session.id)
                    val nextSequence = maxOf(latest?.sequence ?: 0L, historySequence ?: 0L) + 1
                    val current = conversations.get(session.id) ?: return@forEach
                    if (current.nextTurnSequence < nextSequence) {
                        conversations.update(current.copy(nextTurnSequence = nextSequence))
                    }
                }
            }
            try {
                toolResultFileStore.reclaimPendingRollbacks()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                when (failure) {
                    is IOException, is DirectoryIteratorException, is SecurityException -> recordToolResultCleanupFailure()
                    else -> throw failure
                }
            }
            reconcileCheckpointProjection()
            reconcileRetiredReplyHistory()
            reconcileHistoryProjectionOutbox()
            reconcileDeliveredHistoryMessages()
            reconcileHistoryTurnStates()
            cleanupUnreferencedAssets()
            initialized = true
        }
    }

    /** Rollback markers remain on disk for a later retry when startup cleanup fails. */
    private suspend fun recordToolResultCleanupFailure() = withContext(Dispatchers.IO) {
        try {
            RuntimeDiagnosticLogStores.forCacheDirectory(appContext.cacheDir).record(
                DiagnosticSeverity.WARNING,
                DiagnosticComponent.STORAGE,
                DiagnosticEventCode.STORAGE_FAILURE,
            )
        } catch (_: IOException) {
            // Diagnostics must not prevent startup when storage is unavailable.
        } catch (_: SecurityException) {
            // Diagnostics may be unavailable for the same reason as the result store.
        }
        Unit
    }

    internal suspend fun ensureSessionHistoryReady(sessionId: String): Set<String> {
        initialize()
        reconcileCheckpointProjection(sessionId)
        val removedPaths = completePendingCheckpointRestore(sessionId)
        reconcileHistoryProjectionOutbox(sessionId)
        reconcileDeliveredHistoryMessages(sessionId)
        reconcileHistoryTurnStates(sessionId)
        return removedPaths
    }

    internal suspend fun completeCheckpointRestoreIntent(sessionId: String, checkpointId: String): Set<String> =
        withContext(NonCancellable) {
            val current = database.conversationDao().get(sessionId)
                ?.takeIf { it.historyRestoreCheckpointId == checkpointId } ?: return@withContext emptySet()
            val (checkpoint, removed) = withHistoryProjectionLock(sessionId) {
                val excluded = database.replyDeliveryDao().retiredManualMessageIds(sessionId).toSet()
                historyStore.restoreCheckpoint(sessionId, checkpointId, excluded)
            }
            val retainedReferences = historyStore.messages(sessionId).asSequence()
                .flatMap { TOOL_RESULT_REFERENCE.findAll(it.text) }
                .map { it.value }
                .toSet()
            toolResultFileStore.reclaimAfterRestore(sessionId, checkpoint.boundaryTurnSequence, retainedReferences)
            database.withTransaction {
                val latest = database.conversationDao().get(current.id) ?: return@withTransaction
                if (latest.historyRestoreCheckpointId == checkpointId) {
                    database.conversationDao().update(latest.copy(historyRestoreCheckpointId = null))
                }
            }
            removed.flatMap { message -> message.attachments.map(SessionHistoryAttachment::privatePath) }.toSet()
        }

    private suspend fun completePendingCheckpointRestore(sessionId: String): Set<String> {
        val checkpointId = database.conversationDao().get(sessionId)?.historyRestoreCheckpointId
            ?: return emptySet()
        return completePendingCheckpointRestore(sessionId, checkpointId)
    }

    private suspend fun completePendingCheckpointRestore(sessionId: String, checkpointId: String): Set<String> =
        completeCheckpointRestoreIntent(sessionId, checkpointId)

    internal suspend fun reconcileHistoryProjectionOutbox(sessionId: String? = null) {
        val sessionIds = if (sessionId != null) {
            listOf(sessionId)
        } else {
            database.conversationDao().getAllDedicated().map(ConversationEntity::id) +
                listOfNotNull(database.conversationDao().getMain()?.id)
        }
        for (currentSessionId in sessionIds.distinct().sorted()) {
            withHistoryProjectionLock(currentSessionId) {
                reconcileHistoryProjectionOutboxLocked(currentSessionId)
            }
        }
    }

    private suspend fun reconcileHistoryProjectionOutboxLocked(sessionId: String) {
        val retiredOutbox = database.messageDao().retiredHistoryProjectionOutbox()
            .filter { it.message.sessionId == sessionId }
        for (item in retiredOutbox) {
            database.withTransaction {
                val current = database.messageDao().get(item.message.id)
                val turn = database.turnDao().get(item.message.sessionId, item.message.turnSequence)
                if (current != null && turn?.status == TURN_STATUS_RETIRED) {
                    database.messageDao().completeHistoryProjectionOutbox(current.id)
                    database.attachmentDao().deleteForMessage(current.id)
                }
            }
        }

        val outbox = database.messageDao().pendingHistoryProjectionOutbox()
            .filter { it.message.sessionId == sessionId }
        for (item in outbox) {
            val message = item.message
            val turn = database.turnDao().get(message.sessionId, message.turnSequence) ?: continue
            if (turn.status == TURN_STATUS_RETIRED) continue
            val controlIntent = database.sessionControlIntentDao().get(message.id)
            val takeoverSource = if (controlIntent?.action == "OWNER_RESUME") {
                database.platformRouteDao().inboundById(controlIntent.controlId)
            } else null
            val acceptedControl = controlIntent?.takeIf {
                it.status == SESSION_CONTROL_STATUS_ACCEPTED &&
                    (it.action in setOf(SESSION_CONTROL_ACTION_ANSWER, SESSION_CONTROL_ACTION_STEER) ||
                        (it.action == "OWNER_RESUME" && takeoverSource != null &&
                            takeoverSource.sessionId == it.sessionId && takeoverSource.status == "CONTROLLED" &&
                            takeoverSource.channelId == it.principalChannelId &&
                            takeoverSource.conversationId == it.principalConversationId &&
                            takeoverSource.accountId == it.principalAccountId &&
                            takeoverSource.actorId == it.principalActorId)) &&
                    it.sessionId == message.sessionId &&
                    it.turnSequence == message.turnSequence &&
                    it.executionId == turn.executionId &&
                    it.attemptId == turn.attemptId &&
                    it.messageText == message.text
            }
            if (controlIntent != null && acceptedControl == null) {
                database.withTransaction {
                    if (controlIntent.status == SESSION_CONTROL_STATUS_ACCEPTED) {
                        database.sessionControlIntentDao().markAcceptedUnknown(
                            controlIntent.controlId,
                            "PROJECTION_IDENTITY_MISMATCH",
                            System.currentTimeMillis(),
                        )
                    }
                    val current = database.messageDao().get(message.id)
                    if (current != null && current.category in setOf(
                            MESSAGE_CATEGORY_OUTBOX,
                            MESSAGE_CATEGORY_PROJECTION_OUTBOX,
                        )
                    ) {
                        database.messageDao().completeHistoryProjectionOutbox(message.id)
                        database.attachmentDao().deleteForMessage(message.id)
                    }
                }
                continue
            }
            val createdAt = acceptedControl?.createdAtEpochMillis ?: projectedInputTime(message, turn)
            val visibilityScopeId = if (message.role == MESSAGE_ROLE_USER && acceptedControl == null) {
                database.platformRouteDao().getTriggeredInboundForTurn(message.sessionId, message.turnSequence)?.visibilityScopeId
            } else null
            val projectionLeases = item.attachments.map { attachment ->
                assets.retainReferenceLease(attachment.privatePath)
            }
            try {
                val projection = SessionHistoryMessage(
                    id = message.id,
                    sessionId = message.sessionId,
                    turnSequence = message.turnSequence,
                    messageIndex = message.messageIndex,
                    role = message.role,
                    text = message.text,
                    normalizedMessageJson = message.normalizedMessageJson,
                    category = when {
                        acceptedControl != null -> MESSAGE_CATEGORY_HISTORY
                        message.scheduledTaskId != null -> MESSAGE_CATEGORY_SCHEDULED_TASK
                        message.category == MESSAGE_CATEGORY_PROJECTION_OUTBOX -> MESSAGE_CATEGORY_FEEDBACK
                        else -> MESSAGE_CATEGORY_HISTORY
                    },
                    createdAtEpochMillis = createdAt,
                    status = message.status,
                    author = message.author,
                    scheduledTaskId = message.scheduledTaskId,
                    visibilityScopeId = visibilityScopeId,
                    attachments = item.attachments.map { attachment ->
                        SessionHistoryAttachment(
                            id = attachment.id,
                            privatePath = attachment.privatePath,
                            mediaType = attachment.mediaType,
                            byteSize = attachment.byteSize,
                        )
                    },
                )
                val existing = historyStore.message(message.sessionId, message.id)
                if (existing != null) {
                    check(existing.copy(createdAtEpochMillis = projection.createdAtEpochMillis) == projection) {
                        "Room and JSONL disagree about a projected message payload."
                    }
                }
                withContext(NonCancellable) {
                    if (existing == null) {
                        historyStore.appendMessage(projection)
                    }
                    afterHistoryProjectionPersisted()
                    database.withTransaction {
                        val current = database.messageDao().get(message.id)
                        val currentTurn = database.turnDao().get(message.sessionId, message.turnSequence)
                        if (current != null && currentTurn?.status != TURN_STATUS_RETIRED &&
                            current.category in setOf(MESSAGE_CATEGORY_OUTBOX, MESSAGE_CATEGORY_PROJECTION_OUTBOX)
                        ) {
                            database.messageDao().completeHistoryProjectionOutbox(message.id)
                            database.attachmentDao().deleteForMessage(message.id)
                        }
                    }
                }
            } finally {
                projectionLeases.forEach(AssetReferenceLease::close)
            }
        }
    }

    internal suspend fun appendHistoryMessage(message: SessionHistoryMessage): SessionHistoryMessage {
        initialize()
        return withHistoryProjectionLock(message.sessionId) {
            appendHistoryMessageLocked(message)
        }
    }

    private suspend fun appendHistoryMessageLocked(message: SessionHistoryMessage): SessionHistoryMessage {
        val existingHistory = historyStore.message(message.sessionId, message.id)
        if (existingHistory != null) {
            ensurePositionAnchor(existingHistory)
            val stable = message.copy(
                messageIndex = existingHistory.messageIndex,
                createdAtEpochMillis = existingHistory.createdAtEpochMillis,
            )
            historyStore.appendMessage(stable)
            return stable
        }

        val projectionLeases = message.attachments.map { attachment ->
            assets.retainReferenceLease(attachment.privatePath)
        }
        try {
            val projection = database.withTransaction {
                val current = database.messageDao().get(message.id)
                if (current != null) {
                    require(current.sessionId == message.sessionId && current.turnSequence == message.turnSequence) {
                        "History message identity belongs to a different Room position."
                    }
                    check(current.category in setOf(MESSAGE_CATEGORY_OUTBOX, MESSAGE_CATEGORY_PROJECTION_OUTBOX) &&
                        current.role == message.role && current.text == message.text && current.status == message.status &&
                        current.author == message.author && current.scheduledTaskId == message.scheduledTaskId
                    ) { "Room and JSONL disagree about a projected message payload." }
                    current
                } else {
                    val turn = database.turnDao().get(message.sessionId, message.turnSequence)
                        ?: error("History message turn is unavailable.")
                    check(turn.status != TURN_STATUS_RETIRED) { "Cannot append history to a retired turn." }
                    val row = MessageEntity(
                        id = message.id,
                        sessionId = message.sessionId,
                        turnSequence = message.turnSequence,
                        messageIndex = database.messageDao().nextIndex(message.sessionId, message.turnSequence),
                        role = message.role,
                        text = message.text,
                        category = MESSAGE_CATEGORY_PROJECTION_OUTBOX,
                        status = message.status,
                        author = message.author,
                        scheduledTaskId = message.scheduledTaskId,
                    )
                    database.messageDao().insert(row)
                    if (message.attachments.isNotEmpty()) {
                        database.attachmentDao().insertAll(
                            message.attachments.map { attachment ->
                                AttachmentEntity(
                                    id = attachment.id,
                                    messageId = row.id,
                                    privatePath = attachment.privatePath,
                                    mediaType = attachment.mediaType,
                                    byteSize = attachment.byteSize,
                                )
                            },
                        )
                    }
                    row
                }
            }
            val stable = message.copy(messageIndex = projection.messageIndex)
            withContext(NonCancellable) {
                afterHistoryProjectionReserved()
                historyStore.appendMessage(stable)
                afterHistoryProjectionPersisted()
                database.withTransaction {
                    val current = database.messageDao().get(message.id)
                    val turn = database.turnDao().get(message.sessionId, message.turnSequence)
                    if (current?.category == MESSAGE_CATEGORY_PROJECTION_OUTBOX && turn?.status != TURN_STATUS_RETIRED) {
                        database.messageDao().completeHistoryProjectionOutbox(message.id)
                        database.attachmentDao().deleteForMessage(message.id)
                    }
                }
            }
            return stable
        } finally {
            projectionLeases.forEach(AssetReferenceLease::close)
        }
    }

    internal suspend fun projectDeliveredHistoryMessage(sessionId: String, messageId: String): Boolean {
        return withHistoryProjectionLock(sessionId) {
            projectDeliveredHistoryMessageLocked(sessionId, messageId)
        }
    }

    internal suspend fun projectDeliveredHistoryMessageWithNotification(
        sessionId: String,
        messageId: String,
        onNewProjection: suspend (NewlyProjectedDeliveredHistoryMessage) -> Unit,
    ): Boolean {
        return withHistoryProjectionLock(sessionId) {
            projectDeliveredHistoryMessageLocked(sessionId, messageId, onNewProjection)
        }
    }

    private suspend fun projectDeliveredHistoryMessageLocked(
        sessionId: String,
        messageId: String,
        onNewProjection: (suspend (NewlyProjectedDeliveredHistoryMessage) -> Unit)? = null,
    ): Boolean {
        val delivered = database.replyDeliveryDao()
            .deliveredHistoryVisibilityMessage(sessionId, messageId) ?: return false
        val scheduledRun = if (onNewProjection != null) {
            database.scheduledTaskRunInboxDao().getForTurn(delivered.sessionId, delivered.turnSequence)
        } else {
            null
        }
        val platformTurnRoute = if (onNewProjection != null) {
            database.platformRouteDao().getTurnRoute(delivered.sessionId, delivered.turnSequence)
        } else {
            null
        }
        val isScheduledResult = scheduledRun?.origin == ScheduledTaskRunOrigin.SCHEDULED.name
        val publicScope = database.platformRouteDao().getTriggeredInboundForTurn(delivered.sessionId, delivered.turnSequence)
            ?.takeIf { inbound ->
                database.replyDeliveryDao().forMessage(delivered.messageId).any { delivery ->
                    delivery.status == "DELIVERED" && delivery.targetKind == "PLATFORM" &&
                        delivery.pluginId == inbound.pluginId && delivery.installationInstanceId == inbound.installationInstanceId &&
                        delivery.channelId == inbound.channelId && delivery.accountId == inbound.accountId &&
                        delivery.conversationId == inbound.targetConversationId
                }
            }?.visibilityScopeId
        // Reply attachments retain the original segment index in their IDs. Preserve
        // those IDs when projecting so mixed replies can be reconstructed in order.
        val attachments = database.replyDeliveryDao().replyAttachments(delivered.messageId)
            .sortedBy { it.id.substringAfterLast(':').toIntOrNull() ?: Int.MAX_VALUE }
            .map { SessionHistoryAttachment(it.id, it.privatePath, it.mediaType, it.byteSize) }
        val projected = SessionHistoryMessage(
            id = delivered.messageId,
            sessionId = delivered.sessionId,
            turnSequence = delivered.turnSequence,
            messageIndex = delivered.messageIndex,
            role = MESSAGE_ROLE_ASSISTANT,
            text = delivered.text,
            category = MESSAGE_CATEGORY_HISTORY,
            createdAtEpochMillis = delivered.acceptedAtEpochMillis,
            status = TURN_STATUS_COMPLETED,
            author = delivered.author,
            historyVisible = true,
            displayedAtEpochMillis = delivered.deliveredAtEpochMillis,
            visibilityScopeId = publicScope,
            attachments = attachments,
            normalizedMessageJson = delivered.normalizedMessageJson,
        )
        val current = historyStore.message(sessionId, messageId)
        withContext(NonCancellable) {
            if (current == null) {
                historyStore.appendMessage(projected)
            } else {
                val displayedAt = current.displayedAtEpochMillis?.let { minOf(it, delivered.deliveredAtEpochMillis) }
                    ?: delivered.deliveredAtEpochMillis
                if (!current.historyVisible || current.status != TURN_STATUS_COMPLETED ||
                    current.displayedAtEpochMillis != displayedAt
                ) {
                    historyStore.updateMessage(
                        current.copy(
                            historyVisible = true,
                            status = TURN_STATUS_COMPLETED,
                            displayedAtEpochMillis = displayedAt,
                        ),
                    )
                }
            }
            val newlyProjected = database.withTransaction {
                database.messageDao().markReplyHistoryProjected(messageId) == 1
            }
            if (newlyProjected && onNewProjection != null) {
                try {
                    onNewProjection(
                        NewlyProjectedDeliveredHistoryMessage(
                            sessionId = delivered.sessionId,
                            messageId = delivered.messageId,
                            isScheduledResult = isScheduledResult,
                            text = delivered.text,
                            author = delivered.author,
                            deliveredAtEpochMillis = delivered.deliveredAtEpochMillis,
                            scheduledTaskName = scheduledRun?.title?.takeIf(String::isNotBlank),
                            platformTurnRoute = platformTurnRoute,
                        ),
                    )
                } catch (_: Exception) {
                    // The durable delivery projection remains valid if an observer is unavailable.
                }
            }
        }
        return true
    }

    internal suspend fun reconcileDeliveredHistoryMessages(sessionId: String? = null) {
        val sessionIds = if (sessionId != null) {
            listOf(sessionId)
        } else {
            database.conversationDao().getAllDedicated().map(ConversationEntity::id) +
                listOfNotNull(database.conversationDao().getMain()?.id)
        }
        for (currentSessionId in sessionIds.distinct().sorted()) {
            withHistoryProjectionLock(currentSessionId) {
                val messages = database.replyDeliveryDao()
                    .deliveredHistoryVisibilityMessagesForSession(currentSessionId)
                for (message in messages) {
                    projectDeliveredHistoryMessageLocked(message.sessionId, message.messageId)
                }
            }
        }
    }

    private suspend fun projectedInputTime(message: MessageEntity, turn: TurnEntity): Long {
        val platformSources = database.platformRouteDao().triggeredTurnSources(message.sessionId, message.turnSequence)
        val platformSource = platformSources.firstOrNull { source ->
            message.id == stableHistoryMessageId("platform-inbound:${source.inboxId}")
        }
        if (platformSource != null) return platformSource.receivedAtEpochMillis

        val scheduled = database.scheduledTaskRunInboxDao().getForTurn(message.sessionId, message.turnSequence)
        if (scheduled != null && message.id == stableHistoryMessageId("scheduled:${scheduled.runId}")) {
            return scheduled.triggeredAtEpochMillis
        }
        return turn.startedAt
    }

    private suspend fun ensurePositionAnchor(message: SessionHistoryMessage) {
        database.withTransaction {
            val current = database.messageDao().get(message.id)
            if (current != null) {
                require(current.sessionId == message.sessionId && current.turnSequence == message.turnSequence &&
                    current.messageIndex == message.messageIndex
                ) { "Room and JSONL disagree about a history message position." }
                return@withTransaction
            }
            val collision = database.messageDao().atPosition(
                message.sessionId,
                message.turnSequence,
                message.messageIndex,
            )
            check(collision == null) { "Room and JSONL contain different messages at one history position." }
            val turn = database.turnDao().get(message.sessionId, message.turnSequence)
                ?: error("History message turn is unavailable.")
            if (turn.status == TURN_STATUS_RETIRED) return@withTransaction
            database.messageDao().insert(
                MessageEntity(
                    id = message.id,
                    sessionId = message.sessionId,
                    turnSequence = message.turnSequence,
                    messageIndex = message.messageIndex,
                    role = "ANCHOR",
                    text = "",
                    category = MESSAGE_CATEGORY_POSITION_ANCHOR,
                    status = null,
                    author = null,
                ),
            )
        }
    }

    private fun stableHistoryMessageId(value: String): String =
        UUID.nameUUIDFromBytes("elymbot-history:$value".toByteArray(Charsets.UTF_8)).toString()

    internal suspend fun reconcileRetiredReplyHistory(sessionId: String? = null) {
        val sessions = if (sessionId != null) {
            listOf(sessionId)
        } else {
            database.conversationDao().getAllDedicated().map(ConversationEntity::id) +
                listOfNotNull(database.conversationDao().getMain()?.id)
        }
        for (currentSessionId in sessions) {
            for (retired in database.retiredReplyDao().executionsForSession(currentSessionId)) {
                val current = database.turnDao().get(retired.sessionId, retired.turnSequence) ?: continue
                if (current.status == TURN_STATUS_RETIRED ||
                    (current.executionId == retired.executionId && current.attemptId == retired.attemptId)
                ) continue
                val staleReplies = historyStore.messages(currentSessionId)
                    .filter { it.turnSequence == retired.turnSequence && it.role == MESSAGE_ROLE_ASSISTANT }
                    .filter { it.createdAtEpochMillis < current.startedAt }
                    .filterNot { database.replyDeliveryDao().hasDeliveredTranscriptReply(it.id) }
                    .map(SessionHistoryMessage::id)
                    .toSet()
                historyStore.removeMessages(currentSessionId, staleReplies)
            }
        }
    }

    internal suspend fun reconcileCheckpointProjection(sessionId: String? = null) {
        val sessions = database.conversationDao().getAllDedicated()
            .plusNotNull(database.conversationDao().getMain())
            .filter { sessionId == null || it.id == sessionId }
        for (session in sessions) {
            val roomPoints = database.checkpointDao().getForSession(session.id)
            val historyPoints = historyStore.checkpoints(session.id)
            if (roomPoints.isEmpty() && historyPoints.isNotEmpty()) {
                database.withTransaction {
                    if (database.checkpointDao().getForSession(session.id).isEmpty()) {
                        historyPoints.forEach { point ->
                            database.checkpointDao().insert(
                                CheckpointEntity(
                                    id = point.id,
                                    sessionId = point.sessionId,
                                    displayNumber = point.displayNumber,
                                    boundaryTurnSequence = point.boundaryTurnSequence,
                                    creationOrder = point.creationOrder,
                                    createdAt = point.createdAtEpochMillis,
                                ),
                            )
                        }
                    }
                }
            }
            val currentPoints = database.checkpointDao().getForSession(session.id)
            currentPoints.forEach { point ->
                historyStore.appendCheckpoint(
                    SessionHistoryCheckpoint(
                        id = point.id,
                        sessionId = point.sessionId,
                        displayNumber = point.displayNumber,
                        boundaryTurnSequence = point.boundaryTurnSequence,
                        creationOrder = point.creationOrder,
                        createdAtEpochMillis = point.createdAt,
                    ),
                )
            }
        }
    }

    private suspend fun reconcileHistoryTurnStates(sessionId: String? = null) {
        database.turnDao().getAll().asSequence()
            .filter { sessionId == null || it.sessionId == sessionId }
            .forEach { turn ->
                historyStore.appendTurnState(
                    sessionId = turn.sessionId,
                    turnSequence = turn.sequence,
                    status = turn.status,
                    successfulSilence = turn.successfulSilence,
                )
            }
    }

    suspend fun cleanupUnreferencedAssets() {
        val snapshot = assetReferenceSnapshot() ?: return
        assets.removeUnreferenced(
            referencedPaths = snapshot.referencedPaths,
            expectedGeneration = snapshot.generation,
        )
    }

    suspend fun cleanupUnreferencedAssets(candidates: Collection<String>) {
        val candidatePaths = candidates.toSet()
        if (candidatePaths.isEmpty()) return
        val snapshot = assetReferenceSnapshot() ?: return
        assets.removeUnreferenced(
            referencedPaths = snapshot.referencedPaths,
            candidatePaths = candidatePaths,
            expectedGeneration = snapshot.generation,
        )
    }

    internal fun assetCacheCleanupOwner(): CacheCleanupOwner = object : CacheCleanupOwner {
        override val cleanupOwnerId: String = PrivateAssetStore.CACHE_OWNER_ID

        override suspend fun inspect(protectedResourceIds: Set<String>): CacheOwnerUsage? {
            val snapshot = assetReferenceSnapshot() ?: return null
            return assets.inspectUnreferenced(
                referencedPaths = snapshot.referencedPaths,
                expectedGeneration = snapshot.generation,
                protectedResourceIds = protectedResourceIds,
            )
        }

        override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult {
            val snapshot = assetReferenceSnapshot()
                ?: throw IOException("Private media references are unavailable")
            return assets.removeUnreferenced(
                referencedPaths = snapshot.referencedPaths,
                expectedGeneration = snapshot.generation,
                protectedResourceIds = protectedResourceIds,
            )
        }
    }

    private suspend fun assetReferenceSnapshot(): AssetReferenceSnapshot? {
        val generation = assets.beginCleanupSnapshot()
        val historyPaths = try {
            historyStore.allAttachmentPaths()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        val roomAttachmentPaths = database.attachmentDao().referencedPaths()
        val inboundMediaPaths = database.platformRouteDao().referencedInboundMediaPaths()
        val coverPaths = database.personaDao().getAll().mapNotNull { it.coverPath }
        return AssetReferenceSnapshot(
            referencedPaths = (roomAttachmentPaths + inboundMediaPaths + coverPaths + historyPaths).toSet(),
            generation = generation,
        )
    }

    private data class AssetReferenceSnapshot(
        val referencedPaths: Set<String>,
        val generation: Long,
    )

    private suspend fun ensureInitialCheckpoint(session: ConversationEntity) {
        val roomPoints = database.checkpointDao().getForSession(session.id)
        val historyPoints = if (roomPoints.isEmpty()) historyStore.checkpoints(session.id) else emptyList()
        if (roomPoints.isEmpty() && historyPoints.isNotEmpty()) {
            historyPoints.forEach { point ->
                database.checkpointDao().insert(
                    CheckpointEntity(
                        id = point.id,
                        sessionId = point.sessionId,
                        displayNumber = point.displayNumber,
                        boundaryTurnSequence = point.boundaryTurnSequence,
                        creationOrder = point.creationOrder,
                        createdAt = point.createdAtEpochMillis,
                    ),
                )
            }
        }
        val points = database.checkpointDao().getForSession(session.id)
        if (points.isEmpty()) {
            val id = session.currentCheckpointId.ifBlank { emptyCheckpointId(session.id) }
            database.checkpointDao().insert(
                CheckpointEntity(
                    id = id,
                    sessionId = session.id,
                    displayNumber = 1,
                    boundaryTurnSequence = 0,
                    creationOrder = 1,
                    createdAt = session.createdAt,
                ),
            )
            if (session.currentCheckpointId != id) {
                database.conversationDao().update(session.copy(currentCheckpointId = id))
            }
        } else if (points.none { it.id == session.currentCheckpointId }) {
            database.conversationDao().update(session.copy(currentCheckpointId = points.first().id))
        }
    }

    private suspend fun <T> withHistoryProjectionLock(sessionId: String, action: suspend () -> T): T {
        val lock = historyProjectionLocks.computeIfAbsent(sessionId) { Mutex() }
        lock.lock()
        try {
            return action()
        } finally {
            lock.unlock()
        }
    }

    private fun defaultCommandNames() = listOf(
        CommandNameEntity("Help", "help"),
        CommandNameEntity("Persona", "persona"),
        CommandNameEntity("Checkpoint", "checkpoint"),
        CommandNameEntity("Reset", "reset"),
        CommandNameEntity("Mark", "mark"),
    )

    private fun emptyCheckpointId(sessionId: String) = "empty:$sessionId"

    private companion object {
        val TOOL_RESULT_REFERENCE = Regex(ToolResultReferences.REF_PATTERN)
        const val MAIN_SESSION_ID = "main"
        const val MAIN_KEY = "main"
        const val SESSION_KIND_MAIN = "MAIN"
        const val SESSION_KIND_DEDICATED = "DEDICATED"
        const val TURN_STATUS_COMPLETED = "COMPLETED"
        const val TURN_STATUS_INTERRUPTED = "INTERRUPTED"
        const val TURN_STATUS_RETIRED = "RETIRED"
        const val MESSAGE_ROLE_USER = "USER"
        const val MESSAGE_ROLE_ASSISTANT = "ASSISTANT"
        const val MESSAGE_CATEGORY_OUTBOX = "OUTBOX"
        const val MESSAGE_CATEGORY_PROJECTION_OUTBOX = "PROJECTION_OUTBOX"
        const val MESSAGE_CATEGORY_FEEDBACK = "FEEDBACK"
        const val MESSAGE_CATEGORY_HISTORY = "HISTORY"
        const val MESSAGE_CATEGORY_SCHEDULED_TASK = "SCHEDULED_TASK"
    }
}

internal data class NewlyProjectedDeliveredHistoryMessage(
    val sessionId: String,
    val messageId: String,
    val isScheduledResult: Boolean,
    val text: String,
    val author: String?,
    val deliveredAtEpochMillis: Long,
    val scheduledTaskName: String?,
    val platformTurnRoute: PlatformTurnRouteEntity?,
) {
    override fun toString(): String =
        "NewlyProjectedDeliveredHistoryMessage(isScheduledResult=$isScheduledResult, hasText=${text.isNotEmpty()})"
}

private fun List<ConversationEntity>.plusNotNull(item: ConversationEntity?): List<ConversationEntity> =
    if (item == null) this else this + item
