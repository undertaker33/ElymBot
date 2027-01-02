package com.elymbot.core.contract

/** Optional capability for host authorization of a pending task confirmation. */
interface ScheduledTaskPendingActionProvider : PluginHandle {
    /** Returns the exact pending action, or null if the confirmation is no longer available. */
    suspend fun pendingAction(confirmationId: String): ScheduledTaskAction?
}
