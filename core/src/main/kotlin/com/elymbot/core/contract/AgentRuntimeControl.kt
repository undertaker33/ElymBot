package com.elymbot.core.contract

/** Optional live-control capability; legacy [AgentRuntime] implementations need not implement it. */
interface AgentRuntimeControl {
    /**
     * Accepts a host-authorized control for one exact execution. [AgentControlResult.Accepted] means
     * the request was queued; callers observe its effect through the matching execution snapshot.
     * The host must authenticate the principal and authorize the action before calling this method.
     */
    suspend fun control(request: AgentControlRequest): AgentControlResult

    /**
     * Reports the durable delivery fact for the exact pending AskUser prompt. The host may call
     * this only after its delivery row is `DELIVERED` and its history-visibility gate is true;
     * accepting or queueing a reply submission is not sufficient. Accepted means the fact was
     * queued for the run owner. `WAITING_FOR_ANSWER` becomes effective only when the matching
     * execution snapshot reports that phase. Stale, duplicate, and mismatched message IDs are
     * rejected and must not resume or suspend a different turn.
     */
    suspend fun notifyAskUserReplyDelivered(
        executionKey: AgentExecutionKey,
        submissionMessageId: String,
    ): AgentControlResult
}

/** Optional host-owned lookup for the durable delivery fact used by AskUser. */
fun interface AskUserReplyDeliveryLookup {
    /**
     * Returns true only when the exact submission under [executionKey] has a durable delivery whose
     * status is `DELIVERED` and whose history-visibility gate is enabled. Queue acceptance is false.
     */
    suspend fun isReplyDelivered(
        executionKey: AgentExecutionKey,
        submissionMessageId: String,
    ): Boolean
}
