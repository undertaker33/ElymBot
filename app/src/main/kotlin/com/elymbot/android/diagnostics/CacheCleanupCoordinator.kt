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

    /** Called under the coordinator lock; must not mutate storage. Null means safe measurement is unavailable. */
    suspend fun inspect(protectedResourceIds: Set<String>): CacheOwnerUsage? = null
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

internal data class CacheOwnerUsage(
    val reclaimableItems: Int,
    val reclaimableBytes: Long,
    val protectedItems: Int,
    val protectedBytes: Long,
) {
    init {
        require(reclaimableItems >= 0 && reclaimableBytes >= 0 && protectedItems >= 0 && protectedBytes >= 0)
    }
}

internal data class CacheOwnerInspectionResult(
    val ownerId: String,
    val usage: CacheOwnerUsage?,
    val failed: Boolean,
)

/** Serializes resource pinning with cleanup so a cleaner cannot remove a resource as it is opened. */
internal class CacheCleanupCoordinator {
    private val mutex = Mutex()
    private val owners = linkedMapOf<String, CacheCleanupOwner>()
    private val resourceLock = Any()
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
        synchronized(resourceLock) { activeResources[key] = (activeResources[key] ?: 0) + 1 }
        CacheResourceLease {
            mutex.withLock {
                synchronized(resourceLock) {
                    val references = activeResources[key] ?: return@synchronized
                    if (references == 1) activeResources.remove(key) else activeResources[key] = references - 1
                }
            }
        }
    }

    /** Atomically retires an unleased resource. The callback must only detach it from live storage. */
    fun retireIfUnleased(ownerId: String, resourceId: String, retire: () -> Unit): Boolean = synchronized(resourceLock) {
        if ((activeResources[ownerId to resourceId] ?: 0) > 0) return@synchronized false
        retire()
        true
    }

    suspend fun <T> withLease(ownerId: String, resourceId: String, block: suspend () -> T): T {
        val lease = acquireLease(ownerId, resourceId)
        try {
            return block()
        } finally {
            lease.release()
        }
    }

    suspend fun inspectAll(): List<CacheOwnerInspectionResult> = mutex.withLock {
        owners.values.map { owner ->
            try {
                CacheOwnerInspectionResult(
                    ownerId = owner.cleanupOwnerId,
                    usage = owner.inspect(protectedResourceIds(owner.cleanupOwnerId)),
                    failed = false,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                CacheOwnerInspectionResult(owner.cleanupOwnerId, usage = null, failed = true)
            }
        }
    }

    suspend fun cleanAll(): List<CacheOwnerCleanupResult> = mutex.withLock {
        owners.values.map { owner ->
            try {
                CacheOwnerCleanupResult(
                    owner.cleanupOwnerId,
                    owner.clean(protectedResourceIds(owner.cleanupOwnerId)),
                    failed = false,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                CacheOwnerCleanupResult(owner.cleanupOwnerId, result = null, failed = true)
            }
        }
    }

    private fun protectedResourceIds(ownerId: String): Set<String> = synchronized(resourceLock) {
        activeResources.keys.asSequence()
            .filter { (id, _) -> id == ownerId }
            .map { (_, resourceId) -> resourceId }
            .toSet()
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
