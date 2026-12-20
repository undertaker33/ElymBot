package com.elymbot.android.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Room22To23MigrationTest {
    @Test
    fun migrationPreservesLegacyMessagesAndSegments() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "room-22-to-23-${UUID.randomUUID()}.db"
        val factory = FrameworkSQLiteOpenHelperFactory()
        val old = factory.create(SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name).callback(object : SupportSQLiteOpenHelper.Callback(22) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE messages (id TEXT PRIMARY KEY, text TEXT NOT NULL)")
                    db.execSQL("CREATE TABLE platform_inbound_segments (inboxId TEXT, segmentIndex INTEGER, kind TEXT)")
                    db.execSQL("INSERT INTO messages VALUES ('message', 'legacy')")
                    db.execSQL("INSERT INTO platform_inbound_segments VALUES ('inbox', 0, 'IMAGE')")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build())
        try {
            old.writableDatabase
            old.close()
            val migrated = factory.create(SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name).callback(object : SupportSQLiteOpenHelper.Callback(23) {
                    override fun onCreate(db: SupportSQLiteDatabase) = error("Legacy database missing")
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        assertEquals(22, oldVersion)
                        ElymBotDatabase.MIGRATION_22_23.migrate(db)
                    }
                }).build())
            try {
                val db = migrated.writableDatabase
                db.query("SELECT text, normalizedMessageJson FROM messages").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("legacy", it.getString(0))
                    assertTrue(it.isNull(1))
                }
                db.query("SELECT kind, detailsJson FROM platform_inbound_segments").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("IMAGE", it.getString(0))
                    assertTrue(it.isNull(1))
                }
            } finally {
                migrated.close()
            }
        } finally {
            old.close()
            context.deleteDatabase(name)
        }
    }
}
