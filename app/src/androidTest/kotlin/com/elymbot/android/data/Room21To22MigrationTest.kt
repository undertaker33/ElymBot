package com.elymbot.android.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Room21To22MigrationTest {
    @Test
    fun migrationRemovesObservedActorsAndPreservesBindingsAndDirectory() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "room-21-to-22-${UUID.randomUUID()}.db"
        val owner = PlatformOwnerBindingEntity("qq", "installation", "qq", "123456", "private:222", "222", true, false, 123)
        val directory = QqObservedCandidateEntity("qq", "qq", "123456", "installation", "PRIVATE", "", "222", "Name")
        try {
            val original = ElymBotDatabase.open(context, name)
            try {
                original.platformRouteDao().upsertOwnerBinding(owner)
                original.qqObservedCandidateDao().insertIfMissing(directory)
            } finally {
                original.close()
            }
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
                raw.execSQL("CREATE TABLE platform_observed_actors (pluginId TEXT NOT NULL, installationInstanceId TEXT NOT NULL, accountId TEXT NOT NULL, actorId TEXT NOT NULL, routeJson TEXT NOT NULL, PRIMARY KEY(pluginId, installationInstanceId, accountId, actorId))")
                raw.execSQL("INSERT INTO platform_observed_actors VALUES ('qq', 'installation', '123456', '222', '{}')")
                raw.execSQL("PRAGMA user_version = 21")
            }
            val migrated = ElymBotDatabase.open(context, name)
            try {
                assertEquals(owner, migrated.platformRouteDao().getOwnerBinding("qq", "installation", "123456"))
                assertEquals(listOf(directory), migrated.qqObservedCandidateDao().observed(
                    "qq", "qq", "123456", "installation", "PRIVATE", "",
                ))
                val oldTable = migrated.openHelper.readableDatabase.query(
                    "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'platform_observed_actors'",
                ).use { it.moveToFirst() }
                assertFalse(oldTable)
            } finally {
                migrated.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
