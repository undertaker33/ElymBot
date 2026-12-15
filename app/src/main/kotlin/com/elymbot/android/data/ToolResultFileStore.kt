package com.elymbot.android.data

import com.elymbot.android.diagnostics.CacheCleanupCoordinator
import com.elymbot.android.diagnostics.CacheCleanupResult
import com.elymbot.android.diagnostics.CacheOwnerUsage
import com.elymbot.core.contract.ToolResultPage
import com.elymbot.core.contract.ToolResultPolicy
import com.elymbot.core.contract.ToolResultReference
import com.elymbot.core.contract.ToolResultReferences
import com.elymbot.core.contract.ToolResultStore
import com.elymbot.core.contract.ToolResultStoreErrorCode
import com.elymbot.core.contract.ToolResultStoreException
import com.elymbot.core.tool.ToolResultUtf8
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/** App-private, session-scoped storage for complete tool results. */
internal class ToolResultFileStore(
    rootDirectory: File,
    private val sessionExists: suspend (String) -> Boolean,
    private val policy: ToolResultPolicy = ToolResultPolicy(),
    private val sessionSuspended: suspend (String) -> Boolean = { false },
    trustedDataDirectory: File? = null,
) : ToolResultStore {
    private val rootPath = rootDirectory.absoluteFile.toPath().normalize()
    private val dataDirectoryPath = trustedDataDirectory?.absoluteFile?.toPath()?.normalize()
    private val operationMutex = Mutex()
    private val cacheRegistrationMutex = Mutex()
    private val cacheCleanupOwner = ToolResultFileCacheCleanupOwner(this)
    private val activeSessionProtections = mutableMapOf<String, Int>()
    private val activeSessionStartedAtMillis = mutableMapOf<String, Long>()
    private val pendingQuotaReclamations = ConcurrentHashMap<String, QuotaReclamationRequest>()
    private val activeReadLock = Any()
    private val activeReadReferences = mutableMapOf<String, Int>()
    private val pendingRollbackSessions = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var cacheCleanupCoordinator: CacheCleanupCoordinator? = null

    init {
        require(rootPath != rootPath.root) { "Tool result root must not be a filesystem root." }
    }

    override suspend fun persist(sessionId: String, content: String): ToolResultReference =
        persistResult(sessionId, null, content)

    override suspend fun persist(sessionId: String, turnSequence: Long, content: String): ToolResultReference {
        require(turnSequence > 0)
        return persistResult(sessionId, turnSequence, content)
    }

    private suspend fun persistResult(sessionId: String, turnSequence: Long?, content: String): ToolResultReference = operationMutex.withLock {
        val pendingPath = java.util.concurrent.atomic.AtomicReference<Path?>(null)
        try {
            validateSessionId(sessionId)
            if (!sessionExists(sessionId)) throw storeError(ToolResultStoreErrorCode.NOT_FOUND)

            val prepared = withContext(Dispatchers.IO) {
                val sizeBytes = ToolResultUtf8.byteLength(content)
                if (sizeBytes > policy.singleResultHardCapBytes) {
                    throw storeError(ToolResultStoreErrorCode.RESULT_TOO_LARGE)
                }
                val bytes = ToolResultUtf8.encode(content)
                if (bytes.size.toLong() != sizeBytes) {
                    throw storeError(ToolResultStoreErrorCode.INVALID_CONTENT)
                }
                PreparedResult(bytes, sha256(bytes), sizeBytes)
            }

            val reference = withContext(Dispatchers.IO) {
                val resultsPath = sessionResultsPath(sessionId)
                ensureDirectoryPath(resultsPath)
                val usedBytes = measureSessionUsage(sessionId, resultsPath)
                if (usedBytes > policy.sessionQuotaBytes ||
                    prepared.sizeBytes > policy.sessionQuotaBytes - usedBytes
                ) {
                    if (prepared.sizeBytes <= policy.sessionQuotaBytes) {
                        val quotaReclamationCutoff = activeSessionStartedAtMillis[sessionId]
                            ?: System.currentTimeMillis()
                        val request = rememberQuotaReclamation(
                            sessionId = sessionId,
                            requiredBytes = prepared.sizeBytes,
                            olderThanMillis = quotaReclamationCutoff,
                        )
                        if ((activeSessionProtections[sessionId] ?: 0) == 0 &&
                            reclaimSessionQuota(sessionId, request)
                        ) {
                            pendingQuotaReclamations.remove(sessionId)
                        }
                        val reclaimedUsage = measureSessionUsage(sessionId, resultsPath)
                        if (reclaimedUsage <= policy.sessionQuotaBytes &&
                            prepared.sizeBytes <= policy.sessionQuotaBytes - reclaimedUsage
                        ) {
                            pendingQuotaReclamations.remove(sessionId)
                        } else {
                            throw storeError(ToolResultStoreErrorCode.SESSION_QUOTA_EXCEEDED)
                        }
                    } else {
                        throw storeError(ToolResultStoreErrorCode.SESSION_QUOTA_EXCEEDED)
                    }
                }

                val ref = newReference(resultsPath)
                val temporaryDirectory = resultsPath.resolve("$TEMP_PREFIX$ref")
                assertSafePath(temporaryDirectory)
                Files.createDirectory(temporaryDirectory)
                pendingPath.set(temporaryDirectory)
                assertSafePath(temporaryDirectory)
                writeDurable(temporaryDirectory.resolve(CONTENT_FILE), prepared.bytes)
                val metadata = metadataJson(sessionId, ref, prepared.sizeBytes, prepared.sha256, turnSequence)
                writeDurable(temporaryDirectory.resolve(METADATA_FILE), metadata.toByteArray(StandardCharsets.UTF_8))

                val publishedDirectory = resultsPath.resolve(ref)
                assertSafePath(publishedDirectory)
                if (Files.exists(publishedDirectory, LinkOption.NOFOLLOW_LINKS)) {
                    throw IOException("Generated tool result reference already exists.")
                }
                Files.move(temporaryDirectory, publishedDirectory, StandardCopyOption.ATOMIC_MOVE)
                pendingPath.set(publishedDirectory)
                ToolResultReference(ref, sessionId, prepared.sizeBytes, prepared.sha256)
            }
            currentCoroutineContext().ensureActive()
            pendingPath.set(null)
            reference
        } catch (failure: Throwable) {
            cleanupPendingPath(pendingPath, failure)
            throwAsStoreFailure(failure)
        }
    }

    override suspend fun readPage(
        sessionId: String,
        ref: String,
        offset: Long,
        limitBytes: Int,
    ): ToolResultPage {
        val resourceId = ToolResultFileCacheCleanupOwner.resourceId(sessionId, ref)
        acquireReadReference(resourceId)
        try {
            val coordinator = cacheCleanupCoordinator
            return if (coordinator == null) {
                readPageUnderStoreLock(sessionId, ref, offset, limitBytes)
            } else {
                coordinator.withLease(cacheCleanupOwner.cleanupOwnerId, resourceId) {
                    readPageUnderStoreLock(sessionId, ref, offset, limitBytes)
                }
            }
        } finally {
            releaseReadReference(resourceId)
            retryPendingRollbackAfterRead(sessionId)
            retryPendingQuotaReclamation(sessionId)
        }
    }

    private suspend fun readPageUnderStoreLock(
        sessionId: String,
        ref: String,
        offset: Long,
        limitBytes: Int,
    ): ToolResultPage = operationMutex.withLock {
        try {
            validateSessionId(sessionId)
            validateReference(ref)
            if (offset < 0 || offset > policy.singleResultHardCapBytes.toLong()) {
                throw storeError(ToolResultStoreErrorCode.INVALID_OFFSET)
            }
            if (limitBytes <= 0 || limitBytes > policy.readPageLimitBytes) {
                throw storeError(ToolResultStoreErrorCode.INVALID_OFFSET)
            }
            if (!sessionExists(sessionId)) throw storeError(ToolResultStoreErrorCode.NOT_FOUND)

            val entry = withContext(Dispatchers.IO) { readEntry(sessionId, ref) }
            if (offset > entry.bytes.size.toLong()) throw storeError(ToolResultStoreErrorCode.INVALID_OFFSET)
            val slice = ToolResultUtf8.slice(entry.bytes, offset, limitBytes)
            withContext(Dispatchers.IO) { touchResultEntry(sessionId, ref) }
            ToolResultPage(
                ref = ref,
                content = slice.content,
                offset = slice.offset,
                nextOffset = slice.nextOffset,
                totalBytes = entry.bytes.size.toLong(),
                sha256 = entry.metadata.sha256,
                eof = slice.eof,
            )
        } catch (failure: Throwable) {
            throwAsStoreFailure(failure)
        }
    }

    /** Registers this store as the sole owner of its result files with the shared cache coordinator. */
    suspend fun registerCacheOwner(coordinator: CacheCleanupCoordinator) = cacheRegistrationMutex.withLock {
        val current = cacheCleanupCoordinator
        if (current === coordinator) return@withLock
        check(current == null) { "Tool result store is already registered with another cache coordinator." }
        coordinator.registerOwner(cacheCleanupOwner)
        cacheCleanupCoordinator = coordinator
    }

    /** Protects all results in a session while its current turn can still reference them. */
    suspend fun acquireSessionProtection(sessionId: String): ToolResultSessionProtectionLease =
        operationMutex.withLock {
            validateSessionId(sessionId)
            if (!sessionExists(sessionId)) throw storeError(ToolResultStoreErrorCode.NOT_FOUND)
            val references = activeSessionProtections[sessionId] ?: 0
            if (references == 0) {
                val startedAt = System.currentTimeMillis()
                activeSessionStartedAtMillis[sessionId] = startedAt
                pendingQuotaReclamations[sessionId]?.let { request ->
                    pendingQuotaReclamations[sessionId] = request.copy(
                        olderThanMillis = maxOf(request.olderThanMillis, startedAt),
                    )
                }
            }
            activeSessionProtections[sessionId] = references + 1
            ToolResultSessionProtectionLease { releaseSessionProtection(sessionId) }
        }

    private suspend fun releaseSessionProtection(sessionId: String) {
        withContext(NonCancellable) {
            operationMutex.withLock {
                val references = activeSessionProtections[sessionId] ?: return@withLock
                if (references == 1) {
                    activeSessionProtections.remove(sessionId)
                    activeSessionStartedAtMillis.remove(sessionId)
                    withContext(Dispatchers.IO) { retryPendingRollbacksSafely(sessionId) }
                    val request = pendingQuotaReclamations[sessionId]
                    if (request != null) {
                        try {
                            val reclaimed = withContext(Dispatchers.IO) {
                                reclaimSessionQuota(sessionId, request)
                            }
                            if (reclaimed) pendingQuotaReclamations.remove(sessionId)
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (_: Exception) {
                            // Keep the request for the next safe cleanup opportunity.
                        }
                    }
                } else {
                    activeSessionProtections[sessionId] = references - 1
                }
            }
        }
    }

    /** Marks only results owned by truncated turns and absent from the retained history. */
    internal suspend fun reclaimAfterRestore(
        sessionId: String,
        boundaryTurnSequence: Long,
        retainedReferences: Set<String>,
    ) = operationMutex.withLock {
        validateSessionId(sessionId)
        require(boundaryTurnSequence >= 0)
        withContext(Dispatchers.IO) {
            val candidates = findSessionQuotaCandidates(sessionId, sessionResultsPath(sessionId))
            for (candidate in candidates) {
                val metadata = candidate.metadata ?: continue
                val sequence = metadata.turnSequence ?: continue
                if (sequence <= boundaryTurnSequence || candidate.ref in retainedReferences) continue
                if (!metadata.rollbackPending) {
                    writePendingRollbackMetadata(candidate.path, metadata)
                }
                pendingRollbackSessions.add(sessionId)
            }
            retryPendingRollbacksSafely(sessionId)
        }
    }

    /** Recovers pending markers after process restart without reapplying an old boundary. */
    internal suspend fun reclaimPendingRollbacks() = operationMutex.withLock {
        withContext(Dispatchers.IO) {
            val coroutineContext = currentCoroutineContext()
            findCacheCleanupCandidates().asSequence().filterNot { it.temporary }
                .filter { candidate ->
                    coroutineContext.ensureActive()
                    try {
                        readResultMetadata(candidate.sessionId, candidate.ref).rollbackPending
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: ToolResultStoreException) {
                        if (failure.code != ToolResultStoreErrorCode.INTEGRITY_FAILURE &&
                            failure.code != ToolResultStoreErrorCode.NOT_FOUND
                        ) throw failure
                        false
                    }
                }.map { it.sessionId }.distinct().forEach { sessionId ->
                    pendingRollbackSessions.add(sessionId)
                    retryPendingRollbacksSafely(sessionId)
                }
        }
    }

    private fun writePendingRollbackMetadata(path: Path, metadata: ResultMetadata) {
        val temporary = path.parent.resolve("$TEMP_PREFIX${UUID.randomUUID().toString().replace("-", "")}")
        assertSafePath(temporary)
        Files.createDirectory(temporary)
        try {
            val file = temporary.resolve(METADATA_FILE)
            val json = metadataJson(
                metadata.sessionId, metadata.ref, metadata.sizeBytes, metadata.sha256,
                metadata.turnSequence, rollbackPending = true,
            )
            writeDurable(file, json.toByteArray(StandardCharsets.UTF_8))
            Files.move(file, path.resolve(METADATA_FILE), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            deleteTreeNoFollow(temporary)
        }
    }

    /** Called with the store gate held. Failed or protected entries remain marked on disk. */
    private suspend fun retryPendingRollbacksSafely(sessionId: String) {
        if (sessionId !in pendingRollbackSessions) return
        try {
            if (isSessionProtected(sessionId)) return
            val candidates = findSessionQuotaCandidates(sessionId, sessionResultsPath(sessionId))
            var remaining = false
            for (candidate in candidates) {
                if (candidate.metadata?.rollbackPending != true) continue
                if (deleteIfNotReading(sessionId, candidate.ref, candidate.path) == null) remaining = true
            }
            if (!remaining) pendingRollbackSessions.remove(sessionId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The durable marker allows another cleanup opportunity to retry.
        }
    }

    /** Runs under the same gate as publish, read, session protection and session deletion. */
    internal suspend fun cleanCache(protectedResourceIds: Set<String>): CacheCleanupResult = operationMutex.withLock {
        val candidates = withContext(Dispatchers.IO) { findCacheCleanupCandidates() }
        val sessionProtections = mutableMapOf<String, Boolean>()
        var removedItems = 0
        var reclaimedBytes = 0L
        var protectedItems = 0
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            if (isProtectedCleanupCandidate(candidate, protectedResourceIds, sessionProtections)) {
                protectedItems += 1
                continue
            }
            val deletedBytes = withContext(Dispatchers.IO) { deleteIfNotReading(candidate.sessionId, candidate.ref, candidate.path, candidate.temporary) }
            if (deletedBytes != null) {
                removedItems += 1
                reclaimedBytes = saturatingAdd(reclaimedBytes, deletedBytes)
            }
        }
        CacheCleanupResult(
            removedItems = removedItems,
            reclaimedBytes = reclaimedBytes,
            protectedItems = protectedItems,
        )
    }

    /** Inspects the same candidates and protections as cleanup without changing the filesystem. */
    internal suspend fun inspectCache(protectedResourceIds: Set<String>): CacheOwnerUsage = operationMutex.withLock {
        val candidates = withContext(Dispatchers.IO) { findCacheCleanupCandidates() }
        val sessionProtections = mutableMapOf<String, Boolean>()
        val coroutineContext = currentCoroutineContext()
        var reclaimableItems = 0
        var reclaimableBytes = 0L
        var protectedItems = 0
        var protectedBytes = 0L

        for (candidate in candidates) {
            coroutineContext.ensureActive()
            val protected = isProtectedCleanupCandidate(candidate, protectedResourceIds, sessionProtections)
            val bytes = withContext(Dispatchers.IO) { measureCacheCandidate(candidate.path, coroutineContext) }
                ?: continue
            if (protected) {
                protectedItems += 1
                protectedBytes = saturatingAdd(protectedBytes, bytes)
            } else {
                reclaimableItems += 1
                reclaimableBytes = saturatingAdd(reclaimableBytes, bytes)
            }
        }

        CacheOwnerUsage(
            reclaimableItems = reclaimableItems,
            reclaimableBytes = reclaimableBytes,
            protectedItems = protectedItems,
            protectedBytes = protectedBytes,
        )
    }

    private suspend fun isProtectedCleanupCandidate(
        candidate: CacheCleanupCandidate,
        protectedResourceIds: Set<String>,
        sessionProtections: MutableMap<String, Boolean>,
    ): Boolean {
        if (candidate.temporary) return false
        val resourceId = ToolResultFileCacheCleanupOwner.resourceId(candidate.sessionId, candidate.ref)
        return resourceId in protectedResourceIds || isReadReferenceActive(resourceId) ||
            sessionProtections.getOrPut(candidate.sessionId) { isSessionProtected(candidate.sessionId) }
    }

    private suspend fun isSessionProtected(sessionId: String): Boolean {
        if ((activeSessionProtections[sessionId] ?: 0) > 0) return true
        return try {
            sessionSuspended(sessionId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            true
        }
    }

    private fun deleteIfNotReading(sessionId: String, ref: String, path: Path, temporary: Boolean = false): Long? {
        if (temporary) return deleteCacheCandidate(path)
        val resourceId = ToolResultFileCacheCleanupOwner.resourceId(sessionId, ref)
        var detached: Path? = null
        synchronized(activeReadLock) {
            if ((activeReadReferences[resourceId] ?: 0) > 0) return null
            val retire = {
                assertSafePath(path)
                val target = path.parent.resolve("$TEMP_PREFIX${UUID.randomUUID().toString().replace("-", "")}")
                assertSafePath(target)
                Files.move(path, target, StandardCopyOption.ATOMIC_MOVE)
                detached = target
            }
            val coordinator = cacheCleanupCoordinator
            if (coordinator == null) retire()
            else if (!coordinator.retireIfUnleased(cacheCleanupOwner.cleanupOwnerId, resourceId, retire)) return null
        }
        // Detachment is atomic. A failed recursive deletion leaves only a temporary tree.
        val target = detached ?: return null
        return try {
            deleteCacheCandidate(target)
        } catch (_: IOException) {
            0L
        }
    }

    /** Runs a session-delete transaction and removes its result trees before releasing the store gate. */
    suspend fun <T> withDeletedSessions(delete: suspend () -> Pair<T, Collection<String>>): T =
        operationMutex.withLock {
            val (value, sessionIds) = delete()
            var cleanupFailure: Throwable? = null
            withContext(NonCancellable) {
                for (sessionId in sessionIds.distinct()) {
                    try {
                        validateSessionId(sessionId)
                        withContext(Dispatchers.IO) { deleteSessionResults(sessionId) }
                        pendingQuotaReclamations.remove(sessionId)
                    } catch (failure: Throwable) {
                        if (failure is CancellationException) throw failure
                        if (cleanupFailure == null) cleanupFailure = failure
                        else cleanupFailure?.addSuppressed(failure)
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            cleanupFailure?.let { failure ->
                if (failure is ToolResultStoreException) throw failure
                throw storeError(ToolResultStoreErrorCode.STORAGE_UNAVAILABLE, failure)
            }
            value
        }

    private suspend fun cleanupPendingPath(
        pendingPath: java.util.concurrent.atomic.AtomicReference<Path?>,
        originalFailure: Throwable,
    ) {
        try {
            withContext(NonCancellable + Dispatchers.IO) {
                pendingPath.getAndSet(null)?.let(::deleteTreeNoFollow)
            }
        } catch (cleanupFailure: Throwable) {
            if (cleanupFailure !== originalFailure) originalFailure.addSuppressed(cleanupFailure)
        }
    }

    private fun sessionResultsPath(sessionId: String): Path =
        rootPath.resolve(sessionId).resolve(RESULTS_DIRECTORY)

    private fun readEntry(sessionId: String, ref: String): StoredResult {
        val resultsPath = sessionResultsPath(sessionId)
        assertSafePath(resultsPath)
        if (!Files.exists(resultsPath, LinkOption.NOFOLLOW_LINKS)) {
            throw storeError(ToolResultStoreErrorCode.NOT_FOUND)
        }
        if (!Files.isDirectory(resultsPath, LinkOption.NOFOLLOW_LINKS)) {
            throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
        }

        val entryDirectory = resultsPath.resolve(ref)
        assertSafePath(entryDirectory)
        if (!Files.exists(entryDirectory, LinkOption.NOFOLLOW_LINKS)) {
            throw storeError(ToolResultStoreErrorCode.NOT_FOUND)
        }
        if (!Files.isDirectory(entryDirectory, LinkOption.NOFOLLOW_LINKS)) {
            throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
        }
        val entryFiles = Files.newDirectoryStream(entryDirectory).use { entries ->
            entries.map { it.fileName.toString() }.toSet()
        }
        if (entryFiles != setOf(CONTENT_FILE, METADATA_FILE)) {
            throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
        }

        val metadata = readResultMetadata(sessionId, ref)

        val bytes = readNoFollow(entryDirectory.resolve(CONTENT_FILE), policy.singleResultHardCapBytes)
        if (bytes.size.toLong() != metadata.sizeBytes || sha256(bytes) != metadata.sha256) {
            throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
        }
        return StoredResult(bytes, metadata)
    }

    private fun readResultMetadata(sessionId: String, ref: String): ResultMetadata {
        val path = sessionResultsPath(sessionId).resolve(ref).resolve(METADATA_FILE)
        val metadataText = decodeMetadata(readNoFollow(path, MAX_METADATA_BYTES))
        val metadata = parseMetadata(metadataText)
            ?: throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
        if (metadata.sessionId != sessionId || metadata.ref != ref ||
            metadata.sizeBytes > policy.singleResultHardCapBytes
        ) {
            throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
        }
        return metadata
    }

    private fun measureSessionUsage(sessionId: String, resultsPath: Path): Long =
        findSessionQuotaCandidates(sessionId, resultsPath)
            .fold(0L) { total, candidate -> saturatingAdd(total, candidate.sizeBytes) }

    private fun findSessionQuotaCandidates(
        sessionId: String,
        resultsPath: Path,
    ): List<SessionQuotaCandidate> {
        assertSafePath(resultsPath)
        if (!Files.exists(resultsPath, LinkOption.NOFOLLOW_LINKS)) return emptyList()
        if (Files.isSymbolicLink(resultsPath) || !Files.isDirectory(resultsPath, LinkOption.NOFOLLOW_LINKS)) {
            throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
        }
        val candidates = mutableListOf<SessionQuotaCandidate>()
        Files.newDirectoryStream(resultsPath).use { entries ->
            for (entry in entries) {
                val name = entry.fileName.toString()
                if (name.startsWith(TEMP_PREFIX) && TEMP_REFERENCE_PATTERN.matches(name.removePrefix(TEMP_PREFIX))) {
                    try {
                        deleteTreeNoFollow(entry)
                    } catch (_: IOException) {
                        // An interrupted retirement remains outside the live namespace.
                    }
                    continue
                }
                if (!ToolResultReferences.isValid(name) || Files.isSymbolicLink(entry) ||
                    !Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)
                ) continue
                val stored = try {
                    readEntry(sessionId, name)
                } catch (failure: ToolResultStoreException) {
                    if (failure.code != ToolResultStoreErrorCode.INTEGRITY_FAILURE &&
                        failure.code != ToolResultStoreErrorCode.NOT_FOUND
                    ) throw failure
                    null
                }
                candidates += SessionQuotaCandidate(
                    ref = name,
                    path = entry,
                    sizeBytes = stored?.bytes?.size?.toLong() ?: measureIncompleteResult(entry),
                    lastAccessMillis = Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toMillis(),
                    metadata = stored?.metadata ?: try {
                        readResultMetadata(sessionId, name)
                    } catch (_: ToolResultStoreException) {
                        null
                    },
                )
            }
        }
        return candidates
    }

    private fun measureIncompleteResult(path: Path): Long {
        assertSafePath(path)
        var size = 0L
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                if (attributes.isRegularFile) size = saturatingAdd(size, attributes.size())
                return FileVisitResult.CONTINUE
            }
        })
        return size
    }

    private fun rememberQuotaReclamation(
        sessionId: String,
        requiredBytes: Long,
        olderThanMillis: Long,
    ): QuotaReclamationRequest {
        val current = pendingQuotaReclamations[sessionId]
        val request = QuotaReclamationRequest(
            requiredBytes = maxOf(requiredBytes, current?.requiredBytes ?: 0L),
            olderThanMillis = maxOf(olderThanMillis, current?.olderThanMillis ?: Long.MIN_VALUE),
        )
        pendingQuotaReclamations[sessionId] = request
        return request
    }

    /** Reclaims only results older than the active turn and skips references with an active read. */
    private suspend fun reclaimSessionQuota(sessionId: String, request: QuotaReclamationRequest): Boolean {
        if (isSessionProtected(sessionId)) return false
        val resultsPath = sessionResultsPath(sessionId)
        val candidates = findSessionQuotaCandidates(sessionId, resultsPath)
            .sortedWith(compareBy<SessionQuotaCandidate> { if (it.metadata?.rollbackPending == true) 0 else 1 }
                .thenBy(SessionQuotaCandidate::lastAccessMillis))
        var usedBytes = candidates.fold(0L) { total, candidate -> saturatingAdd(total, candidate.sizeBytes) }
        val maxUsedBytes = policy.sessionQuotaBytes - request.requiredBytes

        for (candidate in candidates) {
            if (usedBytes <= maxUsedBytes) break
            if (candidate.metadata?.rollbackPending != true && candidate.lastAccessMillis >= request.olderThanMillis) continue
            val deletedBytes = deleteIfNotReading(sessionId, candidate.ref, candidate.path)
            if (deletedBytes != null) usedBytes = (usedBytes - candidate.sizeBytes).coerceAtLeast(0L)
        }
        return usedBytes <= maxUsedBytes
    }

    private fun touchResultEntry(sessionId: String, ref: String) {
        val entryDirectory = sessionResultsPath(sessionId).resolve(ref)
        assertSafePath(entryDirectory)
        if (!Files.isDirectory(entryDirectory, LinkOption.NOFOLLOW_LINKS)) {
            throw storeError(ToolResultStoreErrorCode.NOT_FOUND)
        }
        Files.setLastModifiedTime(entryDirectory, FileTime.fromMillis(System.currentTimeMillis()))
    }

    private fun acquireReadReference(resourceId: String) {
        synchronized(activeReadLock) {
            activeReadReferences[resourceId] = (activeReadReferences[resourceId] ?: 0) + 1
        }
    }

    private fun releaseReadReference(resourceId: String) {
        synchronized(activeReadLock) {
            val references = activeReadReferences[resourceId] ?: return
            if (references == 1) activeReadReferences.remove(resourceId)
            else activeReadReferences[resourceId] = references - 1
        }
    }

    private fun isReadReferenceActive(resourceId: String): Boolean = synchronized(activeReadLock) {
        (activeReadReferences[resourceId] ?: 0) > 0
    }

    private suspend fun retryPendingQuotaReclamation(sessionId: String) {
        if (!pendingQuotaReclamations.containsKey(sessionId)) return
        withContext(NonCancellable + Dispatchers.IO) {
            operationMutex.withLock {
                if ((activeSessionProtections[sessionId] ?: 0) > 0) return@withLock
                val request = pendingQuotaReclamations[sessionId] ?: return@withLock
                try {
                    if (reclaimSessionQuota(sessionId, request)) pendingQuotaReclamations.remove(sessionId)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    // Keep the request for the next safe cleanup opportunity.
                }
            }
        }
    }

    private suspend fun retryPendingRollbackAfterRead(sessionId: String) {
        if (sessionId !in pendingRollbackSessions) return
        withContext(NonCancellable + Dispatchers.IO) {
            operationMutex.withLock { retryPendingRollbacksSafely(sessionId) }
        }
    }

    private fun deleteSessionResults(sessionId: String) {
        assertSafePath(rootPath)
        val sessionDirectory = rootPath.resolve(sessionId)
        assertUnderRoot(sessionDirectory)
        if (Files.isSymbolicLink(sessionDirectory)) {
            Files.deleteIfExists(sessionDirectory)
            return
        }
        val resultsPath = sessionDirectory.resolve(RESULTS_DIRECTORY)
        assertUnderRoot(resultsPath)
        if (Files.isSymbolicLink(resultsPath)) {
            Files.deleteIfExists(resultsPath)
            return
        }
        deleteTreeNoFollow(resultsPath)
    }

    private fun newReference(resultsPath: Path): String {
        repeat(MAX_REFERENCE_ATTEMPTS) {
            val reference = UUID.randomUUID().toString().replace("-", "")
            if (!Files.exists(resultsPath.resolve(reference), LinkOption.NOFOLLOW_LINKS)) return reference
        }
        throw IOException("Unable to allocate a tool result reference.")
    }

    private fun ensureDirectoryPath(path: Path) {
        assertUnderRoot(path)
        assertSafeRootPath()
        if (!Files.exists(rootPath, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(rootPath)
        if (Files.isSymbolicLink(rootPath) || !Files.isDirectory(rootPath, LinkOption.NOFOLLOW_LINKS)) {
            throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
        }
        var current = rootPath
        for (part in rootPath.relativize(path)) {
            current = current.resolve(part)
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    Files.createDirectory(current)
                } catch (_: java.nio.file.FileAlreadyExistsException) {
                    // Re-check the concurrently created path below.
                }
            }
            if (Files.isSymbolicLink(current) || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
            }
        }
    }

    private fun assertSafePath(path: Path) {
        assertUnderRoot(path)
        assertSafeRootPath()
        var current = rootPath
        for (part in rootPath.relativize(path.normalize())) {
            current = current.resolve(part)
            if (Files.isSymbolicLink(current)) throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
        }
    }

    private fun assertSafeRootPath() {
        // Android may expose aliases above its application data directory. Only the
        // platform-supplied data directory is trusted; check each child without following links.
        dataDirectoryPath?.let { dataDirectory ->
            if (rootPath == dataDirectory || !rootPath.startsWith(dataDirectory) || !Files.isDirectory(dataDirectory)) {
                throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
            }
            var current = dataDirectory
            for (part in dataDirectory.relativize(rootPath)) {
                current = current.resolve(part)
                val attributes = try {
                    Files.readAttributes(current, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                } catch (_: java.nio.file.NoSuchFileException) {
                    null
                }
                if (attributes != null && (!attributes.isDirectory || attributes.isSymbolicLink)) {
                    throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
                }
            }
            return
        }
        var current = rootPath.root ?: throw storeError(ToolResultStoreErrorCode.INVALID_REFERENCE)
        for (part in rootPath) {
            current = current.resolve(part)
            if (Files.isSymbolicLink(current)) throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
        }
    }

    private fun assertUnderRoot(path: Path) {
        val normalized = path.toAbsolutePath().normalize()
        if (!normalized.startsWith(rootPath)) throw storeError(ToolResultStoreErrorCode.INVALID_REFERENCE)
    }

    private fun writeDurable(path: Path, bytes: ByteArray) {
        assertSafePath(path)
        FileChannel.open(
            path,
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS,
        ).use { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(true)
        }
    }

    private fun readNoFollow(path: Path, maxBytes: Int): ByteArray {
        assertSafePath(path)
        if (maxBytes < 0 || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
        }
        FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
            val size = channel.size()
            if (size < 0 || size > maxBytes) throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
            val bytes = ByteArray(size.toInt())
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) <= 0) throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
            }
            if (channel.size() != size) throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
            return bytes
        }
    }

    private fun decodeMetadata(bytes: ByteArray): String = try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (failure: Exception) {
        throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE, failure)
    }

    private fun parseMetadata(value: String): ResultMetadata? {
        val match = METADATA_PATTERN.matchEntire(value) ?: return null
        val size = match.groupValues[3].toLongOrNull() ?: return null
        val sequence = match.groupValues[5].takeIf { it.isNotEmpty() }?.let { it.toLongOrNull() ?: return null }
        return ResultMetadata(
            sessionId = match.groupValues[1],
            ref = match.groupValues[2],
            sizeBytes = size,
            sha256 = match.groupValues[4],
            turnSequence = sequence,
            rollbackPending = match.groupValues[6].isNotEmpty(),
        )
    }

    private fun metadataJson(
        sessionId: String,
        ref: String,
        sizeBytes: Long,
        sha256: String,
        turnSequence: Long? = null,
        rollbackPending: Boolean = false,
    ): String = buildString {
        append("""{"session_id":"$sessionId","ref":"$ref","size_bytes":$sizeBytes,"sha256":"$sha256"""")
        if (turnSequence != null) append(",\"turn_sequence\":$turnSequence")
        if (rollbackPending) append(",\"rollback_pending\":true")
        append('}')
    }

    private fun deleteTreeNoFollow(path: Path) {
        assertUnderRoot(path)
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(directory: Path, failure: IOException?): FileVisitResult {
                if (failure != null) throw failure
                Files.deleteIfExists(directory)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun findCacheCleanupCandidates(): List<CacheCleanupCandidate> {
        assertSafeRootPath()
        if (!Files.exists(rootPath, LinkOption.NOFOLLOW_LINKS)) return emptyList()
        if (!Files.isDirectory(rootPath, LinkOption.NOFOLLOW_LINKS)) {
            throw storeError(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
        }

        val candidates = mutableListOf<CacheCleanupCandidate>()
        Files.newDirectoryStream(rootPath).use { sessionDirectories ->
            for (sessionDirectory in sessionDirectories) {
                val sessionId = sessionDirectory.fileName.toString()
                if (!SESSION_ID_PATTERN.matches(sessionId) || Files.isSymbolicLink(sessionDirectory) ||
                    !Files.isDirectory(sessionDirectory, LinkOption.NOFOLLOW_LINKS)
                ) {
                    continue
                }
                val resultsPath = sessionDirectory.resolve(RESULTS_DIRECTORY)
                if (!Files.exists(resultsPath, LinkOption.NOFOLLOW_LINKS) ||
                    Files.isSymbolicLink(resultsPath) || !Files.isDirectory(resultsPath, LinkOption.NOFOLLOW_LINKS)
                ) {
                    continue
                }
                Files.newDirectoryStream(resultsPath).use { resultEntries ->
                    for (entry in resultEntries) {
                        val name = entry.fileName.toString()
                        val temporary = name.startsWith(TEMP_PREFIX) &&
                            TEMP_REFERENCE_PATTERN.matches(name.removePrefix(TEMP_PREFIX))
                        val ref = if (temporary) name.removePrefix(TEMP_PREFIX) else name
                        if ((!temporary && !ToolResultReferences.isValid(ref)) ||
                            Files.isSymbolicLink(entry) || !Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)
                        ) {
                            continue
                        }
                        candidates += CacheCleanupCandidate(sessionId, ref, entry, temporary)
                    }
                }
            }
        }
        return candidates
    }

    private fun deleteCacheCandidate(path: Path): Long? {
        assertSafePath(path)
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
        var reclaimedBytes = 0L
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                val sizeBytes = if (attributes.isRegularFile) attributes.size() else 0L
                if (Files.deleteIfExists(file) && sizeBytes > 0) {
                    reclaimedBytes = saturatingAdd(reclaimedBytes, sizeBytes)
                }
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(directory: Path, failure: IOException?): FileVisitResult {
                if (failure != null) throw failure
                Files.deleteIfExists(directory)
                return FileVisitResult.CONTINUE
            }
        })
        return reclaimedBytes
    }

    private fun measureCacheCandidate(path: Path, coroutineContext: CoroutineContext): Long? {
        assertSafePath(path)
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
        var measuredBytes = 0L
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(directory: Path, attributes: BasicFileAttributes): FileVisitResult {
                coroutineContext.ensureActive()
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                coroutineContext.ensureActive()
                if (attributes.isRegularFile) {
                    measuredBytes = saturatingAdd(measuredBytes, attributes.size())
                }
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(directory: Path, failure: IOException?): FileVisitResult {
                if (failure != null) throw failure
                coroutineContext.ensureActive()
                return FileVisitResult.CONTINUE
            }
        })
        return measuredBytes
    }

    private fun saturatingAdd(left: Long, right: Long): Long =
        if (right > Long.MAX_VALUE - left) Long.MAX_VALUE else left + right

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun validateSessionId(sessionId: String) {
        if (!SESSION_ID_PATTERN.matches(sessionId)) throw storeError(ToolResultStoreErrorCode.INVALID_REFERENCE)
    }

    private fun validateReference(ref: String) {
        if (!ToolResultReferences.isValid(ref)) throw storeError(ToolResultStoreErrorCode.INVALID_REFERENCE)
    }

    private suspend fun throwAsStoreFailure(failure: Throwable): Nothing {
        when (failure) {
            is CancellationException -> throw failure
            is ToolResultStoreException -> throw failure
            is Exception -> throw storeError(ToolResultStoreErrorCode.STORAGE_UNAVAILABLE, failure)
            else -> throw failure
        }
    }

    private fun storeError(code: ToolResultStoreErrorCode, cause: Throwable? = null) =
        ToolResultStoreException(code, cause)

    private data class PreparedResult(
        val bytes: ByteArray,
        val sha256: String,
        val sizeBytes: Long,
    )

    private data class ResultMetadata(
        val sessionId: String,
        val ref: String,
        val sizeBytes: Long,
        val sha256: String,
        val turnSequence: Long?,
        val rollbackPending: Boolean,
    )

    private data class StoredResult(
        val bytes: ByteArray,
        val metadata: ResultMetadata,
    )

    private data class QuotaReclamationRequest(
        val requiredBytes: Long,
        val olderThanMillis: Long,
    )

    private data class SessionQuotaCandidate(
        val ref: String,
        val path: Path,
        val sizeBytes: Long,
        val lastAccessMillis: Long,
        val metadata: ResultMetadata?,
    )

    private data class CacheCleanupCandidate(
        val sessionId: String,
        val ref: String,
        val path: Path,
        val temporary: Boolean,
    )

    companion object {
        private const val RESULTS_DIRECTORY = "tool-results"
        private const val CONTENT_FILE = "content.bin"
        private const val METADATA_FILE = "metadata.json"
        private const val TEMP_PREFIX = ".tmp-"
        private const val MAX_METADATA_BYTES = 512
        private const val MAX_REFERENCE_ATTEMPTS = 8
        private val SESSION_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
        private val TEMP_REFERENCE_PATTERN = Regex(ToolResultReferences.REF_PATTERN)
        private val METADATA_PATTERN = Regex(
            """\{"session_id":"([A-Za-z0-9][A-Za-z0-9._-]{0,127})","ref":"([0-9a-f]{32})","size_bytes":(0|[1-9][0-9]*),"sha256":"([0-9a-f]{64})"(?:,"turn_sequence":([1-9][0-9]*))?(,"rollback_pending":true)?\}""",
        )
    }
}

internal class ToolResultSessionProtectionLease internal constructor(
    private val releaseAction: suspend () -> Unit,
) {
    private val released = AtomicBoolean(false)

    suspend fun release() {
        if (released.compareAndSet(false, true)) releaseAction()
    }
}
