package com.elymbot.android.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import com.elymbot.android.diagnostics.CacheCleanupResult
import com.elymbot.android.diagnostics.CacheOwnerUsage
import com.elymbot.core.contract.PlatformMediaReadResult
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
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

internal class AssetTooLargeException : IOException("Asset exceeds limit")

class AssetReferenceLease internal constructor(private val release: (Boolean) -> Unit) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    internal val isClosed: Boolean get() = closed.get()

    override fun close() {
        if (closed.compareAndSet(false, true)) release(true)
    }

    internal fun abandon() {
        if (closed.compareAndSet(false, true)) release(false)
    }
}

data class StoredAsset(
    val relativePath: String,
    val mediaType: String,
    val byteSize: Long,
    internal val referenceLease: AssetReferenceLease? = null,
    internal val createdArchive: Boolean = false,
    val displayName: String? = null,
)

sealed interface PlatformAssetImportResult {
    data class Stored(val asset: StoredAsset, val contentType: String) : PlatformAssetImportResult

    data class Rejected(val result: PlatformMediaReadResult) : PlatformAssetImportResult
}

class PrivateAssetStore(
    context: Context,
    private val resolver: ContentResolver = context.applicationContext.contentResolver,
    private val root: File = File(context.applicationContext.filesDir, "media"),
    val mediaSpace: MediaSpaceStore = MediaSpaceStore(context, resolver, root),
) {
    private val names = context.applicationContext.getSharedPreferences(
        "asset-names-" + MessageDigest.getInstance("SHA-256").digest(root.absolutePath.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(24),
        Context.MODE_PRIVATE,
    )

    internal fun displayName(path: String): String? =
        externalId(path)?.let(mediaSpace::attachmentName) ?: names.getString(path, null)

    internal fun externalId(path: String): String? =
        if (MediaSpaceStore.isSpacePath(path)) path else names.getString("link/" + path, null)

    internal fun isExternalPath(path: String): Boolean = externalId(path) != null

    private val assetLock = ReentrantLock()
    private val activePaths = mutableMapOf<String, Int>()
    private val discardingPaths = mutableSetOf<String>()
    private var cleanupGeneration = 0L

    internal fun beginCleanupSnapshot(): Long = assetLock.withLock { cleanupGeneration }

    /** Archives an incoming chat attachment in the selected tree, or uses legacy storage when none is selected. */
    suspend fun importPlatformMedia(
        sessionId: String,
        displayName: String,
        maxBytes: Long,
        copy: suspend (OutputStream) -> PlatformMediaReadResult,
    ): PlatformAssetImportResult = importPlatformMedia(sessionId, displayName, maxBytes, null, copy)

    suspend fun importPlatformMedia(
        sessionId: String,
        displayName: String,
        maxBytes: Long,
        mediaType: String?,
        copy: suspend (OutputStream) -> PlatformMediaReadResult,
    ): PlatformAssetImportResult {
        if (mediaSpace.selectedTree() == null) {
            val result = importPlatformMedia(maxBytes, copy)
            if (result is PlatformAssetImportResult.Stored) {
                val name = MediaSpaceStore.safeName(displayName)
                names.edit().putString(result.asset.relativePath, name).commit()
                return result.copy(asset = result.asset.copy(displayName = name))
            }
            return result
        }
        return when (val result = mediaSpace.archive(sessionId, displayName, maxBytes, mediaType, copy)) {
            is PlatformAssetImportResult.Rejected -> result
            is PlatformAssetImportResult.Stored -> result.copy(
                asset = result.asset.copy(referenceLease = acquireLease(result.asset.relativePath, publishOnClose = true)),
            )
        }
    }

    /** Imports a document explicitly selected by the user. Its source permission is not retained. */
    suspend fun import(uri: Uri, sessionId: String, maxBytes: Long): StoredAsset = withContext(Dispatchers.IO) {
        require(maxBytes > 0 && sessionId.isNotBlank())
        val name = try {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (_: Exception) { null }?.let { MediaSpaceStore.safeName(it) } ?: "附件"
        mediaSpace.existing(uri, sessionId)?.let { existing ->
            if (existing.byteSize > maxBytes) throw AssetTooLargeException()
            return@withContext existing.copy(referenceLease = acquireLease(existing.relativePath), displayName = name)
        }
        val suppliedMime = resolver.getType(uri)
        val mime = suppliedMime?.takeUnless { it.equals("application/octet-stream", ignoreCase = true) }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        mediaSpace.registerSelected(uri, sessionId, mime, maxBytes)?.let { selected ->
            return@withContext selected.copy(referenceLease = acquireLease(selected.relativePath), displayName = name)
        }
        val copy: suspend (OutputStream) -> PlatformMediaReadResult = { output ->
            val input = resolver.openInputStream(uri) ?: throw IOException("Unable to open selected document")
            val coroutine = currentCoroutineContext()
            var count = 0L
            var tooLarge = false
            input.use {
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    coroutine.ensureActive()
                    val read = it.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    if (count > maxBytes - read) {
                        tooLarge = true
                        break
                    }
                    output.write(buffer, 0, read)
                    count += read
                }
            }
            if (tooLarge) PlatformMediaReadResult.TooLarge else PlatformMediaReadResult.Copied(mime, count, name)
        }
        val result = importPlatformMedia(sessionId, name, maxBytes, mime, copy)
        if (result is PlatformAssetImportResult.Rejected && result.result == PlatformMediaReadResult.TooLarge) {
            throw AssetTooLargeException()
        }
        val stored = (result as? PlatformAssetImportResult.Stored)?.asset
            ?: throw IOException("Unable to import selected document")
        if (!MediaSpaceStore.isSpacePath(stored.relativePath)) names.edit().putString(stored.relativePath, name).commit()
        stored.copy(displayName = name)
    }

    /** Reads verified content within the caller's bound. The file is valid only during the block. */
    suspend fun <T> withAssetFile(relativePath: String, maxBytes: Long, block: suspend (File) -> T): T =
        withContext(Dispatchers.IO) {
            require(maxBytes > 0)
            val external = externalId(relativePath)
            if (external != null) {
                mediaSpace.withVerifiedFile(external, maxBytes, block)
            } else {
                val file = resolve(relativePath)
                if (!file.isFile || file.length() > maxBytes) throw IOException("Asset is unavailable or exceeds limit")
                currentCoroutineContext().ensureActive()
                block(file)
            }
        }

    suspend fun <T> withAssetInput(relativePath: String, maxBytes: Long, block: suspend (InputStream) -> T): T =
        withAssetFile(relativePath, maxBytes) { file -> file.inputStream().use { block(it) } }

    suspend fun isAvailable(relativePath: String): Boolean = withContext(Dispatchers.IO) {
        val external = externalId(relativePath)
        if (external != null) mediaSpace.isAvailable(external)
        else try { resolve(relativePath).isFile } catch (_: IllegalArgumentException) { false }
    }

    /**
     * Moves a private attachment into the selected tree. The private original is retained until
     * the external content and durable link are both verified. All messages keep their original key.
     */
    internal suspend fun movePrivateAttachment(
        path: String, session: String, mime: String, size: Long, destination: MaterialRef,
        authorize: suspend (MaterialAction) -> Boolean,
    ): MaterialResult<MaterialEntry> = withContext(Dispatchers.IO) {
        if (size <= 0 || MediaSpaceStore.isSpacePath(path)) return@withContext MaterialResult.Conflict
        val reserved = assetLock.withLock {
            if (externalId(path) != null || path in activePaths || !discardingPaths.add(path)) false
            else {
                activePaths[path] = 1
                cleanupGeneration++
                true
            }
        }
        if (!reserved) return@withContext MaterialResult.Conflict
        var created: MaterialEntry? = null
        var registered: String? = null
        var linked = false
        try {
            val original = resolve(path)
            if (!original.isFile || original.length() != size) return@withContext MaterialResult.Unavailable
            val digest = hashFile(original, size)
            val name = displayName(path) ?: path.substringAfterLast('/')
            val result = mediaSpace.documents.createFile(destination, name, mime, size, authorize) { output ->
                original.inputStream().use { input -> copyAsset(input, output, size) }
            }
            val entry = (result as? MaterialResult.Success)?.value ?: return@withContext result
            created = entry
            if (entry.ref.fingerprint != digest || hashFile(original, size) != digest) return@withContext MaterialResult.Uncertain
            registered = mediaSpace.registerMovedDocument(entry, session, mime, size) ?: return@withContext MaterialResult.Uncertain
            assetLock.withLock {
                linked = names.edit().putString("link/" + path, registered).commit()
            }
            if (!linked) return@withContext MaterialResult.Uncertain
            original.delete()
            MaterialResult.Success(entry)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                if (!linked) {
                    registered?.let(mediaSpace::forgetReference)
                    created?.let { mediaSpace.documents.delete(it.ref) { true } }
                }
                assetLock.withLock {
                    discardingPaths.remove(path)
                    activePaths.remove(path)
                    cleanupGeneration++
                }
            }
        }
    }

    private suspend fun hashFile(file: File, limit: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { copyAsset(it, null, limit, digest) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private suspend fun copyAsset(input: InputStream, output: OutputStream?, limit: Long, digest: MessageDigest? = null) {
        val context = currentCoroutineContext()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var count = 0L
        while (true) {
            context.ensureActive()
            val n = input.read(buffer)
            if (n < 0) return
            if (n == 0) continue
            if (count > limit - n) throw AssetTooLargeException()
            output?.write(buffer, 0, n)
            digest?.update(buffer, 0, n)
            count += n
        }
    }

    /** Roll back an import before it is committed to history. Reused archives are never deleted. */
    suspend fun discardImport(asset: StoredAsset) = withContext(NonCancellable + Dispatchers.IO) {
        val path = asset.relativePath
        if (MediaSpaceStore.isSpacePath(path) && !asset.createdArchive) {
            asset.referenceLease?.close()
            return@withContext
        }
        if (asset.referenceLease == null || asset.referenceLease.isClosed) return@withContext
        val reserved = assetLock.withLock {
            val ownLease = if (asset.referenceLease != null) 1 else 0
            if ((activePaths[path] ?: 0) > ownLease || !discardingPaths.add(path)) {
                asset.referenceLease.abandon()
                false
            } else {
                asset.referenceLease.abandon()
                cleanupGeneration++
                true
            }
        }
        if (!reserved) return@withContext
        try {
            if (MediaSpaceStore.isSpacePath(path)) mediaSpace.discardCreated(path)
            else resolve(path).delete()
        } finally {
            assetLock.withLock { discardingPaths.remove(path); cleanupGeneration++ }
        }
        Unit
    }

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
        if (relativePath != null && !MediaSpaceStore.isSpacePath(relativePath)) {
            assetLock.withLock {
                if (relativePath !in activePaths) {
                    names.getString("link/" + relativePath, null)?.let(mediaSpace::forgetReference)
                    names.edit().remove("link/" + relativePath).remove(relativePath).apply()
                    resolve(relativePath).delete()
                }
            }
        }
    }

    /** Legacy private URI. Space documents require an asynchronous identity check. */
    fun uri(relativePath: String?): Uri? = relativePath?.takeUnless(::isExternalPath)?.let { Uri.fromFile(resolve(it)) }

    suspend fun verifiedUri(relativePath: String): Uri? = withContext(Dispatchers.IO) {
        val external = externalId(relativePath)
        if (external != null) mediaSpace.verifiedUri(external)
        else if (isAvailable(relativePath)) uri(relativePath) else null
    }

    fun relativePath(uri: Uri): String? {
        if (uri.scheme != "file") return null
        val path = uri.path ?: return null
        val file = File(path).canonicalFile
        val canonicalRoot = root.canonicalFile
        if (!file.toPath().startsWith(canonicalRoot.toPath()) || file == canonicalRoot) return null
        return "media/${file.relativeTo(canonicalRoot).invariantSeparatorsPath}"
    }

    fun file(relativePath: String): File = resolve(relativePath)

    internal suspend fun removeUnreferenced(
        referencedPaths: Set<String>,
        candidatePaths: Set<String>? = null,
        expectedGeneration: Long? = null,
        protectedResourceIds: Set<String> = emptySet(),
    ): CacheCleanupResult = withContext(Dispatchers.IO) {
        val coroutineContext = currentCoroutineContext()
        assetLock.withLock {
            if (expectedGeneration != null && expectedGeneration != cleanupGeneration) {
                return@withLock CacheCleanupResult()
            }
            candidatePaths.orEmpty().filter {
                it !in referencedPaths && it !in activePaths
            }.forEach { path ->
                externalId(path)?.let(mediaSpace::forgetReference)
                if (!MediaSpaceStore.isSpacePath(path)) names.edit().remove("link/" + path).remove(path).apply()
            }
            val tree = scanAssetFiles(coroutineContext)
            var removedItems = 0
            var reclaimedBytes = 0L
            var protectedItems = 0
            for (candidate in tree.files) {
                coroutineContext.ensureActive()
                if (candidatePaths != null && candidate.relativePath !in candidatePaths) continue
                if (isProtected(candidate, referencedPaths, protectedResourceIds)) {
                    protectedItems += 1
                    continue
                }
                try {
                    val attributes = Files.readAttributes(
                        candidate.path,
                        BasicFileAttributes::class.java,
                        LinkOption.NOFOLLOW_LINKS,
                    )
                    if (attributes.isRegularFile && !attributes.isSymbolicLink &&
                        Files.deleteIfExists(candidate.path)
                    ) {
                        names.edit().remove(candidate.relativePath).apply()
                        removedItems += 1
                        reclaimedBytes = saturatingAdd(reclaimedBytes, attributes.size())
                    }
                } catch (_: NoSuchFileException) {
                    // The candidate disappeared after the complete no-follow scan.
                } catch (_: IOException) {
                    // Existing cleanup treats an undeletable candidate as a safe skip.
                }
            }
            deleteEmptyDirectories(tree, coroutineContext)
            CacheCleanupResult(removedItems, reclaimedBytes, protectedItems)
        }
    }

    internal suspend fun inspectUnreferenced(
        referencedPaths: Set<String>,
        expectedGeneration: Long,
        protectedResourceIds: Set<String> = emptySet(),
    ): CacheOwnerUsage? = withContext(Dispatchers.IO) {
        val coroutineContext = currentCoroutineContext()
        assetLock.withLock {
            if (expectedGeneration != cleanupGeneration) return@withLock null
            val tree = scanAssetFiles(coroutineContext)
            var reclaimableItems = 0
            var reclaimableBytes = 0L
            var protectedItems = 0
            var protectedBytes = 0L
            for (candidate in tree.files) {
                coroutineContext.ensureActive()
                if (isProtected(candidate, referencedPaths, protectedResourceIds)) {
                    protectedItems += 1
                    protectedBytes = saturatingAdd(protectedBytes, candidate.sizeBytes)
                } else {
                    reclaimableItems += 1
                    reclaimableBytes = saturatingAdd(reclaimableBytes, candidate.sizeBytes)
                }
            }
            CacheOwnerUsage(reclaimableItems, reclaimableBytes, protectedItems, protectedBytes)
        }
    }

    private fun scanAssetFiles(coroutineContext: kotlin.coroutines.CoroutineContext): AssetTreeSnapshot {
        val rootPath = root.toPath().toAbsolutePath().normalize()
        val rootAttributes = try {
            Files.readAttributes(rootPath, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return AssetTreeSnapshot(rootPath, emptyList(), emptyList())
        }
        if (!rootAttributes.isDirectory || rootAttributes.isSymbolicLink) {
            throw IOException("Private media root is unavailable or unsafe")
        }

        val files = mutableListOf<AssetFileCandidate>()
        val directories = mutableListOf<Path>()
        Files.walkFileTree(rootPath, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attributes: BasicFileAttributes): FileVisitResult {
                coroutineContext.ensureActive()
                if (!attributes.isDirectory || attributes.isSymbolicLink) {
                    throw IOException("Private media directory is unsafe")
                }
                directories.add(dir)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                coroutineContext.ensureActive()
                if (attributes.isRegularFile && !attributes.isSymbolicLink) {
                    val suffix = rootPath.relativize(file).joinToString("/") { it.toString() }
                    files += AssetFileCandidate(
                        path = file,
                        relativePath = "media/$suffix",
                        sizeBytes = attributes.size(),
                    )
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, failure: IOException): FileVisitResult = throw failure

            override fun postVisitDirectory(dir: Path, failure: IOException?): FileVisitResult {
                coroutineContext.ensureActive()
                if (failure != null) throw failure
                return FileVisitResult.CONTINUE
            }
        })
        return AssetTreeSnapshot(rootPath, files, directories)
    }

    private fun deleteEmptyDirectories(
        tree: AssetTreeSnapshot,
        coroutineContext: kotlin.coroutines.CoroutineContext,
    ) {
        for (directory in tree.directories.asReversed()) {
            coroutineContext.ensureActive()
            if (directory == tree.rootPath) continue
            try {
                val attributes = Files.readAttributes(
                    directory,
                    BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS,
                )
                if (attributes.isDirectory && !attributes.isSymbolicLink) Files.deleteIfExists(directory)
            } catch (_: NoSuchFileException) {
                // The directory disappeared after the no-follow scan.
            } catch (_: DirectoryNotEmptyException) {
                // Referenced files or preserved links still occupy this directory.
            } catch (_: IOException) {
                // Empty-directory cleanup is best effort; it does not affect file statistics.
            }
        }
    }

    private fun isProtected(
        candidate: AssetFileCandidate,
        referencedPaths: Set<String>,
        protectedResourceIds: Set<String>,
    ): Boolean = candidate.relativePath in referencedPaths ||
        candidate.relativePath in activePaths ||
        cacheResourceId(candidate.relativePath) in protectedResourceIds

    private fun saturatingAdd(left: Long, right: Long): Long =
        if (right > Long.MAX_VALUE - left) Long.MAX_VALUE else left + right

    private data class AssetFileCandidate(val path: Path, val relativePath: String, val sizeBytes: Long)

    private data class AssetTreeSnapshot(
        val rootPath: Path,
        val files: List<AssetFileCandidate>,
        val directories: List<Path>,
    )

    private fun acquireLease(relativePath: String, publishOnClose: Boolean = false): AssetReferenceLease {
        assetLock.withLock {
            check(relativePath !in discardingPaths) { "Asset is being discarded" }
            activePaths[relativePath] = (activePaths[relativePath] ?: 0) + 1
            cleanupGeneration += 1
        }
        return AssetReferenceLease { publish ->
            val shouldPublish = assetLock.withLock {
                val allowed = publish && publishOnClose && relativePath !in discardingPaths
                val references = activePaths[relativePath]
                if (references != null) {
                    if (references <= 1) activePaths.remove(relativePath)
                    else activePaths[relativePath] = references - 1
                    cleanupGeneration += 1
                }
                allowed
            }
            if (shouldPublish) mediaSpace.publish(relativePath)
        }
    }

    internal fun retainReferenceLease(relativePath: String): AssetReferenceLease {
        if (MediaSpaceStore.isSpacePath(relativePath)) {
            require(relativePath.matches(Regex("space/[0-9a-fA-F-]{36}")))
        } else resolve(relativePath)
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

    internal companion object {
        const val CACHE_OWNER_ID = "media-assets"

        fun cacheResourceId(relativePath: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(relativePath.toByteArray(Charsets.UTF_8))
                .copyOf(24)
                .joinToString("") { "%02x".format(it) }
            return "media-$digest"
        }
    }
}
