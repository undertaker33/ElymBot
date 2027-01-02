package com.elymbot.android.session

import com.elymbot.core.contract.PlatformVerifiedConfigurationResult

/** Retire old authority before committing a verified identity change. */
internal suspend fun replaceVerifiedPlatformConfiguration(
    oldAccount: String?,
    verify: suspend () -> PlatformVerifiedConfigurationResult,
    retire: suspend (Set<String>) -> Unit,
    commit: suspend (String) -> PlatformVerifiedConfigurationResult,
): Boolean {
    val candidate = verify() as? PlatformVerifiedConfigurationResult.Saved ?: return false
    if (candidate.accountId.isBlank()) return false
    if (oldAccount != candidate.accountId) retire(setOfNotNull(oldAccount, candidate.accountId))
    val saved = commit(candidate.accountId) as? PlatformVerifiedConfigurationResult.Saved ?: return false
    if (saved.accountId != candidate.accountId) {
        retire(setOf(saved.accountId))
        return false
    }
    return true
}
