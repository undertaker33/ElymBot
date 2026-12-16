package com.elymbot.android.diagnostics

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Owns temporary and published export leases until the result has been handed to its caller. */
internal class DiagnosticExportTransaction(
    private val cleanupCoordinator: CacheCleanupCoordinator,
) {
    suspend fun <T> create(
        write: suspend () -> DiagnosticExportArchive,
        publish: suspend (DiagnosticExportArchive, CacheResourceLease) -> T,
        record: suspend (DiagnosticEventCode) -> Unit,
    ): T {
        val writeLease = AtomicReference<CacheResourceLease?>(null)
        val archive = AtomicReference<DiagnosticExportArchive?>(null)
        val exportLease = AtomicReference<CacheResourceLease?>(null)
        try {
            withContext(NonCancellable) {
                cleanupCoordinator.acquireLease(
                    DiagnosticExportCacheOwner.OWNER_ID,
                    DiagnosticExportCacheOwner.WRITE_RESOURCE_ID,
                ).also(writeLease::set)
            }
            currentCoroutineContext().ensureActive()

            // Preserve the completed path before returning to a possibly cancelled caller context.
            withContext(NonCancellable + Dispatchers.IO) { write().also(archive::set) }
            currentCoroutineContext().ensureActive()

            val completedArchive = archive.get() ?: throw IllegalStateException("Diagnostic archive was not created")
            withContext(NonCancellable) {
                cleanupCoordinator.acquireLease(
                    DiagnosticExportCacheOwner.OWNER_ID,
                    completedArchive.file.name,
                ).also(exportLease::set)
            }
            currentCoroutineContext().ensureActive()

            val completedLease = exportLease.get() ?: throw IllegalStateException("Diagnostic archive lease was not acquired")
            val result = publish(completedArchive, completedLease)
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { record(DiagnosticEventCode.DIAGNOSTIC_EXPORT_CREATED) }
            }
            currentCoroutineContext().ensureActive()

            exportLease.set(null)
            return result
        } catch (cancellation: CancellationException) {
            discardAbandonedArchive(archive, exportLease)
            throw cancellation
        } catch (failure: Throwable) {
            discardAbandonedArchive(archive, exportLease)
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { record(DiagnosticEventCode.DIAGNOSTIC_EXPORT_FAILED) }
            }
            throw failure
        } finally {
            writeLease.getAndSet(null)?.release()
        }
    }

    private suspend fun discardAbandonedArchive(
        archive: AtomicReference<DiagnosticExportArchive?>,
        exportLease: AtomicReference<CacheResourceLease?>,
    ) = withContext(NonCancellable) {
        exportLease.getAndSet(null)?.release()
        archive.getAndSet(null)?.file?.delete()
    }
}
