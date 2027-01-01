package com.elymbot.android.session

import com.elymbot.core.contract.*
import kotlinx.coroutines.sync.Mutex

/** Stable identities authorize and persist the task. The active runtime identifies plugin calls. */
internal object ScheduledReadingDispatch {
    suspend fun read(
        handle: ScheduledPlatformReadingHandle,
        runtime: ToolInstallationIdentity,
        plan: ScheduledTaskReadingPlan,
        accountId: String,
    ): ScheduledPlatformReadResult = handle.readScheduledPosts(
        ScheduledPlatformReadRequest(runtime, accountId, plan.source, emptySet(), plan.postsPerRun),
    )

    suspend fun mention(
        handle: ScheduledPlatformReadingHandle,
        runtime: ToolInstallationIdentity,
        accountId: String,
        post: ScheduledPlatformPost,
        targetAccountId: String,
        operationId: String,
    ): PlatformDeliveryResult = handle.mentionScheduledPost(
        ScheduledPlatformMentionRequest(runtime, accountId, post.id, post.url, targetAccountId, operationId),
    )
}

internal data class ScheduledReadingAccount(
    val runtime: ToolInstallationIdentity,
    val installation: ToolInstallationIdentity,
    val accountId: String,
)

/** Serialize confirmed login loss with the read and its terminal receipt for this platform. */
internal class ScheduledReadingLoginGate {
    val completion = Mutex()
    @Volatile var verifiedAccount: ScheduledReadingAccount? = null
    private var pausedAccount: ScheduledReadingAccount? = null
    private var pausedState: PlatformRuntimeState? = null

    fun loginLoss(runtime: ToolInstallationIdentity, state: PlatformRuntimeState): ScheduledReadingAccount? =
        verifiedAccount?.takeIf {
            it.runtime == runtime && state.requiresScheduledReadingLogin() &&
                (state.accountId == null || state.accountId == it.accountId)
        }

    // The caller owns completion, including when the observer saw the same loss as the read.
    suspend fun pauseOnce(account: ScheduledReadingAccount, state: PlatformRuntimeState, pause: suspend () -> Unit) {
        if (pausedAccount == account && pausedState === state) return
        pause()
        pausedAccount = account
        pausedState = state
    }
}

private fun PlatformRuntimeState.requiresScheduledReadingLogin(): Boolean =
    phase == PlatformRuntimePhase.WAITING_FOR_LOGIN &&
        failure?.let { it.reason == PlatformRuntimeFailureReason.AUTHENTICATION && !it.retryable } == true

/** A failed connection may clear the live account. The fallback is scoped to a previously verified runtime. */
internal fun scheduledReadingFailureAccountMatches(
    state: PlatformRuntimeState,
    verified: Pair<String, String>?,
    previous: ScheduledReadingAccount?,
    expected: ScheduledReadingAccount,
): Boolean {
    val persisted = expected.installation.instanceId to expected.accountId
    if (state.accountId != null && state.accountId != expected.accountId) return false
    if (verified != null && verified != persisted) return false
    return when (state.phase) {
        PlatformRuntimePhase.CONNECTED -> verified == persisted && state.accountId == expected.accountId
        PlatformRuntimePhase.WAITING_FOR_LOGIN -> previous == expected && state.requiresScheduledReadingLogin()
        PlatformRuntimePhase.FAILED -> previous == expected
        else -> false
    }
}

internal suspend fun scheduledReadingDetailCount(
    count: ScheduledReadingRunCounts,
    sameRevision: Boolean,
    authorized: Boolean,
    failedCountAuthorized: suspend () -> Boolean,
): ScheduledReadingRunCounts? = when {
    authorized -> count
    sameRevision && count.status == ScheduledReadingRunStatus.READ_FAILED && failedCountAuthorized() ->
        count.copy(matchCount = null, summary = null)
    else -> null
}
