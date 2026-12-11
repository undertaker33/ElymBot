package com.elymbot.android.diagnostics

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.elymbot.android.data.ToolResultFileStore
import com.elymbot.android.runtime.container.ProotTemporaryDirectoryCacheOwner
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class DiagnosticExportHandle internal constructor(
    val uri: Uri,
    val manifest: DiagnosticExportManifest,
    val markdown: String,
    internal val issueBody: String,
    private val archiveFile: java.io.File,
    private val lease: CacheResourceLease,
) {
    /** Keep this lease until asynchronous URI recipients have finished reading the archive. */
    internal suspend fun release() = lease.release()

    internal fun sourceFile(): java.io.File = archiveFile
}

/** Builds a local export and exposes it only through the diagnostics FileProvider authority. */
internal class AndroidDiagnosticExportService(
    context: Context,
    private val logStore: RuntimeDiagnosticLogStore = RuntimeDiagnosticLogStores.forCacheDirectory(context.applicationContext.cacheDir),
    private val cleanupCoordinator: CacheCleanupCoordinator,
    private val snapshotProvider: suspend () -> DiagnosticSnapshot,
    private val toolResultFileStore: ToolResultFileStore? = null,
    private val registerAdditionalCacheOwners: suspend () -> Unit = {},
) : DiagnosticExportOperations {
    private val appContext = context.applicationContext
    private val exportDirectory = java.io.File(appContext.cacheDir, EXPORT_DIRECTORY)
    private val writer = DiagnosticExportWriter(exportDirectory)
    private val transaction = DiagnosticExportTransaction(cleanupCoordinator)
    private val shareProtector = DiagnosticExportShareProtector(exportDirectory, cleanupCoordinator)
    private val previewReader = DiagnosticExportPreviewReader(exportDirectory, cleanupCoordinator)
    private val containerLogStore = ContainerRuntimeLogStores.forCacheDirectory(appContext.cacheDir)
    private val authority = "${appContext.packageName}.$FILE_PROVIDER_SUFFIX"
    private val cacheRegistrationMutex = Mutex()
    private var cacheOwnersRegistered = false

    override suspend fun collectLocalSnapshot(): DiagnosticSnapshot = snapshotProvider()

    override suspend fun registerCacheOwner() = cacheRegistrationMutex.withLock {
        if (cacheOwnersRegistered) return@withLock
        withContext(NonCancellable) {
            toolResultFileStore?.registerCacheOwner(cleanupCoordinator)
            cleanupCoordinator.registerOwner(logStore)
            cleanupCoordinator.registerOwner(DiagnosticExportCacheOwner(exportDirectory))
            cleanupCoordinator.registerOwner(containerLogStore)
            cleanupCoordinator.registerOwner(ProotTemporaryDirectoryCacheOwner(appContext.cacheDir))
            registerAdditionalCacheOwners()
            cacheOwnersRegistered = true
        }
    }

    override suspend fun createExport(symptom: String?): DiagnosticExportHandle {
        var snapshot: DiagnosticSnapshot? = null
        return transaction.create(
            write = {
                val currentSnapshot = snapshotProvider()
                snapshot = currentSnapshot
                val containerLog = cleanupCoordinator.withLease(
                    containerLogStore.cleanupOwnerId,
                    BoundedRedactedContainerLogStore.READ_RESOURCE_ID,
                ) {
                    containerLogStore.readRecent()
                }
                val recentEvents = cleanupCoordinator.withLease(
                    logStore.cleanupOwnerId,
                    RuntimeDiagnosticLogStore.READ_RESOURCE_ID,
                ) {
                    logStore.readRecent()
                }
                writer.write(currentSnapshot, recentEvents, symptom, containerLog)
            },
            publish = { archive, lease ->
                val currentSnapshot = snapshot ?: throw IllegalStateException("Diagnostic snapshot was not captured")
                val uri = FileProvider.getUriForFile(appContext, authority, archive.file)
                DiagnosticExportHandle(
                    uri = uri,
                    manifest = archive.manifest,
                    markdown = archive.markdown,
                    issueBody = DiagnosticReportBuilder.compactIssueBody(currentSnapshot, symptom),
                    archiveFile = archive.file,
                    lease = lease,
                )
            },
            record = { event ->
                logStore.record(
                    if (event == DiagnosticEventCode.DIAGNOSTIC_EXPORT_CREATED) DiagnosticSeverity.INFO else DiagnosticSeverity.ERROR,
                    DiagnosticComponent.EXPORT,
                    event,
                )
            }
        )
    }

    override suspend fun createShareIntent(handle: DiagnosticExportHandle): Intent {
        registerCacheOwner()
        shareProtector.protectForShare(handle.sourceFile())
        return Intent(Intent.ACTION_SEND).apply {
            type = MIME_TYPE_ZIP
            putExtra(Intent.EXTRA_STREAM, handle.uri)
            clipData = ClipData.newRawUri(null, handle.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    override suspend fun previewExportFile(handle: DiagnosticExportHandle, entryName: String): String {
        registerCacheOwner()
        return previewReader.readEntry(handle.sourceFile(), handle.manifest, entryName)
    }

    override suspend fun saveZipTo(handle: DiagnosticExportHandle, destination: Uri): Long =
        copyDiagnosticArchiveTo(cleanupCoordinator, handle.sourceFile()) {
            appContext.contentResolver.openOutputStream(destination, "w")
        }

    override fun createIssueUri(issueCreationPage: Uri, title: String, handle: DiagnosticExportHandle): Uri {
        return Uri.parse(DiagnosticIssueLink.build(issueCreationPage.toString(), title, handle.issueBody))
    }

    private companion object {
        const val EXPORT_DIRECTORY = "diagnostics/exports"
        const val FILE_PROVIDER_SUFFIX = "diagnostics"
        const val MIME_TYPE_ZIP = "application/zip"
    }
}

/** Pins and opens the source before asking a SAF provider to create or truncate the destination. */
internal suspend fun copyDiagnosticArchiveTo(
    cleanupCoordinator: CacheCleanupCoordinator,
    archiveFile: java.io.File,
    openDestination: suspend () -> OutputStream?,
): Long = withContext(Dispatchers.IO) {
    cleanupCoordinator.withLease(DiagnosticExportCacheOwner.OWNER_ID, archiveFile.name) {
        FileInputStream(archiveFile).use { source ->
            val output = openDestination()
                ?: throw IOException("Unable to open the selected export destination")
            output.use { target -> source.copyTo(target) }
        }
    }
}
