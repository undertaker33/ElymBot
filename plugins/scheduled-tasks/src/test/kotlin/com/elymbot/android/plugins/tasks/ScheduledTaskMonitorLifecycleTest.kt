package com.elymbot.android.plugins.tasks

import com.elymbot.core.contract.*
import java.time.Instant
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class ScheduledTaskMonitorLifecycleTest {
    private val installation = ToolInstallationIdentity("scheduled-tasks", "task-install")
    private val platform = ToolInstallationIdentity("bilibili", "platform-install")
    private val start = Instant.parse("2026-11-23T10:00:00Z")
    private val source = MessageRoute("bilibili", "author", "owner", "author", platform, PlatformMessageScene.CONTENT)
    private val target = ScheduledTaskTarget(platform, MessageRoute("bilibili", "comments", "owner",
        installationIdentity = platform, scene = PlatformMessageScene.COMMENT), mentionAccountId = "recipient")
    private val monitor = ScheduledTaskMonitor(source, ScheduledTaskToolGrant(platform, "check", "owner", ScheduledTaskGrantOrigin.APP_MAIN),
        ScheduledTaskToolGrant(platform, "comment", "owner", ScheduledTaskGrantOrigin.APP_MAIN), ScheduledTaskMonitorMode.NEXT_CHANGE, target)

    private fun task() = TaskRecord("task", 1, "Review", "Write a comment", LocalDateTime.parse("2026-11-23T10:00"),
        "UTC", TaskRepeatRule(TaskRepeatKind.INTERVAL_HOURS, 1), TaskEndCondition(TaskEndKind.NEVER), true,
        start.minusSeconds(1), TaskCreationSource.APP, start.minusSeconds(1), start.minusSeconds(1),
        monitor = monitor, grants = listOf(monitor.checkTool, monitor.actionTool))

    private fun item(id: String, actor: String = "author") = PlatformMonitorItem(
        source.copy(conversationId = "video-$id", actorId = actor, contentId = id), id, start.toEpochMilli(),
    )

    @Test
    fun baselineAuthorCheckAndEventPollingShareDeduplication() {
        val repository = InMemoryScheduledTaskRepository(TaskStoreState(tasks = mapOf("task" to task())))
        val scheduler = ScheduledTaskScheduler(repository, installation)
        val initial = scheduler.monitorChecks(installation, start).single()
        assertTrue(scheduler.recordMonitorCheck(installation, initial,
            PlatformMonitorResult.Changes(listOf(item("old")), "cursor-0"), start).isEmpty())
        val signal = scheduler.activeMonitors(installation).single()
        val runs = scheduler.recordMonitorCheck(installation, signal,
            PlatformMonitorResult.Changes(listOf(item("bad", "other"), item("new")), "cursor-1"), start.plusSeconds(1))
        assertEquals(1, runs.size)
        assertEquals("new", runs.single().contentId)
        assertEquals("new", runs.single().target?.route?.contentId)
        assertEquals("recipient", runs.single().target?.mentionAccountId)
        scheduler.recordMonitorCheck(installation, signal, PlatformMonitorResult.Changes(listOf(item("new")), "cursor-1"), start.plusSeconds(2))
        val poll = scheduler.activeMonitors(installation).single()
        scheduler.recordMonitorCheck(installation, poll, PlatformMonitorResult.Changes(listOf(item("new")), "cursor-2"), start.plusSeconds(3))
        assertEquals(1, repository.snapshot().runs.size)
        assertEquals(1, repository.snapshot().tasks.getValue("task").acceptedCount)
    }

    @Test
    fun unknownDeliveryDoesNotCompleteOrRetryAndConfirmedReceiptCompletes() {
        val repository = InMemoryScheduledTaskRepository(TaskStoreState(tasks = mapOf("task" to task())))
        val scheduler = ScheduledTaskScheduler(repository, installation)
        scheduler.recordMonitorCheck(installation, scheduler.monitorChecks(installation, start).single(), PlatformMonitorResult.NoChange, start)
        val request = scheduler.recordMonitorCheck(installation, scheduler.activeMonitors(installation).single(),
            PlatformMonitorResult.Changes(listOf(item("new")), "next"), start.plusSeconds(1)).single()
        val receipt = ScheduledTaskRunReceipt("task", request.runId, request.occurrenceId, ScheduledTaskRunStatus.RUNNING, start)
        scheduler.recordRunReceipt(installation, receipt)
        val unknown = ScheduledTaskActionReceipt("new", ScheduledTaskActionStatus.UNKNOWN,
            PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST), "action-1")
        scheduler.recordRunReceipt(installation, receipt.copy(status = ScheduledTaskRunStatus.FAILED, actionReceipts = listOf(unknown)))
        assertEquals(ScheduledTaskState.RUNNING, repository.snapshot().tasks.getValue("task").state)
        scheduler.recordMonitorCheck(installation, scheduler.activeMonitors(installation).single(), PlatformMonitorResult.NoChange, start.plusSeconds(3600))
        assertEquals(1, repository.snapshot().runs.size)
        val delivered = unknown.copy(status = ScheduledTaskActionStatus.SUCCEEDED, delivery = PlatformDeliveryResult.Delivered("remote"))
        scheduler.recordRunReceipt(installation, receipt.copy(status = ScheduledTaskRunStatus.SUCCEEDED, actionReceipts = listOf(delivered)))
        val completed = repository.snapshot().tasks.getValue("task")
        assertEquals(ScheduledTaskState.COMPLETED, completed.state)
        assertEquals("MONITOR_COMPLETED", completed.completionReason)
        assertNotNull(completed.completedAt)
    }

    @Test
    fun countIncludesFailedScheduledRunsAndDependencyRecoveryDoesNotRevivePausedTasks() {
        val counted = task().copy(monitor = null, target = null, grants = emptyList(),
            endCondition = TaskEndCondition(TaskEndKind.COUNT, occurrenceCount = 2))
        val repository = InMemoryScheduledTaskRepository(TaskStoreState(tasks = mapOf("task" to counted)))
        val scheduler = ScheduledTaskScheduler(repository, installation)
        for (offset in listOf(0L, 3600L)) {
            val now = start.plusSeconds(offset)
            val request = scheduler.collectPendingRuns(now, installation).single()
            val receipt = ScheduledTaskRunReceipt("task", request.runId, request.occurrenceId, ScheduledTaskRunStatus.RUNNING, now)
            scheduler.recordRunReceipt(installation, receipt)
            scheduler.recordRunReceipt(installation, receipt.copy(status = ScheduledTaskRunStatus.FAILED))
        }
        assertEquals(ScheduledTaskState.COMPLETED, repository.snapshot().tasks.getValue("task").state)
        assertNull(scheduler.nextWakeAt(start.plusSeconds(7200), installation))
        repository.transact { state -> state.copy(tasks = mapOf("task" to counted.copy(enabled = false, state = ScheduledTaskState.PAUSED))) to Unit }
        scheduler.setDependencyAvailability(installation, "task", 1, true, null, start)
        assertEquals(ScheduledTaskState.PAUSED, repository.snapshot().tasks.getValue("task").state)
    }

    @Test
    fun completedTaskRequiresNewFutureTriggerAndKeepsHistory() = kotlinx.coroutines.runBlocking {
        val repository = InMemoryScheduledTaskRepository(TaskStoreState(tasks = mapOf("task" to task().copy(monitor = null))))
        val clock = java.time.Clock.fixed(start, java.time.ZoneOffset.UTC)
        val handle = ScheduledTasksPluginHandleImpl(repository, installation, clock)
        val access = ScheduledTaskAccessContext(ScheduledTaskAccessOrigin.APP_UI_MAIN, "main", "local-user", ToolScope.MAIN_SESSION, installation)
        val done = handle.requestAction(access, "complete", ScheduledTaskAction.Complete("task", 1)) as ScheduledTaskActionResult.Saved
        val rejected = handle.requestAction(access, "resume-without-schedule", ScheduledTaskAction.Resume("task", done.task.revision))
        assertEquals(ScheduledTaskRejection.INVALID_INPUT, (rejected as ScheduledTaskActionResult.Rejected).reason)
        val draft = ScheduledTaskDraft("Review", "Review", LocalDateTime.parse("2026-11-24T10:00"), "UTC",
            ScheduledTaskRepeatRule.Once, ScheduledTaskEndCondition.Never)
        val resumed = handle.requestAction(access, "resume-new-schedule", ScheduledTaskAction.Resume("task", done.task.revision, draft)) as ScheduledTaskActionResult.Saved
        assertEquals(ScheduledTaskState.RUNNING, resumed.task.state)
        assertNull(resumed.task.completedAt)
    }

    @Test
    fun oversizedPageDoesNotAdvanceCursorAndBoundedPagesAreAdmitted() {
        val every = task().copy(monitor = monitor.copy(mode = ScheduledTaskMonitorMode.EVERY_CHANGE))
        val repository = InMemoryScheduledTaskRepository(TaskStoreState(tasks = mapOf("task" to every)))
        val scheduler = ScheduledTaskScheduler(repository, installation)
        scheduler.recordMonitorCheck(installation, scheduler.monitorChecks(installation, start).single(),
            PlatformMonitorResult.NoChange, start)
        val check = scheduler.activeMonitors(installation).single()
        val items = (1..101).map { item("video-$it") }
        assertTrue(scheduler.recordMonitorCheck(installation, check,
            PlatformMonitorResult.Changes(items, "cursor-101"), start.plusSeconds(1)).isEmpty())
        val rejected = repository.snapshot().tasks.getValue("task")
        assertNull(rejected.monitorCursor)
        assertEquals("MONITOR_BATCH_TOO_LARGE", rejected.dependencyReason)
        assertTrue(repository.snapshot().runs.isEmpty())
        scheduler.recordMonitorCheck(installation, check, PlatformMonitorResult.Changes(items.take(100), "cursor-100"), start.plusSeconds(2))
        val next = scheduler.activeMonitors(installation).single()
        scheduler.recordMonitorCheck(installation, next, PlatformMonitorResult.Changes(items.takeLast(1), "cursor-101"), start.plusSeconds(3))
        assertEquals(101, repository.snapshot().runs.size)
        assertEquals("cursor-101", repository.snapshot().tasks.getValue("task").monitorCursor)
    }

    @Test
    fun mixedReceiptsRetryOnlyConfirmedFailuresAcrossRestart() {
        val directory = java.nio.file.Files.createTempDirectory("scheduled-task-retry").toFile()
        try {
            val repository = FileScheduledTaskRepository(directory)
            repository.transact { state -> state.copy(tasks = mapOf("task" to task())) to Unit }
            val scheduler = ScheduledTaskScheduler(repository, installation)
            scheduler.recordMonitorCheck(installation, scheduler.monitorChecks(installation, start).single(), PlatformMonitorResult.NoChange, start)
            val request = scheduler.recordMonitorCheck(installation, scheduler.activeMonitors(installation).single(),
                PlatformMonitorResult.Changes(listOf(item("new")), "cursor"), start.plusSeconds(1)).single()
            val receipt = ScheduledTaskRunReceipt("task", request.runId, request.occurrenceId, ScheduledTaskRunStatus.RUNNING, start)
            scheduler.recordRunReceipt(installation, receipt)
            val actions = listOf(
                ScheduledTaskActionReceipt("new", ScheduledTaskActionStatus.SUCCEEDED, PlatformDeliveryResult.Delivered("remote"), "sent"),
                ScheduledTaskActionReceipt("new", ScheduledTaskActionStatus.UNKNOWN, PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST), "unknown"),
                ScheduledTaskActionReceipt("new", ScheduledTaskActionStatus.FAILED, PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, true), "retry"),
                ScheduledTaskActionReceipt("new", ScheduledTaskActionStatus.FAILED, PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, false), "denied"),
            )
            scheduler.recordRunReceipt(installation, receipt.copy(status = ScheduledTaskRunStatus.FAILED, actionReceipts = actions))
            val restarted = ScheduledTaskScheduler(FileScheduledTaskRepository(directory), installation)
            val retry = restarted.recordMonitorCheck(installation, restarted.activeMonitors(installation).single(),
                PlatformMonitorResult.NoChange, start.plusSeconds(2)).single()
            assertEquals(setOf("retry"), retry.retryActionIds)
            val stored = FileScheduledTaskRepository(directory).snapshot().runs.getValue(retry.runId)
            assertEquals(actions, stored.actionReceipts)
            assertEquals(setOf("retry"), stored.retryActionIds)
            restarted.recordMonitorCheck(installation, restarted.activeMonitors(installation).single(),
                PlatformMonitorResult.NoChange, start.plusSeconds(3))
            assertEquals(2, FileScheduledTaskRepository(directory).snapshot().runs.size)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun oneTimeTaskCompletesOnlyAfterRequiredDelivery() = kotlinx.coroutines.runBlocking {
        val once = task().copy(monitor = null, target = target, repeatRule = TaskRepeatRule(TaskRepeatKind.ONCE))
        val repository = InMemoryScheduledTaskRepository(TaskStoreState(tasks = mapOf("task" to once)))
        val scheduler = ScheduledTaskScheduler(repository, installation)
        val request = scheduler.collectPendingRuns(start, installation).single()
        val receipt = ScheduledTaskRunReceipt("task", request.runId, request.occurrenceId, ScheduledTaskRunStatus.RUNNING, start)
        scheduler.recordRunReceipt(installation, receipt)
        assertEquals(ScheduledTaskState.RUNNING, repository.snapshot().tasks.getValue("task").state)
        scheduler.recordRunReceipt(installation, receipt.copy(status = ScheduledTaskRunStatus.FAILED))
        assertEquals(ScheduledTaskState.RUNNING, repository.snapshot().tasks.getValue("task").state)
        val successful = ScheduledTaskActionReceipt(null, ScheduledTaskActionStatus.SUCCEEDED, PlatformDeliveryResult.Delivered("remote"), "action")
        val handle = ScheduledTasksPluginHandleImpl(repository, installation, java.time.Clock.fixed(start, java.time.ZoneOffset.UTC))
        val access = ScheduledTaskAccessContext(ScheduledTaskAccessOrigin.APP_UI_MAIN, "main", "local-user", ToolScope.MAIN_SESSION, installation)
        val manual = handle.requestAction(access, "retry-manually", ScheduledTaskAction.RunNow("task", 1)) as ScheduledTaskActionResult.RunQueued
        val manualReceipt = receipt.copy(runId = manual.run.runId, occurrenceId = null)
        scheduler.recordRunReceipt(installation, manualReceipt)
        scheduler.recordRunReceipt(installation, manualReceipt.copy(status = ScheduledTaskRunStatus.SUCCEEDED, actionReceipts = listOf(successful)))
        assertEquals(ScheduledTaskState.COMPLETED, repository.snapshot().tasks.getValue("task").state)
    }
}
