package com.elymbot.android.data

import com.elymbot.android.diagnostics.CacheCleanupCoordinator
import com.elymbot.android.diagnostics.CacheOwnerUsage
import com.elymbot.core.contract.ToolResultPolicy
import com.elymbot.core.contract.ToolResultReferences
import com.elymbot.core.contract.ToolResultStoreErrorCode
import com.elymbot.core.contract.ToolResultStoreException
import com.elymbot.core.tool.ToolResultUtf8
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.LinkOption
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

class ToolResultFileStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun nonstandardRootsRemainConfinedToDataDirectory() = runBlocking {
        val data = temporaryFolder.newFolder("data")
        val nested = File(data, "cache/fixture").apply { mkdirs() }
        val store = ToolResultFileStore(nested, { true }, trustedDataDirectory = data)
        val result = store.persist("main", 1, "payload")
        assertEquals("payload", store.readPage("main", result.ref, 0, 32).content)

        val outside = temporaryFolder.newFolder("data-other")
        for (root in listOf(data, outside)) {
            val rejected = ToolResultFileStore(root, { true }, trustedDataDirectory = data)
            assertStoreError(ToolResultStoreErrorCode.INTEGRITY_FAILURE) { rejected.persist("main", "payload") }
            assertStoreError(ToolResultStoreErrorCode.INTEGRITY_FAILURE) { rejected.reclaimPendingRollbacks() }
        }
        assertTrue(outside.list()!!.isEmpty())
    }

    @Test
    fun nonstandardRootsRejectLinkedIntermediateDirectories() = runBlocking {
        val data = temporaryFolder.newFolder("data")
        val outside = temporaryFolder.newFolder("outside")
        val sentinel = File(outside, "sentinel").apply { writeText("untouched") }
        val intermediate = File(data, "intermediate").toPath()
        createLinkOrSkip(intermediate, outside)
        val store = ToolResultFileStore(File(intermediate.toFile(), "fixture"), { true }, trustedDataDirectory = data)
        assertStoreError(ToolResultStoreErrorCode.INTEGRITY_FAILURE) { store.persist("main", "payload") }
        assertStoreError(ToolResultStoreErrorCode.INTEGRITY_FAILURE) { store.reclaimPendingRollbacks() }
        assertEquals("untouched", sentinel.readText())
        assertEquals(setOf("sentinel"), outside.list()!!.toSet())
    }

    @Test
    fun trustedDataDirectoryAncestorAliasAllowsPendingRollbackReclamation() = runBlocking {
        val physical = temporaryFolder.newFolder("physical")
        val data = File(physical, "data").apply { mkdirs() }
        val files = File(data, "files").apply { mkdirs() }
        val alias = File(temporaryFolder.root, "alias").toPath()
        createLinkOrSkip(alias, physical)
        val previous = ToolResultFileStore(files, { true }, sessionSuspended = { true })
        val pending = previous.persist("main", 2, "pending")
        previous.reclaimAfterRestore("main", 1, emptySet())

        val aliasedData = alias.resolve("data").toFile()
        val reopened = ToolResultFileStore(
            File(aliasedData, "files"), { true }, trustedDataDirectory = aliasedData,
        )
        reopened.reclaimPendingRollbacks()
        assertStoreError(ToolResultStoreErrorCode.NOT_FOUND) { reopened.readPage("main", pending.ref, 0, 32) }
        val next = reopened.persist("main", 3, "next")
        assertEquals("next", reopened.readPage("main", next.ref, 0, 32).content)
    }

    @Test
    fun trustedDataDirectoryDoesNotPermitLinkedFilesRootOrDescendants() = runBlocking {
        val data = temporaryFolder.newFolder("trusted-data")
        val outside = temporaryFolder.newFolder("outside-root")
        val sentinel = File(outside, "sentinel").apply { writeText("untouched") }
        val files = File(data, "files")
        createLinkOrSkip(files.toPath(), outside)
        val linkedRoot = ToolResultFileStore(files, { true }, trustedDataDirectory = data)
        assertStoreError(ToolResultStoreErrorCode.INTEGRITY_FAILURE) { linkedRoot.reclaimPendingRollbacks() }
        assertStoreError(ToolResultStoreErrorCode.INTEGRITY_FAILURE) { linkedRoot.persist("main", "payload") }
        assertEquals("untouched", sentinel.readText())
        assertEquals(setOf("sentinel"), outside.list()!!.toSet())

        Files.delete(files.toPath())
        assertTrue(files.mkdir())
        val store = ToolResultFileStore(files, { true }, trustedDataDirectory = data)
        val result = store.persist("main", 2, "payload")
        val content = File(files, "main/tool-results/${result.ref}/content.bin").toPath()
        Files.delete(content)
        createLinkOrSkip(content, sentinel)
        assertStoreError(ToolResultStoreErrorCode.INTEGRITY_FAILURE) { store.readPage("main", result.ref, 0, 32) }
        store.reclaimAfterRestore("main", 1, emptySet())
        assertEquals("untouched", sentinel.readText())
    }

    private fun createLinkOrSkip(link: java.nio.file.Path, target: File) {
        try {
            Files.createSymbolicLink(link, target.toPath())
        } catch (failure: Exception) {
            assumeNoException("Symbolic links are unavailable on this test host", failure)
        }
    }

    @Test
    fun rollbackRemovesOnlyUnreferencedResultsFromTruncatedTurns() = runBlocking {
        val root = temporaryFolder.newFolder("rollback-results")
        val store = store(root)
        val legacy = store.persist("main", "legacy")
        val before = store.persist("main", 1, "before")
        val retained = store.persist("main", 3, "retained")
        val discarded = store.persist("main", 3, "discarded")
        val lease = store.acquireSessionProtection("main")

        store.reclaimAfterRestore("main", 1, setOf(retained.ref))
        assertEquals("discarded", store.readPage("main", discarded.ref, 0, 32).content)
        val later = store.persist("main", 4, "later")
        lease.release()

        assertStoreError(ToolResultStoreErrorCode.NOT_FOUND) { store.readPage("main", discarded.ref, 0, 32) }
        assertEquals("legacy", store.readPage("main", legacy.ref, 0, 32).content)
        assertEquals("before", store.readPage("main", before.ref, 0, 32).content)
        assertEquals("retained", store.readPage("main", retained.ref, 0, 32).content)
        assertEquals("later", store.readPage("main", later.ref, 0, 32).content)
        store.reclaimAfterRestore("main", 1, setOf(retained.ref, later.ref))
        assertEquals("later", store.readPage("main", later.ref, 0, 32).content)
    }

    @Test
    fun suspendedResultsSurviveCleanupAndRollbackUntilRestartedProtectionEnds() = runBlocking {
        val root = temporaryFolder.newFolder("suspended-results")
        var suspended = true
        val store = ToolResultFileStore(root, { it == "main" }, sessionSuspended = { suspended })
        val result = store.persist("main", 2, "suspended")
        val coordinator = CacheCleanupCoordinator()
        store.registerCacheOwner(coordinator)
        store.reclaimAfterRestore("main", 1, emptySet())
        assertEquals(0, coordinator.cleanAll().single().result?.removedItems)
        assertEquals("suspended", store.readPage("main", result.ref, 0, 32).content)

        val reopened = ToolResultFileStore(root, { it == "main" }, sessionSuspended = { suspended })
        reopened.reclaimPendingRollbacks()
        assertEquals("suspended", reopened.readPage("main", result.ref, 0, 32).content)
        suspended = false
        reopened.reclaimPendingRollbacks()
        assertStoreError(ToolResultStoreErrorCode.NOT_FOUND) { reopened.readPage("main", result.ref, 0, 32) }
    }

    @Test
    fun externalLeaseDefersRollbackAndCanBeRetriedAfterRelease() = runBlocking {
        val root = temporaryFolder.newFolder("external-rollback-lease")
        val store = store(root)
        val coordinator = CacheCleanupCoordinator()
        store.registerCacheOwner(coordinator)
        val result = store.persist("main", 2, "leased")
        val lease = coordinator.acquireLease(
            ToolResultFileCacheCleanupOwner.OWNER_ID,
            ToolResultFileCacheCleanupOwner.resourceId("main", result.ref),
        )

        store.reclaimAfterRestore("main", 1, emptySet())
        assertEquals("leased", store.readPage("main", result.ref, 0, 32).content)
        assertEquals(0, coordinator.cleanAll().single().result?.removedItems)
        lease.release()
        store.reclaimPendingRollbacks()
        assertStoreError(ToolResultStoreErrorCode.NOT_FOUND) { store.readPage("main", result.ref, 0, 32) }
    }

    @Test
    fun quotaPrefersUnleasedPendingRollbackToOlderRetainedResults() = runBlocking {
        val root = temporaryFolder.newFolder("quota-pending-rollback")
        val policy = ToolResultPolicy(inlineThresholdBytes = 1, singleResultHardCapBytes = 16, sessionQuotaBytes = 10)
        val store = store(root, policy)
        val coordinator = CacheCleanupCoordinator()
        store.registerCacheOwner(coordinator)
        val retained = store.persist("main", 1, "keep")
        val pending = store.persist("main", 2, "drop")
        Files.setLastModifiedTime(File(root, "main/tool-results/${retained.ref}").toPath(), FileTime.fromMillis(1))
        val lease = coordinator.acquireLease(
            ToolResultFileCacheCleanupOwner.OWNER_ID,
            ToolResultFileCacheCleanupOwner.resourceId("main", pending.ref),
        )
        store.reclaimAfterRestore("main", 1, setOf(retained.ref))
        lease.release()

        val later = store.persist("main", 3, "next")
        assertEquals("keep", store.readPage("main", retained.ref, 0, 32).content)
        assertEquals("next", store.readPage("main", later.ref, 0, 32).content)
        assertStoreError(ToolResultStoreErrorCode.NOT_FOUND) { store.readPage("main", pending.ref, 0, 32) }
    }

    @Test
    fun incompleteEntriesDoNotBlockRollbackOrPublishing() = runBlocking {
        val root = temporaryFolder.newFolder("incomplete-results")
        val store = store(root)
        val broken = store.persist("main", 1, "incomplete")
        File(root, "main/tool-results/${broken.ref}/content.bin").delete()
        val discarded = store.persist("main", 2, "discarded")
        store.reclaimAfterRestore("main", 1, emptySet())
        assertStoreError(ToolResultStoreErrorCode.NOT_FOUND) { store.readPage("main", discarded.ref, 0, 32) }
        assertStoreError(ToolResultStoreErrorCode.INTEGRITY_FAILURE) { store.readPage("main", broken.ref, 0, 32) }
        val next = store.persist("main", 3, "next")
        assertEquals("next", store.readPage("main", next.ref, 0, 32).content)
    }

    @Test
    fun rollbackNeverFollowsLinksInsideRetiredDirectories() = runBlocking {
        val root = temporaryFolder.newFolder("rollback-links")
        val store = store(root)
        val result = store.persist("main", 2, "payload")
        val content = File(root, "main/tool-results/${result.ref}/content.bin").toPath()
        val outside = temporaryFolder.newFile("rollback-outside.bin").apply { writeText("outside") }
        Files.delete(content)
        try {
            Files.createSymbolicLink(content, outside.toPath())
        } catch (failure: Exception) {
            assumeNoException("Symbolic links are unavailable on this test host", failure)
        }

        store.reclaimAfterRestore("main", 1, emptySet())
        assertFalse(File(root, "main/tool-results/${result.ref}").exists())
        assertEquals("outside", outside.readText())
    }

    @Test
    fun publishesAtomicallyAndReadsChineseEmojiPagesAtUtf8Boundaries() = runBlocking {
        val root = temporaryFolder.newFolder("private-files")
        val store = store(root)
        val original = "A中文😀BC🌿D"

        val reference = store.persist("main", original)

        assertTrue(ToolResultReferences.isValid(reference.ref))
        assertEquals("main", reference.sessionId)
        assertEquals(ToolResultUtf8.byteLength(original), reference.sizeBytes)
        val resultsDirectory = File(root, "main/tool-results")
        val entryDirectory = File(resultsDirectory, reference.ref)
        assertTrue(File(entryDirectory, "content.bin").isFile)
        assertTrue(File(entryDirectory, "metadata.json").isFile)
        assertEquals(setOf("content.bin", "metadata.json"), entryDirectory.list()!!.toSet())
        assertFalse(resultsDirectory.list()!!.any { it.startsWith(".tmp-") })

        var offset = 0L
        val restored = StringBuilder()
        while (true) {
            val page = store.readPage("main", reference.ref, offset, limitBytes = 4)
            restored.append(page.content)
            assertEquals(offset, page.offset)
            assertEquals(reference.sizeBytes, page.totalBytes)
            assertEquals(reference.sha256, page.sha256)
            if (page.eof) {
                assertEquals(reference.sizeBytes, page.nextOffset)
                break
            }
            assertTrue("non-EOF page must advance", page.nextOffset > offset)
            offset = page.nextOffset
        }
        assertEquals(original, restored.toString())
    }

    @Test
    fun enforcesSingleResultHardCapAndConfiguredSessionQuota() = runBlocking {
        val root = temporaryFolder.newFolder("quota-files")
        val policy = ToolResultPolicy(
            inlineThresholdBytes = 2,
            previewLimitBytes = 2,
            singleResultHardCapBytes = 16,
            sessionQuotaBytes = 8,
            readPageLimitBytes = 64,
        )
        val store = store(root, policy = policy)

        val first = store.persist("main", "12345")
        val firstDirectory = File(root, "main/tool-results/${first.ref}").toPath()
        Files.setLastModifiedTime(firstDirectory, FileTime.fromMillis(1L))
        val activeTurn = store.acquireSessionProtection("main")
        assertStoreError(ToolResultStoreErrorCode.SESSION_QUOTA_EXCEEDED) {
            store.persist("main", "6789")
        }
        assertTrue(Files.isDirectory(firstDirectory))
        activeTurn.release()
        assertFalse(Files.exists(firstDirectory))
        assertStoreError(ToolResultStoreErrorCode.NOT_FOUND) {
            store.readPage("main", first.ref, 0, 8)
        }
        val retained = store.persist("main", "333")
        assertStoreError(ToolResultStoreErrorCode.SESSION_QUOTA_EXCEEDED) {
            store.persist("main", "x".repeat(9))
        }
        assertStoreError(ToolResultStoreErrorCode.RESULT_TOO_LARGE) {
            store.persist("main", "x".repeat(17))
        }
        assertEquals("333", store.readPage("main", retained.ref, 0, 8).content)

        assertFalse(File(root, "main/tool-results").list()!!.any { it.startsWith(".tmp-") })
    }

    @Test
    fun quotaReclamationUsesLeastRecentlyUsedResultsAndKeepsCurrentTurnOutput() = runBlocking {
        val root = temporaryFolder.newFolder("quota-reclaim-files")
        val policy = ToolResultPolicy(
            inlineThresholdBytes = 2,
            previewLimitBytes = 2,
            singleResultHardCapBytes = 16,
            sessionQuotaBytes = 10,
            readPageLimitBytes = 64,
        )
        val store = store(root, policy = policy)
        val older = store.persist("main", "old")
        val newer = store.persist("main", "mid")
        val olderDirectory = File(root, "main/tool-results/${older.ref}").toPath()
        val newerDirectory = File(root, "main/tool-results/${newer.ref}").toPath()
        Files.setLastModifiedTime(olderDirectory, FileTime.fromMillis(1L))
        Files.setLastModifiedTime(newerDirectory, FileTime.fromMillis(2L))
        assertEquals("old", store.readPage("main", older.ref, 0, 8).content)

        val activeTurn = store.acquireSessionProtection("main")
        val currentTurnOutput = store.persist("main", "new")
        assertStoreError(ToolResultStoreErrorCode.SESSION_QUOTA_EXCEEDED) {
            store.persist("main", "fit")
        }
        activeTurn.release()

        assertEquals("old", store.readPage("main", older.ref, 0, 8).content)
        assertStoreError(ToolResultStoreErrorCode.NOT_FOUND) {
            store.readPage("main", newer.ref, 0, 8)
        }
        assertEquals("new", store.readPage("main", currentTurnOutput.ref, 0, 8).content)
    }

    @Test
    fun quotaReclamationWaitsForAnInProgressReadBeforePruning() = runBlocking {
        val root = temporaryFolder.newFolder("quota-read-files")
        val policy = ToolResultPolicy(
            inlineThresholdBytes = 2,
            previewLimitBytes = 2,
            singleResultHardCapBytes = 16,
            sessionQuotaBytes = 8,
            readPageLimitBytes = 64,
        )
        val readCheckStarted = CompletableDeferred<Unit>()
        val resumeReadCheck = CompletableDeferred<Unit>()
        var pauseReadCheck = false
        val store = store(root, policy = policy, sessionExists = { sessionId ->
            if (pauseReadCheck && sessionId == "main") {
                pauseReadCheck = false
                readCheckStarted.complete(Unit)
                resumeReadCheck.await()
                true
            } else {
                sessionId == "main"
            }
        })
        val old = store.persist("main", "12345")
        val oldDirectory = File(root, "main/tool-results/${old.ref}").toPath()
        Files.setLastModifiedTime(oldDirectory, FileTime.fromMillis(1L))
        val activeTurn = store.acquireSessionProtection("main")
        assertStoreError(ToolResultStoreErrorCode.SESSION_QUOTA_EXCEEDED) {
            store.persist("main", "6789")
        }

        pauseReadCheck = true
        val read = async(Dispatchers.Default) {
            store.readPage("main", old.ref, 0, 8)
        }
        readCheckStarted.await()

        val releaseStarted = CompletableDeferred<Unit>()
        val releaseProtection = async(Dispatchers.Default) {
            releaseStarted.complete(Unit)
            activeTurn.release()
        }
        releaseStarted.await()
        delay(25)
        assertFalse("quota cleanup must wait for the in-progress read", releaseProtection.isCompleted)
        assertTrue(Files.isDirectory(oldDirectory))

        resumeReadCheck.complete(Unit)
        assertEquals("12345", read.await().content)
        releaseProtection.await()
        assertTrue(Files.isDirectory(oldDirectory))
    }

    @Test
    fun rejectsContentTamperingAndMetadataFromAnotherSession() = runBlocking {
        val contentRoot = temporaryFolder.newFolder("content-tamper")
        val contentStore = store(contentRoot)
        val contentRef = contentStore.persist("main", "payload")
        File(contentRoot, "main/tool-results/${contentRef.ref}/content.bin").writeText("tamper!")
        assertStoreError(ToolResultStoreErrorCode.INTEGRITY_FAILURE) {
            contentStore.readPage("main", contentRef.ref, 0, 16)
        }

        val metadataRoot = temporaryFolder.newFolder("metadata-tamper")
        val metadataStore = store(metadataRoot)
        val metadataRef = metadataStore.persist("main", "payload")
        val metadataFile = File(metadataRoot, "main/tool-results/${metadataRef.ref}/metadata.json")
        metadataFile.writeText(metadataFile.readText().replace("\"session_id\":\"main\"", "\"session_id\":\"other\""))
        assertStoreError(ToolResultStoreErrorCode.INTEGRITY_FAILURE) {
            metadataStore.readPage("main", metadataRef.ref, 0, 16)
        }
    }

    @Test
    fun rejectsPathReferencesCrossSessionReadsAndSymlinkFiles() = runBlocking {
        val root = temporaryFolder.newFolder("path-files")
        val store = store(root)
        val reference = store.persist("main", "payload")

        assertStoreError(ToolResultStoreErrorCode.INVALID_REFERENCE) {
            store.readPage("main", "../payload", 0, 8)
        }
        assertStoreError(ToolResultStoreErrorCode.INVALID_REFERENCE) {
            store.persist("../outside", "payload")
        }
        assertStoreError(ToolResultStoreErrorCode.NOT_FOUND) {
            store.readPage("other-session", reference.ref, 0, 8)
        }

        val outside = temporaryFolder.newFile("outside.bin").apply { writeText("payload") }
        val contentPath = File(root, "main/tool-results/${reference.ref}/content.bin").toPath()
        Files.delete(contentPath)
        try {
            Files.createSymbolicLink(contentPath, outside.toPath())
        } catch (failure: Exception) {
            assumeNoException("Symbolic links are unavailable on this test host", failure)
        }
        assertStoreError(ToolResultStoreErrorCode.INTEGRITY_FAILURE) {
            store.readPage("main", reference.ref, 0, 8)
        }
        assertEquals("payload", outside.readText())
    }

    @Test
    fun deletionGateCleansBeforeLatePersistenceCanRevalidateSession() = runBlocking {
        val root = temporaryFolder.newFolder("delete-files")
        val sessions = mutableSetOf("session-1")
        val store = store(root, sessionExists = { it in sessions })
        val original = store.persist("session-1", "before deletion")
        val deleteStarted = CompletableDeferred<Unit>()
        val allowDeleteToFinish = CompletableDeferred<Unit>()
        val deletion = async(Dispatchers.Default) {
            store.withDeletedSessions {
                deleteStarted.complete(Unit)
                allowDeleteToFinish.await()
                sessions.remove("session-1")
                "deleted" to listOf("session-1")
            }
        }
        deleteStarted.await()

        val writerStarted = CompletableDeferred<Unit>()
        val latePersistence = async(Dispatchers.Default) {
            writerStarted.complete(Unit)
            runCatching { store.persist("session-1", "after deletion") }
        }
        writerStarted.await()
        delay(25)
        assertFalse("writer must wait behind the database delete and cleanup", latePersistence.isCompleted)

        allowDeleteToFinish.complete(Unit)
        assertEquals("deleted", deletion.await())
        val result = latePersistence.await()
        val failure = result.exceptionOrNull() as? ToolResultStoreException
        assertEquals(ToolResultStoreErrorCode.NOT_FOUND, failure?.code)
        assertFalse(File(root, "session-1/tool-results/${original.ref}").exists())
        assertFalse(File(root, "session-1/tool-results").exists())
    }

    @Test
    fun inspectionAndCleanupProtectActiveSessionAndReadReferencesButReclaimsIdleResults() = runBlocking {
        val root = temporaryFolder.newFolder("cleanup-files")
        val existingSessions = mutableSetOf("main", "removed-session")
        val store = store(root, sessionExists = { it in existingSessions })
        val retained = store.persist("main", "active and possibly referenced")
        val orphan = store.persist("removed-session", "orphan payload")
        val leasedOrphan = store.persist("removed-session", "active read lease")
        existingSessions.remove("removed-session")

        val temporaryRef = "a".repeat(32)
        val temporaryDirectory = File(root, "main/tool-results/.tmp-$temporaryRef")
        assertTrue(temporaryDirectory.mkdirs())
        val temporaryContent = File(temporaryDirectory, "content.bin").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        }
        val retainedDirectory = File(root, "main/tool-results/${retained.ref}")
        val orphanDirectory = File(root, "removed-session/tool-results/${orphan.ref}")
        val leasedOrphanDirectory = File(root, "removed-session/tool-results/${leasedOrphan.ref}")
        val expectedReclaimableBytes = temporaryContent.length() + storedResultBytes(orphanDirectory)
        val expectedLeasedOrphanBytes = storedResultBytes(leasedOrphanDirectory)
        val expectedProtectedBytes = storedResultBytes(retainedDirectory) + expectedLeasedOrphanBytes

        val coordinator = CacheCleanupCoordinator()
        store.registerCacheOwner(coordinator)
        val activeSessionProtection = store.acquireSessionProtection("main")
        val readLease = coordinator.acquireLease(
            ToolResultFileCacheCleanupOwner.OWNER_ID,
            ToolResultFileCacheCleanupOwner.resourceId("removed-session", leasedOrphan.ref),
        )
        val filesBeforeInspection = snapshotCacheTree(root)

        val inspection = coordinator.inspectAll().single()

        assertFalse(inspection.failed)
        assertEquals(
            CacheOwnerUsage(
                reclaimableItems = 2,
                reclaimableBytes = expectedReclaimableBytes,
                protectedItems = 2,
                protectedBytes = expectedProtectedBytes,
            ),
            inspection.usage,
        )
        assertEquals(filesBeforeInspection, snapshotCacheTree(root))

        val cleanupWhileReadLeaseActive = coordinator.cleanAll().single()

        assertFalse(cleanupWhileReadLeaseActive.failed)
        assertEquals(2, cleanupWhileReadLeaseActive.result?.removedItems)
        assertEquals(expectedReclaimableBytes, cleanupWhileReadLeaseActive.result?.reclaimedBytes)
        assertEquals(2, cleanupWhileReadLeaseActive.result?.protectedItems)
        assertTrue(retainedDirectory.isDirectory)
        assertTrue(leasedOrphanDirectory.isDirectory)
        assertFalse(orphanDirectory.exists())
        assertFalse(temporaryDirectory.exists())

        readLease.release()
        val cleanupAfterReadLease = coordinator.cleanAll().single()

        assertFalse(cleanupAfterReadLease.failed)
        assertEquals(1, cleanupAfterReadLease.result?.removedItems)
        assertEquals(expectedLeasedOrphanBytes, cleanupAfterReadLease.result?.reclaimedBytes)
        assertEquals(1, cleanupAfterReadLease.result?.protectedItems)
        assertTrue(retainedDirectory.isDirectory)
        assertFalse(leasedOrphanDirectory.exists())

        activeSessionProtection.release()
        val expectedRetainedBytes = storedResultBytes(retainedDirectory)
        val cleanupAfterSessionIdle = coordinator.cleanAll().single()

        assertFalse(cleanupAfterSessionIdle.failed)
        assertEquals(1, cleanupAfterSessionIdle.result?.removedItems)
        assertEquals(expectedRetainedBytes, cleanupAfterSessionIdle.result?.reclaimedBytes)
        assertEquals(0, cleanupAfterSessionIdle.result?.protectedItems)
        assertFalse(retainedDirectory.exists())
        assertStoreError(ToolResultStoreErrorCode.NOT_FOUND) {
            store.readPage("main", retained.ref, 0, 32)
        }
    }

    @Test
    fun cleanupWaitsForReadLeaseBeforeReclaimingOrphanedPublishedResult() = runBlocking {
        val root = temporaryFolder.newFolder("leased-cleanup-files")
        val existingSessions = mutableSetOf("main")
        val readExistenceCheckStarted = CompletableDeferred<Unit>()
        val resumeReadExistenceCheck = CompletableDeferred<Unit>()
        var pauseReadExistenceCheck = false
        val store = store(root, sessionExists = { sessionId ->
            if (pauseReadExistenceCheck && sessionId == "main") {
                pauseReadExistenceCheck = false
                val existedAtReadStart = sessionId in existingSessions
                readExistenceCheckStarted.complete(Unit)
                resumeReadExistenceCheck.await()
                existedAtReadStart
            } else {
                sessionId in existingSessions
            }
        })
        val reference = store.persist("main", "payload")
        val resultDirectory = File(root, "main/tool-results/${reference.ref}")
        val expectedReclaimedBytes = File(resultDirectory, "content.bin").length() +
            File(resultDirectory, "metadata.json").length()
        val coordinator = CacheCleanupCoordinator()
        store.registerCacheOwner(coordinator)
        pauseReadExistenceCheck = true
        val read = async(Dispatchers.Default) {
            runCatching { store.readPage("main", reference.ref, 0, 32) }
        }
        readExistenceCheckStarted.await()
        existingSessions.remove("main")

        val cleanupStarted = CompletableDeferred<Unit>()
        val cleanup = async(Dispatchers.Default) {
            cleanupStarted.complete(Unit)
            coordinator.cleanAll().single().result
        }
        cleanupStarted.await()
        delay(25)
        assertFalse("cleanup must wait while the store read holds its lease", cleanup.isCompleted)
        assertTrue(resultDirectory.isDirectory)

        resumeReadExistenceCheck.complete(Unit)
        assertEquals("payload", read.await().getOrThrow().content)
        val firstCleanup = cleanup.await()
        val reclaimed = if (resultDirectory.exists()) {
            coordinator.cleanAll().single().result
        } else {
            firstCleanup
        }
        assertEquals(1, reclaimed?.removedItems)
        assertEquals(expectedReclaimedBytes, reclaimed?.reclaimedBytes)
        assertFalse(resultDirectory.exists())
    }

    private fun store(
        root: File,
        policy: ToolResultPolicy = ToolResultPolicy(),
        sessionExists: suspend (String) -> Boolean = { it == "main" },
    ) = ToolResultFileStore(root, sessionExists, policy)

    private fun storedResultBytes(directory: File): Long =
        File(directory, "content.bin").length() + File(directory, "metadata.json").length()

    private fun snapshotCacheTree(root: File): Map<String, CacheFileSnapshot> {
        val rootPath = root.toPath()
        val snapshot = linkedMapOf<String, CacheFileSnapshot>()
        Files.walk(rootPath).use { paths ->
            val iterator = paths.iterator()
            while (iterator.hasNext()) {
                val path = iterator.next()
                val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                snapshot[rootPath.relativize(path).toString()] = CacheFileSnapshot(
                    isDirectory = attributes.isDirectory,
                    sizeBytes = attributes.size(),
                    modifiedMillis = attributes.lastModifiedTime().toMillis(),
                    content = if (attributes.isRegularFile) Files.readAllBytes(path).toList() else null,
                )
            }
        }
        return snapshot
    }

    private data class CacheFileSnapshot(
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val modifiedMillis: Long,
        val content: List<Byte>?,
    )

    private suspend fun assertStoreError(
        expected: ToolResultStoreErrorCode,
        operation: suspend () -> Any?,
    ) {
        try {
            operation()
            throw AssertionError("Expected ToolResultStoreException($expected)")
        } catch (failure: ToolResultStoreException) {
            assertEquals(expected, failure.code)
        }
    }
}
