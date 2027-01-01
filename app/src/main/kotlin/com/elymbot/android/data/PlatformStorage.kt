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

@Entity(
    tableName = "platform_owner_bindings",
    primaryKeys = ["pluginId", "installationInstanceId", "accountId"],
)
data class PlatformOwnerBindingEntity(
    val pluginId: String,
    val installationInstanceId: String,
    val channelId: String,
    val accountId: String,
    val conversationId: String,
    val actorId: String,
    @ColumnInfo(defaultValue = "1") val ownerBound: Boolean = true,
    @ColumnInfo(defaultValue = "0") val autoGrantedPrivatePermission: Boolean = false,
    val updatedAtEpochMillis: Long,
)

/** Host-owned policy is scoped to an installation and verified account. */
@Entity(tableName = "platform_account_policies", primaryKeys = ["pluginId", "installationInstanceId", "accountId"])
data class PlatformAccountPolicyEntity(
    val pluginId: String,
    val installationInstanceId: String,
    val accountId: String,
    val revision: Long,
    val settingsJson: String,
)

@Entity(tableName = "platform_hosting_states", primaryKeys = ["pluginId", "installationInstanceId", "accountId", "scopeId"])
data class PlatformHostingStateEntity(
    val pluginId: String,
    val installationInstanceId: String,
    val accountId: String,
    val scopeId: String,
    val firstUnansweredAt: Long?,
    val pausedUntil: Long?,
)

@Entity(tableName = "platform_rate_states", primaryKeys = ["pluginId", "installationInstanceId", "accountId", "scopeId"])
data class PlatformRateStateEntity(
    val pluginId: String, val installationInstanceId: String, val accountId: String, val scopeId: String, val stateJson: String,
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
        Index(value = ["pluginId", "installationInstanceId", "routeScopeId", "messageId"], unique = true),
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
    val normalizedRouteJson: String? = null,
    val visibilityScopeId: String? = null,
    val routeScopeId: String? = null,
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
    val detailsJson: String? = null,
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
    /** Count automatic reply turns with a confirmed or possibly applied effect. */
    @Query("""
        SELECT COUNT(*) FROM (
            SELECT s.turnSequence FROM reply_submissions s
            JOIN reply_deliveries d ON d.messageId = s.messageId
            WHERE s.sessionId = :session AND s.turnSequence != :exceptTurn
            AND s.toolCallId NOT LIKE 'manual:%' AND d.targetKey NOT LIKE 'manual:%'
            AND d.targetKind = 'PLATFORM' AND d.status IN ('DELIVERED', 'SENDING', 'UNKNOWN')
            UNION
            SELECT turnSequence FROM retired_reply_receipts
            WHERE sessionId = :session AND turnSequence != :exceptTurn
            AND targetKey NOT LIKE 'manual:%' AND status IN ('DELIVERED', 'UNKNOWN')
        )
    """)
    suspend fun communityAutomaticReplyCount(session: String, exceptTurn: Long): Int
    @Query("SELECT * FROM platform_rate_states WHERE pluginId = :plugin AND installationInstanceId = :instance AND accountId = :account AND scopeId = :scope LIMIT 1")
    suspend fun rateState(plugin: String, instance: String, account: String, scope: String): PlatformRateStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRateState(state: PlatformRateStateEntity)

    @Query("SELECT COUNT(*) FROM platform_rate_states")
    suspend fun rateStateCount(): Int

    @Query("SELECT * FROM platform_rate_states")
    suspend fun allRateStates(): List<PlatformRateStateEntity>

    @Query("DELETE FROM platform_rate_states WHERE pluginId = :plugin AND installationInstanceId = :instance AND accountId = :account AND scopeId = :scope")
    suspend fun deleteRateState(plugin: String, instance: String, account: String, scope: String)

    @Query("UPDATE platform_inbound_inbox SET policyRevision = :revision WHERE id = :id AND status = 'QUEUED'")
    suspend fun updateQueuedPolicyRevision(id: String, revision: Long): Int
    @Query("""
        SELECT * FROM platform_inbound_inbox WHERE sessionId = :session AND pluginId = :plugin
        AND installationInstanceId = :instance AND accountId = :account AND routeScopeId = :scope
        AND visibilityScopeId = :visibility AND processing = 'CONTEXT_ONLY' AND historyVisibility = 'GROUP_PUBLIC'
        AND status = 'STORED_CONTEXT' AND rowid < (SELECT rowid FROM platform_inbound_inbox WHERE id = :trigger)
        ORDER BY rowid DESC LIMIT :limit
    """)
    suspend fun scopedPublicHistory(session: String, plugin: String, instance: String, account: String, scope: String,
        visibility: String, trigger: String, limit: Int): List<PlatformInboundInboxEntity>

    @Query("SELECT * FROM platform_inbound_inbox WHERE pluginId = :plugin AND installationInstanceId = :instance AND routeScopeId = :scope AND status IN ('QUEUED', 'RUNNING') ORDER BY receivedAtEpochMillis, rowid")
    suspend fun scopedQueued(plugin: String, instance: String, scope: String): List<PlatformInboundInboxEntity>

    @Query("SELECT * FROM platform_inbound_inbox WHERE pluginId = :plugin AND installationInstanceId = :instance " +
        "AND accountId = :account AND processing = 'TRIGGER_AGENT' AND status IN ('QUEUED', 'RUNNING', 'RATE_STASHED')")
    suspend fun accountPendingAutomatic(plugin: String, instance: String, account: String): List<PlatformInboundInboxEntity>

    @Query("SELECT * FROM platform_inbound_inbox WHERE pluginId = :plugin AND installationInstanceId = :instance AND routeScopeId = :scope AND messageId = :message LIMIT 1")
    suspend fun scopedInbound(plugin: String, instance: String, scope: String, message: String): PlatformInboundInboxEntity?

    @Query("""SELECT * FROM platform_inbound_inbox WHERE sessionId = :session AND pluginId = :plugin
        AND installationInstanceId = :instance AND accountId = :account AND routeScopeId = :scope
        ORDER BY rowid DESC LIMIT 1""")
    suspend fun latestScopedSource(session: String, plugin: String, instance: String, account: String, scope: String): PlatformInboundInboxEntity?

    @Query("""
        SELECT i.* FROM platform_inbound_inbox i
        JOIN reply_submissions s ON s.sessionId = i.sessionId AND s.turnSequence = i.turnSequence
        JOIN reply_deliveries d ON d.messageId = s.messageId
        WHERE d.pluginId = :plugin AND d.installationInstanceId = :instance AND d.accountId = :account
            AND d.channelId = :channel AND d.remoteMessageId = :remoteId AND d.status = 'DELIVERED'
            AND d.targetKind = 'PLATFORM' AND i.processing = 'TRIGGER_AGENT'
            AND s.toolCallId NOT LIKE 'manual:%' AND d.targetKey NOT LIKE 'manual:%'
        ORDER BY d.updatedAtEpochMillis DESC LIMIT 1
    """)
    suspend fun confirmedReplySource(plugin: String, instance: String, account: String, channel: String, remoteId: String): PlatformInboundInboxEntity?

    /** Confirmed outbound receipts, including manual replies to context-only messages. */
    @Query("""
        SELECT d.* FROM reply_deliveries d
        JOIN reply_submissions s ON s.messageId = d.messageId
        WHERE d.pluginId = :plugin AND d.installationInstanceId = :instance AND d.accountId = :account
            AND d.channelId = :channel AND d.conversationId = :conversation AND d.remoteMessageId = :remoteId
            AND d.status = 'DELIVERED' AND d.targetKind = 'PLATFORM' AND d.targetMessageJson IS NOT NULL
    """)
    suspend fun confirmedEchoDeliveries(plugin: String, instance: String, account: String, channel: String,
        conversation: String, remoteId: String): List<ReplyDeliveryEntity>

    @Query("SELECT * FROM platform_account_policies WHERE pluginId = :plugin AND installationInstanceId = :instance AND accountId = :account LIMIT 1")
    suspend fun accountPolicy(plugin: String, instance: String, account: String): PlatformAccountPolicyEntity?

    @Query("SELECT COUNT(*) FROM platform_account_policies WHERE pluginId = :plugin AND installationInstanceId = :instance AND accountId != ''")
    suspend fun hasAccountPolicy(plugin: String, instance: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAccountPolicy(policy: PlatformAccountPolicyEntity)

    @Query("SELECT * FROM platform_hosting_states WHERE pluginId = :plugin AND installationInstanceId = :instance AND accountId = :account AND scopeId = :scope LIMIT 1")
    suspend fun hostingState(plugin: String, instance: String, account: String, scope: String): PlatformHostingStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putHostingState(state: PlatformHostingStateEntity)

    @Query("UPDATE platform_hosting_states SET firstUnansweredAt = NULL WHERE pluginId = :plugin AND installationInstanceId = :instance AND accountId = :account AND scopeId != 'account-pause'")
    suspend fun clearHostingBatchTimes(plugin: String, instance: String, account: String)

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
            AND processing = 'TRIGGER_AGENT' AND status != 'STALE'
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

    @Query(
        "SELECT * FROM platform_owner_bindings WHERE pluginId = :pluginId " +
            "AND installationInstanceId = :installationInstanceId AND accountId = :accountId",
    )
    suspend fun getOwnerBinding(
        pluginId: String,
        installationInstanceId: String,
        accountId: String,
    ): PlatformOwnerBindingEntity?

    @Query("SELECT * FROM platform_owner_bindings WHERE pluginId = :pluginId ORDER BY installationInstanceId, accountId")
    suspend fun listOwnerBindings(pluginId: String): List<PlatformOwnerBindingEntity>

    @Query("SELECT * FROM platform_owner_bindings WHERE pluginId = :pluginId ORDER BY installationInstanceId, accountId")
    fun observeOwnerBindings(pluginId: String): Flow<List<PlatformOwnerBindingEntity>>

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
        "SELECT * FROM platform_inbound_inbox WHERE sessionId = :sessionId " +
            "AND processing = 'CONTEXT_ONLY' AND historyVisibility IN ('GROUP_PUBLIC', 'PRIVATE') " +
            "AND status = 'STORED_CONTEXT' ORDER BY receivedAtEpochMillis, rowid",
    )
    fun observeStoredContextForSession(sessionId: String): Flow<List<PlatformInboundInboxEntity>>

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

    @Query(
        "DELETE FROM platform_owner_bindings WHERE pluginId = :pluginId " +
            "AND installationInstanceId = :installationInstanceId AND accountId = :accountId",
    )
    suspend fun deleteOwnerBinding(pluginId: String, installationInstanceId: String, accountId: String): Int

    @Query(
        "UPDATE platform_owner_bindings SET ownerBound = 0, autoGrantedPrivatePermission = :autoGrantedPrivatePermission, " +
            "updatedAtEpochMillis = :now WHERE pluginId = :pluginId " +
            "AND installationInstanceId = :installationInstanceId AND accountId = :accountId",
    )
    suspend fun markOwnerUnbound(
        pluginId: String,
        installationInstanceId: String,
        accountId: String,
        autoGrantedPrivatePermission: Boolean,
        now: Long,
    ): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertInbound(item: PlatformInboundInboxEntity): Long

    @Update
    suspend fun updateInbound(item: PlatformInboundInboxEntity): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertInboundSegments(items: List<PlatformInboundSegmentEntity>)

    @Query("DELETE FROM platform_inbound_segments WHERE inboxId = :inboxId")
    suspend fun deleteInboundSegments(inboxId: String)

    @Query("SELECT * FROM platform_inbound_segments WHERE inboxId = :inboxId ORDER BY segmentIndex")
    suspend fun inboundSegments(inboxId: String): List<PlatformInboundSegmentEntity>

    @Query("SELECT privatePath FROM platform_inbound_segments WHERE privatePath IS NOT NULL")
    suspend fun referencedInboundMediaPaths(): List<String>

    @Query("UPDATE platform_inbound_segments SET privatePath = NULL WHERE inboxId = :inboxId")
    suspend fun clearInboundMediaPaths(inboxId: String): Int

    /** Preserve the inbox and its deduplication key when its context media loses its route. */
    @Query(
        """
        SELECT i.id FROM platform_inbound_inbox i
        WHERE i.pluginId = :pluginId AND i.processing = 'CONTEXT_ONLY' AND i.status = 'STORED_CONTEXT'
            AND EXISTS (SELECT 1 FROM platform_inbound_segments s WHERE s.inboxId = i.id AND s.privatePath IS NOT NULL)
            AND (
                (:installationKnown AND (:installedInstance IS NULL OR i.installationInstanceId != :installedInstance))
                OR (:currentInstance IS NOT NULL AND i.installationInstanceId != :currentInstance)
                OR (:currentAccount IS NOT NULL AND i.accountId != :currentAccount)
                OR (
                    NOT EXISTS (
                        SELECT 1 FROM platform_conversation_bindings b WHERE b.sessionId = i.sessionId
                            AND b.pluginId = i.pluginId AND b.installationInstanceId = i.installationInstanceId
                            AND b.channelId = i.channelId AND b.accountId = i.accountId
                            AND b.conversationId = COALESCE(i.routeScopeId, i.conversationId) AND b.historyVisibility = i.historyVisibility
                            AND (i.historyVisibility = 'GROUP_PUBLIC' OR b.actorId = i.actorId)
                    ) AND NOT EXISTS (
                        SELECT 1 FROM platform_owner_bindings o JOIN conversations c ON c.id = i.sessionId
                        WHERE c.kind = 'MAIN' AND o.ownerBound = 1 AND o.pluginId = i.pluginId
                            AND o.installationInstanceId = i.installationInstanceId AND o.channelId = i.channelId
                            AND o.accountId = i.accountId AND o.conversationId = i.conversationId
                            AND o.actorId = i.actorId AND i.historyVisibility = 'PRIVATE'
                    )
                )
            )
        """,
    )
    suspend fun invalidContextMediaInboxes(
        pluginId: String,
        currentInstance: String?,
        currentAccount: String?,
        installationKnown: Boolean,
        installedInstance: String?,
    ): List<String>

    @Query(
        """
        SELECT i.* FROM platform_inbound_inbox i WHERE i.pluginId = :pluginId
            AND i.installationInstanceId = :instanceId AND i.processing = 'CONTEXT_ONLY'
            AND i.status = 'STORED_CONTEXT' AND EXISTS (
                SELECT 1 FROM platform_inbound_segments s WHERE s.inboxId = i.id AND s.privatePath IS NOT NULL
            )
        """,
    )
    suspend fun contextMediaInboxes(pluginId: String, instanceId: String): List<PlatformInboundInboxEntity>

    /** Context can be read by any member session or restored continuation. */
    @Query(
        """
        SELECT (EXISTS (SELECT 1 FROM turns WHERE status = 'RUNNING')
            OR EXISTS (SELECT 1 FROM session_continuations)
            OR EXISTS (SELECT 1 FROM platform_inbound_inbox WHERE status IN ('QUEUED', 'RUNNING')))
        """,
    )
    suspend fun hasWorkProtectingContextMedia(): Boolean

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

    @Query(
        "SELECT * FROM platform_inbound_inbox WHERE pluginId = :pluginId AND installationInstanceId = :installationId " +
            "AND sessionId = :sessionId AND channelId = :channelId AND accountId = :accountId " +
            "AND conversationId = :conversationId AND messageId = :messageId",
    )
    suspend fun referenceCandidates(
        pluginId: String, installationId: String, sessionId: String, channelId: String,
        accountId: String, conversationId: String, messageId: String,
    ): List<PlatformInboundInboxEntity>

    /** A public group message and its member-trigger route share the same QQ message ID. */
    @Query(
        """
        SELECT * FROM platform_inbound_inbox WHERE pluginId = :pluginId
            AND installationInstanceId = :instanceId AND channelId = :channelId
            AND accountId = :accountId AND messageId = :messageId
            AND (conversationId = :groupRoute OR substr(conversationId, 1, length(:memberPrefix)) = :memberPrefix)
        """,
    )
    suspend fun groupMessageCopies(
        pluginId: String,
        instanceId: String,
        channelId: String,
        accountId: String,
        groupRoute: String,
        memberPrefix: String,
        messageId: String,
    ): List<PlatformInboundInboxEntity>

    @Query("DELETE FROM platform_inbound_inbox WHERE id = :id AND processing = 'CONTEXT_ONLY' AND status = 'STORED_CONTEXT'")
    suspend fun deleteStoredContext(id: String): Int

    @Query("""
        SELECT MAX(updatedAtEpochMillis) FROM platform_inbound_inbox
        WHERE sessionId = :sessionId AND processing = 'CONTEXT_ONLY' AND status = 'STORED_CONTEXT'
    """)
    suspend fun latestStoredContextTime(sessionId: String): Long?

    @Query("""
        UPDATE platform_inbound_inbox SET status = 'STALE', updatedAtEpochMillis = :now
        WHERE sessionId = :sessionId AND processing = 'TRIGGER_AGENT'
            AND turnSequence > :boundary AND status != 'STALE'
    """)
    suspend fun retireTriggeredAfterCheckpoint(sessionId: String, boundary: Long, now: Long): Int

    /** Retire context received after the checkpoint while keeping its inbound deduplication key. */
    @Query("""
        UPDATE platform_inbound_inbox SET status = 'STALE', updatedAtEpochMillis = :now
        WHERE sessionId = :sessionId AND processing = 'CONTEXT_ONLY' AND status = 'STORED_CONTEXT'
            AND (turnSequence > :boundary OR (turnSequence IS NULL AND
                (updatedAtEpochMillis > :checkpointCreatedAt OR
                    (:includeEqual AND updatedAtEpochMillis = :checkpointCreatedAt))))
    """)
    suspend fun retireContextAfterCheckpoint(
        sessionId: String, boundary: Long, checkpointCreatedAt: Long, includeEqual: Boolean, now: Long,
    ): Int

    @Query("SELECT * FROM platform_inbound_inbox WHERE id = :id LIMIT 1")
    suspend fun inboundById(id: String): PlatformInboundInboxEntity?

    /** A takeover uses the locally generated inbox UUID as its control ID. Keep the App turn source intact. */
    @Query(
        "SELECT i.* FROM session_control_intents c JOIN platform_inbound_inbox i ON i.id = c.controlId " +
            "WHERE c.sessionId = :sessionId AND c.turnSequence = :turn AND c.executionId = :execution " +
            "AND c.attemptId = :attempt AND c.action = 'OWNER_RESUME' AND c.status IN ('ACCEPTED','PROJECTED') " +
            "AND i.sessionId = c.sessionId AND i.status = 'CONTROLLED' ORDER BY c.rowid LIMIT 1",
    )
    suspend fun ownerTakeover(sessionId: String, turn: Long, execution: String, attempt: String): PlatformInboundInboxEntity?

    /** An explicit App resume ends the previous owner's delivery authority for this attempt. */
    @Query(
        "SELECT i.* FROM session_control_intents c JOIN platform_inbound_inbox i ON i.id = c.controlId " +
            "WHERE c.sessionId = :sessionId AND c.turnSequence = :turn AND c.executionId = :execution " +
            "AND c.attemptId = :attempt AND c.action = 'OWNER_RESUME' AND c.status IN ('ACCEPTED','PROJECTED') " +
            "AND i.sessionId = c.sessionId AND i.status = 'CONTROLLED' " +
            "AND NOT EXISTS (SELECT 1 FROM session_control_intents a WHERE a.sessionId = c.sessionId " +
            "AND a.turnSequence = c.turnSequence AND a.executionId = c.executionId AND a.attemptId = c.attemptId " +
            "AND a.action = 'RESUME' AND (a.status IN ('ACCEPTED','OBSERVED') OR " +
            "(a.status = 'UNKNOWN' AND a.resultCode IN ('EXECUTION_NOT_LIVE','PHASE_TRANSITION_UNRESOLVED'," +
            "'EXECUTION_FINISHED_BEFORE_PHASE_OBSERVED'))) AND a.rowid > c.rowid) " +
            "ORDER BY c.rowid DESC LIMIT 1",
    )
    suspend fun activeOwnerTakeover(sessionId: String, turn: Long, execution: String, attempt: String): PlatformInboundInboxEntity?

    /** Resolve the owner in effect when this control was recorded, even after a later takeover. */
    @Query(
        "SELECT i.* FROM session_control_intents c JOIN platform_inbound_inbox i ON i.id = c.controlId " +
            "JOIN session_control_intents t ON t.controlId = :controlId " +
            "WHERE c.sessionId = :sessionId AND c.turnSequence = :turn AND c.executionId = :execution " +
            "AND c.attemptId = :attempt AND t.sessionId = c.sessionId AND t.turnSequence = c.turnSequence " +
            "AND t.executionId = c.executionId AND t.attemptId = c.attemptId AND c.rowid <= t.rowid " +
            "AND c.action = 'OWNER_RESUME' AND c.status IN ('ACCEPTED','PROJECTED') " +
            "AND (t.action <> 'OWNER_RESUME' OR t.controlId = c.controlId) " +
            "AND i.sessionId = c.sessionId AND i.status = 'CONTROLLED' " +
            "AND i.pluginId IN ('qq','qq-official') AND i.pluginId = c.principalChannelId " +
            "AND i.channelId = c.principalChannelId AND i.conversationId = c.principalConversationId " +
            "AND i.accountId = c.principalAccountId AND i.actorId = c.principalActorId " +
            "AND NOT EXISTS (SELECT 1 FROM session_control_intents a WHERE a.sessionId = c.sessionId " +
            "AND a.turnSequence = c.turnSequence AND a.executionId = c.executionId AND a.attemptId = c.attemptId " +
            "AND a.action = 'RESUME' AND (a.status IN ('ACCEPTED','OBSERVED') OR " +
            "(a.status = 'UNKNOWN' AND a.resultCode IN ('EXECUTION_NOT_LIVE','PHASE_TRANSITION_UNRESOLVED'," +
            "'EXECUTION_FINISHED_BEFORE_PHASE_OBSERVED'))) " +
            "AND a.rowid > c.rowid AND a.rowid <= t.rowid) ORDER BY c.rowid DESC LIMIT 1",
    )
    suspend fun ownerTakeoverForControl(
        sessionId: String, turn: Long, execution: String, attempt: String, controlId: String,
    ): PlatformInboundInboxEntity?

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
            "AND turnSequence = :turnSequence AND processing = 'TRIGGER_AGENT' AND status != 'STALE' LIMIT 1",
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

    /** Bounded, host-received context for one currently authorized endpoint. */
    @Query(
        """
        SELECT * FROM platform_inbound_inbox
        WHERE sessionId = :sessionId AND pluginId = :pluginId
            AND installationInstanceId = :instanceId AND channelId = :channelId
            AND accountId = :accountId AND conversationId = :conversationId
            AND (:actorId IS NULL OR actorId = :actorId)
            AND processing = 'CONTEXT_ONLY' AND historyVisibility = :visibility
            AND status = 'STORED_CONTEXT'
            AND (:beforeInboxId IS NULL OR rowid < (SELECT rowid FROM platform_inbound_inbox WHERE id = :beforeInboxId))
            AND (:acceptedBefore IS NULL OR updatedAtEpochMillis < :acceptedBefore)
        ORDER BY receivedAtEpochMillis DESC, rowid DESC LIMIT :limit
        """,
    )
    suspend fun authorizedImageContext(
        sessionId: String,
        pluginId: String,
        instanceId: String,
        channelId: String,
        accountId: String,
        conversationId: String,
        actorId: String?,
        visibility: String,
        beforeInboxId: String?,
        acceptedBefore: Long?,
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

    @Query("SELECT * FROM qq_observed_candidates WHERE pluginId = :plugin AND channelId = :plugin " +
        "AND accountId = :account AND installationInstanceId = :instance AND candidateKind = 'GROUP_MEMBER' " +
        "ORDER BY candidateId, scopeId")
    suspend fun observedGroupMembers(plugin: String, instance: String, account: String): List<QqObservedCandidateEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfMissing(candidate: QqObservedCandidateEntity): Long

    @Query(
        "UPDATE qq_observed_candidates SET displayName = COALESCE(:displayName, displayName) " +
            "WHERE pluginId = :pluginId AND channelId = :channelId AND accountId = :accountId " +
            "AND installationInstanceId = :installationInstanceId AND candidateKind = :candidateKind " +
            "AND scopeId = :scopeId AND candidateId = :candidateId AND :displayName IS NOT NULL " +
            "AND (displayName IS NULL OR displayName != :displayName)",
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
