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
    fun migrationAddsNullableScheduledTaskIdAndPreservesExistingMessage() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "room-9-to-10-" + UUID.randomUUID() + ".db"
        var openDatabase: ElymBotDatabase? = null

        try {
            val version10Database = ElymBotDatabase.open(context, databaseName)
            openDatabase = version10Database

            val personaId = "migration-persona"
            val sessionId = "migration-session"
            val messageId = "migration-message"
            val now = System.currentTimeMillis()
            version10Database.personaDao().insert(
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
            version10Database.conversationDao().insert(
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
            version10Database.turnDao().insert(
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
            version10Database.messageDao().insert(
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

            version10Database.close()
            openDatabase = null

            val sqliteDatabase = SQLiteDatabase.openDatabase(
                context.getDatabasePath(databaseName).path,
                null,
                SQLiteDatabase.OPEN_READWRITE,
            )
            try {
                sqliteDatabase.execSQL("ALTER TABLE messages DROP COLUMN scheduledTaskId")
                sqliteDatabase.execSQL("PRAGMA user_version = 9")
            } finally {
                sqliteDatabase.close()
            }

            val migratedDatabase = ElymBotDatabase.open(context, databaseName)
            openDatabase = migratedDatabase
            val retainedMessage = migratedDatabase.messageDao().get(messageId)

            assertNotNull(retainedMessage)
            assertEquals("Message retained through migration", retainedMessage?.text)
            assertNull(retainedMessage?.scheduledTaskId)
        } finally {
            openDatabase?.close()
            context.deleteDatabase(databaseName)
        }
    }
}
