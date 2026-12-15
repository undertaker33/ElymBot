package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.ConversationEntity
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PlatformConversationBindingEntity
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.android.data.PlatformInboundSegmentEntity
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.SessionContinuationEntity
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InvalidContextMediaCleanupTest {
    @Test
    fun revokedContextDetachesOnlyUnreferencedMediaAfterWorkFinishes() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "context-cleanup-${UUID.randomUUID()}")
        val assets = File(root, "assets")
        val db = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        try {
            val repository = ElymBotDataRepository(
                context, db, assets = PrivateAssetStore(context, root = assets),
                historyStore = JsonlSessionHistoryStore(File(root, "history")),
            )
            db.personaDao().insert(
                PersonaEntity(
                    id = "persona", name = "Test", description = "", tagsValue = "", prompt = "",
                    favorite = false, coverPath = null, atlasTile = 0, coverX = 0f, coverY = 0f,
                    avatarX = 0f, avatarY = 0f, sortOrder = 0,
                ),
            )
            db.conversationDao().insert(
                ConversationEntity(
                    id = "session", kind = "DEDICATED", personaId = "persona", title = null,
                    mainKey = null, currentCheckpointId = "checkpoint", nextTurnSequence = 1,
                    unread = false, createdAt = 1, lastActivityAt = 1,
                ),
            )
            val routes = db.platformRouteDao()
            routes.insertBinding(
                PlatformConversationBindingEntity(
                    pluginId = "qq", installationInstanceId = "new", channelId = "qq", accountId = "42",
                    conversationId = "group:100", actorId = "", sessionId = "session",
                    historyVisibility = "GROUP_PUBLIC", createdAtEpochMillis = 1, updatedAtEpochMillis = 1,
                ),
            )
            fun inbox(id: String, instance: String, processing: String, status: String) =
                PlatformInboundInboxEntity(
                    id = id, pluginId = "qq", installationInstanceId = instance, channelId = "qq",
                    accountId = "42", conversationId = "group:100", actorId = "1", messageId = id,
                    sessionId = "session", processing = processing, historyVisibility = "GROUP_PUBLIC",
                    policyRevision = 1, status = status, text = id, targetChannelId = null,
                    targetConversationId = null, targetAccountId = null, targetActorId = null,
                    referenceMessageId = null, turnSequence = null, receivedAtEpochMillis = 1,
                    updatedAtEpochMillis = 1,
                )
            suspend fun add(row: PlatformInboundInboxEntity, path: String) {
                routes.insertInbound(row)
                routes.insertInboundSegments(
                    listOf(
                        PlatformInboundSegmentEntity(
                            inboxId = row.id, segmentIndex = 0, kind = "IMAGE", textValue = null,
                            resourceId = null, mediaType = "image/png", displayName = null,
                            declaredSizeBytes = null, privatePath = path, byteSize = 1, projectionStatus = "IMAGE_READY",
                        ),
                    ),
                )
            }
            val media = assets.apply { mkdirs() }
            listOf("old.bin", "shared.bin", "current.bin").forEach { File(media, it).writeBytes(byteArrayOf(1)) }
            add(inbox("old", "old", "CONTEXT_ONLY", "STORED_CONTEXT"), "media/old.bin")
            add(inbox("shared-old", "old", "CONTEXT_ONLY", "STORED_CONTEXT"), "media/shared.bin")
            add(inbox("current", "new", "CONTEXT_ONLY", "STORED_CONTEXT"), "media/current.bin")
            add(inbox("live", "old", "TRIGGER_AGENT", "QUEUED"), "media/shared.bin")
            suspend fun clean() = cleanInvalidContextMedia(repository, "qq", { "new" to "42" }, { false })
            clean()
            assertNotNull(routes.inboundSegments("old").single().privatePath)
            routes.updateInboundStatus("live", "COMPLETED", 2)
            db.sessionContinuationDao().put(
                SessionContinuationEntity("session", "execution", "attempt", 1, "checkpoint", "PAUSED", null),
            )
            clean()
            assertNotNull(routes.inboundSegments("old").single().privatePath)
            db.sessionContinuationDao().remove("session", "execution", "attempt", 1, "checkpoint")
            clean()
            assertNull(routes.inboundSegments("old").single().privatePath)
            assertNull(routes.inboundSegments("shared-old").single().privatePath)
            assertNotNull(routes.inboundById("old"))
            assertNotNull(routes.inboundSegments("current").single().privatePath)
            assertNotNull(routes.inboundSegments("live").single().privatePath)
            assertFalse(File(media, "old.bin").exists())
            assertTrue(File(media, "shared.bin").exists())
            assertTrue(File(media, "current.bin").exists())

            // A disabled installation retains its identity and its bound context.
            cleanInvalidContextMedia(
                repository, "qq", { null }, { false },
                installedIdentity = { InstalledContextMediaIdentity("new") },
            )
            assertNotNull(routes.inboundSegments("current").single().privatePath)

            // A live policy denial detaches context only after active work ends.
            suspend fun cleanDenied(busy: Boolean) = cleanInvalidContextMedia(
                repository, "qq", { "new" to null }, { busy },
                installedIdentity = { InstalledContextMediaIdentity("new") },
                deniedByCurrentPolicy = { it.id == "current" },
            )
            cleanDenied(true)
            assertNotNull(routes.inboundSegments("current").single().privatePath)
            cleanDenied(false)
            assertNull(routes.inboundSegments("current").single().privatePath)
            assertFalse(File(media, "current.bin").exists())
            assertNotNull(routes.inboundById("current"))

            // Confirmed uninstall also invalidates a still-bound context.
            File(media, "uninstalled.bin").writeBytes(byteArrayOf(1))
            add(inbox("uninstalled", "new", "CONTEXT_ONLY", "STORED_CONTEXT"), "media/uninstalled.bin")
            cleanInvalidContextMedia(
                repository, "qq", { null }, { false },
                installedIdentity = { InstalledContextMediaIdentity(null) },
            )
            assertNull(routes.inboundSegments("uninstalled").single().privatePath)
            assertFalse(File(media, "uninstalled.bin").exists())
            assertTrue(File(media, "shared.bin").exists())
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }
}
