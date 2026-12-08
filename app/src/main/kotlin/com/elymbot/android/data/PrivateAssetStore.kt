package com.elymbot.android.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import com.elymbot.core.contract.PlatformMediaReadResult
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.concurrent.withLock

class AssetReferenceLease internal constructor(private val release: () -> Unit) : AutoCloseable {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (closed.compareAndSet(false, true)) release()
    }
}

data class StoredAsset(
    val relativePath: String,
    val mediaType: String,
    val byteSize: Long,
    internal val referenceLease: AssetReferenceLease? = null,
)

sealed interface PlatformAssetImportResult {
    data class Stored(val asset: StoredAsset, val contentType: String) : PlatformAssetImportResult

    data class Rejected(val result: PlatformMediaReadResult) : PlatformAssetImportResult
}

class PrivateAssetStore(
    context: Context,
    private val resolver: ContentResolver = context.applicationContext.contentResolver,
    private val root: File = File(context.applicationContext.filesDir, "media"),
) {
    private val assetLock = ReentrantLock()
    private val activePaths = mutableMapOf<String, Int>()
    private var cleanupGeneration = 0L

    internal fun beginCleanupSnapshot(): Long = assetLock.withLock { cleanupGeneration }

    suspend fun importPlatformMedia(
        maxBytes: Long,
        copy: suspend (OutputStream) -> PlatformMediaReadResult,
    ): PlatformAssetImportResult {
        if (maxBytes <= 0) return PlatformAssetImportResult.Rejected(PlatformMediaReadResult.Failed)
        val relativePath = "media/${UUID.randomUUID()}.bin"
        val lease = acquireLease(relativePath)
        try {
            val result = withContext(Dispatchers.IO) {
                val destination = resolve(relativePath)
                destination.parentFile?.mkdirs()
                val bounded = try {
                    BoundedOutputStream(FileOutputStream(destination), maxBytes)
                } catch (failure: Throwable) {
                    if (failure is CancellationException) throw failure
                    return@withContext PlatformAssetImportResult.Rejected(PlatformMediaReadResult.Failed)
                }
                try {
                    val copied = try {
                        copy(bounded)
                    } finally {
                        bounded.close()
                    }
                    when (copied) {
                        is PlatformMediaReadResult.Copied -> {
                            if (bounded.bytesWritten != copied.sizeBytes || copied.sizeBytes <= 0 ||
                                copied.sizeBytes > maxBytes
                            ) {
                                PlatformAssetImportResult.Rejected(PlatformMediaReadResult.Failed)
                            } else {
                                PlatformAssetImportResult.Stored(
                                    asset = StoredAsset(relativePath, copied.contentType, copied.sizeBytes, lease),
                                    contentType = copied.contentType,
                                )
                            }
                        }
                        else -> PlatformAssetImportResult.Rejected(copied)
                    }
                } catch (failure: Throwable) {
                    if (failure is CancellationException) throw failure
                    PlatformAssetImportResult.Rejected(
                        if (failure is AssetLimitExceeded) PlatformMediaReadResult.TooLarge
                        else PlatformMediaReadResult.Failed,
                    )
                }
            }
            currentCoroutineContext().ensureActive()
            if (result !is PlatformAssetImportResult.Stored) {
                lease.close()
                withContext(Dispatchers.IO) { resolve(relativePath).delete() }
            }
            return result
        } catch (failure: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) {
                lease.close()
                resolve(relativePath).delete()
            }
            throw failure
        }
    }

    suspend fun import(uri: Uri): StoredAsset {
        val mediaType = withContext(Dispatchers.IO) {
            resolver.getType(uri) ?: "application/octet-stream"
        }
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mediaType)
            ?.takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) }
            ?.let { ".$it" }
            .orEmpty()
        val relativePath = "media/${UUID.randomUUID()}$extension"
        val lease = acquireLease(relativePath)
        try {
            return withContext(Dispatchers.IO) {
                val destination = resolve(relativePath)
                destination.parentFile?.mkdirs()
                val input = resolver.openInputStream(uri) ?: throw IOException("Unable to open selected image")
                val byteSize = input.use { source ->
                    destination.outputStream().use { target -> source.copyTo(target) }
                }
                StoredAsset(relativePath, mediaType, byteSize, lease)
            }
        } catch (failure: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) {
                lease.close()
                resolve(relativePath).delete()
            }
            throw failure
        }
    }

    suspend fun delete(relativePath: String?) = withContext(Dispatchers.IO) {
        if (relativePath != null) {
            assetLock.withLock {
                if (relativePath !in activePaths) resolve(relativePath).delete()
            }
        }
    }

    fun uri(relativePath: String?): Uri? = relativePath?.let { Uri.fromFile(resolve(it)) }

    fun relativePath(uri: Uri): String? {
        if (uri.scheme != "file") return null
        val path = uri.path ?: return null
        val file = File(path).canonicalFile
        val canonicalRoot = root.canonicalFile
        if (!file.toPath().startsWith(canonicalRoot.toPath()) || file == canonicalRoot) return null
        return "media/${file.relativeTo(canonicalRoot).invariantSeparatorsPath}"
    }

    fun file(relativePath: String): File = resolve(relativePath)

    suspend fun removeUnreferenced(
        referencedPaths: Set<String>,
        candidatePaths: Set<String>? = null,
        expectedGeneration: Long? = null,
    ) = withContext(Dispatchers.IO) {
        assetLock.withLock {
            if (expectedGeneration != null && expectedGeneration != cleanupGeneration) return@withLock
            if (!root.exists()) return@withLock
            root.walkTopDown()
                .filter { it.isFile }
                .forEach { file ->
                    val relative = "media/${file.relativeTo(root).invariantSeparatorsPath}"
                    if (relative !in referencedPaths && relative !in activePaths &&
                        (candidatePaths == null || relative in candidatePaths)
                    ) file.delete()
                }
            root.walkBottomUp().filter { it.isDirectory && it != root }.forEach { it.delete() }
        }
    }

    private fun acquireLease(relativePath: String): AssetReferenceLease {
        assetLock.withLock {
            activePaths[relativePath] = (activePaths[relativePath] ?: 0) + 1
            cleanupGeneration += 1
        }
        return AssetReferenceLease {
            assetLock.withLock {
                val references = activePaths[relativePath]
                if (references != null) {
                    if (references <= 1) activePaths.remove(relativePath)
                    else activePaths[relativePath] = references - 1
                    cleanupGeneration += 1
                }
            }
        }
    }

    internal fun retainReferenceLease(relativePath: String): AssetReferenceLease {
        resolve(relativePath)
        return acquireLease(relativePath)
    }

    private fun resolve(relativePath: String): File {
        val assetName = relativePath.removePrefix("media/")
        require(assetName.isNotEmpty() && assetName != relativePath)
        val canonicalRoot = root.canonicalFile
        val file = File(canonicalRoot, assetName).canonicalFile
        require(file != canonicalRoot && file.toPath().startsWith(canonicalRoot.toPath()))
        return file
    }

    private class BoundedOutputStream(
        output: OutputStream,
        private val maxBytes: Long,
    ) : FilterOutputStream(output) {
        var bytesWritten: Long = 0
            private set

        override fun write(value: Int) {
            ensureWithinLimit(1)
            out.write(value)
            bytesWritten += 1
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            ensureWithinLimit(length)
            out.write(buffer, offset, length)
            bytesWritten += length
        }

        private fun ensureWithinLimit(length: Int) {
            if (length < 0 || bytesWritten > maxBytes - length) throw AssetLimitExceeded()
        }
    }

    private class AssetLimitExceeded : IOException()
}
