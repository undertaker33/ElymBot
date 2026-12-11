package com.elymbot.android.diagnostics

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidCacheSettingsHostTest {
    @Test
    fun inspectionRegistersOwnersBeforeTakingCoordinatorLockAndNeverCleans() = runBlocking {
        val coordinator = CacheCleanupCoordinator()
        var initializationCalls = 0
        var registrationCalls = 0
        var registered = false
        var cleanCalls = 0
        val owner = object : CacheCleanupOwner {
            override val cleanupOwnerId = "measured_owner"

            override suspend fun inspect(protectedResourceIds: Set<String>) = CacheOwnerUsage(
                reclaimableItems = 2,
                reclaimableBytes = 34,
                protectedItems = 1,
                protectedBytes = 13,
            )

            override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult {
                cleanCalls += 1
                return CacheCleanupResult(removedItems = 2, reclaimedBytes = 34, protectedItems = 1)
            }
        }
        val host = AndroidCacheSettingsHost(coordinator) {
            initializationCalls += 1
            if (!registered) {
                registrationCalls += 1
                coordinator.registerOwner(owner)
                registered = true
            }
        }

        val inspection = withTimeout(2_000) { host.inspect() }

        assertEquals(1, initializationCalls)
        assertEquals(
            CacheOwnerInspectionResult(
                ownerId = "measured_owner",
                usage = CacheOwnerUsage(2, 34, 1, 13),
                failed = false,
            ),
            inspection.single(),
        )
        assertEquals(0, cleanCalls)

        val cleanup = withTimeout(2_000) { host.clean() }

        assertEquals(2, initializationCalls)
        assertEquals(1, registrationCalls)
        assertEquals(1, cleanCalls)
        assertEquals(
            CacheOwnerCleanupResult(
                ownerId = "measured_owner",
                result = CacheCleanupResult(2, 34, 1),
                failed = false,
            ),
            cleanup.single(),
        )
    }

    @Test
    fun unavailableMeasurementsRemainDistinctFromOwnerFailures() = runBlocking {
        val coordinator = CacheCleanupCoordinator()
        coordinator.registerOwner(object : CacheCleanupOwner {
            override val cleanupOwnerId = "unmeasured_owner"

            override suspend fun clean(protectedResourceIds: Set<String>) = CacheCleanupResult()
        })
        coordinator.registerOwner(object : CacheCleanupOwner {
            override val cleanupOwnerId = "failed_owner"

            override suspend fun clean(protectedResourceIds: Set<String>) = CacheCleanupResult()

            override suspend fun inspect(protectedResourceIds: Set<String>): CacheOwnerUsage? {
                throw IllegalStateException("measurement failed")
            }
        })

        val results = coordinator.inspectAll().associateBy(CacheOwnerInspectionResult::ownerId)

        assertEquals(null, results.getValue("unmeasured_owner").usage)
        assertFalse(results.getValue("unmeasured_owner").failed)
        assertEquals(null, results.getValue("failed_owner").usage)
        assertTrue(results.getValue("failed_owner").failed)
    }
}
