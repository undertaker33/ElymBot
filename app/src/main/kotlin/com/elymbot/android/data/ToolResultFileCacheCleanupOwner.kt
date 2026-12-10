package com.elymbot.android.data

import com.elymbot.android.diagnostics.CacheCleanupOwner
import com.elymbot.android.diagnostics.CacheCleanupResult
import com.elymbot.android.diagnostics.CacheOwnerUsage
import com.elymbot.core.contract.ToolResultReferences
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** Cleanup/reporting adapter for the files owned by one [ToolResultFileStore]. */
internal class ToolResultFileCacheCleanupOwner(
    private val store: ToolResultFileStore,
) : CacheCleanupOwner {
    override val cleanupOwnerId: String = OWNER_ID

    override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult =
        store.cleanCache(protectedResourceIds)

    override suspend fun inspect(protectedResourceIds: Set<String>): CacheOwnerUsage =
        store.inspectCache(protectedResourceIds)

    companion object {
        internal const val OWNER_ID = "tool-results"
        private val SESSION_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")

        /** Opaque, stable coordinator key; no file path or raw session identity is exposed. */
        fun resourceId(sessionId: String, ref: String): String {
            if (sessionId.length > 128 || ref.length != 32 ||
                !SESSION_ID_PATTERN.matches(sessionId) || !ToolResultReferences.isValid(ref)
            ) {
                return "tr-invalid"
            }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("$sessionId\u0000$ref".toByteArray(StandardCharsets.UTF_8))
                .take(24)
                .joinToString("") { "%02x".format(it) }
            return "tr-$digest"
        }
    }
}
