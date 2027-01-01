package com.elymbot.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.elymbot.android.R
import com.elymbot.core.contract.ScheduledTask
import com.elymbot.core.contract.ScheduledReadingKind
import com.elymbot.core.contract.ScheduledTaskReadingPlan
import com.elymbot.core.contract.ScheduledTaskMonitorMode
import com.elymbot.core.contract.ScheduledTaskState
import com.elymbot.core.contract.ScheduledTaskDraft
import com.elymbot.core.contract.ScheduledTaskEndCondition
import com.elymbot.core.contract.ScheduledTaskRepeatRule
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

private val TaskTimeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)

private enum class RepeatOption(val label: Int) {
    Once(R.string.elym_task_once), Daily(R.string.elym_task_daily),
    Weekly(R.string.elym_task_weekly), Interval(R.string.elym_task_interval),
}

private enum class EndOption(val label: Int) {
    Never(R.string.elym_task_no_end), Date(R.string.elym_task_end_date), Count(R.string.elym_task_count),
}

@Composable
internal fun ScheduledTaskEditor(
    task: ScheduledTask?,
    submitting: Boolean,
    service: ElymBotUiService,
    sessionId: String,
    dismiss: () -> Unit,
    createMonitor: Boolean = false,
    readingOption: ScheduledReadingOption? = null,
    readingKind: ScheduledReadingKind? = null,
    existingPlan: ScheduledTaskReadingPlan? = null,
    save: (ScheduledTaskDraft, ScheduledTaskReadingPlan?) -> Unit,
) {
    val restarting = task?.state == ScheduledTaskState.COMPLETED
    val initial = remember(task) {
        if (task == null || restarting) {
            LocalDateTime.now(task?.timeZoneId?.let(ZoneId::of) ?: ZoneId.systemDefault()).plusMinutes(5)
        } else task.startLocalDateTime
    }
    var condition by rememberSaveable(task?.id) { mutableStateOf(task?.agentCompletionCondition.orEmpty()) }
    val options by remember(service, sessionId, readingKind) {
        if (readingKind == null) service.scheduledTaskMonitorOptions(sessionId)
        else kotlinx.coroutines.flow.flowOf(emptyList<PlatformMonitorOption>())
    }.collectAsStateWithLifecycle(emptyList())
    var monitoring by rememberSaveable(task?.id) { mutableStateOf(readingKind == null && (createMonitor || task?.monitor != null)) }
    var mode by rememberSaveable(task?.id) { mutableStateOf(task?.monitor?.mode ?: ScheduledTaskMonitorMode.NEXT_CHANGE) }
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var rejected by remember { mutableStateOf(false) }
    val busy = submitting || checking
    var title by rememberSaveable(task?.id) { mutableStateOf(task?.title.orEmpty()) }
    var prompt by rememberSaveable(task?.id) { mutableStateOf(task?.prompt.orEmpty()) }
    var date by rememberSaveable(task?.id) { mutableStateOf(initial.toLocalDate().toString()) }
    var time by rememberSaveable(task?.id) { mutableStateOf(initial.toLocalTime().format(TaskTimeFormat)) }
    var timeZone by rememberSaveable(task?.id) { mutableStateOf(task?.timeZoneId ?: ZoneId.systemDefault().id) }
    var repeat by rememberSaveable(task?.id) {
        mutableStateOf(when (task?.repeatRule) {
            null, ScheduledTaskRepeatRule.Once -> if (createMonitor || readingKind != null) RepeatOption.Daily else RepeatOption.Once
            ScheduledTaskRepeatRule.Daily -> RepeatOption.Daily
            ScheduledTaskRepeatRule.Weekly -> RepeatOption.Weekly
            is ScheduledTaskRepeatRule.IntervalHours -> RepeatOption.Interval
        })
    }
    var hours by rememberSaveable(task?.id) {
        mutableStateOf((task?.repeatRule as? ScheduledTaskRepeatRule.IntervalHours)?.hours?.toString().orEmpty())
    }
    var end by rememberSaveable(task?.id) {
        mutableStateOf(when (task?.endCondition) {
            null, ScheduledTaskEndCondition.Never -> EndOption.Never
            is ScheduledTaskEndCondition.OnDate -> EndOption.Date
            is ScheduledTaskEndCondition.AfterOccurrences -> EndOption.Count
        })
    }
    var endDate by rememberSaveable(task?.id) {
        mutableStateOf((task?.endCondition as? ScheduledTaskEndCondition.OnDate)?.date?.toString().orEmpty())
    }
    var count by rememberSaveable(task?.id) {
        mutableStateOf((task?.endCondition as? ScheduledTaskEndCondition.AfterOccurrences)?.count?.toString().orEmpty())
    }
    var invalid by rememberSaveable(task?.id) { mutableStateOf(false) }
    val isoDate = stringResource(R.string.elym_task_date_format)
    val readingPlatform = readingOption?.platformId ?: existingPlan?.readGrant?.installationIdentity?.pluginId
    Sheet(
        if (readingPlatform != null && readingKind == ScheduledReadingKind.DELEGATION) pluginName(readingPlatform)
        else stringResource(when {
            restarting -> R.string.task_restart
            readingKind == ScheduledReadingKind.DAILY_BROWSING -> R.string.tc_daily
            monitoring -> R.string.tm_title
            task == null -> R.string.elym_task_new
            else -> R.string.elym_task_edit
        }),
        { if (!busy) dismiss() },
        maxContentHeightFraction = 0.88f,
        deliberateSwipe = true,
        canDismiss = !busy,
    ) {
        val reading = if (readingKind == null) null else if (readingOption == null) {
            Text(stringResource(R.string.tc_unavailable), color = Danger)
            null
        } else key(sessionId, readingKind, readingOption) {
            ReadingFields(service, sessionId, readingOption, readingKind, existingPlan)
        }
        if (readingKind == null && !createMonitor && task?.monitor == null && task?.target == null && (monitoring || options.isNotEmpty())) {
            TagChip(stringResource(R.string.task_monitor), monitoring) {
                monitoring = !monitoring
                if (monitoring && repeat == RepeatOption.Once) repeat = RepeatOption.Daily
            }
        }
        if (restarting && task?.monitor != null) {
            MonitorGroup(R.string.tm_last) {
                Text(task.title, color = Ink)
                task.completedAt?.let { Text(stringResource(R.string.task_completed_at, taskTime(it, task.timeZoneId)), color = Muted) }
            }
        }
        val schedule: @Composable () -> Unit = {
            MonitorGroup(if (!monitoring) null else if (restarting) R.string.tm_start else R.string.tm_schedule) {
                Field(stringResource(R.string.elym_task_start_date), date, { date = it }, isoDate)
                Field(stringResource(R.string.elym_task_start_time), time, { time = it }, stringResource(R.string.elym_task_time_format))
                Field(stringResource(R.string.elym_task_timezone), timeZone, { timeZone = it }, ZoneId.systemDefault().id)
                val repeats = RepeatOption.entries.filter { !monitoring || it != RepeatOption.Once }
                TaskEditorChoice(R.string.elym_task_repeat, repeat, repeats.map { it to it.label }) { repeat = it }
                if (repeat == RepeatOption.Interval) {
                    Field(stringResource(R.string.elym_task_interval_hours), hours, { hours = it.filter(Char::isDigit).take(3) })
                }
                if (repeat != RepeatOption.Once) {
                    TaskEditorChoice(R.string.elym_task_end, end, EndOption.entries.map { it to it.label }) { end = it }
                    when (end) {
                        EndOption.Never -> Unit
                        EndOption.Date -> Field(stringResource(R.string.elym_task_end_date), endDate, { endDate = it }, isoDate)
                        EndOption.Count -> Field(stringResource(R.string.elym_task_count), count, { count = it.filter(Char::isDigit).take(3) })
                    }
                }
            }
            if (monitoring) {
                Text(stringResource(if (restarting) R.string.tm_new_trigger else R.string.tm_frequency), color = Muted)
                TagStrip(androidx.compose.foundation.rememberScrollState()) {
                    TagChip(stringResource(R.string.task_next), mode == ScheduledTaskMonitorMode.NEXT_CHANGE) {
                        mode = ScheduledTaskMonitorMode.NEXT_CHANGE
                    }
                    TagChip(stringResource(R.string.task_every), mode == ScheduledTaskMonitorMode.EVERY_CHANGE) {
                        mode = ScheduledTaskMonitorMode.EVERY_CHANGE
                    }
                }
            }
        }
        if (!monitoring) {
            Field(stringResource(R.string.elym_task_name), title, { title = it.take(40) })
            Field(stringResource(if (readingKind == null) R.string.elym_prompt else R.string.tc_content), prompt, { prompt = it.take(1600) }, multiline = true)
        }
        val monitor = if (monitoring && task?.monitor == null) MonitorFields(options, mode, schedule) else {
            schedule()
            if (readingKind == null) task?.monitor?.copy(mode = mode) else null
        }
        task?.let { Text(stringResource(it.statusLabel), color = Muted) }
        val grants = if (readingKind != null) {
            listOfNotNull(reading?.readGrant,
                (reading?.delivery as? com.elymbot.core.contract.ScheduledReadingDelivery.PublicMention)?.writeGrant)
        } else if (monitor != null && task?.monitor == null) {
            (task?.grants.orEmpty() + listOf(monitor.checkTool, monitor.actionTool)).distinct()
        } else task?.grants.orEmpty()
        MonitorGroup(if (monitoring) R.string.tm_details else null) {
            if (monitoring) {
                Field(stringResource(R.string.elym_task_name), title, { title = it.take(40) })
                Field(stringResource(R.string.elym_prompt), prompt, { prompt = it.take(1600) }, multiline = true)
            }
            if (readingKind == null) TaskBindings(monitor, task?.target, grants, null, showMode = false)
            if (readingKind == null) Field(stringResource(R.string.task_condition), condition, { condition = it })
        }
        if (rejected) Text(stringResource(R.string.tm_rejected), color = Danger)
        if (invalid) Text(stringResource(R.string.elym_invalid_input), color = Danger)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(stringResource(if (restarting && monitoring) R.string.task_restart else R.string.elym_save), {
                val draft = runCatching {
                    val start = LocalDateTime.of(LocalDate.parse(date.trim()), LocalTime.parse(time.trim(), TaskTimeFormat))
                    val zone = ZoneId.of(timeZone.trim())
                    val repeatRule = when (repeat) {
                        RepeatOption.Once -> ScheduledTaskRepeatRule.Once
                        RepeatOption.Daily -> ScheduledTaskRepeatRule.Daily
                        RepeatOption.Weekly -> ScheduledTaskRepeatRule.Weekly
                        RepeatOption.Interval -> ScheduledTaskRepeatRule.IntervalHours(hours.toInt())
                    }
                    val endCondition = if (repeat == RepeatOption.Once) ScheduledTaskEndCondition.Never else when (end) {
                        EndOption.Never -> ScheduledTaskEndCondition.Never
                        EndOption.Date -> ScheduledTaskEndCondition.OnDate(LocalDate.parse(endDate.trim()))
                        EndOption.Count -> ScheduledTaskEndCondition.AfterOccurrences(count.toInt())
                    }
                    ScheduledTaskDraft(
                        title.trim(), prompt.trim(), start, zone.id, repeatRule, endCondition,
                        target = task?.target?.takeIf { readingKind == null }, monitor = monitor,
                        grants = grants, agentCompletionCondition = condition.trim().takeIf { readingKind == null && it.isNotEmpty() },
                    )
                }.getOrNull()
                invalid = draft == null
                if (draft != null && !busy) {
                    if (monitor == null) {
                        if (!monitoring && (readingKind == null || reading != null)) save(draft, reading)
                    } else {
                        checking = true
                        rejected = false
                        scope.launch {
                            val valid = try {
                                service.validateScheduledTaskMonitor(sessionId, monitor)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                false
                            } finally {
                                checking = false
                            }
                            rejected = !valid
                            if (valid) save(draft, null)
                        }
                    }
                }
            }, primary = true, enabled = !busy && (readingKind == null || reading != null) && (!monitoring || monitor != null) && title.isNotBlank() && prompt.isNotBlank())
            Action(stringResource(R.string.elym_cancel), dismiss, enabled = !busy)
        }
    }
}

@Composable
private fun <T> TaskEditorChoice(label: Int, selected: T, options: List<Pair<T, Int>>, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.first { it.first == selected }.second
    Box {
        ListRow(stringResource(label), R.drawable.elym_sliders, { expanded = true }, subtitle = stringResource(selectedLabel))
        DropdownMenu(expanded, { expanded = false }, containerColor = SurfaceColor) {
            options.forEach { (option, text) ->
                DropdownMenuItem(text = { Text(stringResource(text)) }, onClick = { onSelect(option); expanded = false })
            }
        }
    }
}
