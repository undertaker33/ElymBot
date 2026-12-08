package com.elymbot.android.diagnostics

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class DiagnosticExportFile(
    val name: String,
    val sizeBytes: Long,
)

internal data class DiagnosticExportManifest(
    val files: List<DiagnosticExportFile>,
    val archiveSizeBytes: Long,
) {
    init {
        require(archiveSizeBytes >= 0 && files.all { it.sizeBytes >= 0 })
    }
}

internal data class DiagnosticExportArchive(
    val file: File,
    val manifest: DiagnosticExportManifest,
    val markdown: String,
)

internal class DiagnosticExportWriter(
    private val exportDirectory: File,
    private val maxArchiveBytes: Long = MAX_ARCHIVE_BYTES,
) {
    init {
        require(maxArchiveBytes > 0)
    }

    fun write(
        snapshot: DiagnosticSnapshot,
        recentEvents: List<RuntimeDiagnosticRecord>,
        symptom: String? = null,
        containerLog: String = "",
    ): DiagnosticExportArchive {
        val markdown = DiagnosticReportBuilder.markdown(snapshot, recentEvents, symptom)
        val logText = recentEvents.takeLast(RuntimeDiagnosticLogStore.MAX_RECORDS)
            .joinToString(separator = "\n", postfix = if (recentEvents.isEmpty()) "" else "\n") { it.encode() }
        val entries = linkedMapOf(
            REPORT_ENTRY_NAME to markdown.toByteArray(Charsets.UTF_8),
            LOG_ENTRY_NAME to logText.toByteArray(Charsets.UTF_8),
        )
        val safeContainerLog = containerLog.take(MAX_CONTAINER_LOG_CHARACTERS)
            .lineSequence()
            .take(MAX_CONTAINER_LOG_LINES)
            .joinToString("\n") { line -> DiagnosticTextRedactor.redact(line, MAX_CONTAINER_LOG_LINE_CHARACTERS) }
            .take(MAX_CONTAINER_LOG_CHARACTERS)
        if (safeContainerLog.isNotBlank()) {
            entries[CONTAINER_LOG_ENTRY_NAME] = safeContainerLog.toByteArray(Charsets.UTF_8)
        }
        val uncompressedBytes = entries.values.sumOf { it.size.toLong() }
        if (uncompressedBytes > maxArchiveBytes) throw IOException("Diagnostic export exceeds its size limit")
        ensureDirectory()

        val id = UUID.randomUUID().toString()
        val temporaryFile = File(exportDirectory, ".writing-$id")
        val archiveFile = File(exportDirectory, "$ARCHIVE_PREFIX$id.zip")
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(temporaryFile))).use { zip ->
                entries.forEach { (name, content) ->
                    zip.putNextEntry(ZipEntry(name).apply { size = content.size.toLong() })
                    zip.write(content)
                    zip.closeEntry()
                }
            }
            if (temporaryFile.length() > maxArchiveBytes) throw IOException("Diagnostic export exceeds its size limit")
            if (!temporaryFile.renameTo(archiveFile)) throw IOException("Unable to publish the diagnostic export")
            val manifest = DiagnosticExportManifest(
                files = entries.map { (name, content) -> DiagnosticExportFile(name, content.size.toLong()) },
                archiveSizeBytes = archiveFile.length(),
            )
            return DiagnosticExportArchive(archiveFile, manifest, markdown)
        } catch (failure: Throwable) {
            temporaryFile.delete()
            archiveFile.delete()
            throw failure
        }
    }

    private fun ensureDirectory() {
        if (!exportDirectory.isDirectory && !exportDirectory.mkdirs() && !exportDirectory.isDirectory) {
            throw IOException("Unable to create the diagnostic export directory")
        }
    }

    internal companion object {
        const val MAX_ARCHIVE_BYTES = 512 * 1024L
        const val ARCHIVE_PREFIX = "diagnostic-"
        const val REPORT_ENTRY_NAME = "diagnostics.md"
        const val LOG_ENTRY_NAME = "runtime.log"
        const val CONTAINER_LOG_ENTRY_NAME = "container.log"
        private const val MAX_CONTAINER_LOG_CHARACTERS = 128 * 1024
        private const val MAX_CONTAINER_LOG_LINES = 4_096
        private const val MAX_CONTAINER_LOG_LINE_CHARACTERS = 1_000
        const val WRITE_RESOURCE_ID = "diagnostic-export-write"
    }
}

internal class DiagnosticExportCacheOwner(
    private val exportDirectory: File,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : CacheCleanupOwner {
    override val cleanupOwnerId: String = OWNER_ID

    override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult {
        if (WRITE_RESOURCE_ID in protectedResourceIds) {
            val count = exportDirectory.listFiles()?.count(::isOwnedExport) ?: 0
            return CacheCleanupResult(protectedItems = count)
        }
        val files = exportDirectory.listFiles().orEmpty()
        var removedItems = 0
        var reclaimedBytes = 0L
        var protectedItems = 0

        fun remove(file: File) {
            val size = file.length()
            if (file.delete()) {
                removedItems += 1
                reclaimedBytes += size
            }
        }

        val now = nowMillis()
        val sharedResourceIds = mutableSetOf<String>()
        files.forEach { file ->
            if (file.name.startsWith(".share-") && file.name.endsWith(".lease")) {
                val resourceId = DiagnosticExportShareLeaseFiles.archiveResourceIdFromMarker(file.name)
                val expiresAt = readShareLeaseExpiry(file)
                if (resourceId != null && expiresAt != null && expiresAt > now && File(exportDirectory, resourceId).isFile) {
                    sharedResourceIds += resourceId
                } else {
                    remove(file)
                }
            } else if (file.name.startsWith(DiagnosticExportShareLeaseFiles.TEMP_PREFIX)) {
                val resourceId = DiagnosticExportShareLeaseFiles.archiveResourceIdFromTemporary(file.name)
                if (resourceId == null || resourceId !in protectedResourceIds) remove(file)
            }
        }

        files.forEach { file ->
            if (!file.isFile || !isOwnedExport(file)) return@forEach
            if (file.name in protectedResourceIds || file.name in sharedResourceIds) {
                protectedItems += 1
            } else {
                remove(file)
            }
        }
        return CacheCleanupResult(removedItems, reclaimedBytes, protectedItems)
    }

    private fun readShareLeaseExpiry(file: File): Long? {
        if (file.length() !in 1L..DiagnosticExportShareLeaseFiles.MAX_MARKER_BYTES) return null
        return runCatching { file.readText(Charsets.US_ASCII).trim().toLongOrNull() }.getOrNull()
            ?.takeIf { it >= 0 }
    }

    private fun isOwnedExport(file: File): Boolean =
        file.name.matches(Regex("diagnostic-[0-9a-fA-F-]{36}\\.zip")) ||
            file.name.matches(Regex("\\.writing-[0-9a-fA-F-]{36}"))

    internal companion object {
        const val OWNER_ID = "diagnostic_exports"
        const val WRITE_RESOURCE_ID = DiagnosticExportWriter.WRITE_RESOURCE_ID
    }
}
