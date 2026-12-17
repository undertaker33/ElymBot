package com.elymbot.android.plugins.tasks

import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ScheduledTaskState
import com.elymbot.core.contract.ScheduledTaskMonitorCheck
import com.elymbot.core.contract.PlatformMonitorResult
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.ScheduledTaskMonitorMode
import com.elymbot.core.contract.ScheduledTaskActionReceipt
import com.elymbot.core.contract.ScheduledTaskActionStatus
import java.nio.charset.StandardCharsets
import java.util.UUID
import com.elymbot.core.contract.ScheduledTaskRunFailureKind as ApiRunFailureKind
import com.elymbot.core.contract.ScheduledTaskRunReceipt as ApiRunReceipt
import com.elymbot.core.contract.ScheduledTaskRunRecord as ApiRunRecord
import com.elymbot.core.contract.ScheduledTaskRunStatus as ApiRunStatus
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** The App owns OS alarms and Agent execution; this class only records and returns work. */
internal class ScheduledTaskScheduler(
    private val repository: ScheduledTaskRepository,
    private val installationIdentity: ToolInstallationIdentity,
) {
    fun nextWakeAt(now: Instant, activeIdentity: ToolInstallationIdentity): Instant? {
        if (activeIdentity != installationIdentity) return null
        val state = repository.snapshot()
        if (state.runs.values.any { it.status == TaskRunStatus.QUEUED &&
                it.installationIdentity == activeIdentity
            }
        ) {
            return now
        }

        val dependencyWake = state.tasks.values.filter { it.state == ScheduledTaskState.DEPENDENCY_MISSING && it.monitor != null }
            .map { maxOf(it.lastCheckedAt?.plus(RECOVERY_WINDOW) ?: now, now) }.minOrNull()
        val taskWake = state.tasks.values.asSequence()
            .filter { it.state == ScheduledTaskState.RUNNING && it.enabled }
            .mapNotNull { task ->
                if (TaskLifecycle.reconcile(task, state.runs.values, now) != task) return@mapNotNull now
                val deadline = task.endCondition.endDate?.plusDays(1)?.atStartOfDay(ZoneId.of(task.timeZoneId))?.toInstant()
                if (task.monitor != null) {
                    if (!task.monitorInitialized) return@mapNotNull task.lastCheckedAt?.plus(RECOVERY_WINDOW)?.let { maxOf(it, now) } ?: now
                    val last = task.lastCheckedAt ?: return@mapNotNull now
                    val next = ScheduleCalculator.nextOccurrenceAfter(task, last, task.acceptedCount)?.plannedAt
                    return@mapNotNull listOfNotNull(next?.let { maxOf(it, now) }, deadline).minOrNull()
                }
                val count = task.acceptedCount
                if (task.endCondition.kind == TaskEndKind.COUNT &&
                    count >= requireNotNull(task.endCondition.occurrenceCount)
                ) {
                    return@mapNotNull null
                }
                val unprocessedDue = ScheduleCalculator.latestOccurrenceAtOrBefore(task, now)
                    ?.takeIf { occurrence ->
                        state.runs.values.none { run -> run.occurrenceId == occurrence.occurrenceId }
                    }
                if (unprocessedDue != null) {
                    now
                } else {
                    listOfNotNull(ScheduleCalculator.nextOccurrenceAfter(task, now, count)?.plannedAt, deadline).minOrNull()
                }
            }
            .minOrNull()
        return listOfNotNull(taskWake, dependencyWake).minOrNull()
    }

    fun monitorChecks(activeIdentity: ToolInstallationIdentity, now: Instant): List<ScheduledTaskMonitorCheck> {
        if (activeIdentity != installationIdentity) return emptyList()
        return repository.snapshot().tasks.values.mapNotNull { task ->
            val monitor = task.monitor ?: return@mapNotNull null
            if (task.state !in setOf(ScheduledTaskState.RUNNING, ScheduledTaskState.DEPENDENCY_MISSING)) return@mapNotNull null
            val last = task.lastCheckedAt
            val due = when {
                last == null -> true
                task.state == ScheduledTaskState.DEPENDENCY_MISSING || !task.monitorInitialized -> last.plus(RECOVERY_WINDOW) <= now
                else -> ScheduleCalculator.nextOccurrenceAfter(task, last, task.acceptedCount)?.plannedAt?.let { it <= now } == true
            }
            if (!due) return@mapNotNull null
            ScheduledTaskMonitorCheck(task.id, task.revision, monitor, task.monitorCursor, task.monitorInitialized)
        }
    }

    fun activeMonitors(activeIdentity: ToolInstallationIdentity): List<ScheduledTaskMonitorCheck> {
        if (activeIdentity != installationIdentity) return emptyList()
        return repository.snapshot().tasks.values.mapNotNull { task ->
            val monitor = task.monitor ?: return@mapNotNull null
            if (task.state != ScheduledTaskState.RUNNING || !task.monitorInitialized) return@mapNotNull null
            ScheduledTaskMonitorCheck(task.id, task.revision, monitor, task.monitorCursor, true)
        }
    }

    fun setDependencyAvailability(
        activeIdentity: ToolInstallationIdentity, taskId: String, revision: Long,
        available: Boolean, reason: String?, now: Instant,
    ) {
        if (activeIdentity != installationIdentity) return
        repository.transact { state ->
            val task = state.tasks[taskId] ?: return@transact state to Unit
            if (task.revision != revision || task.state !in setOf(ScheduledTaskState.RUNNING, ScheduledTaskState.DEPENDENCY_MISSING)) {
                return@transact state to Unit
            }
            if (available && !task.hasGrantProvenance()) return@transact state to Unit
            val updated = when {
                !available -> task.copy(enabled = false, state = ScheduledTaskState.DEPENDENCY_MISSING,
                    dependencyReason = reason ?: "DEPENDENCY_UNAVAILABLE", lastCheckedAt = now, updatedAt = now)
                task.state == ScheduledTaskState.DEPENDENCY_MISSING -> task.copy(enabled = true,
                    state = ScheduledTaskState.RUNNING, dependencyReason = null, eligibleFrom = now,
                    monitorInitialized = false, monitorCursor = null, lastCheckedAt = null, updatedAt = now)
                else -> task
            }
            state.copy(tasks = state.tasks + (taskId to updated)) to Unit
        }
    }

    fun canContinueRun(activeIdentity: ToolInstallationIdentity, runId: String): Boolean {
        if (activeIdentity != installationIdentity) return false
        val state = repository.snapshot()
        val run = state.runs[runId] ?: return false
        val task = state.tasks[run.taskId] ?: return false
        return run.installationIdentity == activeIdentity && run.status == TaskRunStatus.RUNNING &&
            run.scheduleRevision == task.revision && task.hasGrantProvenance() && (task.state == ScheduledTaskState.RUNNING ||
            run.origin == TaskRunOrigin.MANUAL && task.state == ScheduledTaskState.PAUSED)
    }

    fun recordMonitorCheck(
        activeIdentity: ToolInstallationIdentity, check: ScheduledTaskMonitorCheck,
        result: PlatformMonitorResult, now: Instant,
    ): List<TaskRunRequest> {
        if (activeIdentity != installationIdentity) return emptyList()
        repository.transact { state ->
            val task = state.tasks[check.taskId] ?: return@transact state to Unit
            val monitor = task.monitor ?: return@transact state to Unit
            if (task.revision != check.revision || monitor != check.monitor ||
                task.monitorCursor != check.cursor || task.monitorInitialized != check.initialized ||
                task.state !in setOf(ScheduledTaskState.RUNNING, ScheduledTaskState.DEPENDENCY_MISSING)
            ) return@transact state to Unit
            if (!task.hasGrantProvenance()) {
                val updated = task.copy(enabled = false, state = ScheduledTaskState.DEPENDENCY_MISSING,
                    dependencyReason = "GRANT_REAUTHORIZATION_REQUIRED", lastCheckedAt = now, updatedAt = now)
                return@transact state.copy(tasks = state.tasks + (task.id to updated)) to Unit
            }
            if (result is PlatformMonitorResult.Changes && result.items.size > MAX_MONITOR_BATCH) {
                // The cursor belongs to the whole page. Advancing it after truncation would
                // permanently lose the unprocessed items. Ask for the same page again.
                val updated = task.copy(lastCheckedAt = now, updatedAt = now, dependencyReason = "MONITOR_BATCH_TOO_LARGE")
                return@transact state.copy(tasks = state.tasks + (task.id to updated)) to Unit
            }
            if (result is PlatformMonitorResult.Rejected) {
                val denied = result.reason in setOf(PlatformDeliveryFailure.INVALID_TARGET,
                    PlatformDeliveryFailure.UNSUPPORTED_SCENE, PlatformDeliveryFailure.UNSUPPORTED_MENTION)
                val updated = task.copy(lastCheckedAt = now, updatedAt = now,
                    state = if (denied) ScheduledTaskState.DEPENDENCY_MISSING else task.state,
                    enabled = if (denied) false else task.enabled,
                    dependencyReason = if (denied) result.reason.name else task.dependencyReason)
                return@transact state.copy(tasks = state.tasks + (task.id to updated)) to Unit
            }
            // A successful check while unavailable establishes a fresh baseline after host reauthorization.
            val baseline = !task.monitorInitialized || task.state == ScheduledTaskState.DEPENDENCY_MISSING
            val changes = result as? PlatformMonitorResult.Changes
            val runs = state.runs.toMutableMap()
            var count = task.acceptedCount
            if (!baseline) {
                // Retry only positively rejected actions with stable IDs. Carry the complete
                // receipt set forward so delivered and unknown actions remain excluded.
                val previous = runs.values.filter { it.taskId == task.id && it.scheduleRevision == task.revision &&
                    it.installationIdentity == activeIdentity && it.contentId != null }
                for ((contentId, attempts) in previous.groupBy { it.contentId }) {
                    if (contentId == null || attempts.any { it.status in setOf(TaskRunStatus.QUEUED, TaskRunStatus.RUNNING, TaskRunStatus.SUCCEEDED) }) continue
                    val latestId = UUID.nameUUIDFromBytes("${task.id}|content|$contentId|attempt|${attempts.size - 1}"
                        .toByteArray(StandardCharsets.UTF_8)).toString()
                    val last = if (attempts.size == 1) attempts.single() else attempts.firstOrNull { it.runId == latestId } ?: continue
                    val actions = last.actionReceipts
                    if (last.status != TaskRunStatus.FAILED || actions.size > 100 ||
                        actions.any { it.actionId.isNullOrBlank() } || actions.map { it.actionId }.distinct().size != actions.size
                    ) continue
                    val retryIds = actions.filter { it.status == ScheduledTaskActionStatus.FAILED &&
                        (it.delivery as? PlatformDeliveryResult.Failed)?.retryable == true }
                        .mapNotNull { it.actionId }.toSet()
                    if (retryIds.isEmpty()) continue
                    if (task.endCondition.kind == TaskEndKind.COUNT && count >= requireNotNull(task.endCondition.occurrenceCount)) break
                    val runId = UUID.nameUUIDFromBytes("${task.id}|content|$contentId|attempt|${attempts.size}"
                        .toByteArray(StandardCharsets.UTF_8)).toString()
                    runs[runId] = last.copy(runId = runId, occurrenceId = runId, triggeredAt = now,
                        status = TaskRunStatus.QUEUED, updatedAt = now, failureKind = null,
                        actionReceipts = actions, retryActionIds = retryIds)
                    count++
                }
                for (item in changes?.items.orEmpty()) {
                    val source = monitor.source
                    val route = item.content
                    if (item.contentId.isBlank() || source.actorId.isNullOrBlank() || route.actorId != source.actorId ||
                        route.channelId != source.channelId || route.accountId != source.accountId ||
                        route.installationIdentity != source.installationIdentity || source.installationIdentity == null
                    ) continue
                    if (runs.values.any { it.taskId == task.id && it.contentId == item.contentId }) continue
                    if (monitor.mode == ScheduledTaskMonitorMode.NEXT_CHANGE && runs.values.any {
                            it.taskId == task.id && it.scheduleRevision == task.revision && it.contentId != null && it.status != TaskRunStatus.MISSED
                        }) break
                    if (task.endCondition.kind == TaskEndKind.COUNT && count >= requireNotNull(task.endCondition.occurrenceCount)) break
                    val key = "${task.id}|content|${item.contentId}"
                    val runId = UUID.nameUUIDFromBytes(key.toByteArray(StandardCharsets.UTF_8)).toString()
                    val target = monitor.target.copy(route = monitor.target.route.copy(
                        conversationId = route.conversationId, contentId = item.contentId), reference = null)
                    runs[runId] = TaskRunRecord(task.id, runId, runId, task.revision, null, now,
                        TaskRunOrigin.SCHEDULED, activeIdentity, null, TaskRunStatus.QUEUED, now,
                        contentId = item.contentId, target = target)
                    count++
                }
            }
            val updated = task.copy(monitorInitialized = true, monitorCursor = changes?.nextCursor ?: task.monitorCursor,
                lastCheckedAt = now, acceptedCount = count, state = ScheduledTaskState.RUNNING, enabled = true,
                dependencyReason = null, updatedAt = now)
            state.copy(tasks = state.tasks + (task.id to TaskLifecycle.reconcile(updated, runs.values, now)), runs = runs) to Unit
        }
        return collectPendingRuns(now, activeIdentity)
    }

    fun collectPendingRuns(
        now: Instant,
        activeIdentity: ToolInstallationIdentity,
    ): List<TaskRunRequest> {
        if (activeIdentity != installationIdentity) return emptyList()

        return repository.transact { currentState ->
            val tasks = currentState.tasks.toMutableMap()
            val runs = currentState.runs.toMutableMap()
            tasks.replaceAll { _, task ->
                if (task.state == ScheduledTaskState.RUNNING && !task.hasGrantProvenance()) {
                    task.copy(enabled = false, state = ScheduledTaskState.DEPENDENCY_MISSING,
                        dependencyReason = "GRANT_REAUTHORIZATION_REQUIRED", lastCheckedAt = now, updatedAt = now)
                } else task
            }

            runs.values.toList().forEach { run ->
                if (run.status !in setOf(TaskRunStatus.QUEUED, TaskRunStatus.RUNNING)) return@forEach
                when {
                    run.installationIdentity != activeIdentity -> {
                        runs[run.runId] = run.copy(
                            status = TaskRunStatus.STALE,
                            updatedAt = now,
                            failureKind = TaskRunFailureKind.PLUGIN_REPLACED,
                        )
                    }
                    else -> {
                        // A running action may already have reached its platform. Its real receipt
                        // must still be accepted after a pause or revision change.
                        if (run.status == TaskRunStatus.RUNNING) return@forEach
                        val task = tasks[run.taskId]
                        val isScheduleStale = task == null ||
                            run.scheduleRevision != task.revision ||
                            run.origin == TaskRunOrigin.SCHEDULED && !task.enabled
                        if (isScheduleStale) {
                            runs[run.runId] = run.copy(
                                status = TaskRunStatus.CANCELLED,
                                updatedAt = now,
                                failureKind = if (task == null) {
                                    TaskRunFailureKind.TASK_CHANGED
                                } else if (!task.enabled) {
                                    TaskRunFailureKind.TASK_PAUSED
                                } else {
                                    TaskRunFailureKind.TASK_CHANGED
                                },
                            )
                        }
                    }
                }
            }

            tasks.values.toList().filter { it.enabled && it.state == ScheduledTaskState.RUNNING }.forEach { task ->
                if (task.monitor != null) return@forEach
                val currentRuns = runs.values.filter { it.taskId == task.id }
                var executionCount = task.acceptedCount
                var cursor = currentRuns.asSequence()
                    .filter { it.origin == TaskRunOrigin.SCHEDULED && it.scheduleRevision == task.revision }
                    .mapNotNull(TaskRunRecord::plannedAt)
                    .maxOrNull()
                    ?: task.eligibleFrom.minusNanos(1)

                val knownOccurrenceIds = currentRuns.asSequence()
                    .filter { it.scheduleRevision == task.revision }
                    .mapNotNull(TaskRunRecord::occurrenceId)
                    .toMutableSet()
                val mostRecentDue = ScheduleCalculator.latestOccurrenceAtOrBefore(task, now)
                while (true) {
                    val candidate = ScheduleCalculator.nextOccurrenceAfter(task, cursor, executionCount)
                        ?: break
                    if (candidate.plannedAt > now) break
                    if (candidate.occurrenceId !in knownOccurrenceIds) {
                        val latestWithinRecoveryWindow = candidate.occurrenceId == mostRecentDue?.occurrenceId &&
                            Duration.between(candidate.plannedAt, now) <= RECOVERY_WINDOW
                        val status = if (latestWithinRecoveryWindow) {
                            TaskRunStatus.QUEUED
                        } else {
                            TaskRunStatus.MISSED
                        }
                        runs[candidate.runId] = TaskRunRecord(
                            taskId = task.id,
                            runId = candidate.runId,
                            occurrenceId = candidate.occurrenceId,
                            scheduleRevision = task.revision,
                            plannedAt = candidate.plannedAt,
                            triggeredAt = now,
                            origin = TaskRunOrigin.SCHEDULED,
                            installationIdentity = activeIdentity,
                            requestId = null,
                            status = status,
                            updatedAt = now,
                        )
                        knownOccurrenceIds += candidate.occurrenceId
                        if (status == TaskRunStatus.QUEUED) executionCount++
                    }
                    cursor = candidate.plannedAt
                    if (task.repeatRule.kind == TaskRepeatKind.ONCE) break
                }
                tasks[task.id] = task.copy(acceptedCount = executionCount)
            }

            tasks.replaceAll { _, task -> TaskLifecycle.reconcile(task, runs.values, now) }

            val updated = TaskStoreState(
                tasks = tasks,
                runs = runs,
                mutationReceipts = currentState.mutationReceipts,
                firstTaskCreated = currentState.firstTaskCreated,
                guideSkipped = currentState.guideSkipped,
            )
            val activeQueued = runs.values.asSequence()
                .filter { it.status == TaskRunStatus.QUEUED && it.installationIdentity == activeIdentity }
                .filter { run ->
                    val task = tasks[run.taskId]
                    task != null && run.scheduleRevision == task.revision &&
                        (run.origin == TaskRunOrigin.MANUAL || task.enabled)
                }
                .mapNotNull { run ->
                    val task = tasks[run.taskId] ?: return@mapNotNull null
                    TaskRunRequest(
                        taskId = task.id,
                        runId = run.runId,
                        occurrenceId = run.occurrenceId,
                        scheduleRevision = run.scheduleRevision,
                        plannedAt = run.plannedAt,
                        triggeredAt = run.triggeredAt,
                        title = task.title,
                        prompt = task.prompt,
                        timeZoneId = task.timeZoneId,
                        origin = run.origin,
                        installationIdentity = run.installationIdentity,
                        target = run.target ?: task.target,
                        monitor = task.monitor,
                        grants = task.grants,
                        contentId = run.contentId,
                        retryActionIds = run.retryActionIds,
                    )
                }
                .sortedWith(compareBy(TaskRunRequest::triggeredAt, TaskRunRequest::runId))
                .toList()
            updated to activeQueued
        }
    }

    fun recordRunReceipt(
        activeIdentity: ToolInstallationIdentity,
        receipt: ApiRunReceipt,
    ): ApiRunRecord? {
        if (activeIdentity != installationIdentity || receipt.status == ApiRunStatus.MISSED ||
            receipt.status == ApiRunStatus.STALE
        ) {
            return null
        }

        return repository.transact { state ->
            val run = state.runs[receipt.runId] ?: return@transact state to null
            if (run.taskId != receipt.taskId || run.occurrenceId != receipt.occurrenceId) {
                return@transact state to null
            }
            if (run.installationIdentity != activeIdentity) return@transact state to null
            val task = state.tasks[run.taskId]
            val status = receipt.status.toDomain()
            val nextRun = when (status) {
                TaskRunStatus.QUEUED -> run
                TaskRunStatus.RUNNING -> {
                    if (run.status == TaskRunStatus.RUNNING && receipt.actionReceipts.isNotEmpty()) {
                        return@transact state.copy(runs = state.runs + (run.runId to run.copy(
                            actionReceipts = mergeActions(run.actionReceipts, receipt.actionReceipts), updatedAt = receipt.updatedAt,
                        ))) to run.copy(actionReceipts = mergeActions(run.actionReceipts, receipt.actionReceipts),
                            updatedAt = receipt.updatedAt).toApi()
                    }
                    if (run.status != TaskRunStatus.QUEUED) return@transact state to null
                    if (task == null || !task.hasGrantProvenance() || task.revision != run.scheduleRevision ||
                        run.origin == TaskRunOrigin.SCHEDULED && !task.enabled
                    ) {
                        run.copy(
                            status = TaskRunStatus.CANCELLED,
                            updatedAt = receipt.updatedAt,
                            failureKind = if (task == null || task.revision != run.scheduleRevision) {
                                TaskRunFailureKind.TASK_CHANGED
                            } else {
                                TaskRunFailureKind.TASK_PAUSED
                            },
                        )
                    } else {
                        run.copy(status = TaskRunStatus.RUNNING, updatedAt = receipt.updatedAt, failureKind = null)
                    }
                }
                TaskRunStatus.SUCCEEDED,
                TaskRunStatus.FAILED,
                TaskRunStatus.CANCELLED -> {
                    if (run.status !in setOf(TaskRunStatus.QUEUED, TaskRunStatus.RUNNING)) {
                        val reconciled = run.actionReceipts.any { it.status == ScheduledTaskActionStatus.UNKNOWN } &&
                            receipt.actionReceipts.any { it.status == ScheduledTaskActionStatus.SUCCEEDED &&
                                it.delivery is PlatformDeliveryResult.Delivered }
                        if (!reconciled) return@transact state to run.toApi()
                        run.copy(status = status, updatedAt = receipt.updatedAt,
                            failureKind = receipt.failureKind?.toDomain(),
                            actionReceipts = mergeActions(run.actionReceipts, receipt.actionReceipts))
                    } else {
                        run.copy(
                            status = status,
                            updatedAt = receipt.updatedAt,
                            failureKind = receipt.failureKind?.toDomain(),
                            actionReceipts = mergeActions(run.actionReceipts, receipt.actionReceipts),
                        )
                    }
                }
                TaskRunStatus.MISSED,
                TaskRunStatus.STALE -> return@transact state to null
            }
            val nextRuns = state.runs + (run.runId to nextRun)
            val updatedTask = task?.let { TaskLifecycle.reconcile(it, nextRuns.values, receipt.updatedAt) }
            val nextState = state.copy(runs = nextRuns, tasks = if (updatedTask == null) state.tasks else state.tasks + (updatedTask.id to updatedTask))
            nextState to nextRun.toApi()
        }
    }

    private fun mergeActions(
        old: List<ScheduledTaskActionReceipt>, new: List<ScheduledTaskActionReceipt>,
    ): List<ScheduledTaskActionReceipt> {
        if (new.isEmpty()) return old
        val result = old.toMutableList()
        for (receipt in new.take(100)) {
            val index = result.indexOfFirst { it.actionId == receipt.actionId && it.contentId == receipt.contentId }
            if (index < 0) result.add(receipt)
            else if (result[index].status != ScheduledTaskActionStatus.SUCCEEDED) result[index] = receipt
        }
        return result.take(100)
    }

    private fun scheduledExecutionCount(
        state: TaskStoreState,
        taskId: String,
        activeIdentity: ToolInstallationIdentity,
    ): Int = state.runs.values.count { run ->
        run.taskId == taskId && run.origin == TaskRunOrigin.SCHEDULED &&
            run.status != TaskRunStatus.MISSED && run.status != TaskRunStatus.STALE &&
            (run.status != TaskRunStatus.QUEUED || run.installationIdentity == activeIdentity)
    }

    private fun scheduledExecutionCount(runs: Collection<TaskRunRecord>): Int =
        runs.count { run -> run.origin == TaskRunOrigin.SCHEDULED && run.status != TaskRunStatus.MISSED &&
            run.status != TaskRunStatus.STALE
        }

    private fun ApiRunStatus.toDomain(): TaskRunStatus = TaskRunStatus.valueOf(name)

    private fun ApiRunFailureKind.toDomain(): TaskRunFailureKind = TaskRunFailureKind.valueOf(name)

    private fun TaskRunRecord.toApi(): ApiRunRecord = ApiRunRecord(
        taskId = taskId,
        runId = runId,
        occurrenceId = occurrenceId,
        scheduleRevision = scheduleRevision,
        plannedAt = plannedAt,
        triggeredAt = triggeredAt,
        origin = com.elymbot.core.contract.ScheduledTaskRunOrigin.valueOf(origin.name),
        installationIdentity = installationIdentity,
        status = ApiRunStatus.valueOf(status.name),
        updatedAt = updatedAt,
        failureKind = failureKind?.let { ApiRunFailureKind.valueOf(it.name) },
        actionReceipts = actionReceipts,
    )

    private companion object {
        const val MAX_MONITOR_BATCH = 100
        val RECOVERY_WINDOW: Duration = Duration.ofMinutes(15)
    }
}
