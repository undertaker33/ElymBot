package com.elymbot.android.plugins.tasks

import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.ScheduledTaskActionStatus
import com.elymbot.core.contract.ScheduledTaskState
import java.time.Instant
import java.time.ZoneId

internal object TaskLifecycle {
    fun reconcile(task: TaskRecord, runs: Collection<TaskRunRecord>, now: Instant): TaskRecord {
        if (task.state != ScheduledTaskState.RUNNING) return task
        val taskRuns = runs.filter { it.taskId == task.id && it.scheduleRevision == task.revision }
        val pending = taskRuns.any { it.status == TaskRunStatus.QUEUED || it.status == TaskRunStatus.RUNNING }
        val successful = taskRuns.any { run ->
            run.status == TaskRunStatus.SUCCEEDED &&
                (task.target == null && task.monitor == null || run.actionReceipts.isNotEmpty() && run.actionReceipts.all {
                    it.status == ScheduledTaskActionStatus.SUCCEEDED && it.delivery is PlatformDeliveryResult.Delivered
                })
        }
        val reason = when {
            task.repeatRule.kind == TaskRepeatKind.ONCE && successful && !pending -> "ACTION_SUCCEEDED"
            task.monitor?.mode == com.elymbot.core.contract.ScheduledTaskMonitorMode.NEXT_CHANGE && successful && !pending -> "MONITOR_COMPLETED"
            task.endCondition.kind == TaskEndKind.COUNT &&
                task.acceptedCount >= requireNotNull(task.endCondition.occurrenceCount) && !pending -> "COUNT_REACHED"
            task.endCondition.kind == TaskEndKind.DATE &&
                now.atZone(ZoneId.of(task.timeZoneId)).toLocalDate() > requireNotNull(task.endCondition.endDate) && !pending -> "DATE_REACHED"
            else -> null
        } ?: return task
        return task.copy(enabled = false, state = ScheduledTaskState.COMPLETED, completedAt = now,
            completionReason = reason, updatedAt = now)
    }
}
