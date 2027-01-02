package com.elymbot.android.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

enum class ReplyDeliveryStatus {
    PENDING,
    SENDING,
    DELIVERED,
    FAILED,
    UNKNOWN,
    CANCELLED,
    STALE,
}

enum class ReplyDeliveryTargetKind {
    APP_TRANSCRIPT,
    PLATFORM,
}

@Entity(
    tableName = "reply_submissions",
    foreignKeys = [
        ForeignKey(
            entity = TurnEntity::class,
            parentColumns = ["sessionId", "sequence"],
            childColumns = ["sessionId", "turnSequence"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(
            value = [
                "sessionId",
                "executionId",
                "attemptId",
                "turnSequence",
                "toolStepOrdinal",
                "toolCallOrdinal",
                "messageOrdinal",
            ],
            unique = true,
        ),
        Index(value = ["sessionId", "turnSequence"]),
    ],
)
data class ReplySubmissionEntity(
    @PrimaryKey val messageId: String,
    val sessionId: String,
    val turnSequence: Long,
    val executionId: String,
    val attemptId: String,
    val toolStepOrdinal: Int,
    val toolCallOrdinal: Int,
    val messageOrdinal: Int,
    val toolCallId: String,
    val suggestedDelayMillis: Long,
    val historyVisibilityTargetKey: String,
    val acceptedAtEpochMillis: Long,
)

@Entity(
    tableName = "reply_deliveries",
    foreignKeys = [
        ForeignKey(
            entity = ReplySubmissionEntity::class,
            parentColumns = ["messageId"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["messageId", "targetKey"], unique = true),
        Index(value = ["status", "availableAtEpochMillis"]),
        Index(value = ["installationInstanceId", "status"]),
    ],
)
data class ReplyDeliveryEntity(
    @PrimaryKey val id: String,
    val messageId: String,
    val targetKey: String,
    val targetKind: String,
    val channelId: String?,
    val conversationId: String?,
    val accountId: String?,
    val actorId: String?,
    val pluginId: String?,
    val installationInstanceId: String?,
    val status: String,
    val historyVisibilityGate: Boolean,
    val availableAtEpochMillis: Long,
    val remoteMessageId: String?,
    val failureCode: String?,
    val updatedAtEpochMillis: Long,
    val targetMessageJson: String? = null,
)

data class ReplyDeliveryWithSubmission(
    @Embedded val delivery: ReplyDeliveryEntity,
    val sessionId: String,
    val turnSequence: Long,
    val executionId: String,
    val attemptId: String,
)

data class PendingAppTranscriptDelivery(
    @Embedded val delivery: ReplyDeliveryEntity,
    val sessionId: String,
    val turnSequence: Long,
    val messageIndex: Int,
)

data class PendingPlatformDelivery(
    @Embedded val delivery: ReplyDeliveryEntity,
    val sessionId: String,
    val turnSequence: Long,
    val messageIndex: Int,
    val acceptedAtEpochMillis: Long,
    val text: String,
)

data class DeliveredHistoryVisibilityMessage(
    val sessionId: String,
    val messageId: String,
    val turnSequence: Long,
    val messageIndex: Int,
    val text: String,
    val author: String?,
    val acceptedAtEpochMillis: Long,
    val deliveredAtEpochMillis: Long,
    val normalizedMessageJson: String?,
)

@Entity(
    tableName = "retired_reply_executions",
    primaryKeys = ["sessionId", "executionId", "attemptId"],
    indices = [Index(value = ["sessionId", "turnSequence"])],
)
data class RetiredReplyExecutionEntity(
    val sessionId: String,
    val executionId: String,
    val attemptId: String,
    val turnSequence: Long,
    val retiredAtEpochMillis: Long,
)

/** Receipt-only record retained after rollback removes the canonical transcript row. */
@Entity(
    tableName = "retired_reply_receipts",
    indices = [
        Index(value = ["sessionId", "messageId", "targetKey"], unique = true),
        Index(value = ["sessionId", "turnSequence"]),
    ],
)
data class RetiredReplyReceiptEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val turnSequence: Long,
    val messageId: String,
    val targetKey: String,
    val channelId: String,
    val conversationId: String,
    val accountId: String?,
    val actorId: String?,
    val pluginId: String,
    val installationInstanceId: String,
    val status: String,
    val remoteMessageId: String?,
    val retiredAtEpochMillis: Long,
)

data class DeliveredPlatformReplyBoundary(
    val remoteMessageId: String?,
    val deliveredAtEpochMillis: Long,
)

data class RetiredPlatformReplyBoundary(
    val remoteMessageId: String?,
)

data class ReplyExecutionIdentity(
    val sessionId: String,
    val turnSequence: Long,
    val executionId: String,
    val attemptId: String,
)

data class RetirableReplyDelivery(
    val sessionId: String,
    val turnSequence: Long,
    val messageId: String,
    val targetKey: String,
    val targetKind: String,
    val channelId: String?,
    val conversationId: String?,
    val accountId: String?,
    val actorId: String?,
    val pluginId: String?,
    val installationInstanceId: String?,
    val status: String,
    val remoteMessageId: String?,
)

@Dao
interface ReplySubmissionDao {
    @Query("""
        SELECT MAX(acceptedAtEpochMillis) FROM reply_submissions
        WHERE sessionId = :sessionId AND toolCallId LIKE 'manual:%'
    """)
    suspend fun latestManualAcceptedAt(sessionId: String): Long?

    @Query("SELECT * FROM reply_submissions WHERE messageId = :messageId LIMIT 1")
    suspend fun get(messageId: String): ReplySubmissionEntity?

    @Query(
        """
        SELECT * FROM reply_submissions
        WHERE sessionId = :sessionId AND executionId = :executionId AND attemptId = :attemptId
            AND turnSequence = :turnSequence AND toolStepOrdinal = :toolStepOrdinal
            AND toolCallOrdinal = :toolCallOrdinal
        ORDER BY messageOrdinal
        """,
    )
    suspend fun forCall(
        sessionId: String,
        executionId: String,
        attemptId: String,
        turnSequence: Long,
        toolStepOrdinal: Int,
        toolCallOrdinal: Int,
    ): List<ReplySubmissionEntity>

    @Query("""
        SELECT MAX(messageOrdinal) FROM reply_submissions
        WHERE sessionId = :sessionId AND executionId = :executionId AND attemptId = :attemptId
            AND turnSequence = :turnSequence AND toolStepOrdinal = :toolStepOrdinal
            AND toolCallOrdinal = :toolCallOrdinal
    """)
    suspend fun highestMessageOrdinalForCall(
        sessionId: String,
        executionId: String,
        attemptId: String,
        turnSequence: Long,
        toolStepOrdinal: Int,
        toolCallOrdinal: Int,
    ): Int?

    @Query(
        """
        SELECT sessionId, turnSequence, executionId, attemptId
        FROM reply_submissions
        WHERE sessionId = :sessionId AND turnSequence > :boundaryExclusive
        GROUP BY sessionId, turnSequence, executionId, attemptId
        """,
    )
    suspend fun executionIdentitiesAfter(
        sessionId: String,
        boundaryExclusive: Long,
    ): List<ReplyExecutionIdentity>

    @Query(
        """
        SELECT reply_submissions.sessionId AS sessionId,
            reply_submissions.turnSequence AS turnSequence,
            reply_submissions.messageId AS messageId,
            reply_deliveries.targetKey AS targetKey,
            reply_deliveries.targetKind AS targetKind,
            reply_deliveries.channelId AS channelId,
            reply_deliveries.conversationId AS conversationId,
            reply_deliveries.accountId AS accountId,
            reply_deliveries.actorId AS actorId,
            reply_deliveries.pluginId AS pluginId,
            reply_deliveries.installationInstanceId AS installationInstanceId,
            CASE WHEN reply_deliveries.status = 'SENDING' THEN 'UNKNOWN' ELSE reply_deliveries.status END AS status,
            reply_deliveries.remoteMessageId AS remoteMessageId
        FROM reply_submissions
        INNER JOIN reply_deliveries ON reply_deliveries.messageId = reply_submissions.messageId
        WHERE reply_submissions.sessionId = :sessionId
            AND (reply_submissions.turnSequence > :boundaryExclusive OR
                (reply_submissions.toolCallId LIKE 'manual:%' AND reply_submissions.acceptedAtEpochMillis > :checkpointCreatedAt))
            AND reply_deliveries.targetKind = 'PLATFORM'
            AND reply_deliveries.status IN ('UNKNOWN', 'SENDING')
        """,
    )
    suspend fun externalEffectsAfter(
        sessionId: String,
        boundaryExclusive: Long,
        checkpointCreatedAt: Long,
    ): List<RetirableReplyDelivery>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(item: ReplySubmissionEntity)

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM reply_submissions
            WHERE sessionId = :sessionId AND turnSequence BETWEEN :fromTurn AND :toTurn
                AND EXISTS (
                    SELECT 1 FROM reply_deliveries
                    WHERE reply_deliveries.messageId = reply_submissions.messageId
                        AND reply_deliveries.historyVisibilityGate = 1
                        AND reply_deliveries.status IN ('PENDING', 'SENDING', 'FAILED', 'UNKNOWN')
                )
        )
        """,
    )
    suspend fun hasIneligibleHistoryMessages(sessionId: String, fromTurn: Long, toTurn: Long): Boolean

    @Query(
        """
        SELECT reply_deliveries.*
        FROM reply_deliveries
        INNER JOIN reply_submissions ON reply_submissions.messageId = reply_deliveries.messageId
        WHERE reply_submissions.sessionId = :sessionId AND reply_submissions.turnSequence = :turnSequence
            AND reply_submissions.executionId = :executionId AND reply_submissions.attemptId = :attemptId
        ORDER BY reply_submissions.messageOrdinal, reply_deliveries.targetKey
        """,
    )
    suspend fun deliveriesForAttempt(
        sessionId: String,
        turnSequence: Long,
        executionId: String,
        attemptId: String,
    ): List<ReplyDeliveryEntity>

    /** The first Agent reply fixes its target. Manual replies have their own target. */
    @Query(
        """
        SELECT * FROM reply_submissions
        WHERE sessionId = :sessionId AND turnSequence = :turnSequence
            AND executionId = :executionId AND attemptId = :attemptId
            AND toolCallId NOT LIKE 'manual:%'
        ORDER BY acceptedAtEpochMillis, messageOrdinal
        LIMIT 1
        """,
    )
    suspend fun firstSubmissionForAttempt(
        sessionId: String,
        turnSequence: Long,
        executionId: String,
        attemptId: String,
    ): ReplySubmissionEntity?

    @Query(
        """
        SELECT reply_deliveries.availableAtEpochMillis
        FROM reply_submissions
        INNER JOIN reply_deliveries ON reply_deliveries.messageId = reply_submissions.messageId
        INNER JOIN messages ON messages.id = reply_submissions.messageId
        WHERE reply_submissions.sessionId = :sessionId
            AND reply_submissions.turnSequence = :turnSequence
            AND reply_submissions.executionId = :executionId
            AND reply_submissions.attemptId = :attemptId
            AND reply_deliveries.historyVisibilityGate = 1
        ORDER BY messages.messageIndex DESC
        LIMIT 1
        """,
    )
    suspend fun lastHistoryGateAvailableAtForExecution(
        sessionId: String,
        turnSequence: Long,
        executionId: String,
        attemptId: String,
    ): Long?

    @Query("SELECT sessionId FROM reply_submissions WHERE messageId = :messageId LIMIT 1")
    suspend fun sessionForMessage(messageId: String): String?
}

@Dao
interface ReplyDeliveryDao {
    @Query("SELECT * FROM attachments WHERE messageId = :messageId")
    suspend fun replyAttachments(messageId: String): List<AttachmentEntity>

    @Query("""SELECT * FROM reply_deliveries WHERE pluginId = :plugin AND installationInstanceId = :instance
        AND accountId = :account AND targetKind = 'PLATFORM' AND status = 'PENDING' AND targetKey NOT LIKE 'manual:%'""")
    suspend fun pendingForPlatform(plugin: String, instance: String, account: String): List<ReplyDeliveryEntity>

    @Query("UPDATE reply_deliveries SET status = 'CANCELLED', updatedAtEpochMillis = :now WHERE id = :id AND status = 'PENDING' AND targetKey NOT LIKE 'manual:%'")
    suspend fun cancelAutomaticPending(id: String, now: Long): Int

    @Query("""SELECT EXISTS(SELECT 1 FROM reply_deliveries d JOIN reply_submissions s ON s.messageId = d.messageId
        WHERE s.sessionId = :session AND s.turnSequence = :turn AND d.targetKind = 'PLATFORM' AND d.status = 'DELIVERED')""")
    suspend fun hasDeliveredPlatformForTurn(session: String, turn: Long): Boolean

    @Query("""
        SELECT EXISTS(SELECT 1 FROM reply_deliveries d JOIN reply_submissions s ON s.messageId = d.messageId
        WHERE s.sessionId = :session AND s.turnSequence = :turn AND d.targetKind = 'PLATFORM'
        AND d.status IN ('PENDING', 'SENDING'))
    """)
    suspend fun hasPendingPlatformForTurn(session: String, turn: Long): Boolean

    @Query(
        """
        SELECT delivery.remoteMessageId AS remoteMessageId,
            delivery.updatedAtEpochMillis AS deliveredAtEpochMillis
        FROM reply_deliveries delivery
        INNER JOIN reply_submissions submission ON submission.messageId = delivery.messageId
        INNER JOIN messages ON messages.id = delivery.messageId
        WHERE delivery.targetKind = 'PLATFORM'
            AND delivery.status = 'DELIVERED'
            AND delivery.remoteMessageId IS NOT NULL
            AND LENGTH(TRIM(delivery.remoteMessageId)) > 0
            AND messages.category IN ('OUTBOX', 'PROJECTED_REPLY')
            AND delivery.pluginId = :pluginId
            AND delivery.installationInstanceId = :installationInstanceId
            AND delivery.channelId = :channelId
            AND delivery.accountId = :accountId
            AND delivery.conversationId = :conversationId
            AND (:includeAnyActor OR
                ((:actorId IS NULL AND delivery.actorId IS NULL) OR delivery.actorId = :actorId))
            AND delivery.updatedAtEpochMillis = (
                SELECT MAX(candidate.updatedAtEpochMillis)
                FROM reply_deliveries candidate
                INNER JOIN reply_submissions candidateSubmission ON candidateSubmission.messageId = candidate.messageId
                INNER JOIN messages candidateMessage ON candidateMessage.id = candidate.messageId
                WHERE candidate.targetKind = 'PLATFORM'
                    AND candidate.status = 'DELIVERED'
                    AND candidate.remoteMessageId IS NOT NULL
                    AND LENGTH(TRIM(candidate.remoteMessageId)) > 0
                    AND candidateMessage.category IN ('OUTBOX', 'PROJECTED_REPLY')
                    AND candidate.pluginId = :pluginId
                    AND candidate.installationInstanceId = :installationInstanceId
                    AND candidate.channelId = :channelId
                    AND candidate.accountId = :accountId
                    AND candidate.conversationId = :conversationId
                    AND (:includeAnyActor OR
                        ((:actorId IS NULL AND candidate.actorId IS NULL) OR candidate.actorId = :actorId))
            )
        ORDER BY delivery.remoteMessageId
        """,
    )
    suspend fun latestDeliveredPlatformReplyBoundaries(
        pluginId: String,
        installationInstanceId: String,
        channelId: String,
        accountId: String,
        conversationId: String,
        actorId: String?,
        includeAnyActor: Boolean,
    ): List<DeliveredPlatformReplyBoundary>

    @Query(
        """
        SELECT reply_submissions.sessionId AS sessionId,
            reply_submissions.messageId AS messageId,
            reply_submissions.turnSequence AS turnSequence,
            messages.messageIndex AS messageIndex,
            messages.text AS text,
            messages.author AS author,
            messages.normalizedMessageJson AS normalizedMessageJson,
            reply_submissions.acceptedAtEpochMillis AS acceptedAtEpochMillis,
            MIN(reply_deliveries.updatedAtEpochMillis) AS deliveredAtEpochMillis
        FROM reply_deliveries
        INNER JOIN reply_submissions ON reply_submissions.messageId = reply_deliveries.messageId
        INNER JOIN messages ON messages.id = reply_submissions.messageId
        WHERE reply_deliveries.historyVisibilityGate = 1 AND reply_deliveries.status = 'DELIVERED'
            AND messages.category = 'OUTBOX' AND (LENGTH(TRIM(messages.text)) > 0 OR messages.normalizedMessageJson IS NOT NULL)
            AND NOT EXISTS (
                SELECT 1 FROM retired_reply_executions retired
                WHERE retired.sessionId = reply_submissions.sessionId
                    AND retired.executionId = reply_submissions.executionId
                    AND retired.attemptId = reply_submissions.attemptId
            )
        GROUP BY reply_submissions.sessionId, reply_submissions.messageId
        """,
    )
    suspend fun deliveredHistoryVisibilityMessages(): List<DeliveredHistoryVisibilityMessage>

    @Query(
        """
        SELECT reply_submissions.sessionId AS sessionId,
            reply_submissions.messageId AS messageId,
            reply_submissions.turnSequence AS turnSequence,
            messages.messageIndex AS messageIndex,
            messages.text AS text,
            messages.author AS author,
            messages.normalizedMessageJson AS normalizedMessageJson,
            reply_submissions.acceptedAtEpochMillis AS acceptedAtEpochMillis,
            MIN(reply_deliveries.updatedAtEpochMillis) AS deliveredAtEpochMillis
        FROM reply_deliveries
        INNER JOIN reply_submissions ON reply_submissions.messageId = reply_deliveries.messageId
        INNER JOIN messages ON messages.id = reply_submissions.messageId
        WHERE reply_submissions.sessionId = :sessionId
            AND reply_deliveries.historyVisibilityGate = 1 AND reply_deliveries.status = 'DELIVERED'
            AND messages.category = 'OUTBOX' AND (LENGTH(TRIM(messages.text)) > 0 OR messages.normalizedMessageJson IS NOT NULL)
            AND NOT EXISTS (
                SELECT 1 FROM retired_reply_executions retired
                WHERE retired.sessionId = reply_submissions.sessionId
                    AND retired.executionId = reply_submissions.executionId
                    AND retired.attemptId = reply_submissions.attemptId
            )
        GROUP BY reply_submissions.sessionId, reply_submissions.messageId
        """,
    )
    suspend fun deliveredHistoryVisibilityMessagesForSession(
        sessionId: String,
    ): List<DeliveredHistoryVisibilityMessage>

    @Query(
        """
        SELECT reply_submissions.sessionId AS sessionId,
            reply_submissions.messageId AS messageId,
            reply_submissions.turnSequence AS turnSequence,
            messages.messageIndex AS messageIndex,
            messages.text AS text,
            messages.author AS author,
            messages.normalizedMessageJson AS normalizedMessageJson,
            reply_submissions.acceptedAtEpochMillis AS acceptedAtEpochMillis,
            MIN(reply_deliveries.updatedAtEpochMillis) AS deliveredAtEpochMillis
        FROM reply_deliveries
        INNER JOIN reply_submissions ON reply_submissions.messageId = reply_deliveries.messageId
        INNER JOIN messages ON messages.id = reply_submissions.messageId
        WHERE reply_submissions.sessionId = :sessionId AND reply_submissions.messageId = :messageId
            AND reply_deliveries.historyVisibilityGate = 1 AND reply_deliveries.status = 'DELIVERED'
            AND messages.category = 'OUTBOX' AND (LENGTH(TRIM(messages.text)) > 0 OR messages.normalizedMessageJson IS NOT NULL)
            AND NOT EXISTS (
                SELECT 1 FROM retired_reply_executions retired
                WHERE retired.sessionId = reply_submissions.sessionId
                    AND retired.executionId = reply_submissions.executionId
                    AND retired.attemptId = reply_submissions.attemptId
            )
        GROUP BY reply_submissions.sessionId, reply_submissions.messageId
        LIMIT 1
        """,
    )
    suspend fun deliveredHistoryVisibilityMessage(
        sessionId: String,
        messageId: String,
    ): DeliveredHistoryVisibilityMessage?

    @Query(
        """
        SELECT reply_deliveries.*,
            reply_submissions.sessionId AS sessionId,
            reply_submissions.turnSequence AS turnSequence,
            reply_submissions.executionId AS executionId,
            reply_submissions.attemptId AS attemptId
        FROM reply_deliveries
        INNER JOIN reply_submissions ON reply_submissions.messageId = reply_deliveries.messageId
        INNER JOIN messages ON messages.id = reply_deliveries.messageId
        WHERE reply_submissions.sessionId = :sessionId
        ORDER BY messages.turnSequence, messages.messageIndex, reply_deliveries.targetKey
        """,
    )
    fun observeForSession(sessionId: String): Flow<List<ReplyDeliveryWithSubmission>>

    @Query("SELECT * FROM reply_deliveries WHERE messageId = :messageId ORDER BY targetKey")
    suspend fun forMessage(messageId: String): List<ReplyDeliveryEntity>

    @Query("SELECT * FROM reply_deliveries WHERE id = :id")
    suspend fun get(id: String): ReplyDeliveryEntity?

    @Query(
        """
        SELECT reply_deliveries.*
        FROM reply_deliveries
        INNER JOIN reply_submissions ON reply_submissions.messageId = reply_deliveries.messageId
        INNER JOIN messages ON messages.id = reply_deliveries.messageId
        WHERE reply_deliveries.status = 'PENDING'
        ORDER BY reply_submissions.acceptedAtEpochMillis, messages.sessionId, messages.turnSequence,
            messages.messageIndex, reply_deliveries.targetKey
        """,
    )
    fun observePending(): Flow<List<ReplyDeliveryEntity>>

    @Query(
        """
        SELECT reply_deliveries.*,
            reply_submissions.sessionId AS sessionId,
            reply_submissions.turnSequence AS turnSequence,
            messages.messageIndex AS messageIndex
        FROM reply_deliveries
        INNER JOIN reply_submissions ON reply_submissions.messageId = reply_deliveries.messageId
        INNER JOIN messages ON messages.id = reply_deliveries.messageId
        WHERE reply_deliveries.status = 'PENDING' AND reply_deliveries.targetKind = 'APP_TRANSCRIPT'
        ORDER BY messages.sessionId, messages.turnSequence, messages.messageIndex
        """,
    )
    fun observePendingAppTranscript(): Flow<List<PendingAppTranscriptDelivery>>

    @Query(
        """
        SELECT reply_deliveries.*,
            reply_submissions.sessionId AS sessionId,
            reply_submissions.turnSequence AS turnSequence,
            messages.messageIndex AS messageIndex
        FROM reply_deliveries
        INNER JOIN reply_submissions ON reply_submissions.messageId = reply_deliveries.messageId
        INNER JOIN messages ON messages.id = reply_deliveries.messageId
        WHERE reply_deliveries.status = 'PENDING' AND reply_deliveries.targetKind = 'APP_TRANSCRIPT'
        ORDER BY messages.sessionId, messages.turnSequence, messages.messageIndex
        """,
    )
    suspend fun pendingAppTranscriptSnapshot(): List<PendingAppTranscriptDelivery>

    @Query(
        """
        SELECT reply_deliveries.*,
            reply_submissions.sessionId AS sessionId,
            reply_submissions.turnSequence AS turnSequence,
            reply_submissions.acceptedAtEpochMillis AS acceptedAtEpochMillis,
            messages.messageIndex AS messageIndex,
            messages.text AS text
        FROM reply_deliveries
        INNER JOIN reply_submissions ON reply_submissions.messageId = reply_deliveries.messageId
        INNER JOIN messages ON messages.id = reply_deliveries.messageId
        WHERE reply_deliveries.status = 'PENDING' AND reply_deliveries.targetKind = 'PLATFORM'
        ORDER BY reply_deliveries.availableAtEpochMillis, reply_submissions.acceptedAtEpochMillis,
            messages.sessionId, messages.turnSequence, messages.messageIndex, reply_deliveries.targetKey
        """,
    )
    fun observePendingPlatform(): Flow<List<PendingPlatformDelivery>>

    @Query(
        """
        SELECT reply_deliveries.*,
            reply_submissions.sessionId AS sessionId,
            reply_submissions.turnSequence AS turnSequence,
            reply_submissions.acceptedAtEpochMillis AS acceptedAtEpochMillis,
            messages.messageIndex AS messageIndex,
            messages.text AS text
        FROM reply_deliveries
        INNER JOIN reply_submissions ON reply_submissions.messageId = reply_deliveries.messageId
        INNER JOIN messages ON messages.id = reply_deliveries.messageId
        WHERE reply_deliveries.status = 'PENDING' AND reply_deliveries.targetKind = 'PLATFORM'
        ORDER BY reply_submissions.acceptedAtEpochMillis,
            messages.sessionId, messages.turnSequence, messages.messageIndex, reply_deliveries.targetKey
        """,
    )
    suspend fun pendingPlatformSnapshot(): List<PendingPlatformDelivery>

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM reply_deliveries
            INNER JOIN reply_submissions ON reply_submissions.messageId = reply_deliveries.messageId
            WHERE reply_submissions.sessionId = :sessionId
                AND reply_submissions.turnSequence = :turnSequence
                AND (
                    (reply_deliveries.targetKind = 'APP_TRANSCRIPT' AND reply_deliveries.status = 'DELIVERED')
                    OR (reply_deliveries.targetKind = 'PLATFORM' AND reply_deliveries.status IN ('DELIVERED', 'UNKNOWN', 'SENDING'))
                )
        )
        """,
    )
    suspend fun hasVisibleOrPossibleEffectInTurn(sessionId: String, turnSequence: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM reply_submissions WHERE messageId = :messageId)")
    suspend fun isCanonicalReply(messageId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM reply_deliveries WHERE messageId = :messageId AND status = 'DELIVERED' AND (targetKind = 'APP_TRANSCRIPT' OR historyVisibilityGate = 1))")
    suspend fun hasDeliveredTranscriptReply(messageId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM reply_deliveries WHERE messageId = :messageId AND historyVisibilityGate = 1 AND status = 'DELIVERED')")
    suspend fun hasDeliveredHistoryGate(messageId: String): Boolean

    @Query("UPDATE reply_deliveries SET status = 'SENDING', updatedAtEpochMillis = :now WHERE id = :id AND status = 'PENDING'")
    suspend fun markSending(id: String, now: Long): Int

    @Query("UPDATE reply_deliveries SET status = 'SENDING', updatedAtEpochMillis = :now WHERE id = :id AND status = 'PENDING' AND availableAtEpochMillis <= :now")
    suspend fun markPlatformSendingIfDue(id: String, now: Long): Int

    @Query("UPDATE reply_deliveries SET status = 'DELIVERED', updatedAtEpochMillis = :now WHERE id = :id AND targetKind = 'APP_TRANSCRIPT' AND status = 'PENDING' AND availableAtEpochMillis <= :now")
    suspend fun releaseDueAppTranscript(id: String, now: Long): Int

    @Query("UPDATE reply_deliveries SET status = :status, remoteMessageId = :remoteMessageId, failureCode = :failureCode, updatedAtEpochMillis = :now WHERE id = :id AND status IN ('SENDING', 'UNKNOWN')")
    suspend fun resolveAttempt(
        id: String,
        status: String,
        remoteMessageId: String?,
        failureCode: String?,
        now: Long,
    ): Int

    @Query("""
        UPDATE reply_deliveries SET status = 'PENDING', failureCode = NULL, remoteMessageId = NULL,
            targetMessageJson = :targetMessageJson, updatedAtEpochMillis = :now
        WHERE id = :deliveryId AND messageId = :messageId AND status = 'FAILED'
            AND failureCode IS :expectedFailureCode AND targetMessageJson IS :expectedTargetMessageJson
    """)
    suspend fun retryConfirmedFailure(
        messageId: String,
        deliveryId: String,
        expectedFailureCode: String?,
        expectedTargetMessageJson: String?,
        targetMessageJson: String?,
        now: Long,
    ): Int

    @Query("""
        UPDATE reply_deliveries SET status = 'CANCELLED', updatedAtEpochMillis = :now
        WHERE id = :deliveryId AND messageId = :messageId AND targetKind = 'PLATFORM'
            AND targetKey LIKE 'manual:%' AND status = 'FAILED'
            AND messageId IN (
                SELECT messageId FROM reply_submissions WHERE sessionId = :sessionId AND toolCallId LIKE 'manual:%'
            )
    """)
    suspend fun dismissFailedManual(sessionId: String, messageId: String, deliveryId: String, now: Long): Int

    @Query("""
        UPDATE reply_deliveries SET historyVisibilityGate = 0,
            status = CASE WHEN status IN ('PENDING', 'FAILED') THEN 'CANCELLED' ELSE status END,
            updatedAtEpochMillis = CASE WHEN status IN ('PENDING', 'FAILED') THEN :now ELSE updatedAtEpochMillis END
        WHERE targetKind = 'PLATFORM' AND targetKey LIKE 'manual:%'
            AND messageId IN (
                SELECT messageId FROM reply_submissions WHERE sessionId = :sessionId AND toolCallId LIKE 'manual:%'
                    AND acceptedAtEpochMillis > :checkpointCreatedAt
            )
    """)
    suspend fun retireManualAfterCheckpoint(sessionId: String, checkpointCreatedAt: Long, now: Long): Int

    @Query("""
        SELECT DISTINCT s.messageId FROM reply_submissions s
        INNER JOIN reply_deliveries d ON d.messageId = s.messageId
        WHERE s.sessionId = :sessionId AND s.toolCallId LIKE 'manual:%'
            AND d.targetKind = 'PLATFORM' AND d.targetKey LIKE 'manual:%' AND d.historyVisibilityGate = 0
    """)
    suspend fun retiredManualMessageIds(sessionId: String): List<String>

    @Query("UPDATE reply_deliveries SET status = 'CANCELLED', updatedAtEpochMillis = :now WHERE messageId IN (SELECT messageId FROM reply_submissions WHERE sessionId = :sessionId) AND status = 'PENDING'")
    suspend fun cancelPendingForSession(sessionId: String, now: Long): Int

    @Query("UPDATE reply_deliveries SET status = 'UNKNOWN', updatedAtEpochMillis = :now WHERE messageId IN (SELECT messageId FROM reply_submissions WHERE sessionId = :sessionId) AND status = 'SENDING'")
    suspend fun markSendingUnknownForSession(sessionId: String, now: Long): Int

    @Query("UPDATE reply_deliveries SET status = 'CANCELLED', updatedAtEpochMillis = :now WHERE messageId IN (SELECT messageId FROM reply_submissions WHERE sessionId = :sessionId AND executionId = :executionId AND attemptId = :attemptId AND toolCallId NOT LIKE 'manual:%') AND status = 'PENDING'")
    suspend fun cancelPendingForAttempt(sessionId: String, executionId: String, attemptId: String, now: Long): Int

    @Query("UPDATE reply_deliveries SET status = 'UNKNOWN', updatedAtEpochMillis = :now WHERE messageId IN (SELECT messageId FROM reply_submissions WHERE sessionId = :sessionId AND executionId = :executionId AND attemptId = :attemptId) AND status = 'SENDING'")
    suspend fun markSendingUnknownForAttempt(sessionId: String, executionId: String, attemptId: String, now: Long): Int

    @Query("UPDATE reply_deliveries SET status = 'CANCELLED', updatedAtEpochMillis = :now WHERE messageId IN (SELECT messageId FROM reply_submissions WHERE sessionId = :sessionId AND turnSequence = :turnSequence) AND status = 'PENDING'")
    suspend fun cancelPendingForTurn(sessionId: String, turnSequence: Long, now: Long): Int

    @Query("UPDATE reply_deliveries SET status = 'UNKNOWN', updatedAtEpochMillis = :now WHERE messageId IN (SELECT messageId FROM reply_submissions WHERE sessionId = :sessionId AND turnSequence = :turnSequence) AND status = 'SENDING'")
    suspend fun markSendingUnknownForTurn(sessionId: String, turnSequence: Long, now: Long): Int

    @Query("UPDATE reply_deliveries SET status = 'UNKNOWN', updatedAtEpochMillis = :now WHERE status = 'SENDING'")
    suspend fun recoverSendingAsUnknown(now: Long): Int

    @Query("UPDATE reply_deliveries SET status = 'STALE', updatedAtEpochMillis = :now WHERE pluginId = :pluginId AND installationInstanceId = :instanceId AND status = 'PENDING'")
    suspend fun markPendingStaleForInstallation(pluginId: String, instanceId: String, now: Long): Int

    @Query("UPDATE reply_deliveries SET status = 'STALE', failureCode = :failureCode, updatedAtEpochMillis = :now WHERE id = :id AND status = 'PENDING'")
    suspend fun markPendingStale(id: String, failureCode: String, now: Long): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(item: ReplyDeliveryEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(items: List<ReplyDeliveryEntity>)
}

@Dao
interface RetiredReplyDao {
    @Query(
        """
        SELECT DISTINCT receipt.remoteMessageId AS remoteMessageId
        FROM retired_reply_receipts receipt
        WHERE receipt.status = 'DELIVERED'
            AND receipt.remoteMessageId IS NOT NULL
            AND LENGTH(TRIM(receipt.remoteMessageId)) > 0
            AND receipt.pluginId = :pluginId
            AND receipt.installationInstanceId = :installationInstanceId
            AND receipt.channelId = :channelId
            AND receipt.accountId = :accountId
            AND receipt.conversationId = :conversationId
            AND (:includeAnyActor OR
                ((:actorId IS NULL AND receipt.actorId IS NULL) OR receipt.actorId = :actorId))
        ORDER BY receipt.remoteMessageId
        LIMIT 2
        """,
    )
    suspend fun deliveredPlatformReplyReceiptIds(
        pluginId: String,
        installationInstanceId: String,
        channelId: String,
        accountId: String,
        conversationId: String,
        actorId: String?,
        includeAnyActor: Boolean,
    ): List<RetiredPlatformReplyBoundary>

    @Query("SELECT EXISTS(SELECT 1 FROM retired_reply_executions WHERE sessionId = :sessionId AND executionId = :executionId AND attemptId = :attemptId)")
    suspend fun isRetired(sessionId: String, executionId: String, attemptId: String): Boolean

    @Query("SELECT * FROM retired_reply_executions WHERE sessionId = :sessionId ORDER BY turnSequence, retiredAtEpochMillis")
    suspend fun executionsForSession(sessionId: String): List<RetiredReplyExecutionEntity>

    @Query("SELECT * FROM retired_reply_receipts WHERE sessionId = :sessionId ORDER BY turnSequence, messageId, targetKey")
    fun observeReceiptsForSession(sessionId: String): Flow<List<RetiredReplyReceiptEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun retireExecutions(items: List<RetiredReplyExecutionEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReceipts(items: List<RetiredReplyReceiptEntity>)

    @Query("DELETE FROM retired_reply_receipts WHERE sessionId = :sessionId AND status = 'DELIVERED'")
    suspend fun deleteDeliveredReceiptsForSession(sessionId: String)

    @Query("UPDATE retired_reply_receipts SET status = :status, remoteMessageId = :remoteMessageId WHERE sessionId = :sessionId AND messageId = :messageId AND targetKey = :targetKey AND status = 'UNKNOWN'")
    suspend fun resolveReceipt(
        sessionId: String,
        messageId: String,
        targetKey: String,
        status: String,
        remoteMessageId: String?,
    ): Int

    @Query("DELETE FROM retired_reply_executions WHERE sessionId IN (:sessionIds)")
    suspend fun deleteExecutionsForSessions(sessionIds: List<String>)

    @Query("DELETE FROM retired_reply_receipts WHERE sessionId IN (:sessionIds)")
    suspend fun deleteReceiptsForSessions(sessionIds: List<String>)
}
