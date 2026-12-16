package com.elymbot.android.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 34)
class Room9To10MigrationTest {
    @Test
    fun migrationFromVersion9RunsThroughCurrentAndRetiresHistorySafely() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "room-9-to-current-" + UUID.randomUUID() + ".db"
        var openDatabase: ElymBotDatabase? = null

        try {
            val currentSchemaDatabase = ElymBotDatabase.open(context, databaseName)
            openDatabase = currentSchemaDatabase

            val personaId = "migration-persona"
            val sessionId = "migration-session"
            val messageId = "migration-message"
            val now = System.currentTimeMillis()
            currentSchemaDatabase.personaDao().insert(
                PersonaEntity(
                    id = personaId,
                    name = "Migration",
                    description = "",
                    tagsValue = "",
                    prompt = "",
                    favorite = false,
                    coverPath = null,
                    atlasTile = 0,
                    coverX = 0f,
                    coverY = 0f,
                    avatarX = 0f,
                    avatarY = 0f,
                    sortOrder = 0,
                ),
            )
            currentSchemaDatabase.conversationDao().insert(
                ConversationEntity(
                    id = sessionId,
                    kind = "MAIN",
                    personaId = personaId,
                    title = null,
                    mainKey = "main",
                    currentCheckpointId = "initial",
                    nextTurnSequence = 2L,
                    unread = false,
                    createdAt = now,
                    lastActivityAt = now,
                ),
            )
            currentSchemaDatabase.turnDao().insert(
                TurnEntity(
                    sessionId = sessionId,
                    sequence = 1L,
                    executionId = "migration-execution",
                    attemptId = "migration-attempt",
                    status = "COMPLETED",
                    startedAt = now,
                    finishedAt = now,
                    personaId = personaId,
                    personaName = "Migration",
                    personaPrompt = "",
                    primaryServiceId = null,
                    primaryModelId = null,
                    visionServiceId = null,
                    visionModelId = null,
                    failureKind = null,
                    retryable = false,
                ),
            )
            currentSchemaDatabase.messageDao().insert(
                MessageEntity(
                    id = messageId,
                    sessionId = sessionId,
                    turnSequence = 1L,
                    messageIndex = 0,
                    role = "USER",
                    text = "Message retained through migration",
                    category = "HISTORY",
                    status = null,
                    author = null,
                ),
            )
            currentSchemaDatabase.replySubmissionDao().insert(
                ReplySubmissionEntity(
                    messageId = messageId,
                    sessionId = sessionId,
                    turnSequence = 1L,
                    executionId = "migration-execution",
                    attemptId = "migration-attempt",
                    toolStepOrdinal = 0,
                    toolCallOrdinal = 0,
                    messageOrdinal = 0,
                    toolCallId = "migration-tool-call",
                    suggestedDelayMillis = 0L,
                    historyVisibilityTargetKey = "app:transcript",
                    acceptedAtEpochMillis = now,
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
                sqliteDatabase.execSQL("ALTER TABLE messages DROP COLUMN scheduledTaskId")
                sqliteDatabase.execSQL("ALTER TABLE conversations DROP COLUMN historyRestoreCheckpointId")
                sqliteDatabase.execSQL("DROP TABLE `session_control_intents`")
                sqliteDatabase.execSQL("PRAGMA user_version = 9")
                assertEquals(9, userVersion(sqliteDatabase))
            } finally {
                sqliteDatabase.close()
            }

            val migratedDatabase = ElymBotDatabase.open(context, databaseName)
            openDatabase = migratedDatabase
            val retainedMessage = migratedDatabase.messageDao().get(messageId)

            assertNotNull(retainedMessage)
            assertEquals("RETIRED", retainedMessage?.category)
            assertEquals("", retainedMessage?.text)
            assertNull(retainedMessage?.scheduledTaskId)
            assertNotNull(migratedDatabase.replySubmissionDao().get(messageId))
            val currentVersion = migratedDatabase.openHelper.readableDatabase.query("PRAGMA user_version").use { cursor ->
                check(cursor.moveToFirst())
                cursor.getInt(0)
            }
            assertEquals(12, currentVersion)
        } finally {
            openDatabase?.close()
            context.deleteDatabase(databaseName)
        }
    }

    private fun userVersion(database: SQLiteDatabase): Int =
        database.rawQuery("PRAGMA user_version", null).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getInt(0)
        }
}
