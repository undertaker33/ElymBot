package com.elymbot.android.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PlatformProcessRestartTest {
    @Test
    fun queuedRestoreRechecksIntentAfterExplicitStop() = runBlocking {
        val lock = Mutex()
        var requested = true
        var starts = 0
        lateinit var restore: Job
        lock.withLock {
            restore = launch(start = CoroutineStart.UNDISPATCHED) {
                lock.withPlatformStart(restoring = true, isRunRequested = { requested }) {
                    starts++
                    true
                }
            }
            requested = false
            assertFalse(restore.isCompleted)
        }
        restore.join()
        assertEquals(0, starts)
        assertTrue(lock.withPlatformStart(restoring = false, isRunRequested = { requested }) {
            starts++
            true
        })
        assertEquals(1, starts)
    }

    @Test
    fun userExitClearsOnlyTheCurrentProcessRunIntent() {
        val requested = PlatformProcessExit(150L, PlatformExitReason.USER_REQUESTED)
        val system = PlatformProcessExit(180L, PlatformExitReason.OTHER)
        assertTrue(shouldClearPlatformRunIntent(100L, listOf(requested, system), 50L, 35))
        assertTrue(shouldClearPlatformRunIntent(100L, listOf(system, requested), 50L, 35))
        assertFalse(shouldClearPlatformRunIntent(null, listOf(requested), 50L, 35))
        assertFalse(shouldClearPlatformRunIntent(160L, listOf(requested, system), 50L, 35))
        assertTrue(shouldClearPlatformRunIntent(100L, null, 50L, 35))
        assertTrue(shouldClearPlatformRunIntent(100L, listOf(requested.copy(timestamp = 90L)), 50L, 35))
    }

    @Test
    fun packageUpdateReportedAsUserRequestedDoesNotClearRunIntent() {
        val requested = PlatformProcessExit(150_000L, PlatformExitReason.USER_REQUESTED)
        assertFalse(shouldClearPlatformRunIntent(100L, listOf(requested), 150_010L, 33))
        assertTrue(shouldClearPlatformRunIntent(100L, listOf(requested), 150_010L, 34))
        assertTrue(shouldClearPlatformRunIntent(100L, listOf(requested.copy(reason = PlatformExitReason.USER_STOPPED)), 150_010L, 33))
        assertTrue(shouldClearPlatformRunIntent(100L, listOf(requested), 149_990L, 33))
        assertTrue(shouldClearPlatformRunIntent(100L, listOf(requested), 250_000L, 33))
    }

    @Test
    fun restoreUsesExplicitRunIntentRegardlessOfBatchSelection() {
        val preferences = mapOf(
            "stopped:qq" to false,
            "stopped:other" to true,
            "stopped:" to false,
            "selected:other" to true,
            "process-start" to 100L,
        )
        assertEquals(listOf("qq"), platformIdsToRestore(preferences))
        assertEquals(emptyList<String>(), platformIdsToRestore(preferences + ("stopped:qq" to true)))
    }
}
