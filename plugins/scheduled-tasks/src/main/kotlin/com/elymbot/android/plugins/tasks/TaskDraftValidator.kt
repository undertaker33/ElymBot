package com.elymbot.android.plugins.tasks

import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import com.elymbot.core.contract.PlatformMessageScene

internal object TaskDraftValidator {
    fun validationError(
        draft: TaskDraft,
        now: Instant,
        existing: TaskRecord? = null,
    ): String? {
        if (draft.grants.size > 100 || draft.grants.any { it.toolId.isBlank() || it.accountId.isNullOrBlank() }) {
            return "Task tool grants require an explicit account and tool."
        }
        fun validTarget(target: com.elymbot.core.contract.ScheduledTaskTarget): Boolean {
            val route = target.route
            val reference = target.reference
            return route.installationIdentity == target.installationIdentity && !route.accountId.isNullOrBlank() &&
                route.channelId.isNotBlank() && route.conversationId.isNotBlank() &&
                route.scene != PlatformMessageScene.UNSPECIFIED &&
                (reference == null || reference.route == route)
        }
        if (draft.target != null && !validTarget(draft.target)) return "Task target is invalid."
        if (draft.target != null && draft.grants.none {
                it.installationIdentity == draft.target.installationIdentity && it.accountId == draft.target.route.accountId
            }) return "Task target requires a matching tool grant."
        val monitor = draft.monitor
        if (monitor != null) {
            val source = monitor.source
            val target = monitor.target
            if (!validTarget(target) || source.actorId.isNullOrBlank() || source.accountId.isNullOrBlank() ||
                source.installationIdentity == null || monitor.checkTool.installationIdentity != source.installationIdentity ||
                monitor.checkTool.accountId != source.accountId || monitor.checkTool.toolId.isBlank() ||
                monitor.actionTool.installationIdentity != target.installationIdentity ||
                monitor.actionTool.accountId != target.route.accountId || monitor.actionTool.toolId.isBlank() ||
                source.installationIdentity != target.installationIdentity || source.channelId != target.route.channelId ||
                source.accountId != target.route.accountId || draft.target != null ||
                draft.repeatRule.kind == TaskRepeatKind.ONCE
            ) return "Task monitor source, target, and tools must identify the same authorized account and a repeating check."
        }
        if (draft.agentCompletionCondition != null && draft.agentCompletionCondition.isBlank()) {
            return "Task completion condition is required."
        }
        if (draft.title.trim().isEmpty() || draft.title.trim().length > MAX_TITLE_LENGTH) {
            return "Task title is required and must be at most $MAX_TITLE_LENGTH characters."
        }
        if (draft.prompt.trim().isEmpty() || draft.prompt.trim().length > MAX_PROMPT_LENGTH) {
            return "Task prompt is required and must be at most $MAX_PROMPT_LENGTH characters."
        }
        if (draft.startLocalDateTime.second != 0 || draft.startLocalDateTime.nano != 0) {
            return "Task time must use minute precision."
        }

        val zone = try {
            ZoneId.of(draft.timeZoneId)
        } catch (_: DateTimeException) {
            return "Task time zone is invalid."
        }
        if (zone.rules.getValidOffsets(draft.startLocalDateTime).isEmpty()) {
            return "The selected local time does not exist in this time zone."
        }

        when (draft.repeatRule.kind) {
            TaskRepeatKind.ONCE, TaskRepeatKind.DAILY, TaskRepeatKind.WEEKLY -> {
                if (draft.repeatRule.intervalHours != null) return "This repeat rule cannot include an interval."
            }
            TaskRepeatKind.INTERVAL_HOURS -> {
                val hours = draft.repeatRule.intervalHours ?: return "An interval is required."
                if (hours !in MIN_INTERVAL_HOURS..MAX_INTERVAL_HOURS) {
                    return "The interval must be between $MIN_INTERVAL_HOURS and $MAX_INTERVAL_HOURS hours."
                }
            }
        }

        when (draft.repeatRule.kind) {
            TaskRepeatKind.ONCE -> {
                if (draft.endCondition.kind != TaskEndKind.NEVER ||
                    draft.endCondition.endDate != null ||
                    draft.endCondition.occurrenceCount != null
                ) {
                    return "One-time tasks cannot have a repeat end condition."
                }
            }
            else -> when (draft.endCondition.kind) {
                TaskEndKind.NEVER -> {
                    if (draft.endCondition.endDate != null || draft.endCondition.occurrenceCount != null) {
                        return "An end condition value is not expected."
                    }
                }
                TaskEndKind.DATE -> {
                    val endDate = draft.endCondition.endDate ?: return "An end date is required."
                    if (endDate.isBefore(draft.startLocalDateTime.toLocalDate()) ||
                        draft.endCondition.occurrenceCount != null
                    ) {
                        return "The end date must be on or after the start date."
                    }
                }
                TaskEndKind.COUNT -> {
                    val count = draft.endCondition.occurrenceCount ?: return "An execution count is required."
                    if (count !in MIN_END_COUNT..MAX_END_COUNT || draft.endCondition.endDate != null) {
                        return "The execution count must be between $MIN_END_COUNT and $MAX_END_COUNT."
                    }
                }
            }
        }

        val startAt = draft.startLocalDateTime.atZone(zone).toInstant()
        val startChanged = existing == null ||
            existing.startLocalDateTime != draft.startLocalDateTime ||
            existing.timeZoneId != draft.timeZoneId ||
            existing.repeatRule != draft.repeatRule
        if (draft.repeatRule.kind == TaskRepeatKind.ONCE && startChanged && startAt <= now) {
            return "A new one-time task must be scheduled in the future."
        }
        return null
    }

    private const val MAX_TITLE_LENGTH = 40
    private const val MAX_PROMPT_LENGTH = 1_600
    private const val MIN_INTERVAL_HOURS = 1
    private const val MAX_INTERVAL_HOURS = 168
    private const val MIN_END_COUNT = 1
    private const val MAX_END_COUNT = 999
}
