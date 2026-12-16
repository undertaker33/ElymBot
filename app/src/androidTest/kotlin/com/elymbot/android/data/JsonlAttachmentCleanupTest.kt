package com.elymbot.android.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.elymbot.android.diagnostics.CacheCleanupCoordinator
import com.elymbot.android.diagnostics.CacheCleanupResult
import com.elymbot.android.diagnostics.CacheOwnerUsage
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
            val coordinator = CacheCleanupCoordinator()
            coordinator.registerOwner(repository.assetCacheCleanupOwner())

            repository.cleanupUnreferencedAssets()

            val unavailableInspection = coordinator.inspectAll().single()
            assertFalse(unavailableInspection.failed)
            assertEquals(null, unavailableInspection.usage)
            val unavailableCleanup = coordinator.cleanAll().single()
            assertTrue(unavailableCleanup.failed)

            assertTrue(File(assetRoot, "unreferenced.png").exists())
            assertTrue(File(assetRoot, "shared.png").exists())
            assertTrue(File(assetRoot, "jsonl.png").exists())

            assertTrue(malformedLog.delete())
            repository.cleanupUnreferencedAssets()

            assertFalse(File(assetRoot, "unreferenced.png").exists())
            assertTrue(File(assetRoot, "shared.png").exists())
            assertTrue(File(assetRoot, "jsonl.png").exists())

            val ownerOrphan = File(assetRoot, "owner-orphan.png").apply {
                writeBytes(byteArrayOf(4, 5, 6, 7, 8))
            }
            val activeAsset = File(assetRoot, "active.png").apply {
                writeBytes(byteArrayOf(9, 10, 11, 12))
            }
            val outsideTarget = File(context.cacheDir, "jsonl-cleanup-outside-$token.bin").apply {
                writeText("outside media root")
            }
            val link = File(assetRoot, "linked.png")
            val hasSymlink = runCatching {
                Files.createSymbolicLink(link.toPath(), outsideTarget.toPath())
            }.isSuccess
            val activeLease = repository.assets.retainReferenceLease("media/active.png")
            try {
                coordinator.withLease(
                    PrivateAssetStore.CACHE_OWNER_ID,
                    PrivateAssetStore.cacheResourceId("media/owner-orphan.png"),
                ) {
                    val leaseInspection = coordinator.inspectAll().single()
                    assertFalse(leaseInspection.failed)
                    assertEquals(CacheOwnerUsage(0, 0, 4, 11), leaseInspection.usage)
                    val leaseCleanup = coordinator.cleanAll().single()
                    assertFalse(leaseCleanup.failed)
                    assertEquals(CacheCleanupResult(0, 0, 4), leaseCleanup.result)
                    assertTrue(ownerOrphan.isFile)
                }

                val inspection = coordinator.inspectAll().single()
                assertFalse(inspection.failed)
                assertEquals(CacheOwnerUsage(1, 5, 3, 6), inspection.usage)
                assertTrue(ownerOrphan.isFile)
                assertEquals(byteArrayOf(4, 5, 6, 7, 8).toList(), ownerOrphan.readBytes().toList())

                val cleanup = coordinator.cleanAll().single()
                assertFalse(cleanup.failed)
                assertEquals(CacheCleanupResult(1, 5, 3), cleanup.result)
                assertFalse(ownerOrphan.exists())
                assertTrue(File(assetRoot, "shared.png").isFile)
                assertTrue(File(assetRoot, "jsonl.png").isFile)
                assertTrue(activeAsset.isFile)
                if (hasSymlink) {
                    assertTrue(Files.isSymbolicLink(link.toPath()))
                    assertEquals("outside media root", outsideTarget.readText())
                }
            } finally {
                activeLease.close()
                if (hasSymlink) Files.deleteIfExists(link.toPath())
                outsideTarget.delete()
            }

            val releasedInspection = coordinator.inspectAll().single()
            assertFalse(releasedInspection.failed)
            assertEquals(CacheOwnerUsage(1, 4, 2, 2), releasedInspection.usage)
            val releasedCleanup = coordinator.cleanAll().single()
            assertFalse(releasedCleanup.failed)
            assertEquals(CacheCleanupResult(1, 4, 2), releasedCleanup.result)
            assertFalse(activeAsset.exists())
            assertTrue(File(assetRoot, "shared.png").isFile)
            assertTrue(File(assetRoot, "jsonl.png").isFile)
        } finally {
            database?.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetRoot.deleteRecursively()
        }
    }
}
