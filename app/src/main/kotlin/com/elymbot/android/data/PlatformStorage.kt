package com.elymbot.android.data

import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** A host-owned mapping from one normalized external route to one read-only App conversation. */
@Entity(
    tableName = "platform_conversation_bindings",
    primaryKeys = ["pluginId", "channelId", "accountId", "conversationId"],
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["sessionId"], unique = true)],
)
data class PlatformConversationBindingEntity(
    val pluginId: String,
    val installationInstanceId: String,
    val channelId: String,
    val accountId: String,
    val conversationId: String,
    val actorId: String,
    val sessionId: String,
    val historyVisibility: String,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

@Entity(tableName = "platform_owner_bindings")
data class PlatformOwnerBindingEntity(
    @PrimaryKey val pluginId: String,
    val installationInstanceId: String,
    val channelId: String,
    val accountId: String,
    val conversationId: String,
    val actorId: String,
    @ColumnInfo(defaultValue = "1") val ownerBound: Boolean = true,
    @ColumnInfo(defaultValue = "0") val autoGrantedPrivatePermission: Boolean = false,
    val updatedAtEpochMillis: Long,
)

/** Stable inbound idempotency record and durable queue for accepted platform messages. */
@Entity(
    tableName = "platform_inbound_inbox",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["pluginId", "channelId", "accountId", "conversationId", "messageId"], unique = true),
        Index(value = ["sessionId", "status", "receivedAtEpochMillis"]),
        Index(value = ["accountId", "conversationId", "installationInstanceId", "receivedAtEpochMillis"]),
    ],
)
data class PlatformInboundInboxEntity(
    @PrimaryKey val id: String,
    val pluginId: String,
    val installationInstanceId: String,
    val channelId: String,
    val accountId: String,
    val conversationId: String,
    val actorId: String,
    val messageId: String,
    val sessionId: String,
    val processing: String,
    val historyVisibility: String,
    val policyRevision: Long,
    val status: String,
    val text: String,
    val commandReceiptText: String? = null,
    val targetChannelId: String?,
    val targetConversationId: String?,
    val targetAccountId: String?,
    val targetActorId: String?,
    val referenceMessageId: String?,
    val turnSequence: Long?,
    val receivedAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

/** Ordered host-owned projection of the normalized message, including unsupported media metadata. */
@Entity(
    tableName = "platform_inbound_segments",
    primaryKeys = ["inboxId", "segmentIndex"],
    foreignKeys = [
        ForeignKey(
            entity = PlatformInboundInboxEntity::class,
            parentColumns = ["id"],
            childColumns = ["inboxId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["inboxId"])],
)
data class PlatformInboundSegmentEntity(
    val inboxId: String,
    val segmentIndex: Int,
    val kind: String,
    val textValue: String?,
    val resourceId: String?,
    val mediaType: String?,
    val displayName: String?,
    val declaredSizeBytes: Long?,
    val privatePath: String?,
    val byteSize: Long?,
    val projectionStatus: String,
)

/** Source and original reply route for a platform-created Agent turn. */
@Entity(
    tableName = "platform_turn_routes",
    primaryKeys = ["sessionId", "turnSequence"],
    foreignKeys = [
        ForeignKey(
            entity = TurnEntity::class,
            parentColumns = ["sessionId", "sequence"],
            childColumns = ["sessionId", "turnSequence"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["pluginId", "installationInstanceId", "channelId", "accountId"])],
)
data class PlatformTurnRouteEntity(
    val sessionId: String,
    val turnSequence: Long,
    val pluginId: String,
    val installationInstanceId: String,
    val channelId: String,
    val accountId: String,
    val conversationId: String,
    val actorId: String,
    val targetChannelId: String,
    val targetConversationId: String,
    val targetAccountId: String,
    val targetActorId: String,
    val referenceMessageId: String?,
)

@Entity(tableName = "platform_launch_selection")
data class PlatformLaunchSelectionEntity(
    @PrimaryKey val key: Int = SINGLETON_KEY,
    val pluginIds: String,
) {
    companion object {
        const val SINGLETON_KEY = 1
    }
}

/** QQ identities seen in authenticated inbound traffic, scoped to the exact active account and install. */
@Entity(
    tableName = "qq_observed_candidates",
    primaryKeys = [
        "pluginId",
        "channelId",
        "accountId",
        "installationInstanceId",
        "candidateKind",
        "scopeId",
        "candidateId",
    ],
)
data class QqObservedCandidateEntity(
    val pluginId: String,
    val channelId: String,
    val accountId: String,
    val installationInstanceId: String,
    val candidateKind: String,
    val scopeId: String,
    val candidateId: String,
    val displayName: String?,
)

data class PlatformInboundTurnTime(
    val turnSequence: Long?,
    val receivedAtEpochMillis: Long,
    val inboxId: String,
)

data class PlatformInboundTurnSource(
    val inboxId: String,
    val messageId: String,
    val receivedAtEpochMillis: Long,
)

internal object PlatformCommandReceiptStatus {
    const val PENDING = "COMMAND_REPLY_PENDING"
    const val SENDING = "COMMAND_REPLY_SENDING"
    const val DELIVERED = "COMMAND_REPLY_DELIVERED"
    const val FAILED = "COMMAND_REPLY_FAILED"
    const val UNKNOWN = "COMMAND_REPLY_UNKNOWN"
}

@Dao
interface PlatformRouteDao {
    @Query(
        """
        SELECT inbox.receivedAtEpochMillis
        FROM platform_turn_routes route
        INNER JOIN platform_inbound_inbox inbox
            ON inbox.sessionId = route.sessionId AND inbox.turnSequence = route.turnSequence
            AND inbox.pluginId = route.pluginId AND inbox.installationInstanceId = route.installationInstanceId
            AND inbox.channelId = route.channelId AND inbox.accountId = route.accountId
            AND inbox.conversationId = route.conversationId AND inbox.actorId = route.actorId
        WHERE route.sessionId = :sessionId AND route.turnSequence = :turnSequence
            AND inbox.status = 'RUNNING'
        ORDER BY inbox.receivedAtEpochMillis, inbox.id
        LIMIT 1
        """,
    )
    suspend fun runningTriggeredTurnReceivedAt(sessionId: String, turnSequence: Long): Long?

    @Query(
        """
        SELECT id AS inboxId, messageId, receivedAtEpochMillis
        FROM platform_inbound_inbox
        WHERE sessionId = :sessionId AND turnSequence = :turnSequence
            AND processing = 'TRIGGER_AGENT'
        ORDER BY CASE WHEN status = 'RUNNING' THEN 1 ELSE 0 END DESC,
            updatedAtEpochMillis DESC, receivedAtEpochMillis DESC, id DESC
        """,
    )
    suspend fun triggeredTurnSources(sessionId: String, turnSequence: Long): List<PlatformInboundTurnSource>

    @Query(
        "SELECT * FROM platform_conversation_bindings " +
            "WHERE pluginId = :pluginId AND channelId = :channelId " +
            "AND accountId = :accountId AND conversationId = :conversationId LIMIT 1",
    )
    suspend fun getBinding(
        pluginId: String,
        channelId: String,
        accountId: String,
        conversationId: String,
    ): PlatformConversationBindingEntity?

    @Query("SELECT * FROM platform_owner_bindings WHERE pluginId = :pluginId LIMIT 1")
    suspend fun getOwnerBinding(pluginId: String): PlatformOwnerBindingEntity?

    @Query("SELECT * FROM platform_owner_bindings WHERE pluginId = :pluginId LIMIT 1")
    fun observeOwnerBinding(pluginId: String): Flow<PlatformOwnerBindingEntity?>

    @Query("SELECT * FROM platform_conversation_bindings WHERE sessionId = :sessionId LIMIT 1")
    suspend fun getForSession(sessionId: String): PlatformConversationBindingEntity?

    @Query(
        """
        SELECT b.* FROM platform_conversation_bindings b
        INNER JOIN conversations c ON c.id = b.sessionId
        WHERE b.pluginId = :pluginId
            AND b.installationInstanceId = :installationInstanceId
            AND b.channelId = :channelId
            AND b.accountId = :accountId
            AND c.kind = 'DEDICATED'
        ORDER BY b.channelId, b.accountId, b.conversationId, b.actorId, b.sessionId
        """,
    )
    suspend fun dedicatedHistoryBindings(
        pluginId: String,
        installationInstanceId: String,
        channelId: String,
        accountId: String,
    ): List<PlatformConversationBindingEntity>

    @Query("SELECT * FROM platform_conversation_bindings WHERE sessionId = :sessionId LIMIT 1")
    fun observeForSession(sessionId: String): Flow<PlatformConversationBindingEntity?>

    @Query(
        "SELECT * FROM platform_inbound_inbox WHERE sessionId = :sessionId " +
            "AND processing = 'CONTEXT_ONLY' AND historyVisibility = 'GROUP_PUBLIC' " +
            "AND status = 'STORED_CONTEXT' ORDER BY receivedAtEpochMillis, id",
    )
    fun observeGroupContextForSession(sessionId: String): Flow<List<PlatformInboundInboxEntity>>

    @Query(
        "SELECT turnSequence, receivedAtEpochMillis, id AS inboxId FROM platform_inbound_inbox " +
            "WHERE sessionId = :sessionId AND processing = 'TRIGGER_AGENT' AND turnSequence IS NOT NULL " +
            "ORDER BY receivedAtEpochMillis, id",
    )
    fun observeTriggeredTurnTimes(sessionId: String): Flow<List<PlatformInboundTurnTime>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBinding(item: PlatformConversationBindingEntity): Long

    @Update
    suspend fun updateBinding(item: PlatformConversationBindingEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOwnerBinding(item: PlatformOwnerBindingEntity)

    @Query("DELETE FROM platform_owner_bindings WHERE pluginId = :pluginId")
    suspend fun deleteOwnerBinding(pluginId: String): Int

    @Query(
        "UPDATE platform_owner_bindings SET ownerBound = 0, autoGrantedPrivatePermission = :autoGrantedPrivatePermission, " +
            "updatedAtEpochMillis = :now WHERE pluginId = :pluginId",
    )
    suspend fun markOwnerUnbound(pluginId: String, autoGrantedPrivatePermission: Boolean, now: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertInbound(item: PlatformInboundInboxEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertInboundSegments(items: List<PlatformInboundSegmentEntity>)

    @Query("SELECT * FROM platform_inbound_segments WHERE inboxId = :inboxId ORDER BY segmentIndex")
    suspend fun inboundSegments(inboxId: String): List<PlatformInboundSegmentEntity>

    @Query("SELECT privatePath FROM platform_inbound_segments WHERE privatePath IS NOT NULL")
    suspend fun referencedInboundMediaPaths(): List<String>

    @Query("UPDATE platform_inbound_segments SET privatePath = NULL WHERE inboxId = :inboxId")
    suspend fun clearInboundMediaPaths(inboxId: String): Int

    @Query(
        "SELECT * FROM platform_inbound_inbox WHERE pluginId = :pluginId AND channelId = :channelId " +
            "AND accountId = :accountId AND conversationId = :conversationId AND messageId = :messageId LIMIT 1",
    )
    suspend fun getInbound(
        pluginId: String,
        channelId: String,
        accountId: String,
        conversationId: String,
        messageId: String,
    ): PlatformInboundInboxEntity?

    @Query("SELECT * FROM platform_inbound_inbox WHERE id = :id LIMIT 1")
    suspend fun inboundById(id: String): PlatformInboundInboxEntity?

    @Query(
        "SELECT * FROM platform_inbound_inbox WHERE sessionId = :sessionId AND status = 'QUEUED' " +
            "ORDER BY rowid",
    )
    suspend fun queuedForSession(sessionId: String): List<PlatformInboundInboxEntity>

    /**
     * Host insertion order is the execution order. Platform timestamps can be delayed or forged.
     * Only live member triggers participate; public history is never a control or a turn.
     */
    @Query(
        """
        SELECT * FROM platform_inbound_inbox
        WHERE pluginId = :pluginId AND installationInstanceId = :installationInstanceId
            AND channelId = :channelId AND accountId = :accountId
            AND conversationId = :groupRoute || ':member:' || actorId
            AND processing = 'TRIGGER_AGENT' AND historyVisibility = 'GROUP_MEMBER'
            AND status IN ('QUEUED', 'RUNNING')
        ORDER BY rowid
        """,
    )
    suspend fun pendingQqGroupTriggersInReceiptOrder(
        pluginId: String,
        installationInstanceId: String,
        channelId: String,
        accountId: String,
        groupRoute: String,
    ): List<PlatformInboundInboxEntity>

    @Query(
        "SELECT * FROM platform_inbound_inbox WHERE sessionId = :sessionId " +
            "AND turnSequence = :turnSequence AND processing = 'TRIGGER_AGENT' LIMIT 1",
    )
    suspend fun getTriggeredInboundForTurn(sessionId: String, turnSequence: Long): PlatformInboundInboxEntity?

    @Query("SELECT sessionId FROM platform_inbound_inbox WHERE status = 'QUEUED' GROUP BY sessionId ORDER BY MIN(rowid)")
    suspend fun queuedSessionIds(): List<String>

    @Query("SELECT id FROM platform_inbound_inbox WHERE status = 'QUEUED' ORDER BY rowid")
    suspend fun queuedInboundIds(): List<String>

    @Query("UPDATE platform_inbound_inbox SET status = 'RUNNING', turnSequence = :turnSequence, updatedAtEpochMillis = :now WHERE id = :id AND status = 'QUEUED'")
    suspend fun markRunning(id: String, turnSequence: Long, now: Long): Int

    @Query("UPDATE platform_inbound_inbox SET status = :status, updatedAtEpochMillis = :now WHERE id = :id")
    suspend fun updateInboundStatus(id: String, status: String, now: Long): Int

    @Query("""
        UPDATE platform_inbound_inbox SET status = 'FAILED_UNKNOWN', updatedAtEpochMillis = :now
        WHERE status IN ('RUNNING', 'CONTROL_PENDING') AND NOT (
            status = 'RUNNING' AND EXISTS (
                SELECT 1 FROM session_continuations sc JOIN turns t
                ON t.sessionId = sc.sessionId AND t.sequence = sc.turnSequence
                AND t.executionId = sc.executionId AND t.attemptId = sc.attemptId
                WHERE sc.platformInboxId = platform_inbound_inbox.id
                AND sc.sessionId = platform_inbound_inbox.sessionId
                AND sc.turnSequence = platform_inbound_inbox.turnSequence
                AND sc.suspension IN ('PAUSED', 'WAITING_FOR_ANSWER', 'ASK_USER_DELIVERY_PENDING') AND t.status = 'RUNNING'
            )
        )
    """)
    suspend fun recoverRunningAsUnknown(now: Long): Int

    @Query(
        "UPDATE platform_inbound_inbox SET status = 'COMMAND_REPLY_PENDING', commandReceiptText = :receipt, " +
            "updatedAtEpochMillis = :now WHERE id = :id AND status = 'QUEUED' AND commandReceiptText IS NULL",
    )
    suspend fun queueCommandReceipt(id: String, receipt: String, now: Long): Int

    @Query(
        "SELECT * FROM platform_inbound_inbox WHERE status = 'COMMAND_REPLY_PENDING' " +
            "ORDER BY receivedAtEpochMillis, id",
    )
    suspend fun pendingCommandReceipts(): List<PlatformInboundInboxEntity>

    @Query(
        "SELECT * FROM platform_inbound_inbox WHERE status = 'COMMAND_REPLY_PENDING' " +
            "ORDER BY receivedAtEpochMillis, id",
    )
    fun observePendingCommandReceipts(): Flow<List<PlatformInboundInboxEntity>>

    @Query(
        "UPDATE platform_inbound_inbox SET status = 'COMMAND_REPLY_SENDING', updatedAtEpochMillis = :now " +
            "WHERE id = :id AND status = 'COMMAND_REPLY_PENDING' AND commandReceiptText IS NOT NULL",
    )
    suspend fun markCommandReceiptSending(id: String, now: Long): Int

    @Query(
        "UPDATE platform_inbound_inbox SET status = :status, updatedAtEpochMillis = :now " +
            "WHERE id = :id AND status = 'COMMAND_REPLY_SENDING' AND " +
            ":status IN ('COMMAND_REPLY_DELIVERED', 'COMMAND_REPLY_FAILED', 'COMMAND_REPLY_UNKNOWN')",
    )
    suspend fun finishCommandReceipt(id: String, status: String, now: Long): Int

    @Query(
        "UPDATE platform_inbound_inbox SET status = 'COMMAND_REPLY_FAILED', updatedAtEpochMillis = :now " +
            "WHERE id = :id AND status = 'COMMAND_REPLY_PENDING'",
    )
    suspend fun failPendingCommandReceipt(id: String, now: Long): Int

    @Query(
        "UPDATE platform_inbound_inbox SET status = 'COMMAND_REPLY_UNKNOWN', updatedAtEpochMillis = :now " +
            "WHERE status = 'COMMAND_REPLY_SENDING'",
    )
    suspend fun recoverSendingCommandReceiptsAsUnknown(now: Long): Int

    @Query(
        "SELECT * FROM platform_inbound_inbox WHERE sessionId = :sessionId " +
            "AND processing = 'CONTEXT_ONLY' AND historyVisibility = 'GROUP_PUBLIC' " +
            "AND accountId = :accountId AND conversationId = :conversationId " +
            "AND installationInstanceId = :installationInstanceId AND status = 'STORED_CONTEXT' " +
            "ORDER BY receivedAtEpochMillis DESC LIMIT :limit",
    )
    suspend fun recentGroupContext(
        sessionId: String,
        accountId: String,
        conversationId: String,
        installationInstanceId: String,
        limit: Int,
    ): List<PlatformInboundInboxEntity>

    @Query(
        "DELETE FROM platform_inbound_inbox WHERE sessionId = :sessionId " +
            "AND processing = 'CONTEXT_ONLY' AND historyVisibility = 'GROUP_PUBLIC' " +
            "AND installationInstanceId = :installationInstanceId AND id NOT IN (" +
            "SELECT id FROM platform_inbound_inbox WHERE sessionId = :sessionId " +
            "AND processing = 'CONTEXT_ONLY' AND historyVisibility = 'GROUP_PUBLIC' " +
            "AND installationInstanceId = :installationInstanceId " +
            "ORDER BY receivedAtEpochMillis DESC LIMIT :limit)",
    )
    suspend fun pruneGroupContext(sessionId: String, installationInstanceId: String, limit: Int): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTurnRoute(item: PlatformTurnRouteEntity)

    @Query("SELECT * FROM platform_turn_routes WHERE sessionId = :sessionId AND turnSequence = :turnSequence LIMIT 1")
    suspend fun getTurnRoute(sessionId: String, turnSequence: Long): PlatformTurnRouteEntity?

    @Query("SELECT * FROM platform_turn_routes WHERE sessionId = :sessionId AND turnSequence = :turnSequence LIMIT 1")
    fun observeTurnRoute(sessionId: String, turnSequence: Long): Flow<PlatformTurnRouteEntity?>
}

@Dao
interface PlatformLaunchSelectionDao {
    @Query("SELECT * FROM platform_launch_selection WHERE `key` = 1 LIMIT 1")
    fun observe(): Flow<PlatformLaunchSelectionEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun replace(selection: PlatformLaunchSelectionEntity)
}

@Dao
interface QqObservedCandidateDao {
    @Query("DELETE FROM qq_observed_candidates WHERE pluginId = :pluginId")
    suspend fun deleteForPlugin(pluginId: String): Int

    @Query(
        "SELECT * FROM qq_observed_candidates WHERE pluginId = :pluginId AND channelId = :channelId " +
            "AND accountId = :accountId AND installationInstanceId = :installationInstanceId " +
            "AND candidateKind = :candidateKind AND scopeId = :scopeId ORDER BY candidateId",
    )
    suspend fun observed(
        pluginId: String,
        channelId: String,
        accountId: String,
        installationInstanceId: String,
        candidateKind: String,
        scopeId: String,
    ): List<QqObservedCandidateEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfMissing(candidate: QqObservedCandidateEntity): Long

    @Query(
        "UPDATE qq_observed_candidates SET displayName = COALESCE(:displayName, displayName) " +
            "WHERE pluginId = :pluginId AND channelId = :channelId AND accountId = :accountId " +
            "AND installationInstanceId = :installationInstanceId AND candidateKind = :candidateKind " +
            "AND scopeId = :scopeId AND candidateId = :candidateId",
    )
    suspend fun updateObservedName(
        pluginId: String,
        channelId: String,
        accountId: String,
        installationInstanceId: String,
        candidateKind: String,
        scopeId: String,
        candidateId: String,
        displayName: String?,
    ): Int
}
