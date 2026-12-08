package com.elymbot.android.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 34)
class JsonlAttachmentCleanupTest {
    @Test
    fun malformedHistoryPreventsCleanupAndValidReferencesProtectSharedAssets() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val token = UUID.randomUUID().toString()
        val databaseName = "jsonl-cleanup-$token.db"
        val historyRoot = File(context.cacheDir, "jsonl-cleanup-history-$token")
        val assetRoot = File(context.cacheDir, "jsonl-cleanup-media-$token")
        var database: ElymBotDatabase? = null

        try {
            val openDatabase = ElymBotDatabase.open(context, databaseName)
            database = openDatabase
            openDatabase.personaDao().insert(
                PersonaEntity(
                    id = "cleanup-persona-$token",
                    name = "Cleanup fixture",
                    description = "",
                    tagsValue = "",
                    prompt = "",
                    favorite = false,
                    coverPath = "media/shared.png",
                    atlasTile = 0,
                    coverX = 0f,
                    coverY = 0f,
                    avatarX = 0f,
                    avatarY = 0f,
                    sortOrder = 0,
                ),
            )

            assetRoot.mkdirs()
            File(assetRoot, "unreferenced.png").writeBytes(byteArrayOf(1))
            File(assetRoot, "shared.png").writeBytes(byteArrayOf(2))
            File(assetRoot, "jsonl.png").writeBytes(byteArrayOf(3))
            val historyStore = JsonlSessionHistoryStore(historyRoot)
            historyStore.appendMessage(
                SessionHistoryMessage(
                    id = "message-$token",
                    sessionId = "session-$token",
                    turnSequence = 1,
                    messageIndex = 0,
                    role = "USER",
                    category = "HISTORY",
                    text = "synthetic cleanup reference",
                    createdAtEpochMillis = System.currentTimeMillis(),
                    attachments = listOf(
                        SessionHistoryAttachment("attachment-$token", "media/jsonl.png", "image/png", 1),
                    ),
                ),
            )
            val repository = ElymBotDataRepository(
                context = context,
                database = openDatabase,
                assets = PrivateAssetStore(context, root = assetRoot),
                historyStore = historyStore,
            )
            val malformedLog = File(historyRoot, "broken.jsonl")
            malformedLog.writeText("{\n", Charsets.UTF_8)

            repository.cleanupUnreferencedAssets()

            assertTrue(File(assetRoot, "unreferenced.png").exists())
            assertTrue(File(assetRoot, "shared.png").exists())
            assertTrue(File(assetRoot, "jsonl.png").exists())

            assertTrue(malformedLog.delete())
            repository.cleanupUnreferencedAssets()

            assertFalse(File(assetRoot, "unreferenced.png").exists())
            assertTrue(File(assetRoot, "shared.png").exists())
            assertTrue(File(assetRoot, "jsonl.png").exists())
        } finally {
            database?.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetRoot.deleteRecursively()
        }
    }
}
