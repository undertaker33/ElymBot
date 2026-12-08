package com.elymbot.android.diagnostics

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Reads copyable content only from the sanitized archive and entries named by its manifest. */
internal class DiagnosticExportPreviewReader(
    private val exportDirectory: File,
    private val cleanupCoordinator: CacheCleanupCoordinator,
    private val maxEntryBytes: Int = DiagnosticExportWriter.MAX_ARCHIVE_BYTES.toInt(),
) {
    init {
        require(maxEntryBytes in 1..DiagnosticExportWriter.MAX_ARCHIVE_BYTES.toInt())
    }

    suspend fun readEntry(
        archiveFile: File,
        manifest: DiagnosticExportManifest,
        entryName: String,
    ): String = withContext(Dispatchers.IO) {
        if (entryName !in ALLOWED_ENTRY_NAMES || '/' in entryName || '\\' in entryName) {
            throw IOException("Diagnostic preview entry is not allowed")
        }
        val manifestEntry = manifest.files.singleOrNull { it.name == entryName }
            ?: throw IOException("Diagnostic preview entry is not listed in the manifest")
        if (manifestEntry.sizeBytes > maxEntryBytes || manifestEntry.sizeBytes < 0) {
            throw IOException("Diagnostic preview exceeds its size limit")
        }

        val canonicalArchive = requireOwnedArchive(exportDirectory, archiveFile)
        cleanupCoordinator.withLease(DiagnosticExportCacheOwner.OWNER_ID, canonicalArchive.name) {
            if (!canonicalArchive.isFile || canonicalArchive.length() > DiagnosticExportWriter.MAX_ARCHIVE_BYTES) {
                throw IOException("Diagnostic archive is unavailable or exceeds its size limit")
            }
            ZipFile(canonicalArchive).use { zip ->
                val entry = zip.singleEntry(entryName)
                if (entry.size < 0 || entry.size > maxEntryBytes || entry.size != manifestEntry.sizeBytes) {
                    throw IOException("Diagnostic preview entry metadata is invalid")
                }
                val content = zip.getInputStream(entry).use { it.readAtMost(maxEntryBytes) }
                if (content.size.toLong() != manifestEntry.sizeBytes) {
                    throw IOException("Diagnostic preview entry size does not match its manifest")
                }
                decodeUtf8(content)
            }
        }
    }

    private fun ZipFile.singleEntry(name: String): ZipEntry {
        val entries = entries()
        var match: ZipEntry? = null
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (entry.name == name) {
                if (match != null) throw IOException("Diagnostic archive contains a duplicate entry")
                match = entry
            }
        }
        return match?.takeUnless(ZipEntry::isDirectory)
            ?: throw IOException("Diagnostic preview entry is missing")
    }

    private fun java.io.InputStream.readAtMost(limit: Int): ByteArray {
        val output = ByteArrayOutputStream(minOf(limit, 8 * 1024))
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            if (count > limit - total) throw IOException("Diagnostic preview exceeds its size limit")
            output.write(buffer, 0, count)
            total += count
        }
        return output.toByteArray()
    }

    private fun decodeUtf8(content: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(content))
            .toString()
    } catch (failure: CharacterCodingException) {
        throw IOException("Diagnostic preview is not valid UTF-8", failure)
    }

    private companion object {
        val ALLOWED_ENTRY_NAMES = setOf(
            DiagnosticExportWriter.REPORT_ENTRY_NAME,
            DiagnosticExportWriter.LOG_ENTRY_NAME,
            DiagnosticExportWriter.CONTAINER_LOG_ENTRY_NAME,
        )
    }
}

internal fun requireOwnedArchive(exportDirectory: File, archiveFile: File): File {
    val root = exportDirectory.canonicalFile
    val archive = archiveFile.canonicalFile
    if (archive.parentFile != root || DiagnosticExportShareLeaseFiles.archiveId(archive.name) == null) {
        throw IOException("Diagnostic archive is outside its owned export directory")
    }
    return archive
}
