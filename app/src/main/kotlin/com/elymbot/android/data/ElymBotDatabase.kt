package com.elymbot.android.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        PersonaEntity::class,
        ConversationEntity::class,
        TurnEntity::class,
        MessageEntity::class,
        SessionControlIntentEntity::class,
        SessionContinuationEntity::class,
        SessionContinuationChunkEntity::class,
        AttachmentEntity::class,
        CheckpointEntity::class,
        HistorySummaryEntity::class,
        ReplySubmissionEntity::class,
        ReplyDeliveryEntity::class,
        RetiredReplyExecutionEntity::class,
        RetiredReplyReceiptEntity::class,
        ScheduledTaskRunInboxEntity::class,
        PlatformConversationBindingEntity::class,
        PlatformOwnerBindingEntity::class,
        PlatformAccountPolicyEntity::class,
        PlatformHostingStateEntity::class,
        PlatformRateStateEntity::class,
        PlatformInboundInboxEntity::class,
        PlatformInboundSegmentEntity::class,
        PlatformTurnRouteEntity::class,
        PlatformLaunchSelectionEntity::class,
        QqObservedCandidateEntity::class,
        ModelServiceEntity::class,
        ModelAssignmentEntity::class,
        ModelProbeEntity::class,
        CommandNameEntity::class,
        CredentialEntity::class,
        PersonaTagEntity::class,
    ],
    version = 23,
    exportSchema = false,
)
abstract class ElymBotDatabase : RoomDatabase() {
    abstract fun personaDao(): PersonaDao
    abstract fun personaTagDao(): PersonaTagDao
    abstract fun conversationDao(): ConversationDao
    abstract fun turnDao(): TurnDao
    abstract fun messageDao(): MessageDao
    abstract fun sessionControlIntentDao(): SessionControlIntentDao
    abstract fun sessionContinuationDao(): SessionContinuationDao
    abstract fun attachmentDao(): AttachmentDao
    abstract fun checkpointDao(): CheckpointDao
    abstract fun historySummaryDao(): HistorySummaryDao
    abstract fun replySubmissionDao(): ReplySubmissionDao
    abstract fun replyDeliveryDao(): ReplyDeliveryDao
    abstract fun retiredReplyDao(): RetiredReplyDao
    abstract fun scheduledTaskRunInboxDao(): ScheduledTaskRunInboxDao
    abstract fun platformRouteDao(): PlatformRouteDao
    abstract fun platformLaunchSelectionDao(): PlatformLaunchSelectionDao
    abstract fun qqObservedCandidateDao(): QqObservedCandidateDao
    abstract fun modelConfigurationDao(): ModelConfigurationDao
    abstract fun credentialDao(): CredentialDao
    abstract fun commandNameDao(): CommandNameDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS `persona_tags` (`name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, PRIMARY KEY(`name`))",
                )

                val names = linkedSetOf<String>()
                database.query("SELECT `tagsValue` FROM `personas` ORDER BY `sortOrder`, `id`").use { cursor ->
                    while (cursor.moveToNext()) {
                        cursor.getString(0).split('\u001f')
                            .filter(String::isNotEmpty)
                            .forEach { names.add(it) }
                    }
                }

                names.forEachIndexed { index, name ->
                    database.execSQL(
                        "INSERT INTO `persona_tags` (`name`, `sortOrder`) VALUES (?, ?)",
                        arrayOf<Any>(name, index.toLong()),
                    )
                }
            }
        }

        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE `turns` ADD COLUMN `successfulSilence` INTEGER NOT NULL DEFAULT 0",
                )
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `reply_submissions` (
                        `messageId` TEXT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `turnSequence` INTEGER NOT NULL,
                        `executionId` TEXT NOT NULL,
                        `attemptId` TEXT NOT NULL,
                        `toolStepOrdinal` INTEGER NOT NULL,
                        `toolCallOrdinal` INTEGER NOT NULL,
                        `messageOrdinal` INTEGER NOT NULL,
                        `toolCallId` TEXT NOT NULL,
                        `suggestedDelayMillis` INTEGER NOT NULL,
                        `historyVisibilityTargetKey` TEXT NOT NULL,
                        `acceptedAtEpochMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`messageId`),
                        FOREIGN KEY(`sessionId`, `turnSequence`) REFERENCES `turns`(`sessionId`, `sequence`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`messageId`) REFERENCES `messages`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_reply_submissions_sessionId_executionId_attemptId_turnSequence_toolStepOrdinal_toolCallOrdinal_messageOrdinal` ON `reply_submissions` (`sessionId`, `executionId`, `attemptId`, `turnSequence`, `toolStepOrdinal`, `toolCallOrdinal`, `messageOrdinal`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_reply_submissions_sessionId_turnSequence` ON `reply_submissions` (`sessionId`, `turnSequence`)",
                )
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `reply_deliveries` (
                        `id` TEXT NOT NULL,
                        `messageId` TEXT NOT NULL,
                        `targetKey` TEXT NOT NULL,
                        `targetKind` TEXT NOT NULL,
                        `channelId` TEXT,
                        `conversationId` TEXT,
                        `accountId` TEXT,
                        `actorId` TEXT,
                        `pluginId` TEXT,
                        `installationInstanceId` TEXT,
                        `status` TEXT NOT NULL,
                        `historyVisibilityGate` INTEGER NOT NULL,
                        `availableAtEpochMillis` INTEGER NOT NULL,
                        `remoteMessageId` TEXT,
                        `failureCode` TEXT,
                        `updatedAtEpochMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`messageId`) REFERENCES `reply_submissions`(`messageId`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_reply_deliveries_messageId_targetKey` ON `reply_deliveries` (`messageId`, `targetKey`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_reply_deliveries_status_availableAtEpochMillis` ON `reply_deliveries` (`status`, `availableAtEpochMillis`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_reply_deliveries_installationInstanceId_status` ON `reply_deliveries` (`installationInstanceId`, `status`)",
                )
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `retired_reply_executions` (
                        `sessionId` TEXT NOT NULL,
                        `executionId` TEXT NOT NULL,
                        `attemptId` TEXT NOT NULL,
                        `turnSequence` INTEGER NOT NULL,
                        `retiredAtEpochMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`sessionId`, `executionId`, `attemptId`)
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_retired_reply_executions_sessionId_turnSequence` ON `retired_reply_executions` (`sessionId`, `turnSequence`)",
                )
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `retired_reply_receipts` (
                        `id` TEXT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `turnSequence` INTEGER NOT NULL,
                        `messageId` TEXT NOT NULL,
                        `targetKey` TEXT NOT NULL,
                        `channelId` TEXT NOT NULL,
                        `conversationId` TEXT NOT NULL,
                        `accountId` TEXT,
                        `actorId` TEXT,
                        `pluginId` TEXT NOT NULL,
                        `installationInstanceId` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `remoteMessageId` TEXT,
                        `retiredAtEpochMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_retired_reply_receipts_sessionId_messageId_targetKey` ON `retired_reply_receipts` (`sessionId`, `messageId`, `targetKey`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_retired_reply_receipts_sessionId_turnSequence` ON `retired_reply_receipts` (`sessionId`, `turnSequence`)",
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scheduled_task_run_inbox` (
                        `runId` TEXT NOT NULL,
                        `taskId` TEXT NOT NULL,
                        `occurrenceId` TEXT,
                        `scheduleRevision` INTEGER NOT NULL,
                        `plannedAtEpochMillis` INTEGER,
                        `triggeredAtEpochMillis` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `prompt` TEXT NOT NULL,
                        `timeZoneId` TEXT NOT NULL,
                        `origin` TEXT NOT NULL,
                        `installationPluginId` TEXT NOT NULL,
                        `installationInstanceId` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `sessionId` TEXT,
                        `turnSequence` INTEGER,
                        `failureKind` TEXT,
                        `updatedAtEpochMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`runId`)
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_scheduled_task_run_inbox_status_triggeredAtEpochMillis_runId` ON `scheduled_task_run_inbox` (`status`, `triggeredAtEpochMillis`, `runId`)",
                )
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE `scheduled_task_run_inbox` ADD COLUMN `receiptPending` INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `platform_conversation_bindings` (
                        `pluginId` TEXT NOT NULL,
                        `installationInstanceId` TEXT NOT NULL,
                        `channelId` TEXT NOT NULL,
                        `accountId` TEXT NOT NULL,
                        `conversationId` TEXT NOT NULL,
                        `actorId` TEXT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `historyVisibility` TEXT NOT NULL,
                        `createdAtEpochMillis` INTEGER NOT NULL,
                        `updatedAtEpochMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`pluginId`, `channelId`, `accountId`, `conversationId`),
                        FOREIGN KEY(`sessionId`) REFERENCES `conversations`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_platform_conversation_bindings_sessionId` ON `platform_conversation_bindings` (`sessionId`)",
                )
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `platform_owner_bindings` (
                        `pluginId` TEXT NOT NULL,
                        `installationInstanceId` TEXT NOT NULL,
                        `channelId` TEXT NOT NULL,
                        `accountId` TEXT NOT NULL,
                        `conversationId` TEXT NOT NULL,
                        `actorId` TEXT NOT NULL,
                        `ownerBound` INTEGER NOT NULL DEFAULT 1,
                        `autoGrantedPrivatePermission` INTEGER NOT NULL DEFAULT 0,
                        `updatedAtEpochMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`pluginId`)
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `platform_inbound_inbox` (
                        `id` TEXT NOT NULL,
                        `pluginId` TEXT NOT NULL,
                        `installationInstanceId` TEXT NOT NULL,
                        `channelId` TEXT NOT NULL,
                        `accountId` TEXT NOT NULL,
                        `conversationId` TEXT NOT NULL,
                        `actorId` TEXT NOT NULL,
                        `messageId` TEXT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `processing` TEXT NOT NULL,
                        `historyVisibility` TEXT NOT NULL,
                        `policyRevision` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `text` TEXT NOT NULL,
                        `targetChannelId` TEXT,
                        `targetConversationId` TEXT,
                        `targetAccountId` TEXT,
                        `targetActorId` TEXT,
                        `referenceMessageId` TEXT,
                        `turnSequence` INTEGER,
                        `receivedAtEpochMillis` INTEGER NOT NULL,
                        `updatedAtEpochMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`sessionId`) REFERENCES `conversations`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_platform_inbound_inbox_pluginId_channelId_accountId_conversationId_messageId` ON `platform_inbound_inbox` (`pluginId`, `channelId`, `accountId`, `conversationId`, `messageId`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_platform_inbound_inbox_sessionId_status_receivedAtEpochMillis` ON `platform_inbound_inbox` (`sessionId`, `status`, `receivedAtEpochMillis`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_platform_inbound_inbox_accountId_conversationId_installationInstanceId_receivedAtEpochMillis` ON `platform_inbound_inbox` (`accountId`, `conversationId`, `installationInstanceId`, `receivedAtEpochMillis`)",
                )
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `platform_turn_routes` (
                        `sessionId` TEXT NOT NULL,
                        `turnSequence` INTEGER NOT NULL,
                        `pluginId` TEXT NOT NULL,
                        `installationInstanceId` TEXT NOT NULL,
                        `channelId` TEXT NOT NULL,
                        `accountId` TEXT NOT NULL,
                        `conversationId` TEXT NOT NULL,
                        `actorId` TEXT NOT NULL,
                        `targetChannelId` TEXT NOT NULL,
                        `targetConversationId` TEXT NOT NULL,
                        `targetAccountId` TEXT NOT NULL,
                        `targetActorId` TEXT NOT NULL,
                        `referenceMessageId` TEXT,
                        PRIMARY KEY(`sessionId`, `turnSequence`),
                        FOREIGN KEY(`sessionId`, `turnSequence`) REFERENCES `turns`(`sessionId`, `sequence`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_platform_turn_routes_pluginId_installationInstanceId_channelId_accountId` ON `platform_turn_routes` (`pluginId`, `installationInstanceId`, `channelId`, `accountId`)",
                )
            }
        }

        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `platform_inbound_segments` (
                        `inboxId` TEXT NOT NULL,
                        `segmentIndex` INTEGER NOT NULL,
                        `kind` TEXT NOT NULL,
                        `textValue` TEXT,
                        `resourceId` TEXT,
                        `mediaType` TEXT,
                        `displayName` TEXT,
                        `declaredSizeBytes` INTEGER,
                        `privatePath` TEXT,
                        `byteSize` INTEGER,
                        `projectionStatus` TEXT NOT NULL,
                        PRIMARY KEY(`inboxId`, `segmentIndex`),
                        FOREIGN KEY(`inboxId`) REFERENCES `platform_inbound_inbox`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_platform_inbound_segments_inboxId` ON `platform_inbound_segments` (`inboxId`)",
                )
            }
        }

        internal val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE platform_inbound_inbox ADD COLUMN commandReceiptText TEXT",
                )
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS `platform_launch_selection` (`key` INTEGER NOT NULL, `pluginIds` TEXT NOT NULL, PRIMARY KEY(`key`))",
                )
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS `qq_observed_candidates` (" +
                        "`pluginId` TEXT NOT NULL, `channelId` TEXT NOT NULL, `accountId` TEXT NOT NULL, " +
                        "`installationInstanceId` TEXT NOT NULL, `candidateKind` TEXT NOT NULL, `scopeId` TEXT NOT NULL, " +
                        "`candidateId` TEXT NOT NULL, `displayName` TEXT, " +
                        "PRIMARY KEY(`pluginId`, `channelId`, `accountId`, `installationInstanceId`, `candidateKind`, `scopeId`, `candidateId`))",
                )
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `messages` ADD COLUMN `scheduledTaskId` TEXT")
            }
        }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `conversations` ADD COLUMN `historyRestoreCheckpointId` TEXT")
                database.execSQL("UPDATE `reply_deliveries` SET `status` = 'UNKNOWN', `updatedAtEpochMillis` = CAST(strftime('%s', 'now') AS INTEGER) * 1000 WHERE `status` = 'SENDING'")
                database.execSQL("UPDATE `reply_deliveries` SET `status` = 'STALE', `failureCode` = COALESCE(`failureCode`, 'history-retired'), `updatedAtEpochMillis` = CAST(strftime('%s', 'now') AS INTEGER) * 1000 WHERE `status` IN ('PENDING', 'FAILED')")
                database.execSQL("DELETE FROM `attachments`")
                database.execSQL("DELETE FROM `history_summaries`")
                database.execSQL("DELETE FROM `checkpoints`")
                database.execSQL("UPDATE `messages` SET `text` = '', `category` = 'RETIRED', `status` = NULL, `author` = NULL, `scheduledTaskId` = NULL WHERE `id` IN (SELECT `messageId` FROM `reply_submissions`)")
                database.execSQL("DELETE FROM `messages` WHERE `id` NOT IN (SELECT `messageId` FROM `reply_submissions`)")
                database.execSQL("UPDATE `turns` SET `status` = 'RETIRED', `finishedAt` = CASE WHEN `status` = 'RUNNING' AND `finishedAt` IS NULL THEN CAST(strftime('%s', 'now') AS INTEGER) * 1000 ELSE `finishedAt` END, `failureKind` = NULL, `retryable` = 0, `successfulSilence` = 0, `personaPrompt` = ''")
                database.execSQL("UPDATE `conversations` SET `currentCheckpointId` = 'empty:' || `id`, `unread` = 0, `historyRestoreCheckpointId` = NULL")
                database.execSQL("DELETE FROM `platform_inbound_segments`")
                database.execSQL("UPDATE `platform_inbound_inbox` SET `text` = '', `commandReceiptText` = NULL, `status` = CASE WHEN `status` IN ('STORED_CONTEXT', 'QUEUED', 'RUNNING', 'COMMAND_REPLY_PENDING') THEN 'STALE' WHEN `status` = 'COMMAND_REPLY_SENDING' THEN 'COMMAND_REPLY_UNKNOWN' ELSE `status` END, `updatedAtEpochMillis` = CASE WHEN `status` IN ('STORED_CONTEXT', 'QUEUED', 'RUNNING', 'COMMAND_REPLY_PENDING', 'COMMAND_REPLY_SENDING') THEN CAST(strftime('%s', 'now') AS INTEGER) * 1000 ELSE `updatedAtEpochMillis` END")
            }
        }

        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `session_control_intents` (
                        `controlId` TEXT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `executionId` TEXT NOT NULL,
                        `attemptId` TEXT NOT NULL,
                        `turnSequence` INTEGER NOT NULL,
                        `principalChannelId` TEXT NOT NULL,
                        `principalConversationId` TEXT NOT NULL,
                        `principalAccountId` TEXT,
                        `principalActorId` TEXT,
                        `action` TEXT NOT NULL,
                        `messageText` TEXT,
                        `createdAtEpochMillis` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `resultCode` TEXT,
                        `updatedAtEpochMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`controlId`),
                        FOREIGN KEY(`sessionId`) REFERENCES `conversations`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_session_control_intents_sessionId_status_createdAtEpochMillis` " +
                        "ON `session_control_intents` (`sessionId`, `status`, `createdAtEpochMillis`)",
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_session_control_intents_sessionId_executionId_attemptId_turnSequence` " +
                        "ON `session_control_intents` (`sessionId`, `executionId`, `attemptId`, `turnSequence`)",
                )
            }
        }

        internal val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """CREATE TABLE IF NOT EXISTS `session_continuations` (
                        `sessionId` TEXT NOT NULL, `executionId` TEXT NOT NULL,
                        `attemptId` TEXT NOT NULL, `turnSequence` INTEGER NOT NULL,
                        `checkpointId` TEXT NOT NULL, `suspension` TEXT NOT NULL,
                        `platformInboxId` TEXT, PRIMARY KEY(`sessionId`),
                        FOREIGN KEY(`sessionId`) REFERENCES `conversations`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )""".trimIndent(),
                )
                database.execSQL(
                    """CREATE TABLE IF NOT EXISTS `session_continuation_chunks` (
                        `sessionId` TEXT NOT NULL, `position` INTEGER NOT NULL, `bytes` BLOB NOT NULL,
                        PRIMARY KEY(`sessionId`, `position`),
                        FOREIGN KEY(`sessionId`) REFERENCES `session_continuations`(`sessionId`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )""".trimIndent(),
                )
            }
        }

        internal val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """CREATE TABLE `platform_owner_bindings_new` (
                        `pluginId` TEXT NOT NULL,
                        `installationInstanceId` TEXT NOT NULL,
                        `channelId` TEXT NOT NULL,
                        `accountId` TEXT NOT NULL,
                        `conversationId` TEXT NOT NULL,
                        `actorId` TEXT NOT NULL,
                        `ownerBound` INTEGER NOT NULL DEFAULT 1,
                        `autoGrantedPrivatePermission` INTEGER NOT NULL DEFAULT 0,
                        `updatedAtEpochMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`pluginId`, `installationInstanceId`, `accountId`)
                    )""".trimIndent(),
                )
                database.execSQL(
                    """INSERT INTO `platform_owner_bindings_new` (
                        `pluginId`, `installationInstanceId`, `channelId`, `accountId`, `conversationId`,
                        `actorId`, `ownerBound`, `autoGrantedPrivatePermission`, `updatedAtEpochMillis`
                    ) SELECT `pluginId`, `installationInstanceId`, `channelId`, `accountId`, `conversationId`,
                        `actorId`, `ownerBound`, `autoGrantedPrivatePermission`, `updatedAtEpochMillis`
                    FROM `platform_owner_bindings`""".trimIndent(),
                )
                database.execSQL("DROP TABLE `platform_owner_bindings`")
                database.execSQL("ALTER TABLE `platform_owner_bindings_new` RENAME TO `platform_owner_bindings`")
            }
        }

        internal val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `platform_inbound_inbox` ADD COLUMN `normalizedRouteJson` TEXT")
            }
        }

        internal val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `platform_inbound_inbox` ADD COLUMN `visibilityScopeId` TEXT")
            }
        }

        internal val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE TABLE IF NOT EXISTS `platform_account_policies` (`pluginId` TEXT NOT NULL, `installationInstanceId` TEXT NOT NULL, `accountId` TEXT NOT NULL, `revision` INTEGER NOT NULL, `settingsJson` TEXT NOT NULL, PRIMARY KEY(`pluginId`, `installationInstanceId`, `accountId`))")
                database.execSQL("CREATE TABLE IF NOT EXISTS `platform_hosting_states` (`pluginId` TEXT NOT NULL, `installationInstanceId` TEXT NOT NULL, `accountId` TEXT NOT NULL, `scopeId` TEXT NOT NULL, `firstUnansweredAt` INTEGER, `pausedUntil` INTEGER, PRIMARY KEY(`pluginId`, `installationInstanceId`, `accountId`, `scopeId`))")
            }
        }

        internal val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `platform_inbound_inbox` ADD COLUMN `routeScopeId` TEXT")
                database.execSQL("CREATE TABLE IF NOT EXISTS `platform_observed_actors` (`pluginId` TEXT NOT NULL, `installationInstanceId` TEXT NOT NULL, `accountId` TEXT NOT NULL, `actorId` TEXT NOT NULL, `routeJson` TEXT NOT NULL, PRIMARY KEY(`pluginId`, `installationInstanceId`, `accountId`, `actorId`))")
                database.execSQL("DROP INDEX IF EXISTS `index_platform_inbound_inbox_pluginId_channelId_accountId_conversationId_messageId`")
                database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_platform_inbound_inbox_pluginId_installationInstanceId_routeScopeId_messageId` ON `platform_inbound_inbox` (`pluginId`, `installationInstanceId`, `routeScopeId`, `messageId`)")
            }
        }

        internal val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `scheduled_task_run_inbox` ADD COLUMN `taskPayloadJson` TEXT")
                database.execSQL("ALTER TABLE `scheduled_task_run_inbox` ADD COLUMN `actionReceiptsJson` TEXT")
            }
        }

        internal val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `reply_deliveries` ADD COLUMN `targetMessageJson` TEXT")
            }
        }

        internal val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE TABLE IF NOT EXISTS `platform_rate_states` (`pluginId` TEXT NOT NULL, `installationInstanceId` TEXT NOT NULL, `accountId` TEXT NOT NULL, `scopeId` TEXT NOT NULL, `stateJson` TEXT NOT NULL, PRIMARY KEY(`pluginId`, `installationInstanceId`, `accountId`, `scopeId`))")
            }
        }

        internal val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("DROP TABLE IF EXISTS `platform_observed_actors`")
            }
        }

        internal val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(database: SupportSQLiteDatabase) {
                fun addColumnIfMissing(table: String, column: String) {
                    val exists = database.query("PRAGMA table_info(`$table`)").use { cursor ->
                        val name = cursor.getColumnIndexOrThrow("name")
                        var found = false
                        while (cursor.moveToNext()) if (cursor.getString(name) == column) found = true
                        found
                    }
                    if (!exists) database.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` TEXT")
                }
                addColumnIfMissing("messages", "normalizedMessageJson")
                addColumnIfMissing("platform_inbound_segments", "detailsJson")
            }
        }

        fun open(context: Context): ElymBotDatabase = open(context, "elymbot.db")

        internal fun open(context: Context, databaseName: String): ElymBotDatabase =
            Room.databaseBuilder(context.applicationContext, ElymBotDatabase::class.java, databaseName)
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10,
                    MIGRATION_10_11,
                    MIGRATION_11_12,
                    MIGRATION_12_13,
                    MIGRATION_13_14,
                    MIGRATION_14_15,
                    MIGRATION_15_16,
                    MIGRATION_16_17,
                    MIGRATION_17_18,
                    MIGRATION_18_19,
                    MIGRATION_19_20,
                    MIGRATION_20_21,
                    MIGRATION_21_22,
                    MIGRATION_22_23,
                )
                .build()
    }
}
