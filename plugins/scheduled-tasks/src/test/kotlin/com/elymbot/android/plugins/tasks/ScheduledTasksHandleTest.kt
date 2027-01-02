package com.elymbot.android.plugins.tasks

import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.HistoryReadPage
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.HistoryReader
import com.elymbot.core.contract.HistorySummary
import com.elymbot.core.contract.HistorySummaryCandidate
import com.elymbot.core.contract.HistorySummaryStore
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelMessage
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ModelRole
import com.elymbot.core.contract.ModelSelection
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PersonaPrompt
import com.elymbot.core.contract.ReplySubmitter
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ScheduledTaskAccessContext
import com.elymbot.core.contract.ScheduledTaskAccessOrigin
import com.elymbot.core.contract.ScheduledTaskAction
import com.elymbot.core.contract.ScheduledTaskActionResult
import com.elymbot.core.contract.ScheduledTaskDraft
import com.elymbot.core.contract.ScheduledTaskEndCondition
import com.elymbot.core.contract.ScheduledTaskManagementOrigin
import com.elymbot.core.contract.ScheduledTaskRejection
import com.elymbot.core.contract.ScheduledTaskRepeatRule
import com.elymbot.core.contract.ScheduledTaskRunStatus
import com.elymbot.core.contract.ScheduledTaskSnapshotResult
import com.elymbot.core.contract.ScheduledTaskUiStateResult
import com.elymbot.core.contract.ScheduledTasksUiHandle
import com.elymbot.core.contract.SummaryCommitResult
import com.elymbot.core.contract.ToolAccessContext
import com.elymbot.core.contract.ToolAccessDecision
import com.elymbot.core.contract.ToolAccessDenial
import com.elymbot.core.contract.ToolAccessPolicy
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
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
    fun authorizedAppAndBoundOwnerActionsApplyImmediatelyWithIdempotencyAndRevisions() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val task = (handle.requestAction(
            uiAccess(),
            requestId = "create-authorized-target",
            action = ScheduledTaskAction.Create(draft("Original task")),
        ) as ScheduledTaskActionResult.Saved).task
        val update = ScheduledTaskAction.Update(task.id, task.revision, draft("Updated task"))
        val updateRequestId = "execution-update:call-1"
        val updated = handle.requestAction(
            agentAccess(executionId = "execution-update"),
            updateRequestId,
            update,
        ) as ScheduledTaskActionResult.Saved
        val replay = handle.requestAction(agentAccess("execution-update"), updateRequestId, update)
            as ScheduledTaskActionResult.Saved
        assertEquals(2L, updated.task.revision)
        assertEquals(updated.task.id, replay.task.id)
        assertEquals(updated.task.revision, replay.task.revision)

        val conflict = handle.requestAction(
            agentAccess("execution-update"),
            updateRequestId,
            ScheduledTaskAction.Update(task.id, task.revision, draft("Different body")),
        ) as ScheduledTaskActionResult.Rejected
        assertEquals(ScheduledTaskRejection.IDEMPOTENCY_CONFLICT, conflict.reason)
        val stale = handle.requestAction(
            agentAccess("execution-stale"),
            "execution-stale:call-1",
            ScheduledTaskAction.Pause(task.id, task.revision),
        ) as ScheduledTaskActionResult.Rejected
        assertEquals(ScheduledTaskRejection.REVISION_CONFLICT, stale.reason)

        val paused = handle.requestAction(
            boundOwnerAccess("execution-pause"),
            "execution-pause:call-1",
            ScheduledTaskAction.Pause(task.id, updated.task.revision),
        ) as ScheduledTaskActionResult.Saved
        assertFalse(paused.task.enabled)
        val resumed = handle.requestAction(
            boundOwnerAccess("execution-resume"),
            "execution-resume:call-1",
            ScheduledTaskAction.Resume(task.id, paused.task.revision),
        ) as ScheduledTaskActionResult.Saved
        assertTrue(resumed.task.enabled)
        val run = handle.requestAction(
            boundOwnerAccess("execution-run-now"),
            "execution-run-now:call-1",
            ScheduledTaskAction.RunNow(task.id, resumed.task.revision),
        ) as ScheduledTaskActionResult.RunQueued
        assertEquals(1, repository.snapshot().runs.size)
        assertEquals(run.run.runId, repository.snapshot().runs.values.single().runId)
        val deleted = handle.requestAction(
            agentAccess("execution-delete"),
            "execution-delete:call-1",
            ScheduledTaskAction.Delete(task.id, resumed.task.revision),
        ) as ScheduledTaskActionResult.Deleted

        assertEquals(task.id, deleted.taskId)
        assertTrue(repository.snapshot().tasks.isEmpty())
        assertTrue(repository.snapshot().runs.isEmpty())
        val state = (handle.observeMainUiState(uiAccess()).first() as ScheduledTaskUiStateResult.Visible).state
        assertTrue(state.pendingConfirmations.isEmpty())
    }

    @Test
    fun authorizedRunNowReplayReturnsTheSameQueuedRun() = runBlocking {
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
        val first = handle.requestAction(access, requestId, action) as ScheduledTaskActionResult.RunQueued
        val replay = handle.requestAction(access, requestId, action)
            as ScheduledTaskActionResult.RunQueued

        assertEquals(first.run.runId, replay.run.runId)
        assertEquals(1, repository.snapshot().runs.size)
    }

    @Test
    fun mainUiStateFlowStreamsDirectChangesWithoutPendingConfirmationsAndCloses() = runBlocking<Unit> {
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
        val updated = handle.requestAction(boundOwnerAccess(), "execution-1:call-ui-flow", action)
            as ScheduledTaskActionResult.Saved
        assertEquals(2L, updated.task.revision)
        val updatedState = states.visibleWhen {
            it.pendingConfirmations.isEmpty() && it.snapshot.tasks.singleOrNull()?.revision == 2L
        }
        assertTrue(updatedState.firstTaskCreated)
        assertTrue(updatedState.dataRevision > createdState.dataRevision)

        val legacyCallback = handle.confirmAction(
            uiAccess(),
            confirmationId = "legacy-confirmation",
            initiatingExecutionId = "execution-1",
            approved = true,
        ) as ScheduledTaskActionResult.Rejected
        assertEquals(ScheduledTaskRejection.CONFIRMATION_EXPIRED, legacyCallback.reason)
        assertEquals("Check the project in detail", repository.snapshot().tasks.getValue(created.task.id).prompt)

        handle.close()
        val invalidated = withTimeout(2_000L) {
            states.receiveAsFlow().first { it is ScheduledTaskUiStateResult.Rejected }
        } as ScheduledTaskUiStateResult.Rejected
        assertEquals(ScheduledTaskRejection.INACTIVE_INSTALLATION, invalidated.reason)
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
        val updated = handle.requestAction(
            uiAccess(),
            requestId = "guide-update",
            action = ScheduledTaskAction.Update(
                created.task.id,
                created.task.revision,
                draft("Keep the guide and edit working"),
            ),
        ) as ScheduledTaskActionResult.Saved
        assertEquals(2L, updated.task.revision)

        handle.requestAction(
            uiAccess(),
            requestId = "guide-delete",
            action = ScheduledTaskAction.Delete(updated.task.id, updated.task.revision),
        )
        val afterDelete = uiHandle.observeMainUiState(uiAccess()).first()
            as ScheduledTaskUiStateResult.Visible
        assertTrue(afterDelete.state.snapshot.tasks.isEmpty())
        assertTrue(afterDelete.state.firstTaskCreated)
        assertTrue(afterDelete.state.guideSkipped)
    }

    @Test
    fun legacyConfirmationCallbackCannotWriteOrCreatePendingUiState() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val created = handle.requestAction(
            uiAccess(),
            requestId = "legacy-confirmation-target",
            action = ScheduledTaskAction.Create(draft("Original prompt")),
        ) as ScheduledTaskActionResult.Saved
        val callback = handle.confirmAction(
            uiAccess(),
            confirmationId = "old-confirmation-id",
            initiatingExecutionId = "execution-2",
            approved = true,
        ) as ScheduledTaskActionResult.Rejected

        assertEquals(ScheduledTaskRejection.CONFIRMATION_EXPIRED, callback.reason)
        assertEquals("Original prompt", repository.snapshot().tasks.getValue(created.task.id).prompt)
        val uiState = (handle.observeMainUiState(uiAccess()).first() as ScheduledTaskUiStateResult.Visible).state
        assertTrue(uiState.pendingConfirmations.isEmpty())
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
    fun toolSourceDoesNotInferTaskAuthorityFromInputRoute() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val source = handle.toolSources.single()
        val routes = listOf(
            toolContext(channel = "app", actor = "local-user", conversation = "main"),
            toolContext(channel = "qq", actor = "owner", conversation = "private:owner"),
            toolContext(channel = "qq", actor = "member", conversation = "group:42"),
            toolContext(channel = "scheduled-task", actor = "scheduled-task", conversation = "main"),
            toolContext(channel = "unknown", actor = "owner", conversation = "main"),
        )
        routes.forEachIndexed { index, context ->
            val list = source.execute(
                call = ModelToolCall("call-list-$index", source.definition.name, "{\"action\":\"list\"}"),
                context = context,
                onProgress = {},
            )
            val create = source.execute(
                call = ModelToolCall(
                    "call-create-$index",
                    source.definition.name,
                    """{"action":"create","title":"Review","prompt":"Review the day","startLocalDateTime":"2026-11-23T11:00","timeZoneId":"UTC","repeatRule":{"kind":"ONCE"}}""",
                ),
                context = context,
                onProgress = {},
            )
            assertEquals(ToolResultStatus.REJECTED, list.status)
            assertEquals(ToolResultStatus.REJECTED, create.status)
            assertTrue(create.content.contains("scheduled task access", ignoreCase = true))
        }
        val missingInstallation = source.execute(
            call = ModelToolCall("call-missing-installation", source.definition.name, "{\"action\":\"list\"}"),
            context = toolContext(channel = "app", actor = "local-user", conversation = "main")
                .copy(installationIdentity = null),
            onProgress = {},
        )
        assertEquals(ToolResultStatus.REJECTED, missingInstallation.status)
        assertEquals("Tool plugin installation is inactive.", missingInstallation.content)
        assertTrue(repository.snapshot().tasks.isEmpty())
    }

    @Test
    fun hostStampedAppMainRunsToolQueryJsonActionsAndRequestReplayThroughCore() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val source = handle.toolSources.single()
        assertEquals("elymbot.scheduled-tasks", source.definition.id)
        assertEquals(source.definition.id, handle.toolDeclarations.single().toolId)
        assertEquals(com.elymbot.core.contract.PluginToolAccess.TASK_MANAGEMENT, handle.toolDeclarations.single().access)
        var timeAwarenessEnabled = true
        var disabledStep = 0
        val appRoute = MessageRoute("app", "main", actorId = "local-user")
        val observedOrigins = mutableListOf<String>()
        val toolAccessPolicy = object : ToolAccessPolicy {
            private fun allowed(owner: ToolRegistrationOwner, context: ToolAccessContext): Boolean = when (owner) {
                ToolRegistrationOwner.Host -> true
                is ToolRegistrationOwner.Plugin ->
                    owner.installation == identity &&
                        handle.toolDeclarations.any { it.toolId == source.definition.id && it.access == com.elymbot.core.contract.PluginToolAccess.TASK_MANAGEMENT } &&
                        context.scope == ToolScope.MAIN_SESSION &&
                        context.sessionId == "main" &&
                        context.inputMessage?.origin == appRoute &&
                        context.scheduledTaskManagementOrigin == ScheduledTaskManagementOrigin.APP_MAIN
            }

            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): Boolean {
                if (owner is ToolRegistrationOwner.Plugin) {
                    observedOrigins += context.scheduledTaskManagementOrigin?.name ?: "missing"
                }
                return allowed(owner, context) && (owner == ToolRegistrationOwner.Host || timeAwarenessEnabled)
            }

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision {
                if (owner is ToolRegistrationOwner.Plugin) {
                    observedOrigins += context.scheduledTaskManagementOrigin?.name ?: "missing"
                }
                if (owner is ToolRegistrationOwner.Plugin && allowed(owner, context) && !timeAwarenessEnabled) {
                    return ToolAccessDecision.Rejected(ToolAccessDenial.PRECONDITION_MISSING)
                }
                return if (allowed(owner, context)) {
                    ToolAccessDecision.Allowed
                } else {
                    ToolAccessDecision.Rejected(ToolAccessDenial.ROUTE_NOT_AUTHORIZED)
                }
            }
        }
        val savedTaskIds = mutableListOf<String>()
        var modelCallIndex = 0
        fun toolResponse(callId: String, name: String, arguments: String) = ModelResponse(
            text = "",
            finishReason = ModelFinishReason.TOOL_CALLS,
            toolCalls = listOf(ModelToolCall(callId, name, arguments)),
        )
        fun toolResultText(request: ModelRequest, callId: String): String {
            val result = request.messages.lastOrNull {
                it.role == ModelRole.TOOL && it.toolCallId == callId
            } ?: error("Tool result $callId was not carried into the next model request")
            return result.content.filterIsInstance<ModelContentPart.Text>().joinToString("\n") { it.value }
        }

        val modelGateway = object : ModelGateway {
            override suspend fun listModels(serviceId: String): List<String> = listOf("scheduled-probe-model")

            override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
                model = model,
                availability = CapabilityStatus.SUPPORTED,
                vision = CapabilityStatus.UNSUPPORTED,
                structuredToolCalls = CapabilityStatus.SUPPORTED,
            )

            override suspend fun complete(request: ModelRequest): ModelResponse {
                if (!timeAwarenessEnabled) {
                    return when (disabledStep++) {
                        0 -> {
                            assertTrue(request.tools.none { it.name == "ScheduledTasks" })
                            toolResponse("disabled-query", "ToolQuery", """{"toolName":"ScheduledTasks"}""")
                        }
                        1 -> {
                            assertTrue(toolResultText(request, "disabled-query").contains("precondition_missing"))
                            assertTrue(request.tools.none { it.name == "ScheduledTasks" })
                            ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
                        }
                        else -> error("Unexpected disabled-tool model request")
                    }
                }
                val step = modelCallIndex++ % 7
                return when (step) {
                    0 -> {
                        assertTrue(request.tools.any { it.name == "ToolQuery" })
                        toolResponse(
                            "scheduled-query",
                            "ToolQuery",
                            """{"toolName":"ScheduledTasks"}""",
                        )
                    }
                    1 -> {
                        assertTrue(toolResultText(request, "scheduled-query").contains("available"))
                        assertTrue(request.tools.any { it.name == "ScheduledTasks" })
                        toolResponse("list-call", "ScheduledTasks", """{"action":"list"}""")
                    }
                    2 -> {
                        val tasks = Json.parseToJsonElement(toolResultText(request, "list-call"))
                            .jsonObject.getValue("tasks").jsonArray
                        assertEquals(savedTaskIds.size, tasks.size)
                        if (savedTaskIds.isNotEmpty()) {
                            assertEquals(
                                savedTaskIds.single(),
                                tasks.single().jsonObject.getValue("id").jsonPrimitive.content,
                            )
                        }
                        toolResponse(
                            "invalid-create",
                            "ScheduledTasks",
                            """{"action":"create","title":"Invalid once task","prompt":"Rejected count end condition","startLocalDateTime":"2026-11-24T11:00","timeZoneId":"UTC","repeatRule":{"kind":"ONCE"},"endCondition":{"kind":"COUNT","count":2}}""",
                        )
                    }
                    3 -> {
                        assertTrue(toolResultText(request, "invalid-create").contains("endCondition"))
                        assertEquals(savedTaskIds.size, repository.snapshot().tasks.size)
                        toolResponse(
                            "create-call",
                            "ScheduledTasks",
                            """{"action":"create","title":"Created through Core","prompt":"Persist this tool task","startLocalDateTime":"2026-11-24T11:00","timeZoneId":"UTC","repeatRule":{"kind":"ONCE"},"endCondition":{"kind":"NEVER"}}""",
                        )
                    }
                    4 -> {
                        val result = Json.parseToJsonElement(toolResultText(request, "create-call")).jsonObject
                        assertEquals("SAVED", result.getValue("status").jsonPrimitive.content)
                        val task = result.getValue("task").jsonObject
                        assertEquals(if (savedTaskIds.isEmpty()) "Created through Core" else "Updated through Core",
                            task.getValue("title").jsonPrimitive.content)
                        val taskId = task.getValue("id").jsonPrimitive.content
                        if (savedTaskIds.isEmpty()) {
                            savedTaskIds += taskId
                        } else {
                            assertEquals("The replay must return the original task ID", savedTaskIds.single(), taskId)
                        }
                        toolResponse("update-call", "ScheduledTasks", """{"action":"update","taskId":"$taskId","expectedRevision":1,"title":"Updated through Core","prompt":"Updated task","startLocalDateTime":"2026-11-24T11:00","timeZoneId":"UTC","repeatRule":{"kind":"ONCE"}}""")
                    }
                    5 -> {
                        val result = Json.parseToJsonElement(toolResultText(request, "update-call")).jsonObject
                        assertEquals("SAVED", result.getValue("status").jsonPrimitive.content)
                        assertEquals("Updated through Core", result.getValue("task").jsonObject.getValue("title").jsonPrimitive.content)
                        toolResponse(
                            "reply-call",
                            "reply",
                            """{"messages":[{"text":"Task action completed."}]}""",
                        )
                    }
                    else -> ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
                }
            }
        }
        val historyReader = HistoryReader { HistoryReadPage(emptyList(), null, false) }
        val summaryStore = object : HistorySummaryStore {
            override suspend fun read(sessionId: String, upperBoundExclusive: Long): List<HistorySummary> = emptyList()

            override suspend fun commit(candidate: HistorySummaryCandidate) = SummaryCommitResult.RejectedStaleCoverage
        }
        val runtime = ReActAgentRuntime(
            modelGateway = modelGateway,
            contextCompiler = ContextCompiler(historyReader, summaryStore, modelGateway),
            historyReader = historyReader,
        )
        val request = AgentRequest(
            sessionId = "main",
            executionId = "scheduled-tool-replay-execution",
            attemptId = "scheduled-tool-replay-attempt",
            turnSequence = 1,
            historyUpperBoundExclusive = 1,
            persona = PersonaPrompt("test-persona", "Test", ""),
            primaryModel = ModelSelection(
                ModelReference("scheduled-test", "scheduled-probe-model"),
                ModelCapabilityReport(
                    ModelReference("scheduled-test", "scheduled-probe-model"),
                    CapabilityStatus.SUPPORTED,
                    CapabilityStatus.UNSUPPORTED,
                    CapabilityStatus.SUPPORTED,
                ),
            ),
            currentInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("Create a task."))),
            toolScope = ToolScope.MAIN_SESSION,
            toolRegistrations = listOf(
                ToolRegistration(source, ToolRegistrationOwner.Plugin(identity)),
            ),
            toolAccessPolicy = toolAccessPolicy,
            replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(emptyList()) },
            inputMessage = AgentMessage(
                messageId = "scheduled-tool-replay-message",
                origin = appRoute,
                segments = listOf(AgentMessageSegment.Text("Create a task.")),
            ),
            turnInitiator = com.elymbot.core.contract.AgentTurnInitiator(
                route = appRoute,
                messageId = "scheduled-tool-replay-message",
            ).withHostScheduledTaskManagementOrigin(ScheduledTaskManagementOrigin.APP_MAIN),
        )

        suspend fun runTurn() {
            val events = mutableListOf<AgentEvent>()
            runtime.run(request).collect(events::add)
            val finished = events.filterIsInstance<AgentEvent.Finished>().single()
            assertEquals(AgentTerminalStatus.COMPLETED, finished.status)
        }

        runTurn()
        val savedState = repository.snapshot()
        assertEquals(1, savedState.tasks.size)
        assertEquals(1, savedTaskIds.size)
        runTurn()

        assertEquals("The same Core tool call must replay without mutating stored task state", savedState, repository.snapshot())
        assertEquals(2, modelCallIndex / 7)
        assertTrue(observedOrigins.isNotEmpty())
        assertTrue(observedOrigins.all { it == ScheduledTaskManagementOrigin.APP_MAIN.name })
        timeAwarenessEnabled = false
        runTurn()
        assertEquals(2, disabledStep)
        assertEquals(savedState, repository.snapshot())
    }

    @Test
    fun scheduledTaskToolSchemaAndDirectValidationRemainBounded() = runBlocking {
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

        val invalidCount = handle.validationErrorForTool(
            ScheduledTaskAction.Create(
                draft("Sensitive prompt").copy(endCondition = ScheduledTaskEndCondition.AfterOccurrences(1)),
            ),
        )
        assertTrue(invalidCount?.contains("endCondition: One-time tasks cannot have a repeat end condition.") == true)
        assertFalse(invalidCount.orEmpty().contains("Sensitive prompt"))
        assertTrue(source.definition.description.contains("apply directly"))
        assertFalse(source.definition.description.contains("PENDING_CONFIRMATION"))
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
        val wrongSession = handle.requestAction(
            agentAccess().copy(sessionId = "persona-session"),
            requestId = "wrong-session",
            action = ScheduledTaskAction.Create(draft("Must not save")),
        ) as ScheduledTaskActionResult.Rejected
        val wrongUser = handle.requestAction(
            boundOwnerAccess().copy(userId = "qq-owner"),
            requestId = "wrong-user",
            action = ScheduledTaskAction.Create(draft("Must not save")),
        ) as ScheduledTaskActionResult.Rejected
        val unknownOrigin = handle.requestAction(
            boundOwnerAccess().copy(origin = ScheduledTaskAccessOrigin.OTHER),
            requestId = "unknown-origin",
            action = ScheduledTaskAction.Create(draft("Must not save")),
        ) as ScheduledTaskActionResult.Rejected
        val modelObserver = uiHandle.observeMainUiState(agentAccess()).first()
        val modelSkip = uiHandle.skipFirstTaskGuide(agentAccess())

        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, (nonMain as ScheduledTaskSnapshotResult.Rejected).reason)
        assertEquals(ScheduledTaskRejection.INACTIVE_INSTALLATION, (wrongInstallation as ScheduledTaskSnapshotResult.Rejected).reason)
        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, wrongSession.reason)
        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, wrongUser.reason)
        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, unknownOrigin.reason)
        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, (modelObserver as ScheduledTaskUiStateResult.Rejected).reason)
        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, (modelSkip as ScheduledTaskUiStateResult.Rejected).reason)
        assertTrue((handle.snapshot(uiAccess()) as ScheduledTaskSnapshotResult.Visible).snapshot.tasks.isEmpty())
    }

    private fun handle(
        repository: ScheduledTaskRepository,
        clock: Clock = Clock.fixed(now, ZoneId.of("UTC")),
        systemZoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
    ) = ScheduledTasksPluginHandleImpl(repository, identity, clock, systemZoneIdProvider)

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
        sessionId = "main",
        userId = userId,
        sessionScope = ToolScope.MAIN_SESSION,
        installationIdentity = identity,
    )

    private fun agentAccess(executionId: String = "execution-1") = ScheduledTaskAccessContext(
        origin = ScheduledTaskAccessOrigin.APP_AGENT_MAIN,
        sessionId = "main",
        userId = "local-user",
        sessionScope = ToolScope.MAIN_SESSION,
        installationIdentity = identity,
        executionId = executionId,
    )

    @Test
    fun grantProvenanceIsStampedByCallerAndCannotBeSuppliedByModel() = runBlocking {
        val repository = InMemoryScheduledTaskRepository()
        val handle = handle(repository)
        val platform = ToolInstallationIdentity("platform", "platform-install")
        val forged = com.elymbot.core.contract.ScheduledTaskToolGrant(platform, "send", "bot",
            com.elymbot.core.contract.ScheduledTaskGrantOrigin.APP_MAIN)
        val draft = draft("Review").copy(grants = listOf(forged))
        val owner = boundOwnerAccess()
        val confirmation = handle.requestAction(owner, "owner-create", ScheduledTaskAction.Create(draft)) as ScheduledTaskActionResult.ConfirmationRequired
        val proposed = (confirmation.requestedAction as ScheduledTaskAction.Create).draft.grants.single()
        assertEquals(com.elymbot.core.contract.ScheduledTaskGrantOrigin.BOUND_OWNER_PLATFORM_PRIVATE, proposed.authorizationOrigin)
        assertEquals(owner.authorizationRoute, proposed.authorizationRoute)
        val wrongRoute = owner.copy(authorizationRoute = owner.authorizationRoute?.copy(actorId = "other"))
        val denied = handle.confirmAction(wrongRoute, confirmation.confirmationId, confirmation.initiatingExecutionId, true)
        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, (denied as ScheduledTaskActionResult.Rejected).reason)
        val saved = handle.confirmAction(owner, confirmation.confirmationId, confirmation.initiatingExecutionId, true) as ScheduledTaskActionResult.Saved
        assertEquals(proposed, saved.task.grants.single())
        val panel = handle.requestAction(uiAccess(), "panel-create", ScheduledTaskAction.Create(
            draft.copy(grants = listOf(proposed)))) as ScheduledTaskActionResult.Saved
        assertEquals(com.elymbot.core.contract.ScheduledTaskGrantOrigin.APP_MAIN, panel.task.grants.single().authorizationOrigin)
        assertNull(panel.task.grants.single().authorizationRoute)
        val automatic = handle.requestAction(owner.copy(origin = ScheduledTaskAccessOrigin.OTHER), "auto-create", ScheduledTaskAction.Create(draft))
        assertEquals(ScheduledTaskRejection.UNAUTHORIZED, (automatic as ScheduledTaskActionResult.Rejected).reason)
        val forgedCall = handle.toolSources.single().execute(
            ModelToolCall("forged", "ScheduledTasks", """{"action":"create","title":"Review","prompt":"Review","startLocalDateTime":"2026-11-23T11:00","timeZoneId":"UTC","repeatRule":{"kind":"ONCE"},"grants":[{"identity":{"pluginId":"platform","instanceId":"platform-install"},"toolId":"send","accountId":"bot","authorizationOrigin":"APP_MAIN"}]}"""),
            toolContext("app", "local-user"), {},
        )
        assertEquals(ToolResultStatus.REJECTED, forgedCall.status)
        assertTrue(forgedCall.content.contains("supplied by the host"))
    }

    private fun boundOwnerAccess(executionId: String = "execution-1") = ScheduledTaskAccessContext(
        origin = ScheduledTaskAccessOrigin.BOUND_OWNER_QQ_PRIVATE,
        sessionId = "main",
        userId = "local-user",
        sessionScope = ToolScope.MAIN_SESSION,
        installationIdentity = identity,
        executionId = executionId,
        authorizationRoute = MessageRoute("qq", "private", "bot", "owner", ToolInstallationIdentity("qq", "qq-install"),
            com.elymbot.core.contract.PlatformMessageScene.PRIVATE),
    )

    private fun toolContext(
        channel: String,
        actor: String,
        conversation: String = "conversation",
    ): ToolExecutionContext = ToolExecutionContext(
        sessionId = "main",
        turnSequence = 1,
        attemptId = "attempt-1",
        historyUpperBoundExclusive = 2,
        scope = ToolScope.MAIN_SESSION,
        executionId = "execution-1",
        installationIdentity = identity,
        inputMessage = AgentMessage(
            origin = MessageRoute(channelId = channel, conversationId = conversation, actorId = actor),
            segments = emptyList(),
        ),
    )

    private suspend fun Channel<ScheduledTaskUiStateResult>.visibleWhen(
        predicate: (com.elymbot.core.contract.ScheduledTaskUiState) -> Boolean,
    ) = withTimeout(2_000L) {
        receiveAsFlow().first { result ->
            result is ScheduledTaskUiStateResult.Visible && predicate(result.state)
        }
    }.let { (it as ScheduledTaskUiStateResult.Visible).state }
}
