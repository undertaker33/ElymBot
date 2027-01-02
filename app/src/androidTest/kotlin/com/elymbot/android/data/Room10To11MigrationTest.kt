package com.elymbot.android.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 34)
class Room10To11MigrationTest {
    @Test
    fun migrationClearsRoomHistoryAndPreservesConfigurationRoutesAndTaskData() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val token = UUID.randomUUID().toString()
        val databaseName = "room-10-to-11-$token.db"
        var openDatabase: ElymBotDatabase? = null

        try {
            val currentSchemaDatabase = ElymBotDatabase.open(context, databaseName)
            openDatabase = currentSchemaDatabase
            val now = System.currentTimeMillis()
            val sessionId = "migration-session-$token"
            val platformSessionId = "migration-platform-session-$token"
            val personaId = "migration-persona-$token"
            val pluginId = "migration-plugin"
            val channelId = "test-channel"
            val accountId = "test-account"
            val conversationId = "test-conversation"
            val installationId = "test-installation"
            val inboundMessageId = "inbound-$token"
            val storedContextMessageId = "stored-context-$token"
            val runningMessageId = "running-$token"
            val commandPendingMessageId = "command-pending-$token"
            val commandSendingMessageId = "command-sending-$token"
            val replyMessageId = "reply-$token"

            currentSchemaDatabase.personaDao().insert(
                PersonaEntity(
                    id = personaId,
                    name = "Migration fixture",
                    description = "",
                    tagsValue = "fixture",
                    prompt = "synthetic persona prompt",
                    favorite = false,
                    coverPath = "media/shared.png",
                    atlasTile = 0,
                    coverX = 0f,
                    coverY = 0f,
                    avatarX = 0f,
                    avatarY = 0f,
                    sortOrder = 0,
                ),
            )
            currentSchemaDatabase.personaTagDao().insert(PersonaTagEntity("fixture", 0))
            currentSchemaDatabase.conversationDao().insert(
                ConversationEntity(
                    id = sessionId,
                    kind = "MAIN",
                    personaId = personaId,
                    title = null,
                    mainKey = "main",
                    currentCheckpointId = "legacy-checkpoint-$token",
                    nextTurnSequence = 6,
                    unread = true,
                    createdAt = now,
                    lastActivityAt = now,
                ),
            )
            currentSchemaDatabase.conversationDao().insert(
                ConversationEntity(
                    id = platformSessionId,
                    kind = "DEDICATED",
                    personaId = personaId,
                    title = "Legacy public group",
                    mainKey = null,
                    currentCheckpointId = "legacy-platform-checkpoint-$token",
                    nextTurnSequence = 4,
                    unread = true,
                    createdAt = now,
                    lastActivityAt = now,
                ),
            )
            currentSchemaDatabase.turnDao().insert(
                TurnEntity(
                    sessionId = sessionId,
                    sequence = 5,
                    executionId = "legacy-execution-$token",
                    attemptId = "legacy-attempt-$token",
                    status = "RUNNING",
                    startedAt = now,
                    finishedAt = null,
                    personaId = personaId,
                    personaName = "Migration fixture",
                    personaPrompt = "synthetic private turn prompt",
                    primaryServiceId = "migration-model-$token",
                    primaryModelId = "fixture-model",
                    visionServiceId = null,
                    visionModelId = null,
                    failureKind = null,
                    retryable = true,
                ),
            )
            currentSchemaDatabase.turnDao().insert(
                TurnEntity(
                    sessionId = platformSessionId,
                    sequence = 3,
                    executionId = "legacy-failed-execution-$token",
                    attemptId = "legacy-failed-attempt-$token",
                    status = "FAILED",
                    startedAt = now - 1_000,
                    finishedAt = now,
                    personaId = personaId,
                    personaName = "Migration fixture",
                    personaPrompt = "synthetic failed turn prompt",
                    primaryServiceId = "migration-model-$token",
                    primaryModelId = "fixture-model",
                    visionServiceId = null,
                    visionModelId = null,
                    failureKind = "MODEL",
                    retryable = true,
                ),
            )
            currentSchemaDatabase.messageDao().insertAll(
                listOf(
                    MessageEntity(
                        id = "history-$token",
                        sessionId = sessionId,
                        turnSequence = 5,
                        messageIndex = 0,
                        role = "USER",
                        text = "synthetic old conversation",
                        category = "HISTORY",
                        status = null,
                        author = null,
                    ),
                    MessageEntity(
                        id = replyMessageId,
                        sessionId = sessionId,
                        turnSequence = 5,
                        messageIndex = 1,
                        role = "ASSISTANT",
                        text = "synthetic pending reply body",
                        category = "HISTORY",
                        status = null,
                        author = "Migration fixture",
                    ),
                    MessageEntity(
                        id = "failed-history-$token",
                        sessionId = platformSessionId,
                        turnSequence = 3,
                        messageIndex = 0,
                        role = "USER",
                        text = "synthetic failed platform history",
                        category = "HISTORY",
                        status = null,
                        author = null,
                    ),
                ),
            )
            currentSchemaDatabase.attachmentDao().insert(
                AttachmentEntity(
                    id = "attachment-$token",
                    messageId = "history-$token",
                    privatePath = "media/legacy.png",
                    mediaType = "image/png",
                    byteSize = 3,
                ),
            )
            currentSchemaDatabase.checkpointDao().insert(
                CheckpointEntity("legacy-checkpoint-$token", sessionId, 1, 5, 1, now),
            )
            currentSchemaDatabase.checkpointDao().insert(
                CheckpointEntity("legacy-platform-checkpoint-$token", platformSessionId, 1, 3, 1, now),
            )
            currentSchemaDatabase.historySummaryDao().insert(
                HistorySummaryEntity("summary-$token", sessionId, 1, 5, "synthetic summary", now),
            )
            currentSchemaDatabase.historySummaryDao().insert(
                HistorySummaryEntity("platform-summary-$token", platformSessionId, 1, 3, "synthetic platform summary", now),
            )
            currentSchemaDatabase.replySubmissionDao().insert(
                ReplySubmissionEntity(
                    messageId = replyMessageId,
                    sessionId = sessionId,
                    turnSequence = 5,
                    executionId = "legacy-execution-$token",
                    attemptId = "legacy-attempt-$token",
                    toolStepOrdinal = 0,
                    toolCallOrdinal = 0,
                    messageOrdinal = 0,
                    toolCallId = "fixture-tool-call",
                    suggestedDelayMillis = 0,
                    historyVisibilityTargetKey = "app:transcript",
                    acceptedAtEpochMillis = now,
                ),
            )
            currentSchemaDatabase.replyDeliveryDao().insertAll(
                listOf(
                    migrationDelivery("pending-$token", replyMessageId, "app:transcript", "PENDING", now),
                    migrationDelivery("sending-$token", replyMessageId, "platform:test", "SENDING", now),
                    migrationDelivery("failed-$token", replyMessageId, "platform:confirmed-failure", "FAILED", now)
                        .copy(historyVisibilityGate = true, failureCode = "confirmed-no-delivery"),
                    migrationDelivery("delivered-$token", replyMessageId, "platform:delivered", "DELIVERED", now)
                        .copy(remoteMessageId = "remote-delivered-$token"),
                ),
            )
            currentSchemaDatabase.platformRouteDao().insertBinding(
                PlatformConversationBindingEntity(
                    pluginId = pluginId,
                    installationInstanceId = installationId,
                    channelId = channelId,
                    accountId = accountId,
                    conversationId = conversationId,
                    actorId = "test-owner",
                    sessionId = platformSessionId,
                    historyVisibility = "GROUP_PUBLIC",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            currentSchemaDatabase.platformRouteDao().upsertOwnerBinding(
                PlatformOwnerBindingEntity(
                    pluginId = pluginId,
                    installationInstanceId = installationId,
                    channelId = channelId,
                    accountId = accountId,
                    conversationId = conversationId,
                    actorId = "test-owner",
                    ownerBound = true,
                    autoGrantedPrivatePermission = false,
                    updatedAtEpochMillis = now,
                ),
            )
            currentSchemaDatabase.platformRouteDao().insertInbound(
                migrationInbound(
                    id = "inbox-$token",
                    pluginId = pluginId,
                    installationId = installationId,
                    channelId = channelId,
                    accountId = accountId,
                    conversationId = conversationId,
                    messageId = inboundMessageId,
                    sessionId = platformSessionId,
                    processing = "TRIGGER_AGENT",
                    historyVisibility = "GROUP_PUBLIC",
                    status = "QUEUED",
                    text = "synthetic old platform content",
                    receiptText = "synthetic command receipt",
                    now = now,
                ),
            )
            currentSchemaDatabase.platformRouteDao().insertInbound(
                migrationInbound(
                    id = "stored-context-inbox-$token",
                    pluginId = pluginId,
                    installationId = installationId,
                    channelId = channelId,
                    accountId = accountId,
                    conversationId = conversationId,
                    messageId = storedContextMessageId,
                    sessionId = platformSessionId,
                    processing = "CONTEXT_ONLY",
                    historyVisibility = "GROUP_PUBLIC",
                    status = "STORED_CONTEXT",
                    text = "synthetic old public-group context",
                    now = now - 500,
                ),
            )
            currentSchemaDatabase.platformRouteDao().insertInbound(
                migrationInbound(
                    id = "running-inbox-$token",
                    pluginId = pluginId,
                    installationId = installationId,
                    channelId = channelId,
                    accountId = accountId,
                    conversationId = conversationId,
                    messageId = runningMessageId,
                    sessionId = platformSessionId,
                    processing = "TRIGGER_AGENT",
                    historyVisibility = "GROUP_PUBLIC",
                    status = "RUNNING",
                    text = "synthetic in-progress platform content",
                    now = now,
                ),
            )
            currentSchemaDatabase.platformRouteDao().insertInbound(
                migrationInbound(
                    id = "command-pending-inbox-$token",
                    pluginId = pluginId,
                    installationId = installationId,
                    channelId = channelId,
                    accountId = accountId,
                    conversationId = conversationId,
                    messageId = commandPendingMessageId,
                    sessionId = platformSessionId,
                    processing = "TRIGGER_AGENT",
                    historyVisibility = "GROUP_PUBLIC",
                    status = "COMMAND_REPLY_PENDING",
                    text = "synthetic pending command",
                    receiptText = "synthetic pending receipt",
                    now = now,
                ),
            )
            currentSchemaDatabase.platformRouteDao().insertInbound(
                migrationInbound(
                    id = "command-sending-inbox-$token",
                    pluginId = pluginId,
                    installationId = installationId,
                    channelId = channelId,
                    accountId = accountId,
                    conversationId = conversationId,
                    messageId = commandSendingMessageId,
                    sessionId = platformSessionId,
                    processing = "TRIGGER_AGENT",
                    historyVisibility = "GROUP_PUBLIC",
                    status = "COMMAND_REPLY_SENDING",
                    text = "synthetic sending command",
                    receiptText = "synthetic sending receipt",
                    now = now,
                ),
            )
            currentSchemaDatabase.platformRouteDao().insertInboundSegments(
                listOf(
                    PlatformInboundSegmentEntity(
                        inboxId = "stored-context-inbox-$token",
                        segmentIndex = 0,
                        kind = "IMAGE",
                        textValue = null,
                        resourceId = "fixture-resource",
                        mediaType = "image/png",
                        displayName = "fixture.png",
                        declaredSizeBytes = 3,
                        privatePath = "media/inbound.png",
                        byteSize = 3,
                        projectionStatus = "STORED",
                    ),
                ),
            )
            currentSchemaDatabase.modelConfigurationDao().upsertService(
                ModelServiceEntity(
                    id = "migration-model-$token",
                    provider = "fixture-provider",
                    name = "Fixture model service",
                    baseUrl = "https://example.invalid",
                    modelId = "fixture-model",
                    catalogValue = "[]",
                ),
            )
            currentSchemaDatabase.modelConfigurationDao().upsertAssignment(
                ModelAssignmentEntity("PRIMARY", "migration-model-$token", "fixture-model"),
            )
            val syntheticIv = byteArrayOf(1, 2, 3)
            val syntheticCiphertext = byteArrayOf(4, 5, 6)
            currentSchemaDatabase.credentialDao().upsert(
                CredentialEntity("migration-model-$token", syntheticIv, syntheticCiphertext),
            )
            currentSchemaDatabase.scheduledTaskRunInboxDao().insertIfAbsent(
                ScheduledTaskRunInboxEntity(
                    runId = "scheduled-run-$token",
                    taskId = "scheduled-task-$token",
                    occurrenceId = "occurrence-$token",
                    scheduleRevision = 2,
                    plannedAtEpochMillis = now,
                    triggeredAtEpochMillis = now,
                    title = "Fixture scheduled task",
                    prompt = "synthetic task-owned prompt",
                    timeZoneId = "UTC",
                    origin = "SCHEDULED",
                    installationPluginId = "scheduler-plugin",
                    installationInstanceId = "scheduler-installation",
                    status = "QUEUED",
                    updatedAtEpochMillis = now,
                ),
            )

            currentSchemaDatabase.close()
            openDatabase = null

            val sqliteDatabase = SQLiteDatabase.openDatabase(
                context.getDatabasePath(databaseName).path,
                null,
                SQLiteDatabase.OPEN_READWRITE,
            )
            try {
                assertEquals(23, userVersion(sqliteDatabase))
                assertTrue(hasColumn(sqliteDatabase, "conversations", "historyRestoreCheckpointId"))
                assertTrue(hasTable(sqliteDatabase, "session_control_intents"))
                // Recreate the version 10 schema for the tables changed after version 10.
                sqliteDatabase.execSQL("DROP TABLE `session_continuation_chunks`")
                sqliteDatabase.execSQL("DROP TABLE `session_continuations`")
                sqliteDatabase.execSQL("ALTER TABLE `conversations` DROP COLUMN `historyRestoreCheckpointId`")
                sqliteDatabase.execSQL("DROP TABLE `session_control_intents`")
                // Remove columns and tables introduced after version 10 before replaying the migrations.
                sqliteDatabase.execSQL("DROP INDEX `index_platform_inbound_inbox_pluginId_installationInstanceId_routeScopeId_messageId`")
                sqliteDatabase.execSQL("ALTER TABLE `platform_inbound_inbox` DROP COLUMN `routeScopeId`")
                sqliteDatabase.execSQL("ALTER TABLE `platform_inbound_inbox` DROP COLUMN `visibilityScopeId`")
                sqliteDatabase.execSQL("ALTER TABLE `platform_inbound_inbox` DROP COLUMN `normalizedRouteJson`")
                sqliteDatabase.execSQL("CREATE UNIQUE INDEX `index_platform_inbound_inbox_pluginId_channelId_accountId_conversationId_messageId` ON `platform_inbound_inbox` (`pluginId`, `channelId`, `accountId`, `conversationId`, `messageId`)")
                sqliteDatabase.execSQL("ALTER TABLE `scheduled_task_run_inbox` DROP COLUMN `taskPayloadJson`")
                sqliteDatabase.execSQL("ALTER TABLE `scheduled_task_run_inbox` DROP COLUMN `actionReceiptsJson`")
                sqliteDatabase.execSQL("ALTER TABLE `reply_deliveries` DROP COLUMN `targetMessageJson`")
                sqliteDatabase.execSQL("ALTER TABLE `messages` DROP COLUMN `normalizedMessageJson`")
                sqliteDatabase.execSQL("ALTER TABLE `platform_inbound_segments` DROP COLUMN `detailsJson`")
                sqliteDatabase.execSQL("DROP TABLE `platform_account_policies`")
                sqliteDatabase.execSQL("DROP TABLE `platform_hosting_states`")
                sqliteDatabase.execSQL("DROP TABLE `platform_rate_states`")
                sqliteDatabase.execSQL(
                    """CREATE TABLE `platform_owner_bindings_v10` (
                        `pluginId` TEXT NOT NULL, `installationInstanceId` TEXT NOT NULL,
                        `channelId` TEXT NOT NULL, `accountId` TEXT NOT NULL,
                        `conversationId` TEXT NOT NULL, `actorId` TEXT NOT NULL,
                        `ownerBound` INTEGER NOT NULL DEFAULT 1,
                        `autoGrantedPrivatePermission` INTEGER NOT NULL DEFAULT 0,
                        `updatedAtEpochMillis` INTEGER NOT NULL, PRIMARY KEY(`pluginId`)
                    )""".trimIndent(),
                )
                sqliteDatabase.execSQL(
                    """INSERT INTO `platform_owner_bindings_v10`
                        SELECT `pluginId`, `installationInstanceId`, `channelId`, `accountId`, `conversationId`,
                            `actorId`, `ownerBound`, `autoGrantedPrivatePermission`, `updatedAtEpochMillis`
                        FROM `platform_owner_bindings`""".trimIndent(),
                )
                sqliteDatabase.execSQL("DROP TABLE `platform_owner_bindings`")
                sqliteDatabase.execSQL("ALTER TABLE `platform_owner_bindings_v10` RENAME TO `platform_owner_bindings`")
                sqliteDatabase.rawQuery("PRAGMA table_info(`platform_owner_bindings`)", null).use { cursor ->
                    val primaryKeyColumns = mutableListOf<String>()
                    while (cursor.moveToNext()) {
                        if (cursor.getInt(cursor.getColumnIndexOrThrow("pk")) > 0) {
                            primaryKeyColumns += cursor.getString(cursor.getColumnIndexOrThrow("name"))
                        }
                    }
                    assertEquals(listOf("pluginId"), primaryKeyColumns)
                }
                assertFalse(hasColumn(sqliteDatabase, "conversations", "historyRestoreCheckpointId"))
                assertFalse(hasTable(sqliteDatabase, "session_control_intents"))
                assertFalse(hasTable(sqliteDatabase, "session_continuations"))
                assertFalse(hasTable(sqliteDatabase, "session_continuation_chunks"))
                sqliteDatabase.execSQL("PRAGMA user_version = 10")
                assertEquals(10, userVersion(sqliteDatabase))
            } finally {
                sqliteDatabase.close()
            }

            val migratedDatabase = ElymBotDatabase.open(context, databaseName)
            openDatabase = migratedDatabase
            val currentVersion = migratedDatabase.openHelper.readableDatabase.query("PRAGMA user_version").use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getInt(0)
            }
            assertEquals(23, currentVersion)
            for (table in listOf("session_continuations", "session_continuation_chunks")) {
                migratedDatabase.openHelper.readableDatabase.query(
                    "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(table),
                ).use { assertTrue(it.moveToFirst()) }
            }
            val conversation = migratedDatabase.conversationDao().get(sessionId)
            val platformConversation = migratedDatabase.conversationDao().get(platformSessionId)
            val retiredRunningTurn = migratedDatabase.turnDao().get(sessionId, 5)
            val retiredFailedTurn = migratedDatabase.turnDao().get(platformSessionId, 3)
            val retiredReply = migratedDatabase.messageDao().get(replyMessageId)
            val migratedQueuedInbox = migratedDatabase.platformRouteDao().getInbound(
                pluginId,
                channelId,
                accountId,
                conversationId,
                inboundMessageId,
            )
            val migratedStoredContext = migratedDatabase.platformRouteDao().getInbound(
                pluginId,
                channelId,
                accountId,
                conversationId,
                storedContextMessageId,
            )
            val migratedRunningInbox = migratedDatabase.platformRouteDao().getInbound(
                pluginId,
                channelId,
                accountId,
                conversationId,
                runningMessageId,
            )
            val migratedPendingCommand = migratedDatabase.platformRouteDao().getInbound(
                pluginId,
                channelId,
                accountId,
                conversationId,
                commandPendingMessageId,
            )
            val migratedSendingCommand = migratedDatabase.platformRouteDao().getInbound(
                pluginId,
                channelId,
                accountId,
                conversationId,
                commandSendingMessageId,
            )
            val migratedDeliveryStates = migratedDatabase.replyDeliveryDao()
                .forMessage(replyMessageId)
                .associateBy(ReplyDeliveryEntity::id)

            assertNull(migratedDatabase.messageDao().get("history-$token"))
            assertNull(migratedDatabase.messageDao().get("failed-history-$token"))
            assertEquals(emptyList<String>(), migratedDatabase.attachmentDao().referencedPaths())
            assertTrue(migratedDatabase.checkpointDao().getForSession(sessionId).isEmpty())
            assertTrue(migratedDatabase.checkpointDao().getForSession(platformSessionId).isEmpty())
            assertTrue(migratedDatabase.historySummaryDao().getForSession(sessionId).isEmpty())
            assertTrue(migratedDatabase.historySummaryDao().getForSession(platformSessionId).isEmpty())
            assertEquals("", retiredReply?.text)
            assertEquals("RETIRED", retiredReply?.category)
            assertEquals("empty:$platformSessionId", platformConversation?.currentCheckpointId)
            assertFalse(platformConversation?.unread ?: true)
            assertEquals("Legacy public group", platformConversation?.title)
            assertEquals("empty:$sessionId", conversation?.currentCheckpointId)
            assertFalse(conversation?.unread ?: true)
            assertNull(conversation?.historyRestoreCheckpointId)
            assertEquals("RETIRED", retiredRunningTurn?.status)
            assertNull(retiredRunningTurn?.failureKind)
            assertFalse(retiredRunningTurn?.retryable ?: true)
            assertEquals("", retiredRunningTurn?.personaPrompt)
            assertNotNull(retiredRunningTurn?.finishedAt)
            assertEquals("RETIRED", retiredFailedTurn?.status)
            assertNull(retiredFailedTurn?.failureKind)
            assertFalse(retiredFailedTurn?.retryable ?: true)
            assertEquals("", retiredFailedTurn?.personaPrompt)
            assertEquals("STALE", migratedDeliveryStates["pending-$token"]?.status)
            assertEquals("UNKNOWN", migratedDeliveryStates["sending-$token"]?.status)
            assertEquals("STALE", migratedDeliveryStates["failed-$token"]?.status)
            assertEquals("confirmed-no-delivery", migratedDeliveryStates["failed-$token"]?.failureCode)
            assertEquals("DELIVERED", migratedDeliveryStates["delivered-$token"]?.status)
            assertEquals("remote-delivered-$token", migratedDeliveryStates["delivered-$token"]?.remoteMessageId)
            assertEquals(replyMessageId, migratedDeliveryStates["sending-$token"]?.messageId)
            assertEquals("", migratedQueuedInbox?.text)
            assertNull(migratedQueuedInbox?.commandReceiptText)
            assertEquals("STALE", migratedQueuedInbox?.status)
            assertEquals("", migratedStoredContext?.text)
            assertEquals("STALE", migratedStoredContext?.status)
            assertEquals("STALE", migratedRunningInbox?.status)
            assertNull(migratedPendingCommand?.commandReceiptText)
            assertEquals("STALE", migratedPendingCommand?.status)
            assertNull(migratedSendingCommand?.commandReceiptText)
            assertEquals("COMMAND_REPLY_UNKNOWN", migratedSendingCommand?.status)
            assertTrue(migratedDatabase.platformRouteDao().queuedForSession(platformSessionId).isEmpty())
            assertTrue(migratedDatabase.platformRouteDao().queuedSessionIds().isEmpty())
            assertTrue(migratedDatabase.platformRouteDao().pendingCommandReceipts().isEmpty())
            assertTrue(
                migratedDatabase.platformRouteDao()
                    .observeGroupContextForSession(platformSessionId)
                    .first()
                    .isEmpty(),
            )
            assertTrue(
                migratedDatabase.platformRouteDao().recentGroupContext(
                    platformSessionId,
                    accountId,
                    conversationId,
                    installationId,
                    limit = 50,
                ).isEmpty(),
            )
            assertTrue(migratedDatabase.platformRouteDao().inboundSegments("stored-context-inbox-$token").isEmpty())
            assertEquals(0, migratedDatabase.replyDeliveryDao().retryConfirmedFailure(
                replyMessageId, "failed-$token", "confirmed-no-delivery", null, null, now,
            ))
            assertTrue(migratedDatabase.replyDeliveryDao().pendingPlatformSnapshot().isEmpty())
            assertTrue(migratedDatabase.replyDeliveryDao().pendingAppTranscriptSnapshot().isEmpty())
            val mainSummary = migratedDatabase.conversationDao().observeMainSummary().first()
            assertNull(mainSummary?.preview)
            assertFalse(mainSummary?.running ?: true)
            val platformSummary = migratedDatabase.conversationDao().observeDedicatedSummaries(personaId).first().single()
            assertNull(platformSummary.preview)
            assertFalse(platformSummary.running)

            assertEquals(
                1,
                migratedDatabase.replyDeliveryDao().resolveAttempt(
                    id = "sending-$token",
                    status = "DELIVERED",
                    remoteMessageId = "late-remote-$token",
                    failureCode = null,
                    now = now + 1,
                ),
            )
            assertEquals("RETIRED", migratedDatabase.messageDao().get(replyMessageId)?.category)
            assertEquals("", migratedDatabase.messageDao().get(replyMessageId)?.text)
            assertEquals("late-remote-$token", migratedDatabase.replyDeliveryDao().get("sending-$token")?.remoteMessageId)

            assertNotNull(migratedDatabase.personaDao().get(personaId))
            assertEquals("fixture", migratedDatabase.personaTagDao().get("fixture"))
            assertEquals(
                platformSessionId,
                migratedDatabase.platformRouteDao()
                    .getBinding(pluginId, channelId, accountId, conversationId)?.sessionId,
            )
            assertEquals(
                "GROUP_PUBLIC",
                migratedDatabase.platformRouteDao()
                    .getBinding(pluginId, channelId, accountId, conversationId)?.historyVisibility,
            )
            assertEquals(
                PlatformOwnerBindingEntity(
                    pluginId, installationId, channelId, accountId, conversationId, "test-owner", true, false, now,
                ),
                migratedDatabase.platformRouteDao().getOwnerBinding(pluginId, installationId, accountId),
            )
            assertEquals(
                "Fixture model service",
                migratedDatabase.modelConfigurationDao().getService("migration-model-$token")?.name,
            )
            assertEquals(
                "fixture-model",
                migratedDatabase.modelConfigurationDao().getAssignment("PRIMARY")?.modelId,
            )
            val retainedCredential = migratedDatabase.credentialDao().get("migration-model-$token")
            assertArrayEquals(syntheticIv, retainedCredential?.iv)
            assertArrayEquals(syntheticCiphertext, retainedCredential?.encryptedKey)
            val retainedTaskRun = migratedDatabase.scheduledTaskRunInboxDao().get("scheduled-run-$token")
            assertEquals("synthetic task-owned prompt", retainedTaskRun?.prompt)
            assertEquals("Fixture scheduled task", retainedTaskRun?.title)

        } finally {
            openDatabase?.close()
            context.deleteDatabase(databaseName)
        }
    }

    private fun migrationInbound(
        id: String,
        pluginId: String,
        installationId: String,
        channelId: String,
        accountId: String,
        conversationId: String,
        messageId: String,
        sessionId: String,
        processing: String,
        historyVisibility: String,
        status: String,
        text: String,
        now: Long,
        receiptText: String? = null,
    ) = PlatformInboundInboxEntity(
        id = id,
        pluginId = pluginId,
        installationInstanceId = installationId,
        channelId = channelId,
        accountId = accountId,
        conversationId = conversationId,
        actorId = "test-peer",
        messageId = messageId,
        sessionId = sessionId,
        processing = processing,
        historyVisibility = historyVisibility,
        policyRevision = 7,
        status = status,
        text = text,
        commandReceiptText = receiptText,
        targetChannelId = channelId,
        targetConversationId = conversationId,
        targetAccountId = accountId,
        targetActorId = "test-peer",
        referenceMessageId = "reference-$id",
        turnSequence = null,
        receivedAtEpochMillis = now,
        updatedAtEpochMillis = now,
    )

    private fun userVersion(database: SQLiteDatabase): Int =
        database.rawQuery("PRAGMA user_version", null).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getInt(0)
        }

    private fun hasColumn(database: SQLiteDatabase, table: String, column: String): Boolean {
        var found = false
        database.rawQuery("PRAGMA table_info(`$table`)", null).use { cursor ->
            val nameColumn = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                if (cursor.getString(nameColumn) == column) found = true
            }
        }
        return found
    }

    private fun hasTable(database: SQLiteDatabase, table: String): Boolean =
        database.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(table),
        ).use { cursor -> cursor.moveToFirst() }

    private fun migrationDelivery(
        id: String,
        messageId: String,
        targetKey: String,
        status: String,
        now: Long,
    ) = ReplyDeliveryEntity(
        id = id,
        messageId = messageId,
        targetKey = targetKey,
        targetKind = if (targetKey == "app:transcript") "APP_TRANSCRIPT" else "PLATFORM",
        channelId = null,
        conversationId = null,
        accountId = null,
        actorId = null,
        pluginId = null,
        installationInstanceId = null,
        status = status,
        historyVisibilityGate = targetKey == "app:transcript",
        availableAtEpochMillis = now,
        remoteMessageId = null,
        failureCode = null,
        updatedAtEpochMillis = now,
    )
}
