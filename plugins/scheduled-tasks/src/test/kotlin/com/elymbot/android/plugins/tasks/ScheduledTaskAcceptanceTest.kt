package com.elymbot.android.plugins.tasks

import com.elymbot.core.contract.*
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.collect
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.context.ContextCompiler

class ScheduledTaskAcceptanceTest {
    private val identity = ToolInstallationIdentity("scheduled-tasks", "active")
    private val platform = ToolInstallationIdentity("platform", "platform-active")
    private val now = Instant.parse("2026-11-23T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val ui = ScheduledTaskAccessContext(ScheduledTaskAccessOrigin.APP_UI_MAIN, "main", "local-user", ToolScope.MAIN_SESSION, identity)
    private val agent = ui.copy(origin = ScheduledTaskAccessOrigin.APP_AGENT_MAIN, executionId = "dialogue")
    private val source = MessageRoute("platform", "author", "account", "author", platform, PlatformMessageScene.CONTENT)
    private val target = ScheduledTaskTarget(platform, MessageRoute("platform", "comments", "account",
        installationIdentity = platform, scene = PlatformMessageScene.COMMENT), mentionAccountId = "recipient")
    private val monitor = ScheduledTaskMonitor(source, ScheduledTaskToolGrant(platform, "check", "account", ScheduledTaskGrantOrigin.APP_MAIN),
        ScheduledTaskToolGrant(platform, "comment", "account", ScheduledTaskGrantOrigin.APP_MAIN), ScheduledTaskMonitorMode.EVERY_CHANGE, target)

    private fun draft() = ScheduledTaskDraft("Review", "Review updates", LocalDateTime.parse("2026-11-23T11:00"), "UTC",
        ScheduledTaskRepeatRule.IntervalHours(1), ScheduledTaskEndCondition.Never)

    private fun monitorTask() = TaskRecord("monitor", 1, "Review", "Review updates", LocalDateTime.parse("2026-11-23T11:00"),
        "UTC", TaskRepeatRule(TaskRepeatKind.INTERVAL_HOURS, 1), TaskEndCondition(TaskEndKind.NEVER), true,
        now, TaskCreationSource.APP, now, now, monitor = monitor, grants = listOf(monitor.checkTool, monitor.actionTool))

    private fun item(id: String) = PlatformMonitorItem(source.copy(conversationId = "video-$id", contentId = id), id, null)

    @Test
    fun dialogueMutationsReopenToTheSamePanelStateAndRejectStaleOrUntrustedRequests() = runBlocking {
        val directory = Files.createTempDirectory("task-dialogue").toFile()
        try {
            val first = ScheduledTasksPluginHandleImpl(FileScheduledTaskRepository(directory), identity, clock)
            val create = ScheduledTaskAction.Create(draft())
            val created = (first.requestAction(agent, "create", create) as ScheduledTaskActionResult.Saved).task
            assertEquals(created.id, (first.requestAction(agent, "create", create) as ScheduledTaskActionResult.Saved).task.id)
            val conflict = first.requestAction(agent, "create", ScheduledTaskAction.Create(draft().copy(title = "Different"))) as ScheduledTaskActionResult.Rejected
            assertEquals(ScheduledTaskRejection.IDEMPOTENCY_CONFLICT, conflict.reason)
            val update = ScheduledTaskAction.Update(created.id, created.revision, draft().copy(title = "Updated"))
            val updated = (first.requestAction(agent, "update", update) as ScheduledTaskActionResult.Saved).task
            val stale = first.requestAction(agent, "stale", update) as ScheduledTaskActionResult.Rejected
            assertEquals(ScheduledTaskRejection.REVISION_CONFLICT, stale.reason)
            val denied = first.requestAction(agent.copy(origin = ScheduledTaskAccessOrigin.OTHER), "untrusted",
                ScheduledTaskAction.Pause(updated.id, updated.revision)) as ScheduledTaskActionResult.Rejected
            assertEquals(ScheduledTaskRejection.UNAUTHORIZED, denied.reason)
            first.close()
            val reopened = ScheduledTasksPluginHandleImpl(FileScheduledTaskRepository(directory), identity, clock)
            val panel = (reopened.observeMainUiState(ui, updated.id).first() as ScheduledTaskUiStateResult.Visible).state.snapshot
            val query = (reopened.snapshot(agent, updated.id) as ScheduledTaskSnapshotResult.Visible).snapshot
            assertEquals(panel.tasks, query.tasks)
            assertEquals(updated, panel.tasks.single())
            assertNull(panel.tasks.single().target)
            reopened.close()
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun noChangeAndQueryFailureAdmitNoModelWorkAndRevocationIsDistinct() = runBlocking {
        val repository = InMemoryScheduledTaskRepository(TaskStoreState(tasks = mapOf("monitor" to monitorTask())))
        val scheduler = ScheduledTaskScheduler(repository, identity)
        var modelCalls = 0
        val model = object : ModelGateway {
            override suspend fun listModels(serviceId: String) = emptyList<String>()
            override suspend fun probe(model: ModelReference) = ModelCapabilityReport(model,
                CapabilityStatus.UNKNOWN, CapabilityStatus.UNKNOWN, CapabilityStatus.UNKNOWN)
            override suspend fun complete(request: ModelRequest): ModelResponse {
                modelCalls++
                return ModelResponse("", ModelFinishReason.STOP)
            }
        }
        suspend fun dispatch(result: PlatformMonitorResult, at: Instant) {
            val check = scheduler.activeMonitors(identity).singleOrNull() ?: scheduler.monitorChecks(identity, at).single()
            scheduler.recordMonitorCheck(identity, check, result, at).forEach {
                model.complete(ModelRequest(ModelReference("synthetic", "probe"), emptyList()))
            }
        }
        val initial = scheduler.monitorChecks(identity, now).single()
        scheduler.recordMonitorCheck(identity, initial, PlatformMonitorResult.Changes(listOf(item("old")), "baseline"), now)
            .forEach { modelCalls++ }
        dispatch(PlatformMonitorResult.NoChange, now.plusSeconds(1))
        dispatch(PlatformMonitorResult.Rejected(PlatformDeliveryFailure.NOT_CONNECTED), now.plusSeconds(2))
        assertEquals(ScheduledTaskState.RUNNING, repository.snapshot().tasks.getValue("monitor").state)
        assertEquals("NOT_CONNECTED", repository.snapshot().tasks.getValue("monitor").dependencyReason)
        dispatch(PlatformMonitorResult.Rejected(PlatformDeliveryFailure.INVALID_TARGET), now.plusSeconds(3))
        assertEquals(ScheduledTaskState.DEPENDENCY_MISSING, repository.snapshot().tasks.getValue("monitor").state)
        assertEquals("INVALID_TARGET", repository.snapshot().tasks.getValue("monitor").dependencyReason)
        assertEquals(0, modelCalls)
        assertTrue(repository.snapshot().runs.isEmpty())
        assertTrue(scheduler.monitorChecks(identity, now.plusSeconds(3600)).isEmpty())
        assertNull(scheduler.nextWakeAt(now.plusSeconds(3600), identity))
        scheduler.setDependencyAvailability(identity, "monitor", 1, true, null, now.plusSeconds(5))
        assertEquals(ScheduledTaskState.DEPENDENCY_MISSING, repository.snapshot().tasks.getValue("monitor").state)
        val handle = ScheduledTasksPluginHandleImpl(repository, identity, clock)
        val paused = (handle.snapshot(ui, "monitor") as ScheduledTaskSnapshotResult.Visible).snapshot.tasks.single()
        assertEquals(ScheduledTaskState.PAUSED, paused.state)
        assertNull(paused.dependencyReason)
        val route = MessageRoute("app", "main", actorId = "local-user")
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) =
                owner == ToolRegistrationOwner.Host || context.scheduledTaskManagementOrigin == ScheduledTaskManagementOrigin.APP_MAIN
            override suspend fun authorize(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) =
                if (canAdvertise(definition, owner, context)) ToolAccessDecision.Allowed
                else ToolAccessDecision.Rejected(ToolAccessDenial.ROUTE_NOT_AUTHORIZED)
        }
        var step = 0
        var sawPaused = false
        val gateway = object : ModelGateway {
            override suspend fun listModels(serviceId: String) = listOf("probe")
            override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
                model, CapabilityStatus.SUPPORTED, CapabilityStatus.UNSUPPORTED, CapabilityStatus.SUPPORTED)
            override suspend fun complete(request: ModelRequest): ModelResponse {
                fun call(id: String, name: String, args: String) =
                    ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall(id, name, args)))
                return when (step++) {
                    0 -> call("query", "ToolQuery", """{"toolName":"ScheduledTasks"}""")
                    1 -> call("list", "ScheduledTasks", """{"action":"list"}""")
                    2 -> {
                        val result = request.messages.last { it.role == ModelRole.TOOL && it.toolCallId == "list" }
                            .content.filterIsInstance<ModelContentPart.Text>().joinToString("\n") { it.value }
                        assertTrue(result, result.contains("PAUSED"))
                        assertFalse(result.contains("DEPENDENCY_MISSING"))
                        assertFalse(result.contains("dependencyReason"))
                        sawPaused = true
                        call("reply", "reply", """{"messages":[{"text":"Checked."}]}""")
                    }
                    else -> ModelResponse("", ModelFinishReason.STOP)
                }
            }
        }
        val history = HistoryReader { HistoryReadPage(emptyList(), null, false) }
        val summaries = object : HistorySummaryStore {
            override suspend fun read(sessionId: String, upperBoundExclusive: Long) = emptyList<HistorySummary>()
            override suspend fun commit(candidate: HistorySummaryCandidate) = SummaryCommitResult.RejectedStaleCoverage
        }
        val runtime = ReActAgentRuntime(gateway, ContextCompiler(history, summaries, gateway), history)
        val probeModel = ModelReference("test", "probe")
        val request = AgentRequest(
            sessionId = "main", executionId = "query-execution", attemptId = "query-attempt",
            turnSequence = 1, historyUpperBoundExclusive = 1, persona = PersonaPrompt("test", "Test", ""),
            primaryModel = ModelSelection(probeModel, ModelCapabilityReport(probeModel, CapabilityStatus.SUPPORTED,
                CapabilityStatus.UNSUPPORTED, CapabilityStatus.SUPPORTED)),
            currentInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("List tasks"))),
            toolScope = ToolScope.MAIN_SESSION,
            toolRegistrations = listOf(ToolRegistration(handle.toolSources.single(), ToolRegistrationOwner.Plugin(identity))),
            toolAccessPolicy = policy,
            replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(emptyList()) },
            inputMessage = AgentMessage(messageId = "input", origin = route, segments = listOf(AgentMessageSegment.Text("List tasks"))),
            turnInitiator = AgentTurnInitiator(route, "input").withHostScheduledTaskManagementOrigin(ScheduledTaskManagementOrigin.APP_MAIN),
        )
        runtime.run(request).collect { }
        assertTrue(sawPaused)
        for (action in listOf(ScheduledTaskAction.Resume("monitor", 1), ScheduledTaskAction.RunNow("monitor", 1))) {
            val pending = handle.requestAction(agent, "sensitive-${action::class.simpleName}", action)
                as ScheduledTaskActionResult.ConfirmationRequired
            assertEquals(action, handle.pendingAction(pending.confirmationId))
            assertEquals(ScheduledTaskState.DEPENDENCY_MISSING, repository.snapshot().tasks.getValue("monitor").state)
            val declined = handle.confirmAction(agent, pending.confirmationId, pending.initiatingExecutionId, false)
            assertEquals(ScheduledTaskRejection.CONFIRMATION_DECLINED, (declined as ScheduledTaskActionResult.Rejected).reason)
            assertNull(handle.pendingAction(pending.confirmationId))
        }
        val run = handle.requestAction(ui, "run-blocked", ScheduledTaskAction.RunNow("monitor", 1))
        assertEquals(ScheduledTaskRejection.TASK_NOT_ENABLED, (run as ScheduledTaskActionResult.Rejected).reason)
        val resumed = handle.requestAction(ui, "resume", ScheduledTaskAction.Resume("monitor", 1)) as ScheduledTaskActionResult.Saved
        assertEquals(ScheduledTaskState.RUNNING, resumed.task.state)
        scheduler.recordMonitorCheck(identity, scheduler.monitorChecks(identity, now.plusSeconds(5)).single(),
            PlatformMonitorResult.NoChange, now.plusSeconds(5))
        dispatch(PlatformMonitorResult.Changes(listOf(item("new")), "new-cursor"), now.plusSeconds(6))
        assertEquals(1, modelCalls)
    }

    @Test
    fun continuousMonitorSurvivesSuccessAndInterruptedBatchDoesNotReplayDeliveredContent() {
        val directory = Files.createTempDirectory("task-batch").toFile()
        try {
            val repository = FileScheduledTaskRepository(directory)
            repository.transact { it.copy(tasks = mapOf("monitor" to monitorTask())) to Unit }
            val scheduler = ScheduledTaskScheduler(repository, identity)
            scheduler.recordMonitorCheck(identity, scheduler.monitorChecks(identity, now).single(), PlatformMonitorResult.NoChange, now)
            val requests = scheduler.recordMonitorCheck(identity, scheduler.activeMonitors(identity).single(),
                PlatformMonitorResult.Changes(listOf(item("one"), item("two")), "cursor"), now.plusSeconds(1))
            assertEquals(2, requests.size)
            val first = requests.single { it.contentId == "one" }
            val second = requests.single { it.contentId == "two" }
            fun receipt(run: TaskRunRequest, status: ScheduledTaskRunStatus, actions: List<ScheduledTaskActionReceipt> = emptyList()) =
                ScheduledTaskRunReceipt("monitor", run.runId, run.occurrenceId, status, now.plusSeconds(2), actionReceipts = actions)
            scheduler.recordRunReceipt(identity, receipt(first, ScheduledTaskRunStatus.RUNNING))
            scheduler.recordRunReceipt(identity, receipt(first, ScheduledTaskRunStatus.SUCCEEDED, listOf(
                ScheduledTaskActionReceipt("one", ScheduledTaskActionStatus.SUCCEEDED, PlatformDeliveryResult.Delivered("remote"), "one-send"))))
            scheduler.recordRunReceipt(identity, receipt(second, ScheduledTaskRunStatus.RUNNING))
            scheduler.recordRunReceipt(identity, receipt(second, ScheduledTaskRunStatus.RUNNING, listOf(
                ScheduledTaskActionReceipt("two", ScheduledTaskActionStatus.PENDING, actionId = "two-send"))))
            val restarted = ScheduledTaskScheduler(FileScheduledTaskRepository(directory), identity)
            val replay = restarted.recordMonitorCheck(identity, restarted.activeMonitors(identity).single(),
                PlatformMonitorResult.Changes(listOf(item("one"), item("two"), item("three")), "next"), now.plusSeconds(3))
            assertEquals(listOf("three"), replay.map { it.contentId })
            assertEquals(ScheduledTaskState.RUNNING, repository.snapshot().tasks.getValue("monitor").state)
            assertNotNull(restarted.monitorChecks(identity, now.plusSeconds(3604)).singleOrNull())
            assertTrue(repository.snapshot().runs.getValue(second.runId).actionReceipts.any { it.status == ScheduledTaskActionStatus.PENDING })
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun expiryStopsSchedulingAndAgentCompletionRequiresTheSpecifiedTasksCondition() = runBlocking {
        val dated = monitorTask().copy(id = "dated", monitor = null, grants = emptyList(),
            endCondition = TaskEndCondition(TaskEndKind.DATE, endDate = LocalDate.parse("2026-11-23")))
        val repository = InMemoryScheduledTaskRepository(TaskStoreState(tasks = mapOf("dated" to dated)))
        val scheduler = ScheduledTaskScheduler(repository, identity)
        val due = now.plusSeconds(3600)
        val run = scheduler.collectPendingRuns(due, identity).single()
        val receipt = ScheduledTaskRunReceipt("dated", run.runId, run.occurrenceId, ScheduledTaskRunStatus.RUNNING, due)
        scheduler.recordRunReceipt(identity, receipt)
        scheduler.recordRunReceipt(identity, receipt.copy(status = ScheduledTaskRunStatus.FAILED))
        val midnight = Instant.parse("2026-11-24T00:00:00Z")
        assertEquals(due.plusSeconds(3600), scheduler.nextWakeAt(due, identity))
        val lastTime = Instant.parse("2026-11-23T23:00:00Z")
        val last = scheduler.collectPendingRuns(lastTime, identity).single()
        val lastReceipt = ScheduledTaskRunReceipt("dated", last.runId, last.occurrenceId, ScheduledTaskRunStatus.RUNNING, lastTime)
        scheduler.recordRunReceipt(identity, lastReceipt)
        scheduler.recordRunReceipt(identity, lastReceipt.copy(status = ScheduledTaskRunStatus.FAILED))
        assertEquals(midnight, scheduler.nextWakeAt(lastTime, identity))
        scheduler.collectPendingRuns(midnight, identity)
        assertEquals(ScheduledTaskState.COMPLETED, repository.snapshot().tasks.getValue("dated").state)
        assertNull(scheduler.nextWakeAt(midnight, identity))

        val handle = ScheduledTasksPluginHandleImpl(repository, identity, clock)
        val authorized = (handle.requestAction(ui, "authorized", ScheduledTaskAction.Create(draft().copy(
            agentCompletionCondition = "Finish after review"))) as ScheduledTaskActionResult.Saved).task
        val other = (handle.requestAction(ui, "other", ScheduledTaskAction.Create(draft())) as ScheduledTaskActionResult.Saved).task
        val rejected = handle.requestAction(agent, "unauthorized-end", ScheduledTaskAction.Complete(other.id, other.revision)) as ScheduledTaskActionResult.Rejected
        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, rejected.reason)
        val completed = (handle.requestAction(agent, "authorized-end", ScheduledTaskAction.Complete(authorized.id, authorized.revision)) as ScheduledTaskActionResult.Saved).task
        assertEquals("AGENT_COMPLETED", completed.completionReason)
        val snapshot = (handle.snapshot(ui, null) as ScheduledTaskSnapshotResult.Visible).snapshot
        assertEquals(ScheduledTaskState.RUNNING, snapshot.tasks.single { it.id == other.id }.state)
        assertEquals(ScheduledTaskState.COMPLETED, snapshot.tasks.single { it.id == authorized.id }.state)
        assertTrue(repository.snapshot().runs.containsKey(run.runId))
        handle.close()
    }
}
