package com.elymbot.android.plugins.tasks

import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ScheduledTaskAccessContext
import com.elymbot.core.contract.ScheduledTaskAccessOrigin
import com.elymbot.core.contract.ScheduledTaskAction
import com.elymbot.core.contract.ScheduledTaskActionResult
import com.elymbot.core.contract.ScheduledTaskDraft
import com.elymbot.core.contract.ScheduledTaskEndCondition
import com.elymbot.core.contract.ScheduledTaskRejection
import com.elymbot.core.contract.ScheduledTaskRepeatRule
import com.elymbot.core.contract.ScheduledTaskRunStatus
import com.elymbot.core.contract.ScheduledTaskSnapshotResult
import com.elymbot.core.contract.ScheduledTaskUiStateResult
import com.elymbot.core.contract.ScheduledTasksUiHandle
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolResultStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class ScheduledTasksHandleTest {
    private val identity = ToolInstallationIdentity("scheduled-tasks", "active-instance")
    private val now = Instant.parse("2026-11-23T10:00:00Z")

    @Test
    fun appMainAgentCreateSavesImmediatelyIntoTheSharedRepository() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val initial = draft("Review the day")

        val result = handle.requestAction(
            agentAccess(),
            requestId = "execution-1:call-1",
            action = ScheduledTaskAction.Create(initial),
        ) as ScheduledTaskActionResult.Saved

        val created = result.task
        assertEquals("Review", created.title)
        assertEquals(1, repository.snapshot().tasks.size)
        assertEquals(TaskCreationSource.AGENT, repository.snapshot().tasks.getValue(created.id).creationSource)
        assertTrue(repository.snapshot().firstTaskCreated)

        val unauthorized = handle.requestAction(
            agentAccess().copy(sessionScope = ToolScope.PERSONA_SESSION),
            requestId = "persona-session-create",
            action = ScheduledTaskAction.Create(draft("Must not save")),
        ) as ScheduledTaskActionResult.Rejected
        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, unauthorized.reason)
        assertEquals(1, repository.snapshot().tasks.size)
    }

    @Test
    fun agentCreateReplayReturnsPersistedMutationResult() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val access = agentAccess(executionId = "execution-create")
        val requestId = "execution-create:call-1"
        val action = ScheduledTaskAction.Create(draft("Daily briefing"))
        val first = handle.requestAction(access, requestId, action) as ScheduledTaskActionResult.Saved
        val replay = handle.requestAction(access, requestId, action)

        assertTrue(replay is ScheduledTaskActionResult.Saved)
        assertEquals(first.task.id, (replay as ScheduledTaskActionResult.Saved).task.id)
        assertEquals(1, repository.snapshot().tasks.size)
        val conflict = handle.requestAction(
            access,
            requestId,
            ScheduledTaskAction.Create(draft("Different request body")),
        ) as ScheduledTaskActionResult.Rejected
        assertEquals(ScheduledTaskRejection.IDEMPOTENCY_CONFLICT, conflict.reason)
    }

    @Test
    fun agentUpdatePauseResumeDeleteAndRunNowStillRequireConfirmation() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val task = (handle.requestAction(
            uiAccess(),
            requestId = "create-confirmation-target",
            action = ScheduledTaskAction.Create(draft("Original task")),
        ) as ScheduledTaskActionResult.Saved).task
        val actions = listOf(
            ScheduledTaskAction.Update(task.id, task.revision, draft("Updated task")),
            ScheduledTaskAction.Pause(task.id, task.revision),
            ScheduledTaskAction.Resume(task.id, task.revision),
            ScheduledTaskAction.Delete(task.id, task.revision),
            ScheduledTaskAction.RunNow(task.id, task.revision),
        )

        actions.forEachIndexed { index, action ->
            val result = handle.requestAction(
                agentAccess(executionId = "execution-change-$index"),
                requestId = "execution-change-$index:call-1",
                action = action,
            )
            assertTrue("$action must require confirmation", result is ScheduledTaskActionResult.ConfirmationRequired)
        }

        assertEquals(1, repository.snapshot().tasks.size)
        assertEquals(task.revision, repository.snapshot().tasks.getValue(task.id).revision)
        assertTrue(repository.snapshot().runs.isEmpty())
    }

    @Test
    fun approvedModelRunNowReplayReturnsTheSameQueuedRun() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val task = (handle.requestAction(
            uiAccess(),
            requestId = "create-run-now-target",
            action = ScheduledTaskAction.Create(draft("Check the latest notes")),
        ) as ScheduledTaskActionResult.Saved).task
        val access = agentAccess(executionId = "execution-run-now")
        val requestId = "execution-run-now:call-1"
        val action = ScheduledTaskAction.RunNow(task.id, task.revision)
        val pending = handle.requestAction(access, requestId, action)
            as ScheduledTaskActionResult.ConfirmationRequired

        val first = handle.confirmAction(uiAccess(), pending, approved = true)
            as ScheduledTaskActionResult.RunQueued
        val replay = handle.requestAction(access, requestId, action)
            as ScheduledTaskActionResult.RunQueued

        assertEquals(first.run.runId, replay.run.runId)
        assertEquals(1, repository.snapshot().runs.size)
    }

    @Test
    fun mainUiStateFlowStreamsConfirmationsAndClosesWithInactiveIdentity() = runBlocking<Unit> {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val uiHandle = handle as ScheduledTasksUiHandle
        val states = Channel<ScheduledTaskUiStateResult>(Channel.UNLIMITED)
        val observer = launch {
            uiHandle.observeMainUiState(uiAccess()).collect { states.send(it) }
        }

        val initial = states.visibleWhen { it.pendingConfirmations.isEmpty() }
        assertEquals(0L, initial.dataRevision)
        assertFalse(initial.firstTaskCreated)

        val created = handle.requestAction(
            agentAccess(),
            "execution-1:call-ui-create",
            ScheduledTaskAction.Create(draft("Check the project")),
        ) as ScheduledTaskActionResult.Saved
        val createdState = states.visibleWhen {
            it.pendingConfirmations.isEmpty() && it.snapshot.tasks.size == 1 && it.firstTaskCreated
        }
        assertEquals(created.task.id, createdState.snapshot.tasks.single().id)

        val action = ScheduledTaskAction.Update(
            taskId = created.task.id,
            expectedRevision = created.task.revision,
            draft = draft("Check the project in detail"),
        )
        val pending = handle.requestAction(agentAccess(), "execution-1:call-ui-flow", action)
            as ScheduledTaskActionResult.ConfirmationRequired
        val pendingState = states.visibleWhen {
            it.pendingConfirmations.singleOrNull()?.confirmationId == pending.confirmationId
        }
        assertEquals(action, pendingState.pendingConfirmations.single().requestedAction)
        assertTrue(pendingState.firstTaskCreated)

        handle.confirmAction(uiAccess(), pending, approved = true)
        val updatedState = states.visibleWhen {
            it.pendingConfirmations.isEmpty() && it.snapshot.tasks.singleOrNull()?.revision == 2L
        }
        assertTrue(updatedState.dataRevision > pendingState.dataRevision)

        handle.close()
        val invalidated = withTimeout(2_000L) {
            states.receiveAsFlow().first { it is ScheduledTaskUiStateResult.Rejected }
        } as ScheduledTaskUiStateResult.Rejected
        assertEquals(ScheduledTaskRejection.INACTIVE_INSTALLATION, invalidated.reason)
        observer.cancelAndJoin()
        states.close()
    }

    @Test
    fun mainUiStateFlowExpiresPendingConfirmationWithoutAnotherAction() = runBlocking<Unit> {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(
            repository,
            clock = Clock.systemUTC(),
            confirmationTtl = Duration.ofMillis(250),
        )
        val futureStart = LocalDateTime.now(ZoneId.of("UTC")).plusDays(1).withSecond(0).withNano(0)
        val created = handle.requestAction(
            uiAccess(),
            "expiry-target",
            ScheduledTaskAction.Create(draft("Original prompt").copy(startLocalDateTime = futureStart)),
        ) as ScheduledTaskActionResult.Saved
        val uiHandle = handle as ScheduledTasksUiHandle
        val states = Channel<ScheduledTaskUiStateResult>(Channel.UNLIMITED)
        val observer = launch {
            uiHandle.observeMainUiState(uiAccess()).collect { states.send(it) }
        }
        states.visibleWhen { it.pendingConfirmations.isEmpty() }

        val action = ScheduledTaskAction.Update(
            taskId = created.task.id,
            expectedRevision = created.task.revision,
            draft = draft("Expired request").copy(startLocalDateTime = futureStart),
        )
        val pending = handle.requestAction(agentAccess(), "execution-expire:call-1", action)
            as ScheduledTaskActionResult.ConfirmationRequired
        val visiblePending = states.visibleWhen {
            it.pendingConfirmations.singleOrNull()?.confirmationId == pending.confirmationId
        }
        assertEquals(pending.confirmationId, visiblePending.pendingConfirmations.single().confirmationId)
        val cleared = states.visibleWhen {
            it.pendingConfirmations.none { confirmation -> confirmation.confirmationId == pending.confirmationId }
        }
        assertTrue(cleared.pendingConfirmations.isEmpty())
        assertEquals("Original prompt", repository.snapshot().tasks.getValue(created.task.id).prompt)
        val result = handle.confirmAction(uiAccess(), pending, approved = true)
            as ScheduledTaskActionResult.Rejected
        assertEquals(ScheduledTaskRejection.CONFIRMATION_EXPIRED, result.reason)

        observer.cancelAndJoin()
        states.close()
    }

    @Test
    fun firstTaskGuideSkipPersistsAndFirstCreationSurvivesDeletingLastTask() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val uiHandle = handle as ScheduledTasksUiHandle

        val skipped = uiHandle.skipFirstTaskGuide(uiAccess()) as ScheduledTaskUiStateResult.Visible
        assertTrue(skipped.state.guideSkipped)
        assertFalse(skipped.state.firstTaskCreated)

        val created = handle.requestAction(
            uiAccess(),
            requestId = "guide-create",
            action = ScheduledTaskAction.Create(draft("Keep the guide complete")),
        ) as ScheduledTaskActionResult.Saved
        assertTrue(repository.snapshot().firstTaskCreated)

        handle.requestAction(
            uiAccess(),
            requestId = "guide-delete",
            action = ScheduledTaskAction.Delete(created.task.id, created.task.revision),
        )
        val afterDelete = uiHandle.observeMainUiState(uiAccess()).first()
            as ScheduledTaskUiStateResult.Visible
        assertTrue(afterDelete.state.snapshot.tasks.isEmpty())
        assertTrue(afterDelete.state.firstTaskCreated)
        assertTrue(afterDelete.state.guideSkipped)
    }

    @Test
    fun refusalAndExpiredConfirmationNeverWrite() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val clock = MutableClock(now)
        val handle = handle(repository, clock)
        val created = handle.requestAction(
            uiAccess(),
            requestId = "confirmation-target",
            action = ScheduledTaskAction.Create(draft("Original prompt")),
        ) as ScheduledTaskActionResult.Saved
        val pending = handle.requestAction(
            agentAccess(executionId = "execution-2"),
            requestId = "execution-2:call-1",
            action = ScheduledTaskAction.Update(
                created.task.id,
                created.task.revision,
                draft("Do not save"),
            ),
        ) as ScheduledTaskActionResult.ConfirmationRequired

        val declined = handle.confirmAction(uiAccess(), pending, approved = false)
        assertEquals(ScheduledTaskRejection.CONFIRMATION_DECLINED, (declined as ScheduledTaskActionResult.Rejected).reason)
        assertEquals("Original prompt", repository.snapshot().tasks.getValue(created.task.id).prompt)

        val another = handle.requestAction(
            agentAccess(executionId = "execution-3"),
            requestId = "execution-3:call-1",
            action = ScheduledTaskAction.Update(
                created.task.id,
                created.task.revision,
                draft("Expire"),
            ),
        ) as ScheduledTaskActionResult.ConfirmationRequired
        clock.current = another.expiresAt
        val expired = handle.confirmAction(uiAccess(), another, approved = true)

        assertEquals(ScheduledTaskRejection.CONFIRMATION_EXPIRED, (expired as ScheduledTaskActionResult.Rejected).reason)
        assertEquals("Original prompt", repository.snapshot().tasks.getValue(created.task.id).prompt)
    }

    @Test
    fun staleRevisionCannotApplyAndPausedTaskStillSupportsImmediateRun() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val created = handle.requestAction(
            uiAccess(),
            requestId = "create-1",
            action = ScheduledTaskAction.Create(draft("Prepare a note")),
        ) as ScheduledTaskActionResult.Saved
        val task = created.task

        val paused = handle.requestAction(
            uiAccess(),
            requestId = "pause-1",
            action = ScheduledTaskAction.Pause(task.id, task.revision),
        ) as ScheduledTaskActionResult.Saved
        assertFalse(paused.task.enabled)

        val staleUpdate = handle.requestAction(
            uiAccess(),
            requestId = "stale-update",
            action = ScheduledTaskAction.Update(task.id, task.revision, draft("Stale edit")),
        ) as ScheduledTaskActionResult.Rejected
        assertEquals(ScheduledTaskRejection.REVISION_CONFLICT, staleUpdate.reason)

        val run = handle.requestAction(
            uiAccess(),
            requestId = "manual-run-1",
            action = ScheduledTaskAction.RunNow(paused.task.id, paused.task.revision),
        ) as ScheduledTaskActionResult.RunQueued
        assertNull(run.run.plannedAt)
        assertNull(run.run.occurrenceId)
        assertEquals(paused.task.startLocalDateTime, repository.snapshot().tasks.getValue(task.id).startLocalDateTime)

        val scheduler = ScheduledTaskScheduler(repository, identity)
        val pendingRuns = scheduler.collectPendingRuns(now, identity)
        assertEquals(1, pendingRuns.size)
        assertEquals(run.run.runId, pendingRuns.single().runId)
        val claimed = scheduler.recordRunReceipt(
            identity,
            com.elymbot.core.contract.ScheduledTaskRunReceipt(
                taskId = run.run.taskId,
                runId = run.run.runId,
                occurrenceId = null,
                status = ScheduledTaskRunStatus.RUNNING,
                updatedAt = now,
            ),
        )
        assertEquals(ScheduledTaskRunStatus.RUNNING, claimed?.status)
    }

    @Test
    fun nonAppMainSourceCannotQueryOrCreateTasksEvenWithMainScope() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val source = handle.toolSources.single()
        val result = source.execute(
            call = ModelToolCall("call-qq", source.definition.name, "{\"action\":\"list\"}"),
            context = toolContext(channel = "qq", actor = "qq-user"),
            onProgress = {},
        )
        val create = source.execute(
            call = ModelToolCall(
                "call-qq-create",
                source.definition.name,
                """{"action":"create","title":"Review","prompt":"Review the day","startLocalDateTime":"2026-11-23T11:00","timeZoneId":"UTC","repeatRule":{"kind":"ONCE"}}""",
            ),
            context = toolContext(channel = "qq", actor = "qq-user"),
            onProgress = {},
        )

        assertEquals(ToolResultStatus.REJECTED, result.status)
        assertEquals(ToolResultStatus.REJECTED, create.status)
        assertTrue(repository.snapshot().tasks.isEmpty())
    }

    @Test
    fun appMainToolListsLocalTimeAndCreateReturnsSavedTaskWithoutPolling() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val clock = MutableClock(now)
        var currentZone = ZoneId.of("Asia/Shanghai")
        val handle = handle(repository, clock = clock, systemZoneIdProvider = { currentZone })
        val source = handle.toolSources.single()
        val list = source.execute(
            call = ModelToolCall("call-list", source.definition.name, "{\"action\":\"list\"}"),
            context = toolContext(channel = "app", actor = "local-user"),
            onProgress = {},
        )
        val createJson = """
            {
              "action":"create",
              "title":"Review",
              "prompt":"Review the day",
              "startLocalDateTime":"2026-11-23T11:00",
              "timeZoneId":"UTC",
              "repeatRule":{"kind":"ONCE"}
            }
        """.trimIndent()
        val create = source.execute(
            call = ModelToolCall("call-create", source.definition.name, createJson),
            context = toolContext(channel = "app", actor = "local-user"),
            onProgress = {},
        )

        assertEquals(ToolResultStatus.SUCCESS, list.status)
        assertEquals(ToolResultStatus.SUCCESS, create.status)
        val listObject = Json.parseToJsonElement(list.content).jsonObject
        assertEquals("Asia/Shanghai", listObject.getValue("currentTimeZoneId").jsonPrimitive.content)
        assertEquals("2026-11-23T18:00", listObject.getValue("currentLocalDateTime").jsonPrimitive.content)

        val saved = Json.parseToJsonElement(create.content).jsonObject
        assertEquals("SAVED", saved.getValue("status").jsonPrimitive.content)
        val task = saved.getValue("task").jsonObject
        assertTrue(task.getValue("id").jsonPrimitive.content.isNotBlank())
        assertEquals("Review", task.getValue("title").jsonPrimitive.content)
        assertEquals("Never", task.getValue("endCondition").jsonPrimitive.content)
        assertEquals(1, repository.snapshot().tasks.size)
        assertEquals(TaskCreationSource.AGENT, repository.snapshot().tasks.values.single().creationSource)

        clock.current = Instant.parse("2026-11-23T11:01:00Z")
        val replay = source.execute(
            call = ModelToolCall("call-create", source.definition.name, createJson),
            context = toolContext(channel = "app", actor = "local-user"),
            onProgress = {},
        )
        val replayTask = Json.parseToJsonElement(replay.content).jsonObject.getValue("task").jsonObject
        assertEquals("SAVED", Json.parseToJsonElement(replay.content).jsonObject.getValue("status").jsonPrimitive.content)
        assertEquals(task.getValue("id").jsonPrimitive.content, replayTask.getValue("id").jsonPrimitive.content)
        assertEquals(1, repository.snapshot().tasks.size)

        currentZone = ZoneId.of("UTC")
        val refreshedList = source.execute(
            call = ModelToolCall("call-list-refresh", source.definition.name, "{\"action\":\"list\"}"),
            context = toolContext(channel = "app", actor = "local-user"),
            onProgress = {},
        )
        val refreshed = Json.parseToJsonElement(refreshedList.content).jsonObject
        assertEquals("UTC", refreshed.getValue("currentTimeZoneId").jsonPrimitive.content)
        assertEquals("2026-11-23T11:01", refreshed.getValue("currentLocalDateTime").jsonPrimitive.content)
    }

    @Test
    fun scheduledTaskToolReportsSchemaRequirementsAndSafeFieldErrors() = runBlocking {
        val handle = handle(InMemoryScheduledTaskRepository())
        val source = handle.toolSources.single()
        val schema = Json.parseToJsonElement(source.definition.parametersJsonSchema).jsonObject
        val schemaText = source.definition.parametersJsonSchema
        assertTrue(schema.getValue("oneOf").jsonArray.isNotEmpty())
        assertTrue(schemaText.contains("\"required\":[\"action\",\"title\",\"prompt\",\"startLocalDateTime\",\"timeZoneId\",\"repeatRule\"]"))
        assertTrue(schemaText.contains("\"required\":[\"action\",\"taskId\",\"expectedRevision\",\"title\",\"prompt\",\"startLocalDateTime\",\"timeZoneId\",\"repeatRule\"]"))
        val timePattern = Regex(
            schema.getValue("properties").jsonObject
                .getValue("startLocalDateTime").jsonObject
                .getValue("pattern").jsonPrimitive.content,
        )
        assertTrue(timePattern.matches("2026-11-23T09:00"))
        assertFalse(timePattern.matches("2026-11-23T09:00+08:00"))

        val missingTitle = source.execute(
            call = ModelToolCall(
                "call-missing-title",
                source.definition.name,
                """{"action":"create","prompt":"Review the day","startLocalDateTime":"2026-11-23T11:00","timeZoneId":"UTC","repeatRule":{"kind":"ONCE"}}""",
            ),
            context = toolContext(channel = "app", actor = "local-user"),
            onProgress = {},
        )
        assertEquals(ToolResultStatus.REJECTED, missingTitle.status)
        assertTrue(missingTitle.content.contains("title is required for create"))

        val invalidCount = source.execute(
            call = ModelToolCall(
                "call-invalid-count",
                source.definition.name,
                """{"action":"create","title":"Review","prompt":"Sensitive prompt","startLocalDateTime":"2026-11-23T11:00","timeZoneId":"UTC","repeatRule":{"kind":"ONCE"},"endCondition":{"kind":"COUNT","count":1}}""",
            ),
            context = toolContext(channel = "app", actor = "local-user"),
            onProgress = {},
        )
        assertEquals(ToolResultStatus.REJECTED, invalidCount.status)
        assertTrue(invalidCount.content.contains("endCondition: One-time tasks cannot have a repeat end condition."))
        assertFalse(invalidCount.content.contains("Sensitive prompt"))

        val offsetTime = source.execute(
            call = ModelToolCall(
                "call-offset-time",
                source.definition.name,
                """{"action":"create","title":"Review","prompt":"Review the day","startLocalDateTime":"2026-11-23T11:00+08:00","timeZoneId":"Asia/Shanghai","repeatRule":{"kind":"ONCE"}}""",
            ),
            context = toolContext(channel = "app", actor = "local-user"),
            onProgress = {},
        )
        assertEquals(ToolResultStatus.REJECTED, offsetTime.status)
        assertTrue(offsetTime.content.contains("startLocalDateTime"))
        assertTrue(offsetTime.content.contains("without an offset"))

        val offsetZone = source.execute(
            call = ModelToolCall(
                "call-offset-zone",
                source.definition.name,
                """{"action":"create","title":"Review","prompt":"Review the day","startLocalDateTime":"2026-11-23T11:00","timeZoneId":"+08:00","repeatRule":{"kind":"ONCE"}}""",
            ),
            context = toolContext(channel = "app", actor = "local-user"),
            onProgress = {},
        )
        assertEquals(ToolResultStatus.REJECTED, offsetZone.status)
        assertTrue(offsetZone.content.contains("timeZoneId must be a valid IANA time zone ID"))
        assertTrue(handle.toolSources.single().definition.description.contains("do not poll with list"))
    }

    @Test
    fun unauthorizedAppRouteAndInactiveInstallationAreRejected() = runBlocking {
        val handle = handle(InMemoryScheduledTaskRepository())
        val uiHandle = handle as ScheduledTasksUiHandle
        val nonMain = handle.snapshot(
            access = uiAccess().copy(sessionScope = ToolScope.PERSONA_SESSION),
        )
        val wrongInstallation = handle.snapshot(
            access = uiAccess().copy(installationIdentity = ToolInstallationIdentity("scheduled-tasks", "old")),
        )
        val modelObserver = uiHandle.observeMainUiState(agentAccess()).first()
        val modelSkip = uiHandle.skipFirstTaskGuide(agentAccess())

        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, (nonMain as ScheduledTaskSnapshotResult.Rejected).reason)
        assertEquals(ScheduledTaskRejection.INACTIVE_INSTALLATION, (wrongInstallation as ScheduledTaskSnapshotResult.Rejected).reason)
        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, (modelObserver as ScheduledTaskUiStateResult.Rejected).reason)
        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, (modelSkip as ScheduledTaskUiStateResult.Rejected).reason)
    }

    private fun handle(
        repository: ScheduledTaskRepository,
        clock: Clock = Clock.fixed(now, ZoneId.of("UTC")),
        confirmationTtl: Duration = Duration.ofMinutes(5),
        systemZoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
    ) = ScheduledTasksPluginHandleImpl(repository, identity, clock, confirmationTtl, systemZoneIdProvider)

    private fun draft(prompt: String) = ScheduledTaskDraft(
        title = "Review",
        prompt = prompt,
        startLocalDateTime = LocalDateTime.parse("2026-11-23T11:00"),
        timeZoneId = "UTC",
        repeatRule = ScheduledTaskRepeatRule.Once,
        endCondition = ScheduledTaskEndCondition.Never,
    )

    private fun uiAccess(userId: String = "local-user") = ScheduledTaskAccessContext(
        origin = ScheduledTaskAccessOrigin.APP_UI_MAIN,
        sessionId = "primary-session",
        userId = userId,
        sessionScope = ToolScope.MAIN_SESSION,
        installationIdentity = identity,
    )

    private fun agentAccess(executionId: String = "execution-1") = ScheduledTaskAccessContext(
        origin = ScheduledTaskAccessOrigin.APP_AGENT_MAIN,
        sessionId = "primary-session",
        userId = "local-user",
        sessionScope = ToolScope.MAIN_SESSION,
        installationIdentity = identity,
        executionId = executionId,
    )

    private suspend fun ScheduledTasksPluginHandleImpl.confirmAction(
        access: ScheduledTaskAccessContext,
        pending: ScheduledTaskActionResult.ConfirmationRequired,
        approved: Boolean,
    ) = confirmAction(access, pending.confirmationId, pending.initiatingExecutionId, approved)

    private fun toolContext(channel: String, actor: String): ToolExecutionContext = ToolExecutionContext(
        sessionId = "primary-session",
        turnSequence = 1,
        attemptId = "attempt-1",
        historyUpperBoundExclusive = 2,
        scope = ToolScope.MAIN_SESSION,
        executionId = "execution-1",
        installationIdentity = identity,
        inputMessage = AgentMessage(
            origin = MessageRoute(channelId = channel, conversationId = "conversation", actorId = actor),
            segments = emptyList(),
        ),
    )

    private class MutableClock(var current: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneId.of("UTC")

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = current
    }

    private suspend fun Channel<ScheduledTaskUiStateResult>.visibleWhen(
        predicate: (com.elymbot.core.contract.ScheduledTaskUiState) -> Boolean,
    ) = withTimeout(2_000L) {
        receiveAsFlow().first { result ->
            result is ScheduledTaskUiStateResult.Visible && predicate(result.state)
        }
    }.let { (it as ScheduledTaskUiStateResult.Visible).state }
}
