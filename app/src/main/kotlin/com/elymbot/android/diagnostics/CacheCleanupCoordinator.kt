package com.elymbot.android.diagnostics

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal interface CacheCleanupOwner {
    val cleanupOwnerId: String

    /** Called under the coordinator lock; owners must skip every resource whose ID is protected. */
    suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult
}

internal data class CacheCleanupResult(
    val removedItems: Int = 0,
    val reclaimedBytes: Long = 0,
    val protectedItems: Int = 0,
) {
    init {
        require(removedItems >= 0 && reclaimedBytes >= 0 && protectedItems >= 0)
    }
}

internal data class CacheOwnerCleanupResult(
    val ownerId: String,
    val result: CacheCleanupResult?,
    val failed: Boolean,
)

/** Serializes resource pinning with cleanup so a cleaner cannot remove a resource as it is opened. */
internal class CacheCleanupCoordinator {
    private val mutex = Mutex()
    private val owners = linkedMapOf<String, CacheCleanupOwner>()
    private val activeResources = linkedMapOf<Pair<String, String>, Int>()

    suspend fun registerOwner(owner: CacheCleanupOwner) = mutex.withLock {
        require(SAFE_ID.matches(owner.cleanupOwnerId))
        require(owner.cleanupOwnerId !in owners) { "Cache cleanup owner is already registered" }
        owners[owner.cleanupOwnerId] = owner
    }

    suspend fun acquireLease(ownerId: String, resourceId: String): CacheResourceLease = mutex.withLock {
        require(ownerId in owners) { "Cache cleanup owner is not registered" }
        require(SAFE_ID.matches(resourceId))
        val key = ownerId to resourceId
        activeResources[key] = (activeResources[key] ?: 0) + 1
        CacheResourceLease {
            mutex.withLock {
                val references = activeResources[key] ?: return@withLock
                if (references == 1) activeResources.remove(key) else activeResources[key] = references - 1
            }
        }
    }

    suspend fun <T> withLease(ownerId: String, resourceId: String, block: suspend () -> T): T {
        val lease = acquireLease(ownerId, resourceId)
        try {
            return block()
        } finally {
            lease.release()
        }
    }

    suspend fun cleanAll(): List<CacheOwnerCleanupResult> = mutex.withLock {
        owners.values.map { owner ->
            val protected = activeResources.keys
                .asSequence()
                .filter { (id, _) -> id == owner.cleanupOwnerId }
                .map { (_, resourceId) -> resourceId }
                .toSet()
            try {
                CacheOwnerCleanupResult(owner.cleanupOwnerId, owner.clean(protected), failed = false)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                CacheOwnerCleanupResult(owner.cleanupOwnerId, result = null, failed = true)
            }
        }
    }

    private companion object {
        val SAFE_ID = Regex("[A-Za-z0-9._-]{1,96}")
    }
}

internal class CacheResourceLease internal constructor(
    private val releaseAction: suspend () -> Unit,
) {
    private val released = AtomicBoolean(false)

    suspend fun release() {
        if (released.compareAndSet(false, true)) {
            withContext(NonCancellable) { releaseAction() }
        }
    }
}
