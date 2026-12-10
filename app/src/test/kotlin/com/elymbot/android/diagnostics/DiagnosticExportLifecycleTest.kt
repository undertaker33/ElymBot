package com.elymbot.android.diagnostics

import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticExportLifecycleTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun sharedArchiveSurvivesHandleReleaseAndCoordinatorRestartUntilTtlExpires() = runBlocking {
        val directory = temporaryFolder.newFolder("shared-export")
        val now = AtomicLong(1_000L)
        val firstCoordinator = coordinator(directory, now)
        val archive = DiagnosticExportWriter(directory).write(
            snapshot(),
            recentEvents = emptyList(),
            symptom = "token=share-secret-marker",
        )
        val handleLease = firstCoordinator.acquireLease(DiagnosticExportCacheOwner.OWNER_ID, archive.file.name)
        val grant = DiagnosticExportShareProtector(
            exportDirectory = directory,
            cleanupCoordinator = firstCoordinator,
            nowMillis = now::get,
            ttlMillis = TEST_SHARE_TTL_MILLIS,
        ).protectForShare(archive.file)

        assertEquals(archive.file.name, grant.resourceId)
        assertEquals(now.get() + TEST_SHARE_TTL_MILLIS, grant.expiresAtEpochMillis)
        handleLease.release()

        // A new coordinator represents the app/provider process after the page and process are gone.
        val restartedCoordinator = coordinator(directory, now)
        val cleanupWhileRecipientHasNotOpenedUri = restartedCoordinator.cleanAll().single().result
        assertEquals(2, cleanupWhileRecipientHasNotOpenedUri?.protectedItems)
        assertTrue(archive.file.exists())

        val preview = DiagnosticExportPreviewReader(directory, restartedCoordinator)
            .readEntry(archive.file, archive.manifest, DiagnosticExportWriter.REPORT_ENTRY_NAME)
        assertEquals(archive.markdown, preview)
        assertFalse(preview.contains("share-secret-marker"))

        now.set(grant.expiresAtEpochMillis)
        restartedCoordinator.cleanAll()
        assertFalse(archive.file.exists())
    }

    @Test
    fun unsharedArchiveRemainsEligibleForNormalCleanup() = runBlocking {
        val directory = temporaryFolder.newFolder("unshared-export")
        val coordinator = coordinator(directory, AtomicLong(1_000L))
        val archive = DiagnosticExportWriter(directory).write(snapshot(), recentEvents = emptyList())

        val cleanup = coordinator.cleanAll().single().result

        assertEquals(1, cleanup?.removedItems)
        assertFalse(archive.file.exists())
    }

    @Test
    fun cacheInspectionMeasuresSharedAndLeasedExportsWithoutChangingFiles() = runBlocking {
        val directory = temporaryFolder.newFolder("export-cache-inspection")
        val now = AtomicLong(1_000L)
        val coordinator = coordinator(directory, now)
        val shared = DiagnosticExportWriter(directory).write(snapshot(), recentEvents = emptyList())
        val pinned = DiagnosticExportWriter(directory).write(snapshot(), recentEvents = emptyList())
        val inactive = DiagnosticExportWriter(directory).write(snapshot(), recentEvents = emptyList())
        DiagnosticExportShareProtector(
            exportDirectory = directory,
            cleanupCoordinator = coordinator,
            nowMillis = now::get,
            ttlMillis = TEST_SHARE_TTL_MILLIS,
        ).protectForShare(shared.file)
        val pinnedLease = coordinator.acquireLease(DiagnosticExportCacheOwner.OWNER_ID, pinned.file.name)
        val shareMarker = directory.listFiles().orEmpty().single { it.name.endsWith(".lease") }
        val filesBefore = directory.listFiles().orEmpty().associate { file ->
            file.name to (file.length() to file.lastModified())
        }

        val inspection = coordinator.inspectAll().single()

        assertFalse(inspection.failed)
        assertEquals(
            CacheOwnerUsage(
                reclaimableItems = 1,
                reclaimableBytes = inactive.file.length(),
                protectedItems = 3,
                protectedBytes = shared.file.length() + pinned.file.length() + shareMarker.length(),
            ),
            inspection.usage,
        )
        assertEquals(
            filesBefore,
            directory.listFiles().orEmpty().associate { file -> file.name to (file.length() to file.lastModified()) },
        )

        val cleanup = coordinator.cleanAll().single().result

        assertEquals(1, cleanup?.removedItems)
        // Owner counts are stored files: the share marker and its ZIP count separately.
        assertEquals(3, cleanup?.protectedItems)
        assertTrue(shared.file.isFile)
        assertTrue(pinned.file.isFile)
        assertTrue(shareMarker.isFile)
        assertFalse(inactive.file.exists())
        pinnedLease.release()
    }

    @Test
    fun previewReadsSanitizedManifestContentAndRejectsUnlistedPathsAndOversizedEntries() = runBlocking {
        val directory = temporaryFolder.newFolder("preview-export")
        val coordinator = coordinator(directory, AtomicLong(1_000L))
        val secret = "preview-secret-marker"
        val archive = DiagnosticExportWriter(directory).write(
            snapshot(),
            recentEvents = emptyList(),
            symptom = "token=$secret",
            containerLog = "Authorization: Bearer container-secret-marker",
        )
        val reader = DiagnosticExportPreviewReader(directory, coordinator)

        val preview = reader.readEntry(archive.file, archive.manifest, DiagnosticExportWriter.REPORT_ENTRY_NAME)
        val previews = archive.manifest.files.associate { file ->
            file.name to reader.readEntry(archive.file, archive.manifest, file.name)
        }
        val zipContent = ZipFile(archive.file).use { zip ->
            archive.manifest.files.associate { file ->
                file.name to zip.getInputStream(zip.getEntry(file.name)).use { input ->
                    input.readBytes().toString(Charsets.UTF_8)
                }
            }
        }

        assertEquals(archive.markdown, preview)
        assertEquals(zipContent, previews)
        assertFalse(preview.contains(secret))
        assertTrue(preview.contains("[REDACTED CREDENTIAL]"))
        assertFalse(previews.getValue(DiagnosticExportWriter.CONTAINER_LOG_ENTRY_NAME).contains("container-secret-marker"))
        assertTrue(
            runCatching {
                reader.readEntry(
                    archive.file,
                    archive.manifest.copy(files = listOf(DiagnosticExportFile("../outside.txt", 1))),
                    "../outside.txt",
                )
            }.exceptionOrNull() is IOException,
        )
        assertTrue(
            runCatching {
                DiagnosticExportPreviewReader(directory, coordinator, maxEntryBytes = 8)
                    .readEntry(archive.file, archive.manifest, DiagnosticExportWriter.REPORT_ENTRY_NAME)
            }.exceptionOrNull() is IOException,
        )
    }

    private suspend fun coordinator(directory: File, now: AtomicLong): CacheCleanupCoordinator =
        CacheCleanupCoordinator().apply {
            registerOwner(DiagnosticExportCacheOwner(directory, now::get))
        }

    private fun snapshot() = DiagnosticSnapshot(
        generatedAtEpochMillis = 1_000L,
        appVersionName = "0.3.0-alpha.1",
        appVersionCode = 1,
        releaseChannel = DiagnosticReleaseChannel.ALPHA,
        androidApiLevel = 35,
        checks = emptyList(),
        sessions = SessionDiagnosticSummary(0, 0, 0, 0, 0, 0),
        platforms = PlatformDiagnosticSummary(0, 0, 0, 0, 0, 0),
        cache = CacheDiagnosticSummary(0, 0, 0, null),
    )

    private companion object {
        const val TEST_SHARE_TTL_MILLIS = 60_000L
    }
}
