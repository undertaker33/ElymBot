package com.elymbot.android.diagnostics

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Keeps only bounded, redacted guest output in app-private cache files. */
internal class BoundedRedactedContainerLogStore(
    private val directory: File,
    private val maxFileBytes: Int = DEFAULT_MAX_FILE_BYTES,
) : CacheCleanupOwner {
    override val cleanupOwnerId: String = OWNER_ID

    private val lock = Any()
    private var activeProducers = 0
    private val currentFile: File get() = File(directory, CURRENT_FILE_NAME)
    private val previousFile: File get() = File(directory, PREVIOUS_FILE_NAME)

    init {
        require(maxFileBytes >= MIN_MAX_FILE_BYTES)
    }

    fun acquireProducer(): ProducerLease = synchronized(lock) {
        activeProducers += 1
        ProducerLease {
            synchronized(lock) {
                check(activeProducers > 0)
                activeProducers -= 1
            }
        }
    }

    fun appendLine(line: String) = synchronized(lock) {
        val safeLine = DiagnosticTextRedactor.redact(line, MAX_LINE_CHARACTERS)
            .replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
        if (safeLine.isEmpty()) return@synchronized
        val bytes = (safeLine + "\n").toByteArray(Charsets.UTF_8)
        if (bytes.size > maxFileBytes) return@synchronized

        runCatching {
            ensureDirectory()
            if (currentFile.isFile && currentFile.length() + bytes.size > maxFileBytes) rotate()
            currentFile.appendBytes(bytes)
        }
    }

    fun readRecent(): String = synchronized(lock) {
        sequenceOf(previousFile, currentFile)
            .filter(File::isFile)
            .mapNotNull { file -> runCatching { file.readText(Charsets.UTF_8) }.getOrNull() }
            .joinToString(separator = "")
            .lineSequence()
            .toList()
            .takeLast(MAX_TOTAL_LINES)
            .joinToString(separator = "\n") { line ->
                DiagnosticTextRedactor.redact(line, MAX_LINE_CHARACTERS)
            }
            .take(MAX_TOTAL_CHARACTERS)
    }

    override suspend fun inspect(protectedResourceIds: Set<String>): CacheOwnerUsage = synchronized(lock) {
        measureUsage(protectedResourceIds)
    }

    override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult = synchronized(lock) {
        val usage = measureUsage(protectedResourceIds)
        val readLeaseActive = READ_RESOURCE_ID in protectedResourceIds
        val reclaimableFiles = buildList {
            if (activeProducers == 0 && !readLeaseActive) currentFile.takeIf(File::isFile)?.let(::add)
            if (!readLeaseActive) previousFile.takeIf(File::isFile)?.let(::add)
        }

        var removedItems = 0
        var reclaimedBytes = 0L
        reclaimableFiles.forEach { file ->
            val size = file.length()
            if (file.delete()) {
                removedItems += 1
                reclaimedBytes += size
            }
        }
        CacheCleanupResult(removedItems, reclaimedBytes, protectedItems = usage.protectedItems)
    }

    private fun measureUsage(protectedResourceIds: Set<String>): CacheOwnerUsage {
        val current = currentFile.takeIf(File::isFile)
        val previous = previousFile.takeIf(File::isFile)
        val readLeaseActive = READ_RESOURCE_ID in protectedResourceIds
        val reclaimableFiles = buildList {
            if (activeProducers == 0 && !readLeaseActive) current?.let(::add)
            if (!readLeaseActive) previous?.let(::add)
        }
        val protectedFiles = buildList {
            if (activeProducers > 0 || readLeaseActive) current?.let(::add)
            if (readLeaseActive) previous?.let(::add)
        }
        return CacheOwnerUsage(
            reclaimableItems = reclaimableFiles.size,
            reclaimableBytes = reclaimableFiles.sumOf { it.length() },
            protectedItems = protectedFiles.size,
            protectedBytes = protectedFiles.sumOf { it.length() },
        )
    }

    private fun ensureDirectory() {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Unable to create the container log directory")
        }
    }

    private fun rotate() {
        if (previousFile.exists() && !previousFile.delete()) {
            throw IOException("Unable to rotate the previous container log")
        }
        if (currentFile.exists() && !currentFile.renameTo(previousFile)) {
            throw IOException("Unable to rotate the container log")
        }
    }

    internal class ProducerLease internal constructor(private val releaseAction: () -> Unit) : AutoCloseable {
        private val released = AtomicBoolean(false)

        override fun close() {
            if (released.compareAndSet(false, true)) releaseAction()
        }
    }

    internal companion object {
        const val OWNER_ID = "container_logs"
        const val READ_RESOURCE_ID = "container_log_read"
        private const val CURRENT_FILE_NAME = "container-runtime.log"
        private const val PREVIOUS_FILE_NAME = "container-runtime.log.1"
        private const val MAX_LINE_CHARACTERS = 1_000
        private const val MAX_TOTAL_LINES = 4_096
        private const val DEFAULT_MAX_FILE_BYTES = 64 * 1024
        private const val MAX_TOTAL_CHARACTERS = DEFAULT_MAX_FILE_BYTES * 2
        private const val MIN_MAX_FILE_BYTES = 256
    }
}

/** Gives the launcher and export service one lock and cache owner for this App's runtime logs. */
internal object ContainerRuntimeLogStores {
    private val stores = ConcurrentHashMap<String, BoundedRedactedContainerLogStore>()

    fun forCacheDirectory(cacheDirectory: File): BoundedRedactedContainerLogStore {
        val directory = File(cacheDirectory, "diagnostics/container").absoluteFile
        return stores.computeIfAbsent(directory.path) { BoundedRedactedContainerLogStore(directory) }
    }
}
