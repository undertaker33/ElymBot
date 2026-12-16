package com.elymbot.android.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Room12To13MigrationTest {
    @Test
    fun migrationPreservesSessionAndControlsAndCreatesWritableContinuationSlots() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "room-12-to-13-${UUID.randomUUID()}.db"
        var database: ElymBotDatabase? = null
        try {
            val original = ElymBotDatabase.open(context, name)
            database = original
            val session = ConversationEntity(
                id = "session", kind = "DEDICATED", personaId = "persona", title = "Session",
                mainKey = null, currentCheckpointId = "empty", nextTurnSequence = 2,
                unread = true, createdAt = 10, lastActivityAt = 20,
            )
            val control = SessionControlIntentEntity(
                controlId = "control", sessionId = session.id, executionId = "execution",
                attemptId = "attempt", turnSequence = 1, principalChannelId = "qq",
                principalConversationId = "chat", principalAccountId = "account", principalActorId = "actor",
                action = "PAUSE", messageText = null, createdAtEpochMillis = 11,
                status = "PERSISTED", resultCode = null, updatedAtEpochMillis = 11,
            )
            original.personaDao().insert(PersonaEntity(
                "persona", "Persona", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0,
            ))
            original.conversationDao().insert(session)
            original.sessionControlIntentDao().insert(control)
            original.close()
            database = null

            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
                it.execSQL("DROP TABLE session_continuation_chunks")
                it.execSQL("DROP TABLE session_continuations")
                it.execSQL("PRAGMA user_version = 12")
            }

            val migrated = ElymBotDatabase.open(context, name)
            database = migrated
            assertEquals(session, migrated.conversationDao().get(session.id))
            assertEquals(control, migrated.sessionControlIntentDao().get(control.controlId))
            val dao = migrated.sessionContinuationDao()
            assertTrue(dao.summaries().isEmpty())
            val slot = SessionContinuationEntity(
                session.id, "execution", "attempt", 1, "checkpoint", "PAUSED", "inbox",
            )
            dao.put(slot)
            dao.putChunks(listOf(SessionContinuationChunkEntity(session.id, 0, byteArrayOf(1, 2, 3))))
            assertEquals(slot, dao.summary(session.id))
            assertArrayEquals(byteArrayOf(1, 2, 3), dao.chunks(session.id).single().bytes)
            assertEquals(0, dao.remove(session.id, "execution", "attempt", 1, "wrong"))
            assertEquals(1, dao.remove(session.id, "execution", "attempt", 1, "checkpoint"))
            assertTrue(dao.chunks(session.id).isEmpty())
            dao.put(slot)
            dao.putChunks(listOf(SessionContinuationChunkEntity(session.id, 0, byteArrayOf(4))))
            migrated.conversationDao().delete(listOf(session.id))
            assertNull(dao.summary(session.id))
            assertTrue(dao.chunks(session.id).isEmpty())
            assertNull(migrated.sessionControlIntentDao().get(control.controlId))
            assertFalse(migrated.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { it.moveToFirst() })
        } finally {
            database?.close()
            context.deleteDatabase(name)
        }
    }
}
