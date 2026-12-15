package com.elymbot.android.diagnostics

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class DiagnosticSeverity {
    INFO,
    WARNING,
    ERROR,
}

internal enum class DiagnosticComponent {
    APP,
    PLATFORM,
    CONTAINER,
    NOTIFICATION,
    STORAGE,
    EXPORT,
    CACHE,
}

/** Event names are intentionally closed so logs cannot accept message text, credentials, or paths. */
internal enum class DiagnosticEventCode {
    APP_STARTED,
    PLATFORM_STARTED,
    PLATFORM_STOPPED,
    PLATFORM_START_FAILED,
    PLATFORM_RECONNECT_FAILED,
    GUEST_EXITED,
    GUEST_START_FAILED,
    FOREGROUND_SERVICE_START_REJECTED,
    NOTIFICATION_PERMISSION_DENIED,
    STORAGE_FAILURE,
    DIAGNOSTIC_EXPORT_CREATED,
    DIAGNOSTIC_EXPORT_FAILED,
    CACHE_CLEANUP_COMPLETED,
    CACHE_CLEANUP_FAILED,
    PROCESS_CRASH_RECORDED,
}

internal data class RuntimeDiagnosticRecord(
    val timestampEpochMillis: Long,
    val severity: DiagnosticSeverity,
    val component: DiagnosticComponent,
    val event: DiagnosticEventCode,
) {
    internal fun encode(): String = listOf(
        VERSION,
        timestampEpochMillis.toString(),
        severity.name,
        component.name,
        event.name,
    ).joinToString("|")

    internal companion object {
        private const val VERSION = "1"

        fun decode(line: String): RuntimeDiagnosticRecord? {
            val fields = line.split('|')
            if (fields.size != 5 || fields[0] != VERSION) return null
            val timestamp = fields[1].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val severity = runCatching { DiagnosticSeverity.valueOf(fields[2]) }.getOrNull() ?: return null
            val component = runCatching { DiagnosticComponent.valueOf(fields[3]) }.getOrNull() ?: return null
            val event = runCatching { DiagnosticEventCode.valueOf(fields[4]) }.getOrNull() ?: return null
            return RuntimeDiagnosticRecord(timestamp, severity, component, event)
        }
    }
}

/** A small rotating log whose API accepts only fixed codes and timestamps. */
internal class RuntimeDiagnosticLogStore(
    private val directory: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxFileBytes: Int = DEFAULT_MAX_FILE_BYTES,
) : CacheCleanupOwner {
    override val cleanupOwnerId: String = OWNER_ID

    private val lock = ReentrantLock()
    private val currentFile: File get() = File(directory, CURRENT_FILE_NAME)
    private val previousFile: File get() = File(directory, PREVIOUS_FILE_NAME)

    init {
        require(maxFileBytes >= MIN_MAX_FILE_BYTES)
    }

    fun record(
        severity: DiagnosticSeverity,
        component: DiagnosticComponent,
        event: DiagnosticEventCode,
    ): RuntimeDiagnosticRecord = lock.withLock {
        appendLocked(severity, component, event)
    }

    /** Never wait for another producer while the process is crashing. */
    fun tryRecordProcessCrash() {
        if (!lock.tryLock()) return
        try {
            appendLocked(DiagnosticSeverity.ERROR, DiagnosticComponent.APP, DiagnosticEventCode.PROCESS_CRASH_RECORDED)
        } finally {
            lock.unlock()
        }
    }

    private fun appendLocked(
        severity: DiagnosticSeverity,
        component: DiagnosticComponent,
        event: DiagnosticEventCode,
    ): RuntimeDiagnosticRecord {
        val record = RuntimeDiagnosticRecord(clock().coerceAtLeast(0), severity, component, event)
        val bytes = (record.encode() + "\n").toByteArray(Charsets.UTF_8)
        require(bytes.size <= maxFileBytes) { "Diagnostic record exceeds the configured limit" }
        ensureDirectory()
        if (currentFile.exists() && currentFile.length() + bytes.size > maxFileBytes) rotate()
        currentFile.appendBytes(bytes)
        return record
    }

    fun readRecent(limit: Int = MAX_RECORDS): List<RuntimeDiagnosticRecord> = lock.withLock {
        require(limit in 0..MAX_RECORDS)
        if (limit == 0) return@withLock emptyList()
        sequenceOf(previousFile, currentFile)
            .filter(File::isFile)
            .flatMap { file ->
                runCatching { file.readLines(Charsets.UTF_8).asSequence() }.getOrElse { emptySequence() }
            }
            .mapNotNull(RuntimeDiagnosticRecord::decode)
            .toList()
            .takeLast(limit)
    }

    override suspend fun inspect(protectedResourceIds: Set<String>): CacheOwnerUsage =
        withContext(Dispatchers.IO) {
            lock.withLock { inventory(protectedResourceIds).usage }
        }

    override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult = withContext(Dispatchers.IO) {
        lock.withLock {
            val inventory = inventory(protectedResourceIds)
            if (READ_RESOURCE_ID in protectedResourceIds) {
                return@withLock CacheCleanupResult(protectedItems = inventory.usage.protectedItems)
            }

            val rotatedFile = previousFile.takeIf { inventory.rotatedFileReclaimable && it.isFile }
            val reclaimedBytes = rotatedFile?.length() ?: 0L
            val removedItems = if (rotatedFile?.delete() == true) 1 else 0
            CacheCleanupResult(
                removedItems = removedItems,
                reclaimedBytes = if (removedItems > 0) reclaimedBytes else 0L,
                protectedItems = inventory.usage.protectedItems,
            )
        }
    }

    private fun inventory(protectedResourceIds: Set<String>): RuntimeLogInventory {
        val current = currentFile.takeIf(File::isFile)
        val rotated = previousFile.takeIf(File::isFile)
        val readLeaseActive = READ_RESOURCE_ID in protectedResourceIds
        val crashRecordInRotatedLog = rotated?.let {
            runCatching { containsCrashRecord(it) }.getOrDefault(true)
        } == true
        val rotatedIsProtected = readLeaseActive || crashRecordInRotatedLog
        val protectedFiles = listOfNotNull(current, rotated.takeIf { rotatedIsProtected })
        val reclaimable = rotated.takeUnless { rotatedIsProtected }
        return RuntimeLogInventory(
            usage = CacheOwnerUsage(
                reclaimableItems = if (reclaimable == null) 0 else 1,
                reclaimableBytes = reclaimable?.length() ?: 0L,
                protectedItems = protectedFiles.size,
                protectedBytes = protectedFiles.sumOf { it.length() },
            ),
            rotatedFileReclaimable = reclaimable != null,
        )
    }

    private fun containsCrashRecord(file: File): Boolean = file.useLines(Charsets.UTF_8) { lines ->
        lines.any { line -> RuntimeDiagnosticRecord.decode(line)?.event == DiagnosticEventCode.PROCESS_CRASH_RECORDED }
    }

    private data class RuntimeLogInventory(
        val usage: CacheOwnerUsage,
        val rotatedFileReclaimable: Boolean,
    )

    private fun ensureDirectory() {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Unable to create the diagnostic log directory")
        }
    }

    private fun rotate() {
        if (previousFile.exists() && !previousFile.delete()) {
            throw IOException("Unable to rotate the previous diagnostic log")
        }
        if (currentFile.exists() && !currentFile.renameTo(previousFile)) {
            throw IOException("Unable to rotate the diagnostic log")
        }
    }

    internal companion object {
        const val OWNER_ID = "runtime_events"
        const val READ_RESOURCE_ID = "runtime_events_read"
        const val DEFAULT_MAX_FILE_BYTES = 256 * 1024
        const val MAX_RECORDS = 512
        private const val MIN_MAX_FILE_BYTES = 128
        private const val CURRENT_FILE_NAME = "app-runtime.log"
        private const val PREVIOUS_FILE_NAME = "app-runtime.log.1"
    }
}

/** Shares one append lock and rotation boundary between runtime producers and export. */
internal object RuntimeDiagnosticLogStores {
    private val stores = ConcurrentHashMap<String, RuntimeDiagnosticLogStore>()

    fun forCacheDirectory(cacheDirectory: File): RuntimeDiagnosticLogStore {
        val directory = File(cacheDirectory, "diagnostics/events").absoluteFile
        return stores.computeIfAbsent(directory.path) { RuntimeDiagnosticLogStore(directory) }
    }
}

/** Records only a fixed event and always lets the previous handler process the crash. */
internal class ProcessCrashDiagnosticHandler(
    private val log: RuntimeDiagnosticLogStore,
    private val previous: Thread.UncaughtExceptionHandler,
) : Thread.UncaughtExceptionHandler {
    private val recorded = AtomicBoolean(false)
    private val handling = ThreadLocal<Boolean>()

    override fun uncaughtException(thread: Thread, error: Throwable) {
        if (handling.get() == true) return
        try {
            handling.set(true)
            if (recorded.compareAndSet(false, true)) {
                try {
                    log.tryRecordProcessCrash()
                } catch (_: Throwable) {
                    // Crash reporting must never prevent the platform handler from running.
                }
            }
        } finally {
            try {
                previous.uncaughtException(thread, error)
            } finally {
                handling.remove()
            }
        }
    }

    companion object {
        private val installer = ProcessCrashDiagnosticInstaller()

        fun install(log: RuntimeDiagnosticLogStore) {
            installer.install(log)
        }
    }
}

/** Remembers installation even if another library later wraps the default handler. */
internal class ProcessCrashDiagnosticInstaller(
    private val getHandler: () -> Thread.UncaughtExceptionHandler? = Thread::getDefaultUncaughtExceptionHandler,
    private val setHandler: (Thread.UncaughtExceptionHandler) -> Unit = Thread::setDefaultUncaughtExceptionHandler,
) {
    private var installed = false

    @Synchronized
    fun install(log: RuntimeDiagnosticLogStore) {
        if (installed) return
        val previous = getHandler() ?: return
        if (previous !is ProcessCrashDiagnosticHandler) {
            setHandler(ProcessCrashDiagnosticHandler(log, previous))
        }
        installed = true
    }
}
