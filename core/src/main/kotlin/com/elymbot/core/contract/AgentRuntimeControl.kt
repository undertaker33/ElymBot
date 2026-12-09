package com.elymbot.core.contract

/** Optional live-control capability; legacy [AgentRuntime] implementations need not implement it. */
interface AgentRuntimeControl {
    /**
     * Accepts a host-authorized control for one exact execution. [AgentControlResult.Accepted] means
     * the request was queued in the live runtime mailbox; it does not mean that the action is applied
     * or that a suspension checkpoint is durable. The host must durably record the control input
     * before calling this method, then use the matching snapshot/checkpoint acknowledgement to
     * observe its effect. Inputs without a matching durable continuation must not be replayed after
     * process death. A PAUSED snapshot inside an open tool batch is process-local unless the host
     * can also observe a committed continuation for that execution.
     * The host must authenticate the principal and authorize the action before calling this method.
     */
    suspend fun control(request: AgentControlRequest): AgentControlResult

    /**
     * Reports the durable delivery fact for the exact pending AskUser prompt. The host may call
     * this only after its delivery row is `DELIVERED` and its history-visibility gate is true;
     * accepting or queueing a reply submission is not sufficient. Accepted means the fact was
     * queued for the run owner. `WAITING_FOR_ANSWER` becomes effective only after the exact fact is
     * accepted and any configured continuation store has durably committed its checkpoint, then
     * the matching execution snapshot reports that phase. Stale, duplicate, and mismatched message
     * IDs are rejected and must not resume or suspend a different turn.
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
