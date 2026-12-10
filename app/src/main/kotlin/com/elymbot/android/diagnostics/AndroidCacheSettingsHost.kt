package com.elymbot.android.diagnostics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Invokes owner registration before entering the coordinator, then delegates inspection and cleanup. */
internal class AndroidCacheSettingsHost(
    private val cleanupCoordinator: CacheCleanupCoordinator,
    private val ensureOwnersRegistered: suspend () -> Unit,
) {
    suspend fun inspect(): List<CacheOwnerInspectionResult> = withContext(Dispatchers.IO) {
        ensureOwnersRegistered()
        cleanupCoordinator.inspectAll()
    }

    suspend fun clean(): List<CacheOwnerCleanupResult> = withContext(Dispatchers.IO) {
        ensureOwnersRegistered()
        cleanupCoordinator.cleanAll()
    }
}
