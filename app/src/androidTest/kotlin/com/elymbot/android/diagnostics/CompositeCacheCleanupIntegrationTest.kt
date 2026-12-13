package com.elymbot.android.diagnostics

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.AttachmentEntity
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.MessageEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.ToolResultFileCacheCleanupOwner
import com.elymbot.android.data.ToolResultFileStore
import com.elymbot.android.data.ToolResultSessionProtectionLease
import com.elymbot.android.data.TurnEntity
import com.elymbot.android.runtime.container.ProotTemporaryDirectoryCacheOwner
import com.elymbot.android.runtime.container.ProotTemporaryDirectoryLease
import com.elymbot.core.contract.ToolResultStoreErrorCode
import com.elymbot.core.contract.ToolResultStoreException
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompositeCacheCleanupIntegrationTest {
    @Test
    fun cleanupPreservesConcurrentReferencesAcrossOwnersAndReclaimsIdleItems() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "composite-cache-${UUID.randomUUID()}")
        assertTrue(root.mkdirs())

        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val historyStore = JsonlSessionHistoryStore(File(root, "history"))
        val mediaRoot = File(root, "media")
        assertTrue(mediaRoot.mkdirs())
        val repository = ElymBotDataRepository(
            context = context,
            database = database,
            assets = PrivateAssetStore(context, root = mediaRoot),
            historyStore = historyStore,
        )

        val coordinator = CacheCleanupCoordinator()
        val toolSessions = mutableSetOf<String>()
        val toolStore = ToolResultFileStore(
            rootDirectory = File(root, "tool-store"),
            sessionExists = { it in toolSessions },
        )
        val runtimeLogDirectory = File(root, "runtime-log")
        val containerLogDirectory = File(root, "container-log")
        val exportDirectory = File(root, "exports")
        val prootCacheDirectory = File(root, "proot")
        val runtimeLog = RuntimeDiagnosticLogStore(runtimeLogDirectory, maxFileBytes = 128)
        val containerLog = BoundedRedactedContainerLogStore(containerLogDirectory, maxFileBytes = 256)
        val exportOwner = DiagnosticExportCacheOwner(exportDirectory)
        val prootOwner = ProotTemporaryDirectoryCacheOwner(prootCacheDirectory)

        var activeToolReadLease: CacheResourceLease? = null
        var suspendedToolLease: ToolResultSessionProtectionLease? = null
        var runtimeLogReadLease: CacheResourceLease? = null
        var containerLogReadLease: CacheResourceLease? = null
        var containerProducerLease: BoundedRedactedContainerLogStore.ProducerLease? = null
        var activeExportLease: CacheResourceLease? = null
        var activeProotResourceLease: CacheResourceLease? = null
        var activeProotLease: ProotTemporaryDirectoryLease? = null
        var exportJob: Deferred<File>? = null
        val finishExportWrite = CompletableDeferred<Unit>()

        try {
            seedReferencedUserAttachment(database, repository, mediaRoot)

            toolStore.registerCacheOwner(coordinator)
            coordinator.registerOwner(runtimeLog)
            coordinator.registerOwner(containerLog)
            coordinator.registerOwner(exportOwner)
            coordinator.registerOwner(prootOwner)
            coordinator.registerOwner(repository.assetCacheCleanupOwner())

            val activeSession = "cache-active"
            val suspendedSession = "cache-suspended"
            val idleSession = "cache-idle"
            toolSessions.addAll(setOf(activeSession, suspendedSession, idleSession))
            val activeResult = toolStore.persist(activeSession, "active read reference payload")
            val suspendedResult = toolStore.persist(suspendedSession, "suspended turn reference payload")
            val idleResult = toolStore.persist(idleSession, "idle result payload")
            activeToolReadLease = coordinator.acquireLease(
                ToolResultFileCacheCleanupOwner.OWNER_ID,
                ToolResultFileCacheCleanupOwner.resourceId(activeSession, activeResult.ref),
            )
            suspendedToolLease = toolStore.acquireSessionProtection(suspendedSession)
            toolSessions.clear()

            repeat(12) {
                runtimeLog.record(DiagnosticSeverity.WARNING, DiagnosticComponent.APP, DiagnosticEventCode.APP_STARTED)
            }
            val runtimeCurrent = File(runtimeLogDirectory, "app-runtime.log")
            val runtimeRotated = File(runtimeLogDirectory, "app-runtime.log.1")
            assertTrue(runtimeCurrent.isFile)
            assertTrue(runtimeRotated.isFile)
            runtimeLogReadLease = coordinator.acquireLease(
                RuntimeDiagnosticLogStore.OWNER_ID,
                RuntimeDiagnosticLogStore.READ_RESOURCE_ID,
            )

            containerProducerLease = containerLog.acquireProducer()
            repeat(48) { index -> containerLog.appendLine("active-container-line-$index") }
            val containerCurrent = File(containerLogDirectory, "container-runtime.log")
            val containerRotated = File(containerLogDirectory, "container-runtime.log.1")
            assertTrue(containerCurrent.isFile)
            assertTrue(containerRotated.isFile)
            containerLogReadLease = coordinator.acquireLease(
                BoundedRedactedContainerLogStore.OWNER_ID,
                BoundedRedactedContainerLogStore.READ_RESOURCE_ID,
            )

            val idleArchive = DiagnosticExportWriter(exportDirectory).write(
                snapshot(),
                recentEvents = emptyList(),
            ).file
            val exportTransaction = DiagnosticExportTransaction(coordinator)
            val exportWriteStarted = CompletableDeferred<DiagnosticExportArchive>()
            exportJob = async {
                exportTransaction.create(
                    write = {
                        DiagnosticExportWriter(exportDirectory).write(
                            snapshot(),
                            recentEvents = emptyList(),
                        ).also { archive ->
                            exportWriteStarted.complete(archive)
                            finishExportWrite.await()
                        }
                    },
                    publish = { archive, lease ->
                        activeExportLease = lease
                        archive.file
                    },
                    record = {},
                )
            }
            val activeArchiveWhileWriting = withTimeout(5_000) { exportWriteStarted.await() }

            assertTrue(prootCacheDirectory.mkdirs())
            val activeProot = ProotTemporaryDirectoryLease.create(prootCacheDirectory)
            activeProotLease = activeProot
            val activeProotDirectory = activeProot.directory
            File(activeProotDirectory, "active-guest-data.bin").writeText("active guest payload")
            val staleProot = ProotTemporaryDirectoryLease.create(prootCacheDirectory)
            val staleProotDirectory = staleProot.directory
            File(staleProotDirectory, "stale-guest-data.bin").writeText("stale guest payload")
            staleProot.close()
            activeProotResourceLease = coordinator.acquireLease(prootOwner.cleanupOwnerId, activeProotDirectory.name)

            val beforeInspection = coordinator.inspectAll().associateBy(CacheOwnerInspectionResult::ownerId)
            assertEquals(
                setOf(
                    ToolResultFileCacheCleanupOwner.OWNER_ID,
                    RuntimeDiagnosticLogStore.OWNER_ID,
                    BoundedRedactedContainerLogStore.OWNER_ID,
                    DiagnosticExportCacheOwner.OWNER_ID,
                    prootOwner.cleanupOwnerId,
                    PrivateAssetStore.CACHE_OWNER_ID,
                ),
                beforeInspection.keys,
            )
            assertTrue(beforeInspection.values.all { !it.failed })
            val toolUsage = requireNotNull(beforeInspection.getValue(ToolResultFileCacheCleanupOwner.OWNER_ID).usage)
            assertEquals(1, toolUsage.reclaimableItems)
            assertEquals(2, toolUsage.protectedItems)
            assertTrue(toolUsage.reclaimableBytes > 0)
            assertTrue(toolUsage.protectedBytes > 0)
            assertEquals(
                CacheOwnerUsage(0, 0, 2, runtimeCurrent.length() + runtimeRotated.length()),
                beforeInspection.getValue(RuntimeDiagnosticLogStore.OWNER_ID).usage,
            )
            assertEquals(
                CacheOwnerUsage(0, 0, 2, containerCurrent.length() + containerRotated.length()),
                beforeInspection.getValue(BoundedRedactedContainerLogStore.OWNER_ID).usage,
            )
            assertEquals(
                CacheOwnerUsage(0, 0, 2, idleArchive.length() + activeArchiveWhileWriting.file.length()),
                beforeInspection.getValue(DiagnosticExportCacheOwner.OWNER_ID).usage,
            )
            assertEquals(null, beforeInspection.getValue(prootOwner.cleanupOwnerId).usage)
            assertEquals(
                CacheOwnerUsage(1, ORPHAN_ASSET_BYTES, 1, ATTACHED_ASSET_BYTES),
                beforeInspection.getValue(PrivateAssetStore.CACHE_OWNER_ID).usage,
            )

            val whileAllReferencesHeld = coordinator.cleanAll().associateBy(CacheOwnerCleanupResult::ownerId)
            assertTrue(whileAllReferencesHeld.values.all { !it.failed && it.result != null })
            assertEquals(1, whileAllReferencesHeld.getValue(ToolResultFileCacheCleanupOwner.OWNER_ID).result?.removedItems)
            assertEquals(2, whileAllReferencesHeld.getValue(ToolResultFileCacheCleanupOwner.OWNER_ID).result?.protectedItems)
            assertEquals(0, whileAllReferencesHeld.getValue(RuntimeDiagnosticLogStore.OWNER_ID).result?.removedItems)
            assertEquals(2, whileAllReferencesHeld.getValue(RuntimeDiagnosticLogStore.OWNER_ID).result?.protectedItems)
            assertEquals(0, whileAllReferencesHeld.getValue(BoundedRedactedContainerLogStore.OWNER_ID).result?.removedItems)
            assertEquals(2, whileAllReferencesHeld.getValue(BoundedRedactedContainerLogStore.OWNER_ID).result?.protectedItems)
            assertEquals(0, whileAllReferencesHeld.getValue(DiagnosticExportCacheOwner.OWNER_ID).result?.removedItems)
            assertEquals(2, whileAllReferencesHeld.getValue(DiagnosticExportCacheOwner.OWNER_ID).result?.protectedItems)
            assertEquals(1, whileAllReferencesHeld.getValue(prootOwner.cleanupOwnerId).result?.removedItems)
            assertEquals(1, whileAllReferencesHeld.getValue(prootOwner.cleanupOwnerId).result?.protectedItems)
            assertEquals(1, whileAllReferencesHeld.getValue(PrivateAssetStore.CACHE_OWNER_ID).result?.removedItems)
            assertEquals(1, whileAllReferencesHeld.getValue(PrivateAssetStore.CACHE_OWNER_ID).result?.protectedItems)

            assertTrue(idleArchive.isFile)
            assertTrue(activeArchiveWhileWriting.file.isFile)
            assertFalse(staleProotDirectory.exists())
            assertTrue(activeProotDirectory.isDirectory)
            assertEquals("active guest payload", File(activeProotDirectory, "active-guest-data.bin").readText())
            assertTrue(runtimeLog.readRecent().isNotEmpty())
            assertTrue(containerLog.readRecent().isNotEmpty())
            assertEquals(ATTACHED_ASSET_CONTENT, File(mediaRoot, ATTACHED_ASSET_NAME).readText())
            assertFalse(File(mediaRoot, ORPHAN_ASSET_NAME).exists())

            toolSessions.addAll(setOf(activeSession, suspendedSession))
            assertEquals("active read reference payload", toolStore.readPage(activeSession, activeResult.ref, 0, 128).content)
            assertEquals(
                "suspended turn reference payload",
                toolStore.readPage(suspendedSession, suspendedResult.ref, 0, 128).content,
            )
            toolSessions.removeAll(setOf(activeSession, suspendedSession))
            toolSessions.add(idleSession)
            val removedIdleRead = runCatching { toolStore.readPage(idleSession, idleResult.ref, 0, 128) }
                .exceptionOrNull()
            assertTrue(removedIdleRead is ToolResultStoreException)
            assertEquals(ToolResultStoreErrorCode.NOT_FOUND, (removedIdleRead as ToolResultStoreException).code)
            toolSessions.remove(idleSession)

            finishExportWrite.complete(Unit)
            val activeArchive = withTimeout(5_000) { requireNotNull(exportJob).await() }
            assertEquals(activeArchiveWhileWriting.file, activeArchive)
            assertTrue(ZipFile(activeArchive).use { it.entries().hasMoreElements() })
            assertNotNull(activeExportLease)

            runtimeLogReadLease?.release()
            runtimeLogReadLease = null
            containerLogReadLease?.release()
            containerLogReadLease = null

            val afterReadLeasesReleased = coordinator.inspectAll().associateBy(CacheOwnerInspectionResult::ownerId)
            assertEquals(
                CacheOwnerUsage(1, runtimeRotated.length(), 1, runtimeCurrent.length()),
                afterReadLeasesReleased.getValue(RuntimeDiagnosticLogStore.OWNER_ID).usage,
            )
            assertEquals(
                CacheOwnerUsage(1, containerRotated.length(), 1, containerCurrent.length()),
                afterReadLeasesReleased.getValue(BoundedRedactedContainerLogStore.OWNER_ID).usage,
            )
            assertEquals(
                CacheOwnerUsage(1, idleArchive.length(), 1, activeArchive.length()),
                afterReadLeasesReleased.getValue(DiagnosticExportCacheOwner.OWNER_ID).usage,
            )

            val afterReadLeaseCleanup = coordinator.cleanAll().associateBy(CacheOwnerCleanupResult::ownerId)
            assertEquals(1, afterReadLeaseCleanup.getValue(RuntimeDiagnosticLogStore.OWNER_ID).result?.removedItems)
            assertEquals(1, afterReadLeaseCleanup.getValue(RuntimeDiagnosticLogStore.OWNER_ID).result?.protectedItems)
            assertEquals(1, afterReadLeaseCleanup.getValue(BoundedRedactedContainerLogStore.OWNER_ID).result?.removedItems)
            assertEquals(1, afterReadLeaseCleanup.getValue(BoundedRedactedContainerLogStore.OWNER_ID).result?.protectedItems)
            assertEquals(1, afterReadLeaseCleanup.getValue(DiagnosticExportCacheOwner.OWNER_ID).result?.removedItems)
            assertEquals(1, afterReadLeaseCleanup.getValue(DiagnosticExportCacheOwner.OWNER_ID).result?.protectedItems)
            assertTrue(runtimeCurrent.isFile)
            assertFalse(runtimeRotated.exists())
            assertTrue(containerCurrent.isFile)
            assertFalse(containerRotated.exists())
            assertFalse(idleArchive.exists())
            assertTrue(activeArchive.isFile)

            containerProducerLease?.close()
            containerProducerLease = null
            val afterProducerReleased = coordinator.cleanAll().associateBy(CacheOwnerCleanupResult::ownerId)
            assertEquals(1, afterProducerReleased.getValue(BoundedRedactedContainerLogStore.OWNER_ID).result?.removedItems)
            assertFalse(containerCurrent.exists())

            activeToolReadLease?.release()
            activeToolReadLease = null
            suspendedToolLease?.release()
            suspendedToolLease = null
            val afterToolLeasesReleased = coordinator.cleanAll().associateBy(CacheOwnerCleanupResult::ownerId)
            assertEquals(2, afterToolLeasesReleased.getValue(ToolResultFileCacheCleanupOwner.OWNER_ID).result?.removedItems)
            assertFalse(toolResultDirectory(activeSession, activeResult.ref, root).exists())
            assertFalse(toolResultDirectory(suspendedSession, suspendedResult.ref, root).exists())

            activeExportLease?.release()
            activeExportLease = null
            val afterExportLeaseReleased = coordinator.cleanAll().associateBy(CacheOwnerCleanupResult::ownerId)
            assertEquals(1, afterExportLeaseReleased.getValue(DiagnosticExportCacheOwner.OWNER_ID).result?.removedItems)
            assertFalse(activeArchive.exists())

            activeProotResourceLease?.release()
            activeProotResourceLease = null
            activeProotLease?.close()
            activeProotLease = null
            val afterProotLeaseReleased = coordinator.cleanAll().associateBy(CacheOwnerCleanupResult::ownerId)
            assertEquals(1, afterProotLeaseReleased.getValue(prootOwner.cleanupOwnerId).result?.removedItems)
            assertFalse(activeProotDirectory.exists())
            assertEquals(ATTACHED_ASSET_CONTENT, File(mediaRoot, ATTACHED_ASSET_NAME).readText())
        } finally {
            finishExportWrite.complete(Unit)
            exportJob?.let { runCatching { withTimeout(5_000) { it.await() } } }
            activeExportLease?.let { runCatching { it.release() } }
            activeToolReadLease?.let { runCatching { it.release() } }
            suspendedToolLease?.let { runCatching { it.release() } }
            runtimeLogReadLease?.let { runCatching { it.release() } }
            containerLogReadLease?.let { runCatching { it.release() } }
            containerProducerLease?.close()
            activeProotResourceLease?.let { runCatching { it.release() } }
            activeProotLease?.close()
            database.close()
            root.deleteRecursively()
        }
    }

    private suspend fun seedReferencedUserAttachment(
        database: ElymBotDatabase,
        repository: ElymBotDataRepository,
        mediaRoot: File,
    ) {
        val personaId = "cache-test-persona-${UUID.randomUUID()}"
        database.personaDao().insert(
            PersonaEntity(
                id = personaId,
                name = "Cache test persona",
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
            ),
        )
        repository.initialize()
        File(mediaRoot, ATTACHED_ASSET_NAME).writeText(ATTACHED_ASSET_CONTENT)
        File(mediaRoot, ORPHAN_ASSET_NAME).writeText(ORPHAN_ASSET_CONTENT)
        val main = requireNotNull(database.conversationDao().getMain())
        val turnSequence = main.nextTurnSequence
        val messageId = "cache-test-attachment-message"
        database.turnDao().insert(
            TurnEntity(
                sessionId = main.id,
                sequence = turnSequence,
                executionId = "cache-test-execution",
                attemptId = "cache-test-attempt",
                status = "COMPLETED",
                startedAt = 1,
                finishedAt = 2,
                personaId = main.personaId,
                personaName = "Cache test persona",
                personaPrompt = "",
                primaryServiceId = null,
                primaryModelId = null,
                visionServiceId = null,
                visionModelId = null,
                failureKind = null,
                retryable = false,
            ),
        )
        database.messageDao().insert(
            MessageEntity(
                id = messageId,
                sessionId = main.id,
                turnSequence = turnSequence,
                messageIndex = 0,
                role = "USER",
                text = "Synthetic attachment reference",
                category = "HISTORY",
                status = "COMPLETED",
                author = null,
            ),
        )
        database.attachmentDao().insert(
            AttachmentEntity(
                id = "cache-test-attachment",
                messageId = messageId,
                privatePath = "media/$ATTACHED_ASSET_NAME",
                mediaType = "text/plain",
                byteSize = ATTACHED_ASSET_BYTES,
            ),
        )
    }

    private fun toolResultDirectory(sessionId: String, ref: String, root: File): File =
        File(File(File(root, "tool-store"), sessionId), "tool-results/$ref")

    private fun snapshot() = DiagnosticSnapshot(
        generatedAtEpochMillis = 1,
        appVersionName = "0.1.0",
        appVersionCode = 1,
        releaseChannel = DiagnosticReleaseChannel.ALPHA,
        androidApiLevel = 0,
        checks = emptyList(),
        sessions = SessionDiagnosticSummary(0, 0, 0, 0, 0, 0),
        platforms = PlatformDiagnosticSummary(0, 0, 0, 0, 0, 0),
        cache = CacheDiagnosticSummary(0, 0, 0, null),
    )

    private companion object {
        const val ATTACHED_ASSET_NAME = "user-attachment.txt"
        const val ATTACHED_ASSET_CONTENT = "preserve this attached user file"
        const val ATTACHED_ASSET_BYTES = 32L
        const val ORPHAN_ASSET_NAME = "orphan.bin"
        const val ORPHAN_ASSET_CONTENT = "remove this orphan"
        const val ORPHAN_ASSET_BYTES = 18L
    }
}
