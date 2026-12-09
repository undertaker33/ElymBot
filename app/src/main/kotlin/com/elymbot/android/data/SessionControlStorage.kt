package com.elymbot.android.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

internal const val SESSION_CONTROL_ACTION_ANSWER = "ANSWER"
internal const val SESSION_CONTROL_STATUS_PERSISTED = "PERSISTED"
internal const val SESSION_CONTROL_STATUS_ACCEPTED = "ACCEPTED"
internal const val SESSION_CONTROL_STATUS_REJECTED = "REJECTED"
internal const val SESSION_CONTROL_STATUS_UNKNOWN = "UNKNOWN"
internal const val SESSION_CONTROL_STATUS_PROJECTED = "PROJECTED"

@Entity(
    tableName = "session_control_intents",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["sessionId", "status", "createdAtEpochMillis"]),
        Index(value = ["sessionId", "executionId", "attemptId", "turnSequence"]),
    ],
)
data class SessionControlIntentEntity(
    @PrimaryKey val controlId: String,
    val sessionId: String,
    val executionId: String,
    val attemptId: String,
    val turnSequence: Long,
    val principalChannelId: String,
    val principalConversationId: String,
    val principalAccountId: String?,
    val principalActorId: String?,
    val action: String,
    val messageText: String?,
    val createdAtEpochMillis: Long,
    val status: String,
    val resultCode: String?,
    val updatedAtEpochMillis: Long,
)

@Dao
interface SessionControlIntentDao {
    @Query("SELECT * FROM session_control_intents WHERE controlId = :controlId LIMIT 1")
    suspend fun get(controlId: String): SessionControlIntentEntity?

    @Query(
        "SELECT * FROM session_control_intents WHERE sessionId = :sessionId AND status = 'ACCEPTED' " +
            "ORDER BY createdAtEpochMillis, controlId",
    )
    suspend fun acceptedForSession(sessionId: String): List<SessionControlIntentEntity>

    @Query(
        "SELECT * FROM session_control_intents WHERE sessionId = :sessionId " +
            "ORDER BY createdAtEpochMillis, controlId",
    )
    suspend fun forSession(sessionId: String): List<SessionControlIntentEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(intent: SessionControlIntentEntity)

    @Query(
        "UPDATE session_control_intents SET status = 'ACCEPTED', resultCode = NULL, updatedAtEpochMillis = :updatedAt " +
            "WHERE controlId = :controlId AND status = 'PERSISTED'",
    )
    suspend fun markAccepted(controlId: String, updatedAt: Long): Int

    @Query(
        "UPDATE session_control_intents SET status = 'REJECTED', resultCode = :reason, updatedAtEpochMillis = :updatedAt " +
            "WHERE controlId = :controlId AND status = 'PERSISTED'",
    )
    suspend fun markRejected(controlId: String, reason: String, updatedAt: Long): Int

    @Query(
        "UPDATE session_control_intents SET status = 'UNKNOWN', resultCode = :reason, updatedAtEpochMillis = :updatedAt " +
            "WHERE controlId = :controlId AND status = 'PERSISTED'",
    )
    suspend fun markUnknown(controlId: String, reason: String, updatedAt: Long): Int

    @Query(
        "UPDATE session_control_intents SET status = 'UNKNOWN', resultCode = :reason, updatedAtEpochMillis = :updatedAt " +
            "WHERE controlId = :controlId AND status = 'ACCEPTED'",
    )
    suspend fun markAcceptedUnknown(controlId: String, reason: String, updatedAt: Long): Int

    @Query(
        "UPDATE session_control_intents SET status = 'UNKNOWN', resultCode = 'PROCESS_INTERRUPTED', " +
            "updatedAtEpochMillis = :updatedAt WHERE sessionId = :sessionId AND status = 'PERSISTED'",
    )
    suspend fun markPersistedUnknownForSession(sessionId: String, updatedAt: Long): Int

    @Query(
        "UPDATE session_control_intents SET status = 'PROJECTED', messageText = NULL, updatedAtEpochMillis = :updatedAt " +
            "WHERE controlId = :controlId AND status = 'ACCEPTED'",
    )
    suspend fun markProjected(controlId: String, updatedAt: Long): Int
}
