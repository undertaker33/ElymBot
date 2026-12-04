package com.elymbot.android.data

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
import java.nio.file.Files

class ToolResultFileStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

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
        assertStoreError(ToolResultStoreErrorCode.SESSION_QUOTA_EXCEEDED) {
            store.persist("main", "6789")
        }
        assertStoreError(ToolResultStoreErrorCode.RESULT_TOO_LARGE) {
            store.persist("main", "x".repeat(17))
        }

        assertEquals("12345", store.readPage("main", first.ref, 0, 8).content)
        assertFalse(File(root, "main/tool-results").list()!!.any { it.startsWith(".tmp-") })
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

    private fun store(
        root: File,
        policy: ToolResultPolicy = ToolResultPolicy(),
        sessionExists: suspend (String) -> Boolean = { it == "main" },
    ) = ToolResultFileStore(root, sessionExists, policy)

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
