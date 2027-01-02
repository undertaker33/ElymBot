package com.elymbot.core.contract

/** Optional read-only capability. Credentials remain inside the plugin. */
interface PluginUsageProvider : PluginHandle {
    suspend fun queryUsage(): PluginUsageResult
}

sealed interface PluginUsageResult {
    data class Success(
        val planName: String?,
        val planLimit: Long?,
        val planUsage: Long?,
        val keyLimit: Long?,
        val keyUsage: Long?,
        val paygoLimit: Long?,
        val paygoUsage: Long?,
    ) : PluginUsageResult {
        val planRemaining: Long? get() = remaining(planLimit, planUsage)
        val keyRemaining: Long? get() = remaining(keyLimit, keyUsage)

        /** Basic search costs one credit. Pay-as-you-go credits are reported separately. */
        val estimatedBasicSearches: Long?
            get() {
                val plan = planRemaining ?: return null
                return if (keyLimit == null) plan else minOf(plan, keyRemaining ?: return null)
            }

        private fun remaining(limit: Long?, usage: Long?): Long? =
            if (limit == null || usage == null || limit < 0 || usage < 0) null
            else (limit - usage).coerceAtLeast(0)
    }

    data class Failure(val reason: PluginUsageError) : PluginUsageResult
}

enum class PluginUsageError {
    UNAVAILABLE, MISSING_KEY, INVALID_KEY, QUOTA_EXHAUSTED, RATE_LIMITED, NETWORK, INVALID_RESPONSE,
}
