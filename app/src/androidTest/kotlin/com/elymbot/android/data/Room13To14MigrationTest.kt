package com.elymbot.android.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Room13To14MigrationTest {
    @Test
    fun migrationPreservesOwnerRowsAndScopesSubsequentChanges() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "room-13-to-14-${UUID.randomUUID()}.db"
        var database: ElymBotDatabase? = null
        val accountA = PlatformOwnerBindingEntity(
            "qq", "install-a", "qq", "account-a", "private:a", "actor-a", true, true, 123,
        )
        val otherPlugin = accountA.copy(pluginId = "other", ownerBound = false, updatedAtEpochMillis = 456)
        try {
            val original = ElymBotDatabase.open(context, name)
            database = original
            original.openHelper.writableDatabase
            original.close()
            database = null

            // Recreate the version 13 table with its original plugin-only primary key.
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
                raw.execSQL("DROP TABLE platform_owner_bindings")
                raw.execSQL(
                    """CREATE TABLE platform_owner_bindings (
                        pluginId TEXT NOT NULL, installationInstanceId TEXT NOT NULL, channelId TEXT NOT NULL,
                        accountId TEXT NOT NULL, conversationId TEXT NOT NULL, actorId TEXT NOT NULL,
                        ownerBound INTEGER NOT NULL DEFAULT 1, autoGrantedPrivatePermission INTEGER NOT NULL DEFAULT 0,
                        updatedAtEpochMillis INTEGER NOT NULL, PRIMARY KEY(pluginId)
                    )""".trimIndent(),
                )
                raw.execSQL("INSERT INTO platform_owner_bindings VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf<Any>("qq", "install-a", "qq", "account-a", "private:a", "actor-a", 1, 1, 123))
                raw.execSQL("INSERT INTO platform_owner_bindings VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf<Any>("other", "install-a", "qq", "account-a", "private:a", "actor-a", 0, 1, 456))
                raw.execSQL("PRAGMA user_version = 13")
            }

            val migrated = ElymBotDatabase.open(context, name)
            database = migrated
            val dao = migrated.platformRouteDao()
            assertEquals(accountA, dao.getOwnerBinding("qq", "install-a", "account-a"))
            assertEquals(otherPlugin, dao.getOwnerBinding("other", "install-a", "account-a"))
            val accountB = accountA.copy(accountId = "account-b", conversationId = "private:b", actorId = "actor-b")
            val newInstall = accountA.copy(installationInstanceId = "install-b")
            assertNull(dao.getOwnerBinding("qq", "install-b", "account-a"))
            dao.upsertOwnerBinding(accountB)
            dao.upsertOwnerBinding(newInstall)
            assertEquals(listOf(accountA, accountB, newInstall), dao.observeOwnerBindings("qq").first())
            assertEquals(1, dao.markOwnerUnbound("qq", "install-a", "account-b", false, 789))
            assertEquals(accountB.copy(ownerBound = false, autoGrantedPrivatePermission = false, updatedAtEpochMillis = 789),
                dao.getOwnerBinding("qq", "install-a", "account-b"))
            assertEquals(accountA, dao.getOwnerBinding("qq", "install-a", "account-a"))
            assertEquals(1, dao.deleteOwnerBinding("qq", "install-a", "account-b"))
            assertNull(dao.getOwnerBinding("qq", "install-a", "account-b"))
            assertEquals(newInstall, dao.getOwnerBinding("qq", "install-b", "account-a"))
            assertEquals(accountA, dao.getOwnerBinding("qq", "install-a", "account-a"))
            assertEquals(0, dao.markOwnerUnbound("qq", "missing", "account-a", false, 999))
            assertEquals(0, dao.deleteOwnerBinding("qq", "missing", "account-a"))
            assertEquals(listOf(accountA, newInstall), dao.listOwnerBindings("qq"))
            assertFalse(migrated.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { it.moveToFirst() })
            assertTrue(dao.listOwnerBindings("missing").isEmpty())
        } finally {
            database?.close()
            context.deleteDatabase(name)
        }
    }
}
