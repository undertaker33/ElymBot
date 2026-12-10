package com.elymbot.android.runtime.pluginpackage

import android.content.Context
import com.elymbot.android.diagnostics.CacheCleanupCoordinator
import com.elymbot.android.diagnostics.CacheCleanupOwner
import com.elymbot.android.diagnostics.CacheCleanupResult
import com.elymbot.android.diagnostics.CacheOwnerUsage
import com.elymbot.android.ui.ArtifactTransferPhase
import com.elymbot.android.ui.ArtifactTransferProgress
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.OpenOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class ArtifactTransferKind { PLUGIN_PACKAGE, APP_UPDATE }

internal data class ArtifactTransferSource(
    val url: String,
    val isAllowed: (String) -> Boolean,
)

internal data class ArtifactTransferLowSpeedPolicy(
    val warmupMillis: Long = 5_000L,
    val windowMillis: Long = 10_000L,
    val minimumAverageBytesPerSecond: Long = 30L * 1024L,
) {
    init {
        require(warmupMillis in 1..60_000L)
        require(windowMillis in 1..60_000L)
        require(minimumAverageBytesPerSecond > 0L)
    }

    internal val warmupNanos: Long get() = warmupMillis * NANOS_PER_MILLI
    internal val windowNanos: Long get() = windowMillis * NANOS_PER_MILLI

    companion object {
        private const val NANOS_PER_MILLI = 1_000_000L
        val DEFAULT = ArtifactTransferLowSpeedPolicy()
    }
}

internal class ArtifactTransferFailure(message: String, cause: Throwable? = null) : IOException(message, cause)

internal class ArtifactIntegrityFailure(message: String, cause: Throwable? = null) : IOException(message, cause)

/** App-private, signed-identity keyed transfer state shared by plugin and App downloads. */
internal object ResumableArtifactTransfer {
    private const val DIRECTORY_NAME = "resumable-artifacts"
    internal const val CACHE_OWNER_ID = "resumable-artifacts"
    private const val MAX_REDIRECTS = 5
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_BYTES = 32 * 1024
    private const val PROGRESS_BYTES = 64 * 1024L
    private const val PROGRESS_INTERVAL_NS = 100_000_000L
    private const val PART_TTL_MS = 7L * 24 * 60 * 60 * 1_000
    private const val PART_CAPACITY_BYTES = 512L * 1024 * 1024
    private val contentRangePattern = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
    private val unsatisfiedRangePattern = Regex("bytes \\*/([0-9]+)")
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val activePaths = mutableSetOf<String>()
    private val maintenanceLock = Any()

    /** Registers the existing private partial-download directory with the shared cache coordinator. */
    internal suspend fun registerCacheOwner(context: Context, coordinator: CacheCleanupCoordinator) {
        val cacheDirectory = context.applicationContext.cacheDir
        coordinator.registerOwner(object : CacheCleanupOwner {
            override val cleanupOwnerId: String = CACHE_OWNER_ID

            override suspend fun inspect(protectedResourceIds: Set<String>): CacheOwnerUsage =
                inspectPartialArtifacts(cacheDirectory, protectedResourceIds)

            override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult =
                cleanPartialArtifacts(cacheDirectory, protectedResourceIds)
        })
    }

    /** Opaque coordinator key for callers that need to pin one partial artifact. */
    internal fun cacheResourceId(partFile: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(partFile.name.toByteArray(Charsets.UTF_8))
            .copyOf(24)
            .toHex()
        return "part-$digest"
    }

    suspend fun download(
        context: Context,
        kind: ArtifactTransferKind,
        familyId: String,
        signedVersion: String,
        signedSha256: String,
        expectedSize: Long,
        maxBytes: Long,
        sources: List<ArtifactTransferSource>,
        destinationDirectoryName: String,
        destinationPrefix: String,
        destinationSuffix: String,
        onProgress: (ArtifactTransferProgress) -> Unit = {},
        onHandoff: (File) -> Unit = {},
        lowSpeedPolicy: ArtifactTransferLowSpeedPolicy = ArtifactTransferLowSpeedPolicy.DEFAULT,
    ): File = withContext(Dispatchers.IO) {
        require(signedVersion.isNotBlank())
        require(familyId.isNotBlank())
        require(signedSha256.matches(Regex("[0-9a-fA-F]{64}")))
        require(expectedSize in 1..maxBytes)
        require(sources.isNotEmpty())
        require(destinationDirectoryName.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,79}")))
        require(destinationPrefix.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,79}")))
        require(destinationSuffix.matches(Regex("\\.[A-Za-z0-9]{1,16}")))

        val cacheRoot = context.applicationContext.cacheDir.canonicalFile
        val transferDirectory = privateDirectory(cacheRoot, DIRECTORY_NAME)
        val outputDirectory = privateDirectory(cacheRoot, destinationDirectoryName)
        val normalizedDigest = signedSha256.lowercase(Locale.ROOT)
        val familyHash = MessageDigest.getInstance("SHA-256").digest(familyId.toByteArray(Charsets.UTF_8)).toHex().take(24)
        val safeVersion = signedVersion.replace(Regex("[^A-Za-z0-9._+-]"), "_").take(48).ifBlank { "version" }
        val familyPrefix = "${kind.name.lowercase(Locale.ROOT)}-$familyHash-"
        val part = File(transferDirectory, "$familyPrefix$safeVersion-$normalizedDigest.part")
        val artifactKey = "${kind.name}:$familyHash:$safeVersion:$normalizedDigest"
        val artifactLock = locks.computeIfAbsent(artifactKey) { Mutex() }

        artifactLock.withLock {
            markActive(part)
            try {
                pruneOldVersions(transferDirectory, familyPrefix, part)
                pruneParts(transferDirectory)
                if (Files.isSymbolicLink(part.toPath())) {
                    throw ArtifactTransferFailure("Partial artifact path is unsafe")
                }
                if (part.exists() && !part.isFile) throw ArtifactTransferFailure("Partial artifact path is not a file")

                val reporter = ProgressReporter(onProgress, expectedSize)
                if (part.isFile && part.length() > expectedSize) part.delete()
                if (part.isFile && part.length() == expectedSize) {
                    reporter.emit(ArtifactTransferPhase.Downloading, expectedSize, resumed = true, force = true)
                    reporter.emit(ArtifactTransferPhase.Verifying, expectedSize, resumed = true, force = true)
                    if (digestFile(part) == normalizedDigest) {
                        return@withLock handoff(part, outputDirectory, destinationPrefix, destinationSuffix, onHandoff)
                    }
                    part.delete()
                }

                var fullRetryUsed = false
                var transferFailure: ArtifactTransferFailure? = null
                for ((sourceIndex, source) in sources.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    try {
                        while (true) {
                            val offset = part.takeIf(File::isFile)?.length() ?: 0L
                            reporter.emit(ArtifactTransferPhase.Downloading, offset, resumed = offset > 0L, force = true)
                            try {
                                transferSource(
                                    source = source,
                                    part = part,
                                    offset = offset,
                                    expectedSize = expectedSize,
                                    maxBytes = maxBytes,
                                    reporter = reporter,
                                    hasNextMirror = sourceIndex < sources.lastIndex,
                                    lowSpeedPolicy = lowSpeedPolicy,
                                )
                                break
                            } catch (failure: RangeNotSatisfiable) {
                                part.delete()
                                if (failure.responseLength != null &&
                                    (failure.responseLength > expectedSize || failure.responseLength > maxBytes)
                                ) {
                                    throw ArtifactIntegrityFailure("Range response exceeded the signed artifact size", failure)
                                }
                                if (fullRetryUsed) {
                                    throw ArtifactTransferFailure("Artifact range remained unavailable after a full retry", failure)
                                }
                                fullRetryUsed = true
                            }
                        }

                        val downloadedSize = part.length()
                        if (downloadedSize != expectedSize) {
                            throw ArtifactTransferFailure("Artifact transfer ended before the signed size was reached")
                        }
                        val resumed = downloadedSize > 0L && reporter.resumedTransfer
                        reporter.emit(ArtifactTransferPhase.Verifying, downloadedSize, resumed, force = true)
                        if (digestFile(part) != normalizedDigest) {
                            part.delete()
                            throw ArtifactIntegrityFailure("Downloaded artifact did not match its signed SHA-256")
                        }
                        currentCoroutineContext().ensureActive()
                        return@withLock handoff(part, outputDirectory, destinationPrefix, destinationSuffix, onHandoff)
                    } catch (failure: ArtifactTransferFailure) {
                        transferFailure = failure
                    }
                }
                throw transferFailure ?: ArtifactTransferFailure("No artifact source was available")
            } finally {
                unmarkActive(part)
                pruneParts(transferDirectory)
            }
        }
    }

    private suspend fun transferSource(
        source: ArtifactTransferSource,
        part: File,
        offset: Long,
        expectedSize: Long,
        maxBytes: Long,
        reporter: ProgressReporter,
        hasNextMirror: Boolean,
        lowSpeedPolicy: ArtifactTransferLowSpeedPolicy,
    ) {
        var current = URI(source.url)
        var redirects = 0
        while (true) {
            if (!source.isAllowed(current.toString())) throw ArtifactTransferFailure("Artifact URL is not allowed")
            val connection = (URL(current.toString()).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = if (hasNextMirror) {
                    minOf(READ_TIMEOUT_MS.toLong(), lowSpeedPolicy.warmupMillis + lowSpeedPolicy.windowMillis).toInt()
                } else {
                    READ_TIMEOUT_MS
                }
                instanceFollowRedirects = false
                requestMethod = "GET"
                setRequestProperty("Accept", "application/octet-stream")
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("User-Agent", "ElymBot-Android")
                if (offset > 0) setRequestProperty("Range", "bytes=$offset-")
            }
            try {
                val status = connection.responseCode
                if (status in 300..399) {
                    if (++redirects > MAX_REDIRECTS) throw ArtifactTransferFailure("Too many artifact redirects")
                    val location = connection.getHeaderField("Location")
                        ?: throw ArtifactTransferFailure("Artifact redirect has no location")
                    current = current.resolve(location)
                    continue
                }
                if (status == 416 && offset > 0) {
                    val responseLength = connection.getHeaderField("Content-Range")
                        ?.let(unsatisfiedRangePattern::matchEntire)
                        ?.groupValues?.getOrNull(1)?.toLongOrNull()
                    throw RangeNotSatisfiable(responseLength)
                }
                if (status != HttpURLConnection.HTTP_OK && status != HttpURLConnection.HTTP_PARTIAL) {
                    throw ArtifactTransferFailure("Artifact request failed with HTTP $status")
                }

                val append = status == HttpURLConnection.HTTP_PARTIAL
                val responseStart: Long
                val responseBytes: Long
                val responseEnd: Long
                if (append) {
                    if (offset <= 0) throw ArtifactTransferFailure("Unrequested partial artifact response")
                    val header = connection.getHeaderField("Content-Range")
                    val match = header?.let(contentRangePattern::matchEntire)
                        ?: throw ArtifactTransferFailure("Artifact partial response has an invalid Content-Range")
                    responseStart = match.groupValues[1].toLongOrNull()
                        ?: throw ArtifactTransferFailure("Artifact partial response range is invalid")
                    responseEnd = match.groupValues[2].toLongOrNull()
                        ?: throw ArtifactTransferFailure("Artifact partial response range is invalid")
                    val total = match.groupValues[3].toLongOrNull()
                        ?: throw ArtifactTransferFailure("Artifact partial response total is invalid")
                    if (responseStart != offset || responseEnd < responseStart || responseEnd != expectedSize - 1 || total != expectedSize) {
                        throw ArtifactTransferFailure("Artifact partial response did not match the requested signed range")
                    }
                    responseBytes = responseEnd - responseStart + 1
                    val declaredLength = connection.getHeaderFieldLong("Content-Length", -1L)
                    if (declaredLength >= 0 && declaredLength != responseBytes) {
                        throw ArtifactTransferFailure("Artifact partial response length did not match Content-Range")
                    }
                } else {
                    responseStart = 0L
                    responseEnd = -1L
                    responseBytes = expectedSize
                    val declaredLength = connection.getHeaderFieldLong("Content-Length", -1L)
                    if (declaredLength > maxBytes || (declaredLength >= 0 && declaredLength != expectedSize)) {
                        throw ArtifactIntegrityFailure("Artifact response did not match its signed size")
                    }
                }

                if (status == HttpURLConnection.HTTP_OK && offset > 0L) {
                    reporter.markResumed(false)
                    reporter.emit(ArtifactTransferPhase.Downloading, 0L, resumed = false, force = true)
                }
                if (append) reporter.markResumed(true)
                var copied = 0L
                try {
                    connection.inputStream.use { input ->
                        val lowSpeedMonitor = if (hasNextMirror) {
                            LowSpeedWindowMonitor(lowSpeedPolicy, System.nanoTime())
                        } else {
                            null
                        }
                        val options = buildSet<OpenOption> {
                            add(StandardOpenOption.CREATE)
                            add(StandardOpenOption.WRITE)
                            add(if (append) StandardOpenOption.APPEND else StandardOpenOption.TRUNCATE_EXISTING)
                            add(LinkOption.NOFOLLOW_LINKS)
                        }
                        FileChannel.open(part.toPath(), options).use { channel ->
                            val output = Channels.newOutputStream(channel)
                            val buffer = ByteArray(BUFFER_BYTES)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                copied += count
                                val totalCopied = responseStart + copied
                                if (totalCopied > expectedSize || totalCopied > maxBytes) {
                                    part.delete()
                                    throw ArtifactIntegrityFailure("Artifact response exceeded its signed size")
                                }
                                output.write(buffer, 0, count)
                                reporter.markResumed(append)
                                reporter.emit(ArtifactTransferPhase.Downloading, totalCopied, resumed = append)
                                currentCoroutineContext().ensureActive()
                                if (totalCopied < expectedSize &&
                                    lowSpeedMonitor?.recordAndIsBelowThreshold(count, System.nanoTime()) == true
                                ) {
                                    currentCoroutineContext().ensureActive()
                                    channel.force(true)
                                    throw ArtifactTransferFailure("Artifact source transfer remained below the low-speed threshold")
                                }
                            }
                            channel.force(true)
                        }
                    }
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: ArtifactIntegrityFailure) {
                    throw failure
                } catch (failure: ArtifactTransferFailure) {
                    throw failure
                } catch (failure: IOException) {
                    throw ArtifactTransferFailure("Artifact transfer was interrupted", failure)
                }
                if (copied != responseBytes) {
                    throw ArtifactTransferFailure("Artifact response ended before its declared range was complete")
                }
                if (responseEnd >= 0 && responseStart + copied - 1 != responseEnd) {
                    throw ArtifactTransferFailure("Artifact response did not fill its declared range")
                }
                if (!append && part.length() < expectedSize) {
                    throw ArtifactTransferFailure("Artifact response ended before the signed size was reached")
                }
                if (part.length() != expectedSize) {
                    throw ArtifactTransferFailure("Artifact response did not produce the signed size")
                }
                reporter.markResumed(append)
                reporter.emit(ArtifactTransferPhase.Downloading, expectedSize, resumed = append, force = true)
                return
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: ArtifactIntegrityFailure) {
                part.delete()
                throw failure
            } catch (failure: ArtifactTransferFailure) {
                throw failure
            } catch (failure: RangeNotSatisfiable) {
                throw failure
            } catch (failure: IOException) {
                throw ArtifactTransferFailure("Artifact transfer failed", failure)
            } finally {
                connection.disconnect()
            }
        }
    }

    private suspend fun digestFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().toHex()
    }

    private fun handoff(
        part: File,
        outputDirectory: File,
        prefix: String,
        suffix: String,
        onHandoff: (File) -> Unit,
    ): File {
        if (Files.isSymbolicLink(part.toPath())) throw ArtifactTransferFailure("Partial artifact path is unsafe")
        val destination = Files.createTempFile(outputDirectory.toPath(), prefix, suffix)
        try {
            Files.move(part.toPath(), destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            if (Files.isSymbolicLink(destination)) throw ArtifactTransferFailure("Verified artifact handoff was unsafe")
            val output = destination.toFile()
            onHandoff(output)
            return output
        } catch (failure: Throwable) {
            Files.deleteIfExists(destination)
            throw failure
        }
    }

    private fun privateDirectory(cacheRoot: File, name: String): File {
        val directory = File(cacheRoot, name)
        if (!directory.exists() && !directory.mkdir() && !directory.isDirectory) {
            throw IOException("Private artifact directory is unavailable")
        }
        if (!directory.isDirectory || Files.isSymbolicLink(directory.toPath()) ||
            !directory.canonicalFile.toPath().startsWith(cacheRoot.canonicalFile.toPath())
        ) {
            throw IOException("Private artifact directory is unsafe")
        }
        return directory.canonicalFile
    }

    private fun markActive(part: File) = synchronized(maintenanceLock) {
        activePaths += part.absolutePath
    }

    private fun unmarkActive(part: File) = synchronized(maintenanceLock) {
        activePaths -= part.absolutePath
    }

    private fun pruneParts(directory: File) = synchronized(maintenanceLock) {
        val now = System.currentTimeMillis()
        directory.listFiles().orEmpty()
            .filter { it.name.endsWith(".part") && it.absolutePath !in activePaths && Files.isSymbolicLink(it.toPath()) }
            .forEach { it.delete() }
        val parts = directory.listFiles().orEmpty().filter {
            it.name.endsWith(".part") && Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS)
        }
        parts.filter { part ->
            part.absolutePath !in activePaths && now - part.lastModified() > PART_TTL_MS
        }.forEach { it.delete() }
        var totalBytes = directory.listFiles().orEmpty()
            .filter { it.name.endsWith(".part") && Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
            .sumOf(File::length)
        if (totalBytes > PART_CAPACITY_BYTES) {
            directory.listFiles().orEmpty()
                .filter {
                    it.name.endsWith(".part") && Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                        it.absolutePath !in activePaths
                }
                .sortedBy(File::lastModified)
                .forEach { part ->
                    if (totalBytes <= PART_CAPACITY_BYTES) return@forEach
                    val length = part.length()
                    if (part.delete()) totalBytes -= length
                }
        }
    }

    private suspend fun inspectPartialArtifacts(
        cacheDirectory: File,
        protectedResourceIds: Set<String>,
    ): CacheOwnerUsage = withContext(Dispatchers.IO) {
        val coroutineContext = currentCoroutineContext()
        synchronized(maintenanceLock) {
            val directory = existingTransferDirectory(cacheDirectory)
                ?: return@synchronized CacheOwnerUsage(0, 0, 0, 0)
            var reclaimableItems = 0
            var reclaimableBytes = 0L
            var protectedItems = 0
            var protectedBytes = 0L

            for (part in findRegularPartFiles(directory, coroutineContext)) {
                coroutineContext.ensureActive()
                if (isProtectedPart(part.path, protectedResourceIds)) {
                    protectedItems += 1
                    protectedBytes = saturatingAdd(protectedBytes, part.sizeBytes)
                } else {
                    reclaimableItems += 1
                    reclaimableBytes = saturatingAdd(reclaimableBytes, part.sizeBytes)
                }
            }

            CacheOwnerUsage(reclaimableItems, reclaimableBytes, protectedItems, protectedBytes)
        }
    }

    private suspend fun cleanPartialArtifacts(
        cacheDirectory: File,
        protectedResourceIds: Set<String>,
    ): CacheCleanupResult = withContext(Dispatchers.IO) {
        val coroutineContext = currentCoroutineContext()
        synchronized(maintenanceLock) {
            val directory = existingTransferDirectory(cacheDirectory)
                ?: return@synchronized CacheCleanupResult()
            var removedItems = 0
            var reclaimedBytes = 0L
            var protectedItems = 0

            for (part in findRegularPartFiles(directory, coroutineContext)) {
                coroutineContext.ensureActive()
                if (isProtectedPart(part.path, protectedResourceIds)) {
                    protectedItems += 1
                    continue
                }
                val attributes = try {
                    Files.readAttributes(part.path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                } catch (_: NoSuchFileException) {
                    continue
                }
                if (!attributes.isRegularFile) continue
                if (Files.deleteIfExists(part.path)) {
                    removedItems += 1
                    reclaimedBytes = saturatingAdd(reclaimedBytes, attributes.size())
                }
            }

            CacheCleanupResult(removedItems, reclaimedBytes, protectedItems)
        }
    }

    private fun isProtectedPart(path: java.nio.file.Path, protectedResourceIds: Set<String>): Boolean =
        path.toFile().absolutePath in activePaths || cacheResourceId(path.toFile()) in protectedResourceIds

    private fun existingTransferDirectory(cacheDirectory: File): java.nio.file.Path? {
        val cacheRoot = cacheDirectory.canonicalFile.toPath()
        val rootAttributes = try {
            Files.readAttributes(cacheRoot, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        if (!rootAttributes.isDirectory || rootAttributes.isSymbolicLink) {
            throw IOException("Artifact cache root is unavailable")
        }

        val directory = cacheRoot.resolve(DIRECTORY_NAME)
        val attributes = try {
            Files.readAttributes(directory, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        if (!attributes.isDirectory || attributes.isSymbolicLink) {
            throw IOException("Partial artifact cache directory is unsafe")
        }
        val canonicalDirectory = directory.toFile().canonicalFile.toPath()
        if (!canonicalDirectory.startsWith(cacheRoot)) {
            throw IOException("Partial artifact cache directory escaped its root")
        }
        return canonicalDirectory
    }

    private fun findRegularPartFiles(
        directory: java.nio.file.Path,
        coroutineContext: kotlin.coroutines.CoroutineContext,
    ): List<PartCacheCandidate> {
        val parts = mutableListOf<PartCacheCandidate>()
        Files.newDirectoryStream(directory).use { entries ->
            for (path in entries) {
                coroutineContext.ensureActive()
                if (!path.fileName.toString().endsWith(".part")) continue
                val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                if (attributes.isRegularFile) parts += PartCacheCandidate(path, attributes.size())
            }
        }
        return parts
    }

    private fun saturatingAdd(left: Long, right: Long): Long =
        if (right > Long.MAX_VALUE - left) Long.MAX_VALUE else left + right

    private data class PartCacheCandidate(val path: java.nio.file.Path, val sizeBytes: Long)

    private fun pruneOldVersions(directory: File, familyPrefix: String, currentPart: File) = synchronized(maintenanceLock) {
        directory.listFiles().orEmpty()
            .filter { part ->
                part.name.startsWith(familyPrefix) && part.name.endsWith(".part") &&
                    part.absolutePath != currentPart.absolutePath && part.absolutePath !in activePaths
            }
            .forEach { it.delete() }
    }

    private fun ByteArray.toHex(): String {
        val digits = "0123456789abcdef"
        val chars = CharArray(size * 2)
        forEachIndexed { index, byte ->
            val value = byte.toInt() and 0xff
            chars[index * 2] = digits[value ushr 4]
            chars[index * 2 + 1] = digits[value and 0x0f]
        }
        return String(chars)
    }

    private class ProgressReporter(
        private val callback: (ArtifactTransferProgress) -> Unit,
        private val totalBytes: Long,
    ) {
        private var lastPhase: ArtifactTransferPhase? = null
        private var lastBytes = -1L
        private var lastAtNanos = 0L
        var resumedTransfer: Boolean = false
            private set

        fun markResumed(resumed: Boolean) {
            resumedTransfer = resumed
        }

        fun emit(phase: ArtifactTransferPhase, downloadedBytes: Long, resumed: Boolean, force: Boolean = false) {
            val now = System.nanoTime()
            val elapsed = now - lastAtNanos
            if (!force && phase == lastPhase && elapsed < PROGRESS_INTERVAL_NS && downloadedBytes - lastBytes < PROGRESS_BYTES) {
                return
            }
            lastPhase = phase
            lastBytes = downloadedBytes
            lastAtNanos = now
            runCatching { callback(ArtifactTransferProgress(phase, downloadedBytes, totalBytes, resumed)) }
        }
    }

    private class LowSpeedWindowMonitor(
        private val policy: ArtifactTransferLowSpeedPolicy,
        private val responseReadStartedAtNanos: Long,
    ) {
        private data class Sample(val bucketIndex: Long, val byteCount: Long)

        private val samples = java.util.ArrayDeque<Sample>()
        private var bytesInWindow = 0L
        private val bucketWidthNanos = maxOf(1L, policy.windowNanos / MAX_BUCKETS)

        fun recordAndIsBelowThreshold(byteCount: Int, nowNanos: Long): Boolean {
            if (byteCount <= 0) return false
            val sinceReadStarted = nowNanos - responseReadStartedAtNanos
            if (sinceReadStarted < policy.warmupNanos) return false

            val elapsedInWindow = sinceReadStarted - policy.warmupNanos
            val bucketIndex = elapsedInWindow / bucketWidthNanos
            val lastSample = samples.peekLast()
            if (lastSample?.bucketIndex == bucketIndex) {
                val updated = samples.removeLast().copy(byteCount = lastSample.byteCount + byteCount)
                samples.addLast(updated)
            } else {
                samples.addLast(Sample(bucketIndex, byteCount.toLong()))
            }
            bytesInWindow += byteCount

            val cutoff = elapsedInWindow - policy.windowNanos
            while (samples.peekFirst()?.bucketIndex?.let { firstBucket ->
                    firstBucket * bucketWidthNanos + bucketWidthNanos <= cutoff
                } == true
            ) {
                bytesInWindow -= samples.removeFirst().byteCount
            }
            if (elapsedInWindow < policy.windowNanos) return false

            val averageBytesPerSecond = bytesInWindow.toDouble() * NANOS_PER_SECOND / policy.windowNanos
            return averageBytesPerSecond < policy.minimumAverageBytesPerSecond.toDouble()
        }

        private companion object {
            const val NANOS_PER_SECOND = 1_000_000_000.0
            const val MAX_BUCKETS = 100L
        }
    }

    private class RangeNotSatisfiable(val responseLength: Long?) : IOException("Artifact range was not satisfiable")
}
