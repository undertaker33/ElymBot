package com.elymbot.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.core.contract.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID
import kotlinx.coroutines.flow.flowOf

private enum class TaskFilter(val label: Int) {
    All(R.string.elym_all), Running(R.string.elym_task_enabled), Paused(R.string.elym_task_paused),
    Completed(R.string.elym_task_ended),
}

@Composable
internal fun ScheduledTasksPage(
    model: ElymBotViewModel,
    sessionId: String,
    owner: String,
    current: Boolean,
    available: Boolean,
    back: () -> Unit,
    center: Boolean = false,
    platformId: String? = null,
    daily: Boolean = false,
    onMarket: () -> Unit = {},
    onPermissions: () -> Unit = {},
    onOpenTask: (String) -> Unit,
) {
    val service = model.service
    val plans by remember(service, sessionId, available) {
        if (available) service.scheduledTaskReadingPlans(sessionId) else flowOf(emptyMap<String, ScheduledTaskReadingPlan>())
    }.collectAsStateWithLifecycle(null)
    val readers by remember(service, sessionId, center, available, platformId) {
        if (available && center) service.scheduledReadingOptions(sessionId) else flowOf(emptyList<ScheduledReadingOption>())
    }.collectAsStateWithLifecycle(emptyList())
    val choices = readers.filter { platformId == null || it.platformId == platformId }
    var dailyOpened by rememberSaveable(sessionId, platformId) { mutableStateOf(false) }
    var picking by rememberSaveable(sessionId) { mutableStateOf(false) }
    var selectedReader by remember(sessionId, available) { mutableStateOf<ScheduledReadingOption?>(null) }
    val latestOpenTask by rememberUpdatedState(onOpenTask)
    var refresh by remember(sessionId) { mutableIntStateOf(0) }
    var filter by rememberSaveable(sessionId) { mutableStateOf(TaskFilter.All) }
    var creatingMonitor by rememberSaveable(sessionId) { mutableStateOf(false) }
    var creating by rememberSaveable(sessionId) { mutableStateOf(false) }
    var issue by remember(sessionId) { mutableStateOf<ScheduledTaskRejection?>(null) }
    var busy by remember(sessionId) { mutableStateOf(false) }
    val outcome by key(sessionId, refresh, available) {
        val updates = remember {
            if (available) service.scheduledTaskUiState(sessionId, null)
            else flowOf<ScheduledTaskUiStateResult?>(null)
        }
        updates.collectAsStateWithLifecycle(initialValue = null)
    }
    val taskState = (outcome as? ScheduledTaskUiStateResult.Visible)?.state
    val snapshot = taskState?.snapshot

    val scoped = snapshot?.tasks.orEmpty().filter { task ->
        platformId == null || plans?.get(task.id)?.let {
            it.readGrant.installationIdentity.pluginId == platformId &&
                it.kind == if (daily) ScheduledReadingKind.DAILY_BROWSING else ScheduledReadingKind.DELEGATION
        } == true
    }
    val dailyTask = if (daily) scoped.firstOrNull { task ->
        plans?.get(task.id)?.readGrant == choices.singleOrNull()?.readGrant
    } else null
    fun newTask() {
        when {
            !center -> creating = true
            dailyTask != null -> latestOpenTask(dailyTask.id)
            platformId != null && choices.size == 1 -> selectedReader = choices.single()
            else -> picking = true
        }
    }

    LaunchedEffect(current, daily, dailyTask, choices, plans, snapshot) {
        if (current && daily && !dailyOpened && snapshot != null && plans != null && choices.size == 1) {
            dailyOpened = true
            newTask()
        }
    }

    fun applyResult(result: ScheduledTaskActionResult) {
        when (result) {
            is ScheduledTaskActionResult.Saved -> {
                selectedReader = null
                creating = false
                creatingMonitor = false
                latestOpenTask(result.task.id)
            }
            is ScheduledTaskActionResult.Deleted,
            is ScheduledTaskActionResult.RunQueued,
            is ScheduledTaskActionResult.ConfirmationRequired -> Unit
            is ScheduledTaskActionResult.Rejected -> {
                if (result.reason != ScheduledTaskRejection.CONFIRMATION_DECLINED) issue = result.reason
            }
        }
    }

    fun request(action: ScheduledTaskAction, plan: ScheduledTaskReadingPlan? = null) {
        if (!current || !available || busy) return
        busy = true
        issue = null
        model.perform {
            try {
                val requestId = UUID.randomUUID().toString()
                applyResult(if (plan == null) service.requestScheduledTaskAction(sessionId, requestId, action)
                    else service.requestScheduledReadingTaskAction(sessionId, requestId, action, plan))
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back)
            Text(
                stringResource(when {
                    daily -> R.string.tc_daily
                    platformId != null -> R.string.tc_delegate
                    center -> R.string.tc_center
                    else -> R.string.elym_scheduled_tasks
                }),
                Modifier.weight(1f).semantics { heading() }, color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold,
            )
            if (snapshot != null && !daily && (platformId == null || choices.isNotEmpty())) {
                RoundAction(R.drawable.elym_plus, stringResource(R.string.elym_task_new), ::newTask, primary = true)
            }
        }
        Column(
            Modifier.fillMaxWidth().weight(1f).then(LocalPageBodyMotion.current).verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when {
                !available -> EmptyMessage(stringResource(if (sessionId.isBlank()) R.string.tc_no_main else R.string.elym_task_unavailable), R.drawable.elym_clock) {
                    if (center) {
                        Action(stringResource(R.string.elym_plugins_discover), onMarket)
                        Action(stringResource(R.string.tp_title), onPermissions)
                    }
                }
                outcome == null -> LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel(stringResource(R.string.elym_task_loading)))
                snapshot == null -> {
                    val failure = (outcome as ScheduledTaskUiStateResult.Rejected).reason
                    EmptyMessage(stringResource(failure.label), R.drawable.elym_clock) {
                        Action(stringResource(R.string.elym_retry), { refresh += 1 })
                        if (center) Action(stringResource(R.string.tp_title), onPermissions)
                    }
                }
                else -> {
                    if (owner.isNotBlank()) Text(owner, color = Muted, fontSize = 14.sp)
                    if (center && choices.isEmpty()) {
                        Group {
                            ListRow(stringResource(R.string.elym_plugins_discover), R.drawable.elym_plugin, onMarket)
                            ListRow(stringResource(R.string.tp_title), R.drawable.elym_lock, onPermissions,
                                subtitle = stringResource(R.string.tc_unavailable))
                        }
                    }
                    if (!center && !taskState.firstTaskCreated && !taskState.guideSkipped) {
                        ScheduledTaskGuide(
                            onCreate = ::newTask,
                            onSkip = {
                                model.perform {
                                    val result = service.skipScheduledTaskGuide(sessionId)
                                    if (result is ScheduledTaskUiStateResult.Rejected) issue = result.reason
                                }
                            },
                        )
                    }
                    TagStrip(rememberScrollState()) {
                        TaskFilter.entries.forEach { choice ->
                            TagChip(stringResource(choice.label), choice == filter) { filter = choice }
                        }
                    }
                    val options by remember(service, sessionId, center) {
                        if (!center) service.scheduledTaskMonitorOptions(sessionId) else flowOf(emptyList<PlatformMonitorOption>())
                    }.collectAsStateWithLifecycle(emptyList())
                    if (!center && options.isNotEmpty()) Group {
                        ListRow(stringResource(R.string.tm_create), R.drawable.elym_plus, { creatingMonitor = true })
                    }
                    if (daily && plans != null && choices.size == 1 && dailyTask == null) {
                        Action(stringResource(R.string.tc_daily), ::newTask, primary = true)
                    }
                    val tasks = scoped.filter {
                        filter == TaskFilter.All || it.filter == filter
                    }
                    if (tasks.isEmpty()) EmptyMessage(stringResource(R.string.elym_task_empty), R.drawable.elym_clock) {
                        if (!daily && filter == TaskFilter.All && (platformId == null || choices.isNotEmpty())) Action(stringResource(R.string.elym_task_new), ::newTask, primary = true)
                    } else Group {
                        tasks.forEachIndexed { index, task ->
                            if (index > 0) HorizontalDivider(color = Line)
                            val next = task.nextRunAt
                            ListRow(
                                task.title, R.drawable.elym_clock, { if (current) onOpenTask(task.id) },
                                subtitle = listOfNotNull(
                                    plans?.get(task.id)?.let {
                                        val name = pluginName(it.readGrant.installationIdentity.pluginId)
                                        if (it.kind == ScheduledReadingKind.DAILY_BROWSING) {
                                            name + " · " + stringResource(R.string.tc_daily)
                                        } else name
                                    },
                                    if (next == null) repeatLabel(task.repeatRule) else stringResource(
                                        R.string.elym_task_next_at, taskTime(next, task.timeZoneId),
                                    ),
                                ).joinToString(" · "),
                                badge = stringResource(task.statusLabel),
                            )
                        }
                    }
                }
            }
        }
    }

    if (current && available && picking) {
        Sheet(stringResource(R.string.elym_task_new), { picking = false }, maxContentHeightFraction = 0.8f) {
            if (platformId == null) {
                ListRow(stringResource(R.string.elym_scheduled_tasks), R.drawable.elym_clock, {
                    picking = false
                    creating = true
                })
                val monitors by remember(service, sessionId) {
                    service.scheduledTaskMonitorOptions(sessionId)
                }.collectAsStateWithLifecycle(emptyList())
                if (monitors.isNotEmpty()) ListRow(stringResource(R.string.tm_create), R.drawable.elym_plus, {
                    picking = false
                    creatingMonitor = true
                })
            }
            choices.forEach { option ->
                ListRow(pluginName(option.platformId), R.drawable.elym_platform, {
                    picking = false
                    selectedReader = option
                }, subtitle = option.readGrant.accountId)
            }
            if (choices.isEmpty()) {
                ListRow(stringResource(R.string.elym_plugins_discover), R.drawable.elym_plugin, { picking = false; onMarket() })
                ListRow(stringResource(R.string.tp_title), R.drawable.elym_lock, { picking = false; onPermissions() })
            }
        }
    }
    if (current && available && selectedReader != null) {
        ScheduledTaskEditor(null, busy, service, sessionId, dismiss = { selectedReader = null },
            readingOption = choices.singleOrNull { it == selectedReader },
            readingKind = if (daily) ScheduledReadingKind.DAILY_BROWSING else ScheduledReadingKind.DELEGATION,
        ) { draft, plan -> if (plan != null) request(ScheduledTaskAction.Create(draft), plan) }
    }
    if (current && available && (creating || creatingMonitor)) {
        ScheduledTaskEditor(null, busy, service, sessionId, dismiss = { creating = false; creatingMonitor = false }, createMonitor = creatingMonitor) { draft, _ ->
            request(ScheduledTaskAction.Create(draft))
        }
    }
    issue?.takeIf { current }?.let { rejection ->
        ElymDialog(
            onDismissRequest = { issue = null },
            message = stringResource(rejection.label),
            confirmLabel = stringResource(R.string.elym_close),
            onConfirm = { issue = null },
        )
    }
}

@Composable
internal fun ScheduledTaskDetailPage(
    model: ElymBotViewModel,
    sessionId: String,
    taskId: String,
    current: Boolean,
    available: Boolean,
    back: () -> Unit,
) {
    val service = model.service
    val plans by remember(service, sessionId, available) {
        if (available) service.scheduledTaskReadingPlans(sessionId) else flowOf(emptyMap<String, ScheduledTaskReadingPlan>())
    }.collectAsStateWithLifecycle(null)
    val plan = plans?.get(taskId)
    val latestBack by rememberUpdatedState(back)
    var refresh by remember(sessionId, taskId) { mutableIntStateOf(0) }
    var editing by remember(sessionId, taskId, available) { mutableStateOf<ScheduledTask?>(null) }
    var deleting by remember(sessionId, taskId) { mutableStateOf<ScheduledTask?>(null) }
    var issue by remember(sessionId, taskId) { mutableStateOf<ScheduledTaskRejection?>(null) }
    var busy by remember(sessionId, taskId) { mutableStateOf(false) }
    val outcome by key(sessionId, taskId, refresh, available) {
        val updates = remember {
            if (available) service.scheduledTaskUiState(sessionId, taskId)
            else flowOf<ScheduledTaskUiStateResult?>(null)
        }
        updates.collectAsStateWithLifecycle(initialValue = null)
    }
    val snapshot = (outcome as? ScheduledTaskUiStateResult.Visible)?.state?.snapshot
    val selected = snapshot?.tasks?.firstOrNull { it.id == taskId }

    fun applyResult(result: ScheduledTaskActionResult) {
        when (result) {
            is ScheduledTaskActionResult.Saved -> editing = null
            is ScheduledTaskActionResult.Deleted -> if (result.taskId == taskId) latestBack()
            is ScheduledTaskActionResult.RunQueued,
            is ScheduledTaskActionResult.ConfirmationRequired -> Unit
            is ScheduledTaskActionResult.Rejected -> {
                if (result.reason != ScheduledTaskRejection.CONFIRMATION_DECLINED) issue = result.reason
            }
        }
    }

    fun request(action: ScheduledTaskAction, plan: ScheduledTaskReadingPlan? = null) {
        if (!current || !available || busy) return
        busy = true
        issue = null
        model.perform {
            try {
                val requestId = UUID.randomUUID().toString()
                applyResult(if (plan == null) service.requestScheduledTaskAction(sessionId, requestId, action)
                    else service.requestScheduledReadingTaskAction(sessionId, requestId, action, plan))
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back)
            Text(
                stringResource(R.string.elym_task_detail),
                Modifier.weight(1f).semantics { heading() }, color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold,
            )
        }
        Column(
            Modifier.fillMaxWidth().weight(1f).then(LocalPageBodyMotion.current).verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when {
                !available -> EmptyMessage(stringResource(R.string.elym_task_unavailable), R.drawable.elym_clock)
                outcome == null -> LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel(stringResource(R.string.elym_task_loading)))
                snapshot == null -> {
                    val failure = (outcome as ScheduledTaskUiStateResult.Rejected).reason
                    EmptyMessage(stringResource(failure.label), R.drawable.elym_clock) {
                        Action(stringResource(R.string.elym_retry), { refresh += 1 })
                    }
                }
                selected == null -> EmptyMessage(stringResource(R.string.elym_task_not_found), R.drawable.elym_clock)
                plans == null -> LinearProgressIndicator()
                else -> ScheduledTaskDetail(
                    selected, snapshot.runs, busy, readingPlan = plan,
                    counts = readingRunCounts(service, sessionId, plan),
                    onRun = { request(ScheduledTaskAction.RunNow(selected.id, selected.revision)) },
                    onToggle = {
                        when (selected.state) {
                            ScheduledTaskState.COMPLETED -> editing = selected
                            ScheduledTaskState.RUNNING -> request(ScheduledTaskAction.Pause(selected.id, selected.revision))
                            else -> request(ScheduledTaskAction.Resume(selected.id, selected.revision))
                        }
                    },
                    onEdit = { editing = selected },
                    onDelete = { deleting = selected },
                    onComplete = { request(ScheduledTaskAction.Complete(selected.id, selected.revision)) },
                )
            }
        }
    }

    editing?.takeIf { current && available }?.let { original ->
        val originalPlan = remember(original) { plan }
        if (originalPlan != plan || selected?.revision != original.revision) {
            LaunchedEffect(original) {
                editing = null
                issue = ScheduledTaskRejection.REVISION_CONFLICT
            }
            return@let
        }
        val readers by remember(service, sessionId, plan) {
            if (plan != null) service.scheduledReadingOptions(sessionId) else flowOf(emptyList<ScheduledReadingOption>())
        }.collectAsStateWithLifecycle(emptyList())
        val activeReader = readers.singleOrNull { it.readGrant == plan?.readGrant }
        ScheduledTaskEditor(original, busy, service, sessionId, dismiss = { editing = null },
            readingOption = activeReader,
            readingKind = plan?.kind, existingPlan = plan,
        ) { draft, updatedPlan ->
            request(
                if (original.state == ScheduledTaskState.COMPLETED) {
                    ScheduledTaskAction.Resume(original.id, original.revision, draft)
                } else ScheduledTaskAction.Update(original.id, original.revision, draft),
                updatedPlan,
            )
        }
    }
    deleting?.takeIf { current && available }?.let { task ->
        ElymDialog(
            onDismissRequest = { deleting = null },
            title = stringResource(R.string.elym_task_delete),
            message = task.title,
            confirmLabel = stringResource(R.string.elym_task_delete),
            onConfirm = {
                deleting = null
                request(ScheduledTaskAction.Delete(task.id, task.revision))
            },
            confirmDanger = true,
            dismissLabel = stringResource(R.string.elym_cancel),
            onDismissAction = { deleting = null },
        )
    }
    issue?.takeIf { current }?.let { rejection ->
        ElymDialog(
            onDismissRequest = { issue = null },
            message = stringResource(rejection.label),
            confirmLabel = stringResource(R.string.elym_close),
            onConfirm = { issue = null },
        )
    }
}

@Composable
private fun ScheduledTaskGuide(onCreate: () -> Unit, onSkip: () -> Unit) {
    GuideStrip(
        title = stringResource(R.string.elym_task_first),
        actionLabel = stringResource(R.string.elym_task_new),
        onAction = onCreate,
        onDismiss = onSkip,
    )
}

@Composable
internal fun ScheduledTaskChatEntry(title: String, enabled: Boolean, task: ScheduledTask?, onOpen: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, Modifier.weight(1f, fill = false), color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        task?.let { Text(stringResource(it.statusLabel), color = Muted) }
        Action(stringResource(R.string.elym_task_card_view), onOpen, enabled = enabled)
    }
}

@Composable
internal fun ScheduledTaskChatDetail(
    service: ElymBotUiService,
    sessionId: String,
    taskId: String,
    onDismiss: () -> Unit,
) {
    val outcome by remember(service, sessionId, taskId) {
        service.scheduledTaskUiState(sessionId, taskId)
    }.collectAsStateWithLifecycle(initialValue = null)

    Sheet(
        stringResource(R.string.elym_task_detail), onDismiss,
        maxContentHeightFraction = 0.88f, deliberateSwipe = true,
    ) {
        when (val result = outcome) {
            null -> LinearProgressIndicator(
                Modifier.fillMaxWidth().semanticsLabel(stringResource(R.string.elym_task_loading)),
            )
            is ScheduledTaskUiStateResult.Rejected -> EmptyMessage(stringResource(result.reason.label), R.drawable.elym_clock)
            is ScheduledTaskUiStateResult.Visible -> {
                val snapshot = result.state.snapshot
                val task = snapshot.tasks.firstOrNull { it.id == taskId }
                if (task == null) {
                    EmptyMessage(stringResource(R.string.elym_task_not_found), R.drawable.elym_clock)
                } else {
                    val plans by remember(service, sessionId) {
                        service.scheduledTaskReadingPlans(sessionId)
                    }.collectAsStateWithLifecycle(emptyMap())
                    val plan = plans[taskId]
                    ScheduledTaskDetailContent(task, snapshot.runs, plan, readingRunCounts(service, sessionId, plan))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScheduledTaskDetail(
    task: ScheduledTask,
    runs: List<ScheduledTaskRunRecord>,
    busy: Boolean,
    onRun: () -> Unit,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onComplete: (() -> Unit)? = null,
    readingPlan: ScheduledTaskReadingPlan? = null,
    counts: Map<String, ScheduledReadingRunCounts> = emptyMap(),
) {
    ScheduledTaskDetailContent(task, runs, readingPlan, counts) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (task.state == ScheduledTaskState.RUNNING || task.state == ScheduledTaskState.PAUSED) {
                Action(stringResource(R.string.elym_task_run_now), onRun, primary = true, enabled = !busy)
            }
            val toggle = when (task.state) {
                ScheduledTaskState.RUNNING -> R.string.elym_task_pause
                ScheduledTaskState.COMPLETED -> R.string.task_restart
                else -> R.string.elym_task_resume
            }
            Action(stringResource(toggle), onToggle, enabled = !busy)
            if (task.state != ScheduledTaskState.COMPLETED) {
                Action(stringResource(R.string.elym_task_edit), onEdit, enabled = !busy)
                if (onComplete != null) Action(stringResource(R.string.task_complete), onComplete, enabled = !busy)
            }
        }
    }
    Action(stringResource(R.string.elym_task_delete), onDelete, danger = true, enabled = !busy)
}

@Composable
private fun readingRunCounts(
    service: ElymBotUiService,
    sessionId: String,
    plan: ScheduledTaskReadingPlan?,
): Map<String, ScheduledReadingRunCounts> {
    if (plan == null) return emptyMap()
    return remember(service, sessionId) {
        service.scheduledReadingRunCounts(sessionId)
    }.collectAsStateWithLifecycle(emptyMap()).value
}

@Composable
private fun ScheduledTaskDetailContent(
    task: ScheduledTask,
    runs: List<ScheduledTaskRunRecord>,
    readingPlan: ScheduledTaskReadingPlan? = null,
    counts: Map<String, ScheduledReadingRunCounts> = emptyMap(),
    actions: @Composable () -> Unit = {},
) {
    Text(task.title, color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
    Text(stringResource(task.statusLabel), color = Muted, fontSize = 14.sp)
    actions()
    readingPlan?.let { ReadingSummary(it) }
    TaskDetails(task.prompt, task.startLocalDateTime.toString().replace('T', ' '), task.timeZoneId, task.repeatRule,
        task.endCondition, if (readingPlan == null) R.string.elym_prompt else R.string.tc_content)
    TaskBindings(task.monitor, task.target, task.grants, task.agentCompletionCondition)
    task.completedAt?.let { Text(stringResource(R.string.task_completed_at, taskTime(it, task.timeZoneId)), color = Muted) }
    task.completionReason?.let { reason ->
        val label = when (reason) {
            "USER_COMPLETED" -> R.string.task_user_done
            "AGENT_COMPLETED" -> R.string.task_agent_done
            "DATE_REACHED" -> R.string.task_date_done
            "COUNT_REACHED" -> R.string.task_count_done
            "ACTION_SUCCEEDED" -> R.string.elym_task_run_succeeded
            "MONITOR_COMPLETED" -> R.string.task_monitor_done
            else -> null
        }
        Text(if (label == null) reason else stringResource(label), color = Muted)
    }
    task.nextRunAt?.let { Text(stringResource(R.string.elym_task_next_at, taskTime(it, task.timeZoneId)), color = Muted) }
    Text(stringResource(if (task.creationSource == ScheduledTaskCreationSource.APP) R.string.elym_task_origin_app else R.string.elym_task_origin_agent), color = Muted)
    Section(stringResource(R.string.elym_task_runs)) {
        val latest = runs.filter { it.taskId == task.id }.sortedByDescending { it.triggeredAt }.take(6)
        if (latest.isEmpty()) EmptyMessage(stringResource(R.string.elym_task_no_runs), R.drawable.elym_clock)
        latest.forEachIndexed { index, run ->
            if (index > 0) HorizontalDivider(color = Line)
            val plannedAt = run.plannedAt
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(taskTime(run.triggeredAt, task.timeZoneId), color = Ink)
                Text(stringResource(run.status.label), color = if (run.status == ScheduledTaskRunStatus.FAILED) Danger else Muted)
                counts[run.runId]?.let { count ->
                    val statusLabel = when (count.status) {
                        ScheduledReadingRunStatus.COMPLETE -> R.string.tc_complete
                        ScheduledReadingRunStatus.INSUFFICIENT -> R.string.tc_insufficient
                        ScheduledReadingRunStatus.READ_FAILED -> R.string.tc_read_failed
                        ScheduledReadingRunStatus.SELECTION_FAILED -> R.string.tc_selection_failed
                        ScheduledReadingRunStatus.SUMMARY_FAILED -> R.string.tc_summary_failed
                    }
                    Text(stringResource(statusLabel), color = if (count.status == ScheduledReadingRunStatus.COMPLETE) Ink else Danger)
                    val matched = count.matchCount
                    Text(if (matched == null) stringResource(R.string.tc_read_count, count.readCount)
                        else stringResource(R.string.tc_read_matches, count.readCount, matched), color = Ink)
                    count.summary?.takeIf { it.isNotBlank() }?.let { Text(it, color = Ink) }
                }
                if (plannedAt != null) Text(stringResource(R.string.elym_task_planned_at, taskTime(plannedAt, task.timeZoneId)), color = Muted)
                else if (run.origin == ScheduledTaskRunOrigin.MANUAL) Text(stringResource(R.string.elym_task_manual), color = Muted)
                run.actionReceipts.forEach { receipt ->
                    val status = when (receipt.status) {
                        ScheduledTaskActionStatus.PENDING -> R.string.task_pending
                        ScheduledTaskActionStatus.SUCCEEDED -> R.string.elym_task_run_succeeded
                        ScheduledTaskActionStatus.FAILED -> R.string.elym_task_run_failed
                        ScheduledTaskActionStatus.UNKNOWN -> R.string.task_unknown
                    }
                    Text(listOfNotNull(receipt.contentId, stringResource(status)).joinToString(" · "), color = Muted)
                }
                run.failureKind?.let { Text(stringResource(it.label), color = Danger) }
            }
        }
    }
}

@Composable
internal fun ScheduledTaskConfirmation(
    service: ElymBotUiService,
    sessionId: String,
    confirmation: ScheduledTaskActionResult.ConfirmationRequired,
    busy: Boolean,
    onDecision: (Boolean) -> Unit,
) {
    var loaded by remember(sessionId, confirmation.confirmationId) { mutableStateOf(false) }
    var readingPlan by remember(sessionId, confirmation.confirmationId) { mutableStateOf<ScheduledTaskReadingPlan?>(null) }
    var failed by remember(sessionId, confirmation.confirmationId) { mutableStateOf(false) }
    LaunchedEffect(service, sessionId, confirmation.confirmationId) {
        try {
            readingPlan = service.scheduledTaskPendingReadingPlan(sessionId, confirmation.confirmationId)
            loaded = true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    Sheet(
        stringResource(confirmation.summary.action.label), { if (!busy) onDecision(false) },
        maxContentHeightFraction = 0.88f, deliberateSwipe = true,
    ) {
        Text(confirmation.summary.title, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        val draft = when (val action = confirmation.requestedAction) {
            is ScheduledTaskAction.Create -> action.draft
            is ScheduledTaskAction.Update -> action.draft
            is ScheduledTaskAction.Resume -> action.draft
            else -> null
        }
        if (failed) Text(stringResource(R.string.elym_task_store_unavailable), color = Danger)
        else if (!loaded) LinearProgressIndicator()
        readingPlan?.let { ReadingSummary(it) }
        draft?.let { TaskBindings(it.monitor, it.target, it.grants, it.agentCompletionCondition) }
        draft?.let { TaskDetails(it.prompt, it.startLocalDateTime.toString().replace('T', ' '), it.timeZoneId, it.repeatRule, it.endCondition,
            if (readingPlan == null) R.string.elym_prompt else R.string.tc_content) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(stringResource(R.string.elym_task_approve), { onDecision(true) }, primary = true, enabled = loaded && !busy)
            Action(stringResource(R.string.elym_task_decline), { onDecision(false) }, enabled = !busy)
        }
    }
}

@Composable
private fun TaskDetails(prompt: String, start: String, zone: String, rule: ScheduledTaskRepeatRule, end: ScheduledTaskEndCondition,
    promptLabel: Int = R.string.elym_prompt,
) {
    Section(stringResource(promptLabel)) {
        Text(prompt, Modifier.padding(14.dp), color = Ink, fontSize = 15.sp, lineHeight = 22.sp)
    }
    Section(stringResource(R.string.elym_task_plan)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(stringResource(R.string.elym_task_start_at, start), color = Ink)
            Text(stringResource(R.string.elym_task_timezone_value, zone), color = Ink)
            Text(repeatLabel(rule), color = Ink)
            if (rule != ScheduledTaskRepeatRule.Once) {
                Text(when (end) {
                    ScheduledTaskEndCondition.Never -> stringResource(R.string.elym_task_no_end)
                    is ScheduledTaskEndCondition.OnDate -> stringResource(R.string.elym_task_until, end.date.toString())
                    is ScheduledTaskEndCondition.AfterOccurrences -> pluralStringResource(R.plurals.elym_task_after_runs, end.count, end.count)
                }, color = Ink)
            }
        }
    }
}

@Composable
private fun repeatLabel(rule: ScheduledTaskRepeatRule): String = when (rule) {
    ScheduledTaskRepeatRule.Once -> stringResource(R.string.elym_task_once)
    ScheduledTaskRepeatRule.Daily -> stringResource(R.string.elym_task_daily)
    ScheduledTaskRepeatRule.Weekly -> stringResource(R.string.elym_task_weekly)
    is ScheduledTaskRepeatRule.IntervalHours -> pluralStringResource(R.plurals.elym_task_every_hours, rule.hours, rule.hours)
}

internal fun taskTime(at: Instant, zone: String): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(ZoneId.of(zone)).format(at)

private val ScheduledTask.filter: TaskFilter get() = when (state) {
    ScheduledTaskState.RUNNING -> TaskFilter.Running
    ScheduledTaskState.PAUSED -> TaskFilter.Paused
    ScheduledTaskState.DEPENDENCY_MISSING -> TaskFilter.Paused
    ScheduledTaskState.COMPLETED -> TaskFilter.Completed
}

internal val ScheduledTask.statusLabel: Int get() = filter.label

private val ScheduledTaskActionKind.label: Int get() = when (this) {
    ScheduledTaskActionKind.COMPLETE -> R.string.task_complete
    ScheduledTaskActionKind.CREATE -> R.string.elym_task_new
    ScheduledTaskActionKind.UPDATE -> R.string.elym_task_edit
    ScheduledTaskActionKind.PAUSE -> R.string.elym_task_pause
    ScheduledTaskActionKind.RESUME -> R.string.elym_task_resume
    ScheduledTaskActionKind.DELETE -> R.string.elym_task_delete
    ScheduledTaskActionKind.RUN_NOW -> R.string.elym_task_run_now
}

internal val ScheduledTaskRejection.label: Int get() = when (this) {
    ScheduledTaskRejection.UNAUTHORIZED, ScheduledTaskRejection.INACTIVE_INSTALLATION -> R.string.elym_task_unavailable
    ScheduledTaskRejection.TASK_NOT_FOUND -> R.string.elym_task_not_found
    ScheduledTaskRejection.REVISION_CONFLICT, ScheduledTaskRejection.IDEMPOTENCY_CONFLICT -> R.string.elym_task_changed
    ScheduledTaskRejection.INVALID_INPUT -> R.string.elym_invalid_input
    ScheduledTaskRejection.TASK_NOT_ENABLED -> R.string.elym_task_paused
    ScheduledTaskRejection.CONFIRMATION_EXPIRED -> R.string.elym_task_confirmation_expired
    ScheduledTaskRejection.CONFIRMATION_DECLINED -> R.string.elym_task_decline
    ScheduledTaskRejection.STORE_UNAVAILABLE -> R.string.elym_task_store_unavailable
}

private val ScheduledTaskRunStatus.label: Int get() = when (this) {
    ScheduledTaskRunStatus.QUEUED -> R.string.elym_task_run_queued
    ScheduledTaskRunStatus.RUNNING -> R.string.elym_task_run_running
    ScheduledTaskRunStatus.SUCCEEDED -> R.string.elym_task_run_succeeded
    ScheduledTaskRunStatus.FAILED -> R.string.elym_task_run_failed
    ScheduledTaskRunStatus.CANCELLED -> R.string.elym_task_run_cancelled
    ScheduledTaskRunStatus.MISSED -> R.string.elym_task_run_missed
    ScheduledTaskRunStatus.STALE -> R.string.elym_task_run_stale
}

private val ScheduledTaskRunFailureKind.label: Int get() = when (this) {
    ScheduledTaskRunFailureKind.HOST_REJECTED -> R.string.elym_task_host_rejected
    ScheduledTaskRunFailureKind.AGENT_FAILED -> R.string.elym_reply_failed
    ScheduledTaskRunFailureKind.USER_CANCELLED -> R.string.elym_task_user_cancelled
    ScheduledTaskRunFailureKind.TASK_CHANGED -> R.string.elym_task_changed
    ScheduledTaskRunFailureKind.TASK_PAUSED -> R.string.elym_task_paused
    ScheduledTaskRunFailureKind.PLUGIN_REPLACED -> R.string.elym_task_plugin_replaced
    ScheduledTaskRunFailureKind.UNKNOWN -> R.string.elym_task_failure_unknown
}

@Composable
internal fun TaskBindings(
    monitor: ScheduledTaskMonitor?,
    target: ScheduledTaskTarget?,
    grants: List<ScheduledTaskToolGrant>,
    condition: String?,
    showMode: Boolean = true,
) {
    fun MessageRoute.location() =
        listOfNotNull(channelId, accountId, conversationId, actorId, contentId, threadId).joinToString(" · ")
    monitor?.let {
        if (showMode) Text(stringResource(if (it.mode == ScheduledTaskMonitorMode.NEXT_CHANGE) R.string.task_next else R.string.task_every), color = Ink)
        Text(stringResource(R.string.task_source, it.source.location()), color = Muted)
        Text(stringResource(R.string.task_check, it.checkTool.toolId), color = Muted)
        Text(stringResource(R.string.task_action, it.actionTool.toolId), color = Muted)
    }
    listOfNotNull(target, monitor?.target).distinct().forEach {
        val position = listOfNotNull(
            it.route.location(), it.reference?.rootMessageId, it.reference?.parentMessageId,
            it.reference?.messageId, it.mentionAccountId,
        ).joinToString(" · ")
        Text(stringResource(R.string.task_target, position), color = Muted)
    }
    grants.forEach {
        Text(stringResource(R.string.task_grant, listOfNotNull(it.toolId, it.accountId).joinToString(" · ")), color = Ink)
    }
    condition?.let { Text(stringResource(R.string.task_condition_value, it), color = Ink) }
}
