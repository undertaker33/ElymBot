package com.elymbot.android.plugins.tasks

import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ScheduledTaskActionReceipt
import com.elymbot.core.contract.ScheduledTaskMonitor
import com.elymbot.core.contract.ScheduledTaskState
import com.elymbot.core.contract.ScheduledTaskTarget
import com.elymbot.core.contract.ScheduledTaskToolGrant
import com.elymbot.core.contract.ScheduledTaskGrantOrigin
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ScheduledTaskReadingPlan
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

internal enum class TaskRepeatKind {
    ONCE,
    DAILY,
    WEEKLY,
    INTERVAL_HOURS,
}

internal data class TaskRepeatRule(
    val kind: TaskRepeatKind,
    val intervalHours: Int? = null,
)

internal enum class TaskEndKind {
    NEVER,
    DATE,
    COUNT,
}

internal data class TaskEndCondition(
    val kind: TaskEndKind,
    val endDate: LocalDate? = null,
    val occurrenceCount: Int? = null,
)

internal data class TaskDraft(
    val title: String,
    val prompt: String,
    val startLocalDateTime: LocalDateTime,
    val timeZoneId: String,
    val repeatRule: TaskRepeatRule,
    val endCondition: TaskEndCondition,
    val target: ScheduledTaskTarget? = null,
    val monitor: ScheduledTaskMonitor? = null,
    val grants: List<ScheduledTaskToolGrant> = emptyList(),
    val agentCompletionCondition: String? = null,
)

internal enum class TaskCreationSource {
    APP,
    AGENT,
}

internal data class TaskRecord(
    val id: String,
    val revision: Long,
    val title: String,
    val prompt: String,
    val startLocalDateTime: LocalDateTime,
    val timeZoneId: String,
    val repeatRule: TaskRepeatRule,
    val endCondition: TaskEndCondition,
    val enabled: Boolean,
    val eligibleFrom: Instant,
    val creationSource: TaskCreationSource,
    val createdAt: Instant,
    val updatedAt: Instant,
    val state: ScheduledTaskState = if (enabled) ScheduledTaskState.RUNNING else ScheduledTaskState.PAUSED,
    val completedAt: Instant? = null,
    val completionReason: String? = null,
    val target: ScheduledTaskTarget? = null,
    val monitor: ScheduledTaskMonitor? = null,
    val grants: List<ScheduledTaskToolGrant> = emptyList(),
    val monitorInitialized: Boolean = false,
    val monitorCursor: String? = null,
    val acceptedCount: Int = 0,
    val agentCompletionCondition: String? = null,
    val lastCheckedAt: Instant? = null,
    val dependencyReason: String? = null,
    val readingPlan: ScheduledTaskReadingPlan? = null,
    val notifiedPostIds: Set<String> = emptySet(),
)

internal enum class TaskRunOrigin {
    SCHEDULED,
    MANUAL,
}

internal enum class TaskRunStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    MISSED,
    STALE,
}

internal enum class TaskRunFailureKind {
    HOST_REJECTED,
    AGENT_FAILED,
    USER_CANCELLED,
    TASK_CHANGED,
    TASK_PAUSED,
    PLUGIN_REPLACED,
    UNKNOWN,
}

internal data class TaskRunRecord(
    val taskId: String,
    val runId: String,
    val occurrenceId: String?,
    val scheduleRevision: Long,
    val plannedAt: Instant?,
    val triggeredAt: Instant,
    val origin: TaskRunOrigin,
    val installationIdentity: ToolInstallationIdentity,
    val requestId: String?,
    val status: TaskRunStatus,
    val updatedAt: Instant,
    val failureKind: TaskRunFailureKind? = null,
    val contentId: String? = null,
    val target: ScheduledTaskTarget? = null,
    val actionReceipts: List<ScheduledTaskActionReceipt> = emptyList(),
    val retryActionIds: Set<String>? = null,
    val readingCounts: com.elymbot.core.contract.ScheduledReadingRunCounts? = null,
    val readingMatchedIds: Set<String> = emptySet(),
    val claimedNotificationIds: Set<String> = emptySet(),
)

internal enum class MutationResultKind {
    CREATED,
    UPDATED,
    PAUSED,
    RESUMED,
    COMPLETED,
    DELETED,
    RUN_QUEUED,
}

internal data class MutationReceipt(
    val requestId: String,
    val fingerprint: String,
    val resultKind: MutationResultKind,
    val taskId: String,
    val revision: Long? = null,
    val runId: String? = null,
)

internal data class TaskStoreState(
    val tasks: Map<String, TaskRecord> = emptyMap(),
    val runs: Map<String, TaskRunRecord> = emptyMap(),
    val mutationReceipts: Map<String, MutationReceipt> = emptyMap(),
    val firstTaskCreated: Boolean = false,
    val guideSkipped: Boolean = false,
)

internal data class PlannedOccurrence(
    val plannedAt: Instant,
    val occurrenceId: String,
    val runId: String,
)

internal data class TaskRunRequest(
    val taskId: String,
    val runId: String,
    val occurrenceId: String?,
    val scheduleRevision: Long,
    val plannedAt: Instant?,
    val triggeredAt: Instant,
    val title: String,
    val prompt: String,
    val timeZoneId: String,
    val origin: TaskRunOrigin,
    val installationIdentity: ToolInstallationIdentity,
    val target: ScheduledTaskTarget? = null,
    val monitor: ScheduledTaskMonitor? = null,
    val grants: List<ScheduledTaskToolGrant> = emptyList(),
    val contentId: String? = null,
    val retryActionIds: Set<String>? = null,
)

/** Legacy grants without provenance require a new user authorization. */
internal fun TaskRecord.hasGrantProvenance(): Boolean {
    fun valid(grant: ScheduledTaskToolGrant): Boolean = when (grant.authorizationOrigin) {
        ScheduledTaskGrantOrigin.APP_MAIN -> grant.authorizationRoute == null
        ScheduledTaskGrantOrigin.BOUND_OWNER_PLATFORM_PRIVATE -> grant.authorizationRoute?.let {
            it.scene == PlatformMessageScene.PRIVATE && it.installationIdentity != null &&
                !it.accountId.isNullOrBlank() && !it.actorId.isNullOrBlank()
        } == true
        null -> false
    }
    val monitorGrants = monitor?.let { listOf(it.checkTool, it.actionTool) }.orEmpty()
    if (!(grants + monitorGrants).all(::valid)) return false
    val destination = target ?: return true
    return grants.any { it.installationIdentity == destination.installationIdentity && it.accountId == destination.route.accountId }
}
