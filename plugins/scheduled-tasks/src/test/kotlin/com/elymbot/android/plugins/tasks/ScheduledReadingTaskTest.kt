package com.elymbot.android.plugins.tasks

import com.elymbot.core.contract.*
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledReadingTaskTest {
    private val installation = ToolInstallationIdentity("scheduled-tasks", "tasks")
    private val platform = ToolInstallationIdentity("community", "installed")
    private val read = ScheduledTaskToolGrant(platform, "read", "account")
    private val plan = ScheduledTaskReadingPlan(ScheduledReadingKind.DELEGATION, read,
        ScheduledReadingSource.Search("theme", "tag"), 2, ScheduledReadingDelivery.AppLink)
    private val now = Instant.parse("2026-11-23T10:00:00Z")
    private val draft = ScheduledTaskDraft("Reading", "Find posts matching the condition",
        LocalDateTime.parse("2026-11-23T11:00"), "UTC", ScheduledTaskRepeatRule.Daily, ScheduledTaskEndCondition.Never)
    private val ui = ScheduledTaskAccessContext(ScheduledTaskAccessOrigin.APP_UI_MAIN, "main", "local-user",
        ToolScope.MAIN_SESSION, installation)
    private val agent = ui.copy(origin = ScheduledTaskAccessOrigin.APP_AGENT_MAIN, executionId = "execution")

    private fun handle(repository: InMemoryScheduledTaskRepository) =
        ScheduledTasksPluginHandleImpl(repository, installation, Clock.fixed(now, ZoneOffset.UTC))

    @Test
    fun delegationNeedsExplicitDeliveryAndAgentConfirmation() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val noDelivery = handle.requestReadingAction(ui, "no-delivery", ScheduledTaskAction.Create(draft),
            plan.copy(delivery = ScheduledReadingDelivery.None)) as ScheduledTaskActionResult.Rejected
        assertEquals(ScheduledTaskRejection.INVALID_INPUT, noDelivery.reason)
        val wrongScope = handle.requestReadingAction(agent.copy(sessionScope = ToolScope.PERSONA_SESSION), "persona",
            ScheduledTaskAction.Create(draft), plan) as ScheduledTaskActionResult.Rejected
        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, wrongScope.reason)
        val pending = handle.requestReadingAction(agent, "request", ScheduledTaskAction.Create(draft), plan)
            as ScheduledTaskActionResult.ConfirmationRequired
        assertTrue(repository.snapshot().tasks.isEmpty())
        assertNotNull(handle.pendingReadingPlan(pending.confirmationId))
        val saved = handle.confirmAction(ui, pending.confirmationId, "execution", true) as ScheduledTaskActionResult.Saved
        assertNull(handle.pendingReadingPlan(pending.confirmationId))
        assertEquals(plan.source, handle.readingPlans(installation).getValue(saved.task.id).source)
        assertEquals(ScheduledTaskGrantOrigin.APP_MAIN, repository.snapshot().tasks.getValue(saved.task.id).grants.single().authorizationOrigin)
    }

    @Test
    fun dailyBrowsingIsUniqueAndCanRestartWithReplacementSchedule() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val daily = plan.copy(kind = ScheduledReadingKind.DAILY_BROWSING, delivery = ScheduledReadingDelivery.None)
        val first = handle.requestReadingAction(ui, "create", ScheduledTaskAction.Create(draft), daily) as ScheduledTaskActionResult.Saved
        val duplicate = handle.requestReadingAction(ui, "duplicate", ScheduledTaskAction.Create(draft), daily)
            as ScheduledTaskActionResult.Rejected
        assertEquals(ScheduledTaskRejection.INVALID_INPUT, duplicate.reason)
        val completed = handle.requestAction(ui, "complete", ScheduledTaskAction.Complete(first.task.id, first.task.revision))
            as ScheduledTaskActionResult.Saved
        val resumed = handle.requestReadingAction(ui, "resume", ScheduledTaskAction.Resume(completed.task.id,
            completed.task.revision, draft), daily) as ScheduledTaskActionResult.Saved
        assertTrue(resumed.task.enabled)
        assertEquals(daily.source, handle.readingPlans(installation).getValue(resumed.task.id).source)
    }

    @Test
    fun readsCanRepeatAcrossRoundsButOnlyConfirmedOrUncertainNotificationsStayClaimed() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val task = (handle.requestReadingAction(ui, "create", ScheduledTaskAction.Create(draft), plan)
            as ScheduledTaskActionResult.Saved).task
        suspend fun start(key: String): ScheduledTaskRunRequest {
            val run = (handle.requestAction(ui, key, ScheduledTaskAction.RunNow(task.id, task.revision))
                as ScheduledTaskActionResult.RunQueued).run
            handle.recordRunReceipt(installation, ScheduledTaskRunReceipt(task.id, run.runId, null,
                ScheduledTaskRunStatus.RUNNING, now))
            return run
        }
        val first = start("run-1")
        val counts = ScheduledReadingRunCounts(2, 1)
        assertFalse(handle.recordReadingPosts(installation, task.id, first.runId, setOf("one"), setOf("other"), counts))
        assertTrue(handle.recordReadingPosts(installation, task.id, first.runId, setOf("one", "two"), setOf("two"), counts))
        assertEquals(ScheduledReadingNotificationClaim.Claimed(setOf("two")), handle.claimReadingNotifications(installation, task.id, first.runId, setOf("two")))
        assertEquals(ScheduledReadingNotificationClaim.Unavailable, handle.claimReadingNotifications(installation, task.id, first.runId, setOf("one")))
        handle.recordRunReceipt(installation, ScheduledTaskRunReceipt(task.id, first.runId, null,
            ScheduledTaskRunStatus.SUCCEEDED, now))
        val second = start("run-2")
        assertTrue(handle.readingRun(installation, task.id, second.runId)?.excludedPostIds.orEmpty().isEmpty())
        assertTrue(handle.recordReadingPosts(installation, task.id, second.runId, setOf("one", "two"), setOf("one", "two"),
            ScheduledReadingRunCounts(2, 2)))
        assertEquals(ScheduledReadingNotificationClaim.Claimed(setOf("one")), handle.claimReadingNotifications(installation, task.id, second.runId, setOf("one", "two")))
        handle.releaseReadingNotifications(installation, task.id, second.runId, setOf("one"))
        assertEquals(setOf("two"), repository.snapshot().tasks.getValue(task.id).notifiedPostIds)
    }

    @Test
    fun failedSelectionDoesNotPreventReadingAgain() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val task = (handle.requestReadingAction(ui, "create", ScheduledTaskAction.Create(draft), plan)
            as ScheduledTaskActionResult.Saved).task
        val run = (handle.requestAction(ui, "run", ScheduledTaskAction.RunNow(task.id, task.revision))
            as ScheduledTaskActionResult.RunQueued).run
        handle.recordRunReceipt(installation, ScheduledTaskRunReceipt(task.id, run.runId, null,
            ScheduledTaskRunStatus.RUNNING, now))
        assertTrue(handle.recordReadingPosts(installation, task.id, run.runId, setOf("one"), null,
            ScheduledReadingRunCounts(1, null, ScheduledReadingRunStatus.SELECTION_FAILED)))
        assertTrue(repository.snapshot().tasks.getValue(task.id).notifiedPostIds.isEmpty())
        assertEquals(ScheduledReadingNotificationClaim.Unavailable, handle.claimReadingNotifications(installation, task.id, run.runId, setOf("one")))
    }
    @Test
    fun partialFailureCountHasNoContentOrNotificationAndStaleClaimsAreUnavailable() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val task = (handle.requestReadingAction(ui, "create", ScheduledTaskAction.Create(draft), plan)
            as ScheduledTaskActionResult.Saved).task
        val run = (handle.requestAction(ui, "run", ScheduledTaskAction.RunNow(task.id, task.revision))
            as ScheduledTaskActionResult.RunQueued).run
        handle.recordRunReceipt(installation, ScheduledTaskRunReceipt(task.id, run.runId, null,
            ScheduledTaskRunStatus.RUNNING, now))
        assertTrue(handle.recordReadingPosts(installation, task.id, run.runId, emptySet(), null,
            ScheduledReadingRunCounts(1, null, ScheduledReadingRunStatus.READ_FAILED)))
        assertEquals(1, handle.readingRunCounts(installation)[run.runId]?.readCount)
        assertEquals(ScheduledReadingNotificationClaim.Unavailable,
            handle.claimReadingNotifications(installation, task.id, run.runId, setOf("unverified")))
        handle.requestAction(ui, "pause", ScheduledTaskAction.Pause(task.id, task.revision))
        assertEquals(ScheduledReadingNotificationClaim.Unavailable,
            handle.claimReadingNotifications(installation, task.id, run.runId, emptySet()))
    }

    @Test
    fun failedReadingCountSurvivesDependencyPauseUntilManualResume() = runBlocking {
        val handle = handle(InMemoryScheduledTaskRepository())
        val task = (handle.requestReadingAction(ui, "create", ScheduledTaskAction.Create(draft), plan)
            as ScheduledTaskActionResult.Saved).task
        val run = (handle.requestAction(ui, "run", ScheduledTaskAction.RunNow(task.id, task.revision))
            as ScheduledTaskActionResult.RunQueued).run
        val receipt = ScheduledTaskRunReceipt(task.id, run.runId, null, ScheduledTaskRunStatus.RUNNING, now)
        handle.recordRunReceipt(installation, receipt)
        val count = ScheduledReadingRunCounts(1, null, ScheduledReadingRunStatus.READ_FAILED)
        assertTrue(handle.recordReadingPosts(installation, task.id, run.runId, emptySet(), null, count))
        handle.recordRunReceipt(installation, receipt.copy(status = ScheduledTaskRunStatus.FAILED))
        handle.setDependencyAvailability(installation, task.id, task.revision, false, "AUTHORIZATION_UNAVAILABLE", now)
        handle.setDependencyAvailability(installation, task.id, task.revision, true, null, now)
        val paused = (handle.snapshot(ui, task.id) as ScheduledTaskSnapshotResult.Visible).snapshot
        assertEquals(ScheduledTaskState.PAUSED, paused.tasks.single().state)
        assertEquals(ScheduledTaskRunStatus.FAILED, paused.runs.single().status)
        assertEquals(count, handle.readingRunCounts(installation)[run.runId])
        assertEquals(plan.source, handle.readingPlans(installation).getValue(task.id).source)
        val resumed = handle.requestAction(ui, "resume", ScheduledTaskAction.Resume(task.id, task.revision))
            as ScheduledTaskActionResult.Saved
        assertTrue(resumed.task.enabled)
        assertEquals(count, handle.readingRunCounts(installation)[run.runId])
    }

    @Test
    fun rebindClearsReadingResultsAndNotificationsWhileScheduleEditsKeepThem() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val task = (handle.requestReadingAction(ui, "create", ScheduledTaskAction.Create(draft), plan)
            as ScheduledTaskActionResult.Saved).task
        val run = (handle.requestAction(ui, "run", ScheduledTaskAction.RunNow(task.id, task.revision))
            as ScheduledTaskActionResult.RunQueued).run
        val receipt = ScheduledTaskRunReceipt(task.id, run.runId, null, ScheduledTaskRunStatus.RUNNING, now)
        handle.recordRunReceipt(installation, receipt)
        val counts = ScheduledReadingRunCounts(1, 1, summary = "old account summary")
        assertTrue(handle.recordReadingPosts(installation, task.id, run.runId, setOf("one"), setOf("one"), counts))
        assertEquals(ScheduledReadingNotificationClaim.Claimed(setOf("one")),
            handle.claimReadingNotifications(installation, task.id, run.runId, setOf("one")))
        handle.recordRunReceipt(installation, receipt.copy(status = ScheduledTaskRunStatus.SUCCEEDED))
        val editedDraft = draft.copy(repeatRule = ScheduledTaskRepeatRule.Once)
        val edited = handle.requestReadingAction(ui, "edit", ScheduledTaskAction.Update(task.id, task.revision, editedDraft), plan)
            as ScheduledTaskActionResult.Saved
        assertEquals(counts, handle.readingRunCounts(installation)[run.runId])
        assertEquals(setOf("one"), repository.snapshot().tasks.getValue(task.id).notifiedPostIds)
        handle.requestReadingAction(ui, "rebind", ScheduledTaskAction.Update(task.id, edited.task.revision, editedDraft),
            plan.copy(readGrant = read.copy(accountId = "different-account"))) as ScheduledTaskActionResult.Saved
        val snapshot = (handle.snapshot(ui, task.id) as ScheduledTaskSnapshotResult.Visible).snapshot
        assertEquals(ScheduledTaskRunStatus.SUCCEEDED, snapshot.runs.single().status)
        assertNull(handle.readingRunCounts(installation)[run.runId])
        val persisted = repository.snapshot()
        assertTrue(persisted.tasks.getValue(task.id).notifiedPostIds.isEmpty())
        assertTrue(persisted.runs.getValue(run.runId).readingMatchedIds.isEmpty())
        assertTrue(persisted.runs.getValue(run.runId).claimedNotificationIds.isEmpty())
    }

    @Test
    fun fullNotificationLedgerIsFailureRatherThanNoNewPosts() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val task = (handle.requestReadingAction(ui, "create", ScheduledTaskAction.Create(draft), plan)
            as ScheduledTaskActionResult.Saved).task
        val run = (handle.requestAction(ui, "run", ScheduledTaskAction.RunNow(task.id, task.revision))
            as ScheduledTaskActionResult.RunQueued).run
        handle.recordRunReceipt(installation, ScheduledTaskRunReceipt(task.id, run.runId, null,
            ScheduledTaskRunStatus.RUNNING, now))
        assertTrue(handle.recordReadingPosts(installation, task.id, run.runId, setOf("new"), setOf("new"),
            ScheduledReadingRunCounts(1, 1)))
        repository.transact { state ->
            val existing = state.tasks.getValue(task.id)
            state.copy(tasks = state.tasks + (task.id to existing.copy(notifiedPostIds = (0 until 100000).map { "old-$it" }.toSet()))) to Unit
        }
        assertEquals(ScheduledReadingNotificationClaim.StorageFailed,
            handle.claimReadingNotifications(installation, task.id, run.runId, setOf("new")))
    }
}
