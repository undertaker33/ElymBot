package com.elymbot.android.diagnostics

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Persisted protection for a share recipient that may open its granted URI after the page closes. */
internal data class DiagnosticExportShareProtectionGrant(
    val resourceId: String,
    val expiresAtEpochMillis: Long,
)

internal class DiagnosticExportShareProtector(
    private val exportDirectory: File,
    private val cleanupCoordinator: CacheCleanupCoordinator,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val ttlMillis: Long = DEFAULT_SHARE_TTL_MILLIS,
) {
    init {
        require(ttlMillis in 1L..MAX_SHARE_TTL_MILLIS)
    }

    /** Call when the user selects Share, while the export handle still has its ordinary read lease. */
    suspend fun protectForShare(archiveFile: File): DiagnosticExportShareProtectionGrant =
        withContext(Dispatchers.IO) {
            val canonicalArchive = requireOwnedArchive(exportDirectory, archiveFile)
            cleanupCoordinator.withLease(DiagnosticExportCacheOwner.OWNER_ID, canonicalArchive.name) {
                if (!canonicalArchive.isFile || canonicalArchive.length() <= 0L ||
                    canonicalArchive.length() > DiagnosticExportWriter.MAX_ARCHIVE_BYTES
                ) {
                    throw IOException("Diagnostic archive is unavailable or exceeds its size limit")
                }
                val now = nowMillis().takeIf { it >= 0 } ?: throw IOException("Invalid share lease clock")
                val expiresAt = try {
                    Math.addExact(now, ttlMillis)
                } catch (failure: ArithmeticException) {
                    throw IOException("Unable to bound diagnostic share lifetime", failure)
                }
                val archiveId = requireNotNull(DiagnosticExportShareLeaseFiles.archiveId(canonicalArchive.name))
                val shareId = UUID.randomUUID().toString()
                val marker = File(exportDirectory, DiagnosticExportShareLeaseFiles.markerName(archiveId, shareId))
                val temporary = File(exportDirectory, DiagnosticExportShareLeaseFiles.temporaryName(archiveId, shareId))
                try {
                    FileOutputStream(temporary).use { output ->
                        output.write(expiresAt.toString().toByteArray(StandardCharsets.US_ASCII))
                        output.fd.sync()
                    }
                    if (!temporary.renameTo(marker)) {
                        throw IOException("Unable to publish diagnostic share protection")
                    }
                } catch (failure: Throwable) {
                    temporary.delete()
                    throw failure
                }
                DiagnosticExportShareProtectionGrant(canonicalArchive.name, expiresAt)
            }
        }

    internal companion object {
        const val DEFAULT_SHARE_TTL_MILLIS = 24L * 60L * 60L * 1_000L
        const val MAX_SHARE_TTL_MILLIS = 24L * 60L * 60L * 1_000L
    }
}

/** Names are derived only from the writer's UUID archive names, never from caller-supplied paths. */
internal object DiagnosticExportShareLeaseFiles {
    const val TEMP_PREFIX = ".share-writing-"
    const val MAX_MARKER_BYTES = 32L

    private val markerName = Regex("^\\.share-([0-9a-fA-F-]{36})-([0-9a-fA-F-]{36})\\.lease$")
    private val temporaryName = Regex("^\\.share-writing-([0-9a-fA-F-]{36})-([0-9a-fA-F-]{36})\\.tmp$")

    fun archiveId(archiveName: String): String? {
        val prefix = DiagnosticExportWriter.ARCHIVE_PREFIX
        if (!archiveName.startsWith(prefix) || !archiveName.endsWith(".zip")) return null
        val id = archiveName.removePrefix(prefix).removeSuffix(".zip")
        return id.canonicalUuid()
    }

    fun markerName(archiveId: String, shareId: String): String = ".share-$archiveId-$shareId.lease"

    fun temporaryName(archiveId: String, shareId: String): String = "$TEMP_PREFIX$archiveId-$shareId.tmp"

    fun archiveResourceIdFromMarker(fileName: String): String? =
        markerName.matchEntire(fileName)?.groupValues?.get(1)?.canonicalUuid()?.let(::archiveResourceId)

    fun archiveResourceIdFromTemporary(fileName: String): String? =
        temporaryName.matchEntire(fileName)?.groupValues?.get(1)?.canonicalUuid()?.let(::archiveResourceId)

    private fun archiveResourceId(archiveId: String): String =
        "${DiagnosticExportWriter.ARCHIVE_PREFIX}$archiveId.zip"

    private fun String.canonicalUuid(): String? = runCatching { UUID.fromString(this).toString() }
        .getOrNull()
        ?.takeIf { it == lowercase(Locale.ROOT) }
}
