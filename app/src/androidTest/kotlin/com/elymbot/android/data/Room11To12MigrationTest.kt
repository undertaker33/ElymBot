package com.elymbot.android.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Room11To12MigrationTest {
    @Test
    fun migrationAddsControlIntentTableAndPreservesExistingSessionData() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val token = UUID.randomUUID().toString()
        val databaseName = "room-11-to-12-$token.db"
        var database: ElymBotDatabase? = null

        try {
            val original = ElymBotDatabase.open(context, databaseName)
            database = original
            val persona = PersonaEntity(
                id = "migration-persona-$token",
                name = "Control migration fixture",
                description = "",
                tagsValue = "",
                prompt = "",
                favorite = false,
                coverPath = null,
                atlasTile = 0,
                coverX = 0.5f,
                coverY = 0.5f,
                avatarX = 0.5f,
                avatarY = 0.5f,
                sortOrder = 0,
            )
            val session = ConversationEntity(
                id = "migration-session-$token",
                kind = "DEDICATED",
                personaId = persona.id,
                title = "Preserved session",
                mainKey = null,
                currentCheckpointId = "empty:$token",
                nextTurnSequence = 1,
                unread = true,
                createdAt = 10L,
                lastActivityAt = 20L,
            )
            original.personaDao().insert(persona)
            original.conversationDao().insert(session)
            original.close()
            database = null

            val raw = android.database.sqlite.SQLiteDatabase.openDatabase(
                context.getDatabasePath(databaseName).path,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READWRITE,
            )
            raw.use {
                it.execSQL("DROP TABLE `session_control_intents`")
                it.execSQL("PRAGMA user_version = 11")
            }

            val migrated = ElymBotDatabase.open(context, databaseName)
            database = migrated
            assertEquals(persona, migrated.personaDao().get(persona.id))
            assertEquals(session, migrated.conversationDao().get(session.id))
            assertTrue(migrated.sessionControlIntentDao().forSession(session.id).isEmpty())

            val tableNames = mutableSetOf<String>()
            migrated.openHelper.readableDatabase.query(
                "SELECT name FROM sqlite_master WHERE type = 'table'",
            ).use { cursor ->
                while (cursor.moveToNext()) tableNames += cursor.getString(0)
            }
            assertTrue("session_control_intents" in tableNames)
            assertFalse(migrated.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { it.moveToFirst() })
        } finally {
            database?.close()
            context.deleteDatabase(databaseName)
        }
    }
}
