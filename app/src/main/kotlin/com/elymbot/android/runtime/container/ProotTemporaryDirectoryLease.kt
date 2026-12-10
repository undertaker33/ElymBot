package com.elymbot.android.runtime.container

import com.elymbot.android.diagnostics.CacheCleanupOwner
import com.elymbot.android.diagnostics.CacheCleanupResult
import com.elymbot.android.diagnostics.CacheOwnerUsage
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** OS-released marker that keeps cache cleanup away from a live guest's temporary directory. */
internal class ProotTemporaryDirectoryLease private constructor(
    val directory: File,
    val cacheRoot: File,
    private val channel: FileChannel,
    private val lock: FileLock,
) : AutoCloseable {
    private val released = AtomicBoolean(false)

    override fun close() {
        if (released.compareAndSet(false, true)) {
            runCatching { lock.release() }
            runCatching { channel.close() }
        }
    }

    internal companion object {
        fun create(cacheDirectory: File): ProotTemporaryDirectoryLease =
            ProotTemporaryDirectoryCleaner.withCacheRootLock(cacheDirectory) { cacheRoot ->
                if (!cacheRoot.isDirectory || Files.isSymbolicLink(cacheRoot.toPath())) {
                    throw IOException("App cache directory is unavailable")
                }
                ProotTemporaryDirectoryCleaner.cleanStaleLocked(cacheRoot)
                val directory = Files.createTempDirectory(cacheRoot.toPath(), DIRECTORY_PREFIX).toFile().canonicalFile
                if (!directory.toPath().startsWith(cacheRoot.toPath())) {
                    ProotTemporaryDirectoryCleaner.deleteOwnedDirectory(directory, cacheRoot)
                    throw IOException("Unable to create a private guest directory")
                }
                tryAcquire(directory) ?: run {
                    ProotTemporaryDirectoryCleaner.deleteOwnedDirectory(directory, cacheRoot)
                    throw IOException("Unable to protect the guest temporary directory")
                }
            }

        fun tryAcquire(directory: File): ProotTemporaryDirectoryLease? {
            if (Files.isSymbolicLink(directory.toPath())) return null
            val canonical = directory.canonicalFile
            val cacheRoot = canonical.parentFile?.canonicalFile ?: return null
            if (!canonical.isDirectory || Files.isSymbolicLink(canonical.toPath())) return null
            val marker = File(canonical, ACTIVE_MARKER)
            if (Files.isSymbolicLink(marker.toPath())) return null
            val channel = try {
                FileChannel.open(
                    marker.toPath(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.READ,
                    StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS,
                )
            } catch (_: Exception) {
                return null
            }
            val lease = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            } catch (_: Exception) {
                null
            }
            if (lease == null) {
                runCatching { channel.close() }
                return null
            }
            return ProotTemporaryDirectoryLease(canonical, cacheRoot, channel, lease)
        }
    }
}

internal data class ProotTemporaryCleanupResult(
    val removedDirectories: Int = 0,
    val protectedDirectories: Int = 0,
    val reclaimedBytes: Long = 0,
) {
    init {
        require(removedDirectories >= 0 && protectedDirectories >= 0 && reclaimedBytes >= 0)
    }
}

/** Removes only owned temporary directories whose marker is not held by a live process. */
internal object ProotTemporaryDirectoryCleaner {
    private val cacheRootLock = Any()

    internal fun <T> withCacheRootLock(cacheDirectory: File, action: (File) -> T): T {
        val cacheRoot = cacheDirectory.canonicalFile
        return synchronized(cacheRootLock) { action(cacheRoot) }
    }

    fun cleanStale(
        cacheDirectory: File,
        protectedResourceIds: Set<String> = emptySet(),
    ): ProotTemporaryCleanupResult {
        return runCatching {
            withCacheRootLock(cacheDirectory) { cacheRoot -> cleanStaleLocked(cacheRoot, protectedResourceIds) }
        }.getOrDefault(ProotTemporaryCleanupResult())
    }

    /** Reads candidate metadata only; determining live-vs-stale would require acquiring the OS lease. */
    fun inspect(cacheDirectory: File): CacheOwnerUsage? = withCacheRootLock(cacheDirectory) { cacheRoot ->
        if (!cacheRoot.exists()) return@withCacheRootLock CacheOwnerUsage(0, 0, 0, 0)
        if (!cacheRoot.isDirectory || Files.isSymbolicLink(cacheRoot.toPath())) {
            throw IOException("App cache directory is unavailable")
        }
        val candidates = cacheRoot.listFiles() ?: throw IOException("Unable to inspect PRoot temporary directories")
        val ownedDirectories = candidates.filter { candidate ->
            candidate.name.startsWith(DIRECTORY_PREFIX) &&
                !Files.isSymbolicLink(candidate.toPath()) &&
                candidate.isDirectory &&
                candidate.canonicalFile.parentFile == cacheRoot &&
                !Files.isSymbolicLink(File(candidate, ACTIVE_MARKER).toPath()) &&
                File(candidate, ACTIVE_MARKER).isFile
        }
        if (ownedDirectories.isEmpty()) {
            CacheOwnerUsage(0, 0, 0, 0)
        } else {
            // A file-lock probe would acquire the same OS lock used by live PRoot owners, so do not report estimates.
            null
        }
    }

    internal fun cleanStaleLocked(
        cacheRoot: File,
        protectedResourceIds: Set<String> = emptySet(),
    ): ProotTemporaryCleanupResult {
        if (!cacheRoot.isDirectory || Files.isSymbolicLink(cacheRoot.toPath())) return ProotTemporaryCleanupResult()

        var removed = 0
        var protected = 0
        var reclaimedBytes = 0L
        cacheRoot.listFiles().orEmpty().forEach { candidate ->
            if (!candidate.name.startsWith(DIRECTORY_PREFIX) ||
                !candidate.isDirectory ||
                Files.isSymbolicLink(candidate.toPath()) ||
                candidate.canonicalFile.parentFile != cacheRoot
            ) {
                return@forEach
            }
            if (candidate.name in protectedResourceIds) {
                protected += 1
                return@forEach
            }
            val marker = File(candidate, ACTIVE_MARKER)
            if (!marker.isFile || Files.isSymbolicLink(marker.toPath())) return@forEach
            val lease = ProotTemporaryDirectoryLease.tryAcquire(candidate)
            if (lease == null) {
                protected += 1
                return@forEach
            }
            lease.close()
            val size = directoryBytes(candidate)
            if (deleteOwnedDirectory(candidate, cacheRoot)) {
                removed += 1
                reclaimedBytes += size
            }
        }
        return ProotTemporaryCleanupResult(removed, protected, reclaimedBytes)
    }

    internal fun deleteOwnedDirectory(directory: File, cacheDirectory: File): Boolean {
        if (Files.isSymbolicLink(directory.toPath())) return false
        val cacheRoot = runCatching { cacheDirectory.canonicalFile.toPath() }.getOrNull() ?: return false
        val target = runCatching { directory.canonicalFile.toPath() }.getOrNull() ?: return false
        if (target.parent != cacheRoot || !target.fileName.toString().startsWith(DIRECTORY_PREFIX)) return false
        return runCatching {
            Files.walkFileTree(target, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.deleteIfExists(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(directory: Path, failure: IOException?): FileVisitResult {
                    if (failure != null) throw failure
                    Files.deleteIfExists(directory)
                    return FileVisitResult.CONTINUE
                }
            })
            true
        }.getOrDefault(false)
    }

    private fun directoryBytes(directory: File): Long {
        var bytes = 0L
        runCatching {
            Files.walkFileTree(directory.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile) bytes += attrs.size()
                    return FileVisitResult.CONTINUE
                }
            })
        }
        return bytes
    }

    private const val DIRECTORY_PREFIX = "elymbot-proot-"
    private const val ACTIVE_MARKER = ".active"
}

internal class ProotTemporaryDirectoryCacheOwner(
    private val cacheDirectory: File,
) : CacheCleanupOwner {
    override val cleanupOwnerId: String = OWNER_ID

    override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult = withContext(Dispatchers.IO) {
        val cleaned = ProotTemporaryDirectoryCleaner.cleanStale(cacheDirectory, protectedResourceIds)
        CacheCleanupResult(
            removedItems = cleaned.removedDirectories,
            reclaimedBytes = cleaned.reclaimedBytes,
            protectedItems = cleaned.protectedDirectories,
        )
    }

    override suspend fun inspect(protectedResourceIds: Set<String>): CacheOwnerUsage? = withContext(Dispatchers.IO) {
        ProotTemporaryDirectoryCleaner.inspect(cacheDirectory)
    }

    private companion object {
        const val OWNER_ID = "proot_temp"
    }
}

private const val DIRECTORY_PREFIX = "elymbot-proot-"
private const val ACTIVE_MARKER = ".active"
