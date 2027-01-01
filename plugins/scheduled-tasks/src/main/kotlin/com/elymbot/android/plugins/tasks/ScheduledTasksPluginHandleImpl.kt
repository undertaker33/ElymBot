package com.elymbot.android.plugins.tasks

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PluginEntrypoint
import com.elymbot.core.contract.PluginHandle
import com.elymbot.core.contract.PluginHostContext
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolDeclaration
import com.elymbot.core.contract.ScheduledTask
import com.elymbot.core.contract.ScheduledTaskState
import com.elymbot.core.contract.ScheduledTaskMonitorCheck
import com.elymbot.core.contract.PlatformMonitorResult
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ScheduledTaskTarget
import com.elymbot.core.contract.ScheduledTaskMonitor
import com.elymbot.core.contract.ScheduledTaskMonitorMode
import com.elymbot.core.contract.ScheduledTaskToolGrant
import com.elymbot.core.contract.ScheduledTaskGrantOrigin
import com.elymbot.core.contract.ScheduledTaskAccessContext
import com.elymbot.core.contract.ScheduledTaskAccessOrigin
import com.elymbot.core.contract.ScheduledTaskAction
import com.elymbot.core.contract.ScheduledTaskActionResult
import com.elymbot.core.contract.ScheduledTaskCreationSource
import com.elymbot.core.contract.ScheduledTaskDraft as ApiTaskDraft
import com.elymbot.core.contract.ScheduledTaskEndCondition as ApiEndCondition
import com.elymbot.core.contract.ScheduledTaskManagementOrigin
import com.elymbot.core.contract.ScheduledTaskRejection
import com.elymbot.core.contract.ScheduledTaskRepeatRule as ApiRepeatRule
import com.elymbot.core.contract.ScheduledTaskRunFailureKind as ApiRunFailureKind
import com.elymbot.core.contract.ScheduledTaskRunOrigin as ApiRunOrigin
import com.elymbot.core.contract.ScheduledTaskRunRecord as ApiRunRecord
import com.elymbot.core.contract.ScheduledTaskRunRequest as ApiRunRequest
import com.elymbot.core.contract.ScheduledTaskRunReceipt as ApiRunReceipt
import com.elymbot.core.contract.ScheduledTaskRunStatus as ApiRunStatus
import com.elymbot.core.contract.ScheduledTaskSnapshot
import com.elymbot.core.contract.ScheduledTaskSnapshotResult
import com.elymbot.core.contract.ScheduledTaskUiState
import com.elymbot.core.contract.ScheduledTaskUiStateResult
import com.elymbot.core.contract.ScheduledTasksPluginHandle
import com.elymbot.core.contract.*
import com.elymbot.core.contract.ScheduledTasksUiHandle
import com.elymbot.core.contract.ScheduledTaskPendingActionProvider
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

private const val MAIN_SESSION_ID = "main"
private const val APP_USER_ID = "local-user"
private const val SCHEDULED_TASKS_TOOL_ID = "elymbot.scheduled-tasks"

/** Public no-argument entrypoint declared by the signed plugin package manifest. */
class ScheduledTasksPluginEntrypoint : PluginEntrypoint {
    override fun prepare(context: PluginHostContext): PluginHandle = ScheduledTasksPluginHandleImpl(
        repository = FileScheduledTaskRepository(context.dataDirectory),
        installationIdentity = context.installationIdentity,
    )
}

internal class ScheduledTasksPluginHandleImpl(
    private val repository: ScheduledTaskRepository,
    private val installationIdentity: ToolInstallationIdentity,
    private val clock: Clock = Clock.systemUTC(),
    private val systemZoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
) : ScheduledTasksPluginHandle, ScheduledTasksUiHandle, ScheduledTasksReadingHandle, ScheduledTaskPendingActionProvider {
    private val service = ScheduledTasksService(repository, installationIdentity, clock)
    private val scheduler = ScheduledTaskScheduler(repository, installationIdentity)
    private data class PendingConfirmation(
        val result: ScheduledTaskActionResult.ConfirmationRequired,
        val origin: ScheduledTaskAccessContext,
        val readingPlan: ScheduledTaskReadingPlan? = null,
    )
    private val confirmations = java.util.concurrent.ConcurrentHashMap<String, PendingConfirmation>()
    private val confirmationRevision = MutableStateFlow(0L)

    override suspend fun pendingAction(confirmationId: String): ScheduledTaskAction? =
        confirmations[confirmationId]?.result?.takeIf { it.expiresAt > clock.instant() }?.requestedAction

    override val toolSources: List<ToolSource> = listOf(ScheduledTasksToolSource(this, systemZoneIdProvider))
    override val toolDeclarations = listOf(PluginToolDeclaration(SCHEDULED_TASKS_TOOL_ID, PluginToolAccess.TASK_MANAGEMENT))

    override suspend fun snapshot(
        access: ScheduledTaskAccessContext,
        taskId: String?,
    ): ScheduledTaskSnapshotResult {
        accessRejection(access, requireUi = false)?.let { return ScheduledTaskSnapshotResult.Rejected(it) }
        return try {
            withContext(Dispatchers.IO) {
                service.snapshot(taskId, clock.instant())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ScheduledTaskSnapshotResult.Rejected(ScheduledTaskRejection.STORE_UNAVAILABLE)
        }
    }

    override fun observeMainUiState(
        access: ScheduledTaskAccessContext,
        taskId: String?,
    ): Flow<ScheduledTaskUiStateResult> = combine(
        service.observeMainUiState(access, taskId).flowOn(Dispatchers.IO), confirmationRevision,
    ) { result, _ ->
        if (result is ScheduledTaskUiStateResult.Visible) {
            ScheduledTaskUiStateResult.Visible(result.state.copy(pendingConfirmations = confirmations.values.map { it.result }))
        } else result
    }

    override suspend fun skipFirstTaskGuide(
        access: ScheduledTaskAccessContext,
    ): ScheduledTaskUiStateResult {
        accessRejection(access, requireUi = true)?.let { return ScheduledTaskUiStateResult.Rejected(it) }
        return try {
            withContext(Dispatchers.IO) {
                service.skipFirstTaskGuide(clock.instant())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ScheduledTaskUiStateResult.Rejected(ScheduledTaskRejection.STORE_UNAVAILABLE)
        }
    }

    override suspend fun pendingReadingPlan(confirmationId: String): ScheduledTaskReadingPlan? =
        confirmations[confirmationId]?.takeIf { it.result.expiresAt > clock.instant() }?.readingPlan

    override suspend fun pendingReadingPlans(): Map<String, ScheduledTaskReadingPlan> =
        confirmations.entries.mapNotNull { (id, pending) ->
            pending.readingPlan?.takeIf { pending.result.expiresAt > clock.instant() }?.let { id to it }
        }.toMap()

    override suspend fun discardReadingConfirmation(confirmationId: String) {
        val pending = confirmations[confirmationId] ?: return
        if (pending.readingPlan != null && confirmations.remove(confirmationId, pending)) confirmationRevision.value += 1L
    }

    override suspend fun readingPlans(activeIdentity: ToolInstallationIdentity): Map<String, ScheduledTaskReadingPlan> =
        withContext(Dispatchers.IO) {
            if (service.isClosed() || activeIdentity != installationIdentity) emptyMap()
            else repository.snapshot().tasks.values.mapNotNull { task -> task.readingPlan?.let { task.id to it } }.toMap()
        }

    override suspend fun requestReadingAction(
        access: ScheduledTaskAccessContext,
        requestId: String,
        action: ScheduledTaskAction,
        plan: ScheduledTaskReadingPlan,
    ): ScheduledTaskActionResult {
        accessRejection(access, requireUi = false)?.let { return ScheduledTaskActionResult.Rejected(it) }
        if (action !is ScheduledTaskAction.Create && action !is ScheduledTaskAction.Update &&
            !(action is ScheduledTaskAction.Resume && action.draft != null) || !validReadingPlan(plan)) return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.INVALID_INPUT)
        val stamped = stampAction(action, access) ?: return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.UNAUTHORIZED)
        fun grant(g: ScheduledTaskToolGrant) = g.copy(
            authorizationOrigin = when (access.origin) {
                ScheduledTaskAccessOrigin.APP_UI_MAIN, ScheduledTaskAccessOrigin.APP_AGENT_MAIN -> ScheduledTaskGrantOrigin.APP_MAIN
                else -> ScheduledTaskGrantOrigin.BOUND_OWNER_PLATFORM_PRIVATE
            },
            authorizationRoute = access.authorizationRoute,
        )
        val trusted = plan.copy(readGrant = grant(plan.readGrant), delivery =
            (plan.delivery as? ScheduledReadingDelivery.PublicMention)?.let { it.copy(writeGrant = grant(it.writeGrant)) } ?: plan.delivery)
        fun draft(d: ApiTaskDraft) = d.copy(grants = listOfNotNull(trusted.readGrant,
            (trusted.delivery as? ScheduledReadingDelivery.PublicMention)?.writeGrant), target = null, monitor = null)
        val operation = when (stamped) {
            is ScheduledTaskAction.Create -> stamped.copy(draft = draft(stamped.draft))
            is ScheduledTaskAction.Update -> stamped.copy(draft = draft(stamped.draft))
            is ScheduledTaskAction.Resume -> stamped.copy(draft = stamped.draft?.let(::draft))
            else -> return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.INVALID_INPUT)
        }
        if (access.origin == ScheduledTaskAccessOrigin.APP_AGENT_MAIN) {
            if (trusted.kind != ScheduledReadingKind.DELEGATION) return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.UNAUTHORIZED)
            val execution = access.executionId ?: return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.UNAUTHORIZED)
            val now = clock.instant()
            confirmations.entries.removeIf { it.value.result.expiresAt <= now }
            if (confirmations.size >= 100) return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.STORE_UNAVAILABLE)
            val kind = when (operation) {
                is ScheduledTaskAction.Create -> ScheduledTaskActionKind.CREATE
                is ScheduledTaskAction.Update -> ScheduledTaskActionKind.UPDATE
                else -> ScheduledTaskActionKind.RESUME
            }
            val title = when (operation) {
                is ScheduledTaskAction.Create -> operation.draft.title
                is ScheduledTaskAction.Update -> operation.draft.title
                is ScheduledTaskAction.Resume -> operation.draft?.title.orEmpty()
                else -> ""
            }
            val confirmation = ScheduledTaskActionResult.ConfirmationRequired(UUID.randomUUID().toString(), requestId,
                execution, operation, ScheduledTaskConfirmationSummary(kind, title), now.plusSeconds(300))
            confirmations[confirmation.confirmationId] = PendingConfirmation(confirmation, access, trusted)
            confirmationRevision.value += 1L
            return confirmation
        }
        if (access.origin != ScheduledTaskAccessOrigin.APP_UI_MAIN) return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.UNAUTHORIZED)
        return try {
            withContext(Dispatchers.IO) { service.apply(requestId, operation, TaskCreationSource.APP, clock.instant(), trusted) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.STORE_UNAVAILABLE) }
    }

    private fun validReadingPlan(plan: ScheduledTaskReadingPlan): Boolean {
        val read = plan.readGrant
        val sourceValid = when (val source = plan.source) {
            is ScheduledReadingSource.Search -> (source.theme.isNotBlank() || !source.tag.isNullOrBlank()) &&
                source.theme.length <= 100 && (source.tag?.length ?: 0) <= 50
            is ScheduledReadingSource.Section -> source.name.isNotBlank() && source.name.length <= 200
            is ScheduledReadingSource.Author -> source.profileUrl.isNotBlank() && source.profileUrl.length <= 1000
        }
        val mention = plan.delivery as? ScheduledReadingDelivery.PublicMention
        if (plan.kind == ScheduledReadingKind.DELEGATION && plan.delivery == ScheduledReadingDelivery.None ||
            plan.kind == ScheduledReadingKind.DAILY_BROWSING && plan.delivery != ScheduledReadingDelivery.None) return false
        return sourceValid && plan.postsPerRun in 1..8 && !read.accountId.isNullOrBlank() && read.toolId.isNotBlank() &&
            (mention == null || (plan.kind == ScheduledReadingKind.DELEGATION && mention.accountId.isNotBlank() &&
                mention.writeGrant.installationIdentity == read.installationIdentity && mention.writeGrant.accountId == read.accountId &&
                mention.writeGrant.toolId.isNotBlank() && mention.writeGrant.toolId != read.toolId))
    }

    override suspend fun readingRunCounts(activeIdentity: ToolInstallationIdentity): Map<String, ScheduledReadingRunCounts> =
        withContext(Dispatchers.IO) {
            if (service.isClosed() || activeIdentity != installationIdentity) emptyMap()
            else repository.snapshot().runs.values.mapNotNull { run -> run.readingCounts?.let { run.runId to it } }.toMap()
        }

    override suspend fun readingRun(activeIdentity: ToolInstallationIdentity, taskId: String, runId: String): ScheduledReadingRunState? =
        withContext(Dispatchers.IO) {
            if (service.isClosed() || activeIdentity != installationIdentity) return@withContext null
            val state = repository.snapshot()
            val task = state.tasks[taskId] ?: return@withContext null
            val run = state.runs[runId] ?: return@withContext null
            val plan = task.readingPlan ?: return@withContext null
            if (run.taskId != taskId || run.scheduleRevision != task.revision || run.status != TaskRunStatus.RUNNING) return@withContext null
            ScheduledReadingRunState(plan, emptySet())
        }

    override suspend fun recordReadingPosts(
        activeIdentity: ToolInstallationIdentity, taskId: String, runId: String, postIds: Set<String>,
        matchedPostIds: Set<String>?, counts: ScheduledReadingRunCounts,
    ): Boolean = withContext(Dispatchers.IO) {
        val validCount = if (counts.status == ScheduledReadingRunStatus.READ_FAILED) {
            postIds.isEmpty() && matchedPostIds == null && counts.summary == null && counts.readCount in 0..8
        } else counts.readCount == postIds.size
        if (service.isClosed() || activeIdentity != installationIdentity || matchedPostIds?.all { it in postIds } == false ||
            postIds.any { it.isBlank() || it.length > 1024 } || !validCount ||
            counts.matchCount != matchedPostIds?.size || (counts.summary?.length ?: 0) > 4000
        ) return@withContext false
        repository.transact { state ->
            val task = state.tasks[taskId]
            val run = state.runs[runId]
            if (task?.readingPlan == null || run?.taskId != taskId || run.scheduleRevision != task.revision ||
                run.status != TaskRunStatus.RUNNING || run.readingCounts != null ||
                counts.readCount > task.readingPlan.postsPerRun || !readingRunCurrent(task, run)
            ) state to false else state.copy(
                runs = state.runs + (runId to run.copy(readingCounts = counts, readingMatchedIds = matchedPostIds.orEmpty())),
            ) to true
        }
    }

    private fun readingRunCurrent(task: TaskRecord, run: TaskRunRecord): Boolean =
        run.scheduleRevision == task.revision && run.status == TaskRunStatus.RUNNING &&
            (task.state == ScheduledTaskState.RUNNING ||
                run.origin == TaskRunOrigin.MANUAL && task.state == ScheduledTaskState.PAUSED)

    override suspend fun claimReadingNotifications(
        activeIdentity: ToolInstallationIdentity, taskId: String, runId: String, postIds: Set<String>,
    ): ScheduledReadingNotificationClaim = withContext(Dispatchers.IO) {
        if (service.isClosed() || activeIdentity != installationIdentity || postIds.size > 8) {
            return@withContext ScheduledReadingNotificationClaim.Unavailable
        }
        try {
            repository.transact { state ->
                val task = state.tasks[taskId]
                val run = state.runs[runId]
                if (task?.readingPlan == null || run?.taskId != taskId || !readingRunCurrent(task, run) ||
                    task.readingPlan.delivery == ScheduledReadingDelivery.None || !run.readingMatchedIds.containsAll(postIds)
                ) return@transact state to ScheduledReadingNotificationClaim.Unavailable
                val claimed = postIds - task.notifiedPostIds - run.claimedNotificationIds
                if (task.notifiedPostIds.size + claimed.size > 100000) {
                    return@transact state to ScheduledReadingNotificationClaim.StorageFailed
                }
                state.copy(tasks = state.tasks + (taskId to task.copy(notifiedPostIds = task.notifiedPostIds + claimed)),
                    runs = state.runs + (runId to run.copy(claimedNotificationIds = run.claimedNotificationIds + claimed))) to
                    ScheduledReadingNotificationClaim.Claimed(claimed)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { ScheduledReadingNotificationClaim.StorageFailed }
    }

    override suspend fun releaseReadingNotifications(
        activeIdentity: ToolInstallationIdentity, taskId: String, runId: String, postIds: Set<String>,
    ) = withContext(Dispatchers.IO) {
        if (service.isClosed() || activeIdentity != installationIdentity) return@withContext
        repository.transact { state ->
            val task = state.tasks[taskId]
            val run = state.runs[runId]
            if (task == null || run?.taskId != taskId || !run.claimedNotificationIds.containsAll(postIds)) state to Unit
            else state.copy(tasks = state.tasks + (taskId to task.copy(notifiedPostIds = task.notifiedPostIds - postIds)),
                runs = state.runs + (runId to run.copy(claimedNotificationIds = run.claimedNotificationIds - postIds))) to Unit
        }
    }

    override suspend fun requestAction(
        access: ScheduledTaskAccessContext,
        requestId: String,
        action: ScheduledTaskAction,
    ): ScheduledTaskActionResult {
        accessRejection(access, requireUi = false)?.let { return ScheduledTaskActionResult.Rejected(it) }
        val editedReadingId = when (action) {
            is ScheduledTaskAction.Update -> action.taskId
            is ScheduledTaskAction.Resume -> action.taskId.takeIf { action.draft != null }
            else -> null
        }
        if (editedReadingId != null && withContext(Dispatchers.IO) {
                repository.snapshot().tasks[editedReadingId]?.readingPlan != null
            }) return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.INVALID_INPUT)
        val stampedAction = stampAction(action, access)
            ?: return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.UNAUTHORIZED)
        if (access.origin != ScheduledTaskAccessOrigin.APP_UI_MAIN) {
            val draft = when (stampedAction) {
                is ScheduledTaskAction.Create -> stampedAction.draft
                is ScheduledTaskAction.Update -> stampedAction.draft
                is ScheduledTaskAction.Resume -> stampedAction.draft
                else -> null
            }
            val existing = when (stampedAction) {
                is ScheduledTaskAction.Resume -> withContext(Dispatchers.IO) { repository.snapshot().tasks[stampedAction.taskId] }
                is ScheduledTaskAction.RunNow -> withContext(Dispatchers.IO) { repository.snapshot().tasks[stampedAction.taskId] }
                else -> null
            }
            val sensitive = draft?.let {
                it.target != null || it.monitor != null || it.grants.isNotEmpty() || it.agentCompletionCondition != null
            } == true || existing?.let {
                it.target != null || it.monitor != null || it.grants.isNotEmpty()
            } == true
            if (sensitive) {
                val executionId = access.executionId ?: return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.UNAUTHORIZED)
                val now = clock.instant()
                confirmations.entries.removeIf { it.value.result.expiresAt <= now }
                if (confirmations.size >= 100) return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.STORE_UNAVAILABLE)
                val kind = when (action) {
                    is ScheduledTaskAction.Create -> com.elymbot.core.contract.ScheduledTaskActionKind.CREATE
                    is ScheduledTaskAction.Update -> com.elymbot.core.contract.ScheduledTaskActionKind.UPDATE
                    is ScheduledTaskAction.RunNow -> com.elymbot.core.contract.ScheduledTaskActionKind.RUN_NOW
                    else -> com.elymbot.core.contract.ScheduledTaskActionKind.RESUME
                }
                val confirmation = ScheduledTaskActionResult.ConfirmationRequired(
                    UUID.randomUUID().toString(), requestId, executionId, stampedAction,
                    com.elymbot.core.contract.ScheduledTaskConfirmationSummary(kind, draft?.title ?: existing?.title.orEmpty()),
                    now.plusSeconds(300),
                )
                confirmations[confirmation.confirmationId] = PendingConfirmation(confirmation, access)
                confirmationRevision.value += 1L
                return confirmation
            }
        }
        return try {
            withContext(Dispatchers.IO) {
                val creationSource = if (access.origin == ScheduledTaskAccessOrigin.APP_UI_MAIN) {
                    TaskCreationSource.APP
                } else {
                    TaskCreationSource.AGENT
                }
                service.apply(requestId, stampedAction, creationSource, clock.instant())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.STORE_UNAVAILABLE)
        }
    }

    /** Grant provenance comes exclusively from the host-attested caller. */
    private fun stampAction(action: ScheduledTaskAction, access: ScheduledTaskAccessContext): ScheduledTaskAction? {
        fun stamp(draft: ApiTaskDraft): ApiTaskDraft? {
            val origin: ScheduledTaskGrantOrigin
            val route: MessageRoute?
            when (access.origin) {
                ScheduledTaskAccessOrigin.APP_UI_MAIN, ScheduledTaskAccessOrigin.APP_AGENT_MAIN -> {
                    origin = ScheduledTaskGrantOrigin.APP_MAIN
                    route = null
                }
                ScheduledTaskAccessOrigin.BOUND_OWNER_QQ_PRIVATE, ScheduledTaskAccessOrigin.BOUND_OWNER_PLATFORM_PRIVATE -> {
                    val owner = access.authorizationRoute ?: return null
                    if (owner.scene != PlatformMessageScene.PRIVATE || owner.installationIdentity == null ||
                        owner.accountId.isNullOrBlank() || owner.actorId.isNullOrBlank()
                    ) return null
                    origin = ScheduledTaskGrantOrigin.BOUND_OWNER_PLATFORM_PRIVATE
                    route = owner
                }
                ScheduledTaskAccessOrigin.OTHER -> return null
            }
            fun grant(value: ScheduledTaskToolGrant) = value.copy(authorizationOrigin = origin, authorizationRoute = route)
            return draft.copy(grants = draft.grants.map(::grant), monitor = draft.monitor?.let {
                it.copy(checkTool = grant(it.checkTool), actionTool = grant(it.actionTool))
            })
        }
        return when (action) {
            is ScheduledTaskAction.Create -> action.copy(draft = stamp(action.draft) ?: return null)
            is ScheduledTaskAction.Update -> action.copy(draft = stamp(action.draft) ?: return null)
            is ScheduledTaskAction.Resume -> action.copy(draft = action.draft?.let { stamp(it) ?: return null })
            else -> action
        }
    }

    override suspend fun confirmAction(
        accessNow: ScheduledTaskAccessContext,
        confirmationId: String,
        initiatingExecutionId: String,
        approved: Boolean,
    ): ScheduledTaskActionResult {
        accessRejection(accessNow, requireUi = false)?.let { return ScheduledTaskActionResult.Rejected(it) }
        val pending = confirmations[confirmationId]
            ?: return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.CONFIRMATION_EXPIRED)
        val originalCaller = accessNow.origin == pending.origin.origin && accessNow.sessionId == pending.origin.sessionId &&
            accessNow.userId == pending.origin.userId && accessNow.authorizationRoute == pending.origin.authorizationRoute &&
            !accessNow.executionId.isNullOrBlank()
        if (accessNow.origin != ScheduledTaskAccessOrigin.APP_UI_MAIN && !originalCaller) {
            return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.UNAUTHORIZED)
        }
        if (pending.result.initiatingExecutionId != initiatingExecutionId || pending.result.expiresAt <= clock.instant()) {
            return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.CONFIRMATION_EXPIRED)
        }
        if (!confirmations.remove(confirmationId, pending)) {
            return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.CONFIRMATION_EXPIRED)
        }
        confirmationRevision.value += 1L
        if (!approved) return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.CONFIRMATION_DECLINED)
        return try {
            withContext(Dispatchers.IO) {
                service.apply(pending.result.requestId, pending.result.requestedAction, TaskCreationSource.AGENT, clock.instant(), pending.readingPlan)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.STORE_UNAVAILABLE)
        }
    }

    internal suspend fun validationErrorForTool(action: ScheduledTaskAction): String? = try {
        withContext(Dispatchers.IO) { service.validationErrorForTool(action, clock.instant()) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    override suspend fun nextWakeAt(
        now: Instant,
        activeIdentity: ToolInstallationIdentity,
    ): Instant? = withContext(Dispatchers.IO) {
        scheduler.nextWakeAt(now, activeIdentity)
    }

    override suspend fun collectPendingRuns(
        now: Instant,
        activeIdentity: ToolInstallationIdentity,
    ): List<ApiRunRequest> = withContext(Dispatchers.IO) {
        scheduler.collectPendingRuns(now, activeIdentity).map(TaskRunRequest::toApi)
    }

    override suspend fun monitorChecks(activeIdentity: ToolInstallationIdentity, now: Instant): List<ScheduledTaskMonitorCheck> =
        withContext(Dispatchers.IO) { scheduler.monitorChecks(activeIdentity, now) }

    override suspend fun activeMonitors(activeIdentity: ToolInstallationIdentity): List<ScheduledTaskMonitorCheck> =
        withContext(Dispatchers.IO) { scheduler.activeMonitors(activeIdentity) }

    override suspend fun recordMonitorCheck(
        activeIdentity: ToolInstallationIdentity,
        check: ScheduledTaskMonitorCheck,
        result: PlatformMonitorResult,
        now: Instant,
    ): List<ApiRunRequest> = withContext(Dispatchers.IO) {
        scheduler.recordMonitorCheck(activeIdentity, check, result, now).map(TaskRunRequest::toApi)
    }

    override suspend fun setDependencyAvailability(
        activeIdentity: ToolInstallationIdentity, taskId: String, revision: Long,
        available: Boolean, reason: String?, now: Instant,
    ) = withContext(Dispatchers.IO) {
        scheduler.setDependencyAvailability(activeIdentity, taskId, revision, available, reason, now)
    }

    override suspend fun canContinueRun(activeIdentity: ToolInstallationIdentity, runId: String): Boolean =
        withContext(Dispatchers.IO) { scheduler.canContinueRun(activeIdentity, runId) }

    override suspend fun recordRunReceipt(
        activeIdentity: ToolInstallationIdentity,
        receipt: ApiRunReceipt,
    ): ApiRunRecord? = withContext(Dispatchers.IO) {
        scheduler.recordRunReceipt(activeIdentity, receipt)
    }

    override fun close() {
        confirmations.clear()
        confirmationRevision.value += 1L
        service.close()
    }

    private fun accessRejection(
        access: ScheduledTaskAccessContext,
        requireUi: Boolean,
    ): ScheduledTaskRejection? {
        if (service.isClosed()) return ScheduledTaskRejection.INACTIVE_INSTALLATION
        if (access.installationIdentity != installationIdentity) {
            return ScheduledTaskRejection.INACTIVE_INSTALLATION
        }
        if (access.sessionId != MAIN_SESSION_ID || access.userId != APP_USER_ID ||
            access.sessionScope != ToolScope.MAIN_SESSION
        ) {
            return ScheduledTaskRejection.UNAUTHORIZED
        }
        return when (access.origin) {
            ScheduledTaskAccessOrigin.APP_UI_MAIN -> null
            ScheduledTaskAccessOrigin.APP_AGENT_MAIN,
            ScheduledTaskAccessOrigin.BOUND_OWNER_QQ_PRIVATE,
            ScheduledTaskAccessOrigin.BOUND_OWNER_PLATFORM_PRIVATE -> {
                if (requireUi || access.executionId.isNullOrBlank()) {
                    ScheduledTaskRejection.UNAUTHORIZED
                } else {
                    null
                }
            }
            ScheduledTaskAccessOrigin.OTHER -> ScheduledTaskRejection.UNAUTHORIZED
        }
    }
}

private class ScheduledTasksService(
    private val repository: ScheduledTaskRepository,
    private val installationIdentity: ToolInstallationIdentity,
    private val clock: Clock,
) {
    private val uiRevision = MutableStateFlow(0L)
    @Volatile
    private var closed = false

    fun isClosed(): Boolean = closed

    fun observeMainUiState(
        access: ScheduledTaskAccessContext,
        taskId: String?,
    ): Flow<ScheduledTaskUiStateResult> = flow {
        uiAccessRejection(access)?.let { reason ->
            emit(ScheduledTaskUiStateResult.Rejected(reason))
            return@flow
        }

        while (currentCoroutineContext().isActive) {
            if (closed) {
                emit(ScheduledTaskUiStateResult.Rejected(ScheduledTaskRejection.INACTIVE_INSTALLATION))
                return@flow
            }
            val beforeDataRevision = repository.dataRevision.value
            val beforeUiRevision = uiRevision.value
            val now = clock.instant()
            val result = try {
                uiState(taskId, now)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ScheduledTaskUiStateResult.Rejected(ScheduledTaskRejection.STORE_UNAVAILABLE)
            }
            val afterDataRevision = repository.dataRevision.value
            val afterUiRevision = uiRevision.value
            emit(
                if (result is ScheduledTaskUiStateResult.Visible) {
                    ScheduledTaskUiStateResult.Visible(result.state.copy(dataRevision = afterDataRevision))
                } else {
                    result
                },
            )
            if (result is ScheduledTaskUiStateResult.Rejected) return@flow
            if (closed || beforeDataRevision != afterDataRevision || beforeUiRevision != afterUiRevision) continue

            awaitUiChange(afterDataRevision, afterUiRevision)
        }
    }

    fun skipFirstTaskGuide(
        now: Instant,
    ): ScheduledTaskUiStateResult {
        repository.transact { state ->
            val nextState = if (state.guideSkipped) state else state.copy(guideSkipped = true)
            nextState to Unit
        }
        return uiState(taskId = null, now = now)
    }

    fun snapshot(
        taskId: String?,
        now: Instant,
    ): ScheduledTaskSnapshotResult {
        return snapshot(repository.snapshot(), taskId, now)
    }

    private fun snapshot(
        state: TaskStoreState,
        taskId: String?,
        now: Instant,
    ): ScheduledTaskSnapshotResult {
        if (taskId != null && taskId !in state.tasks) {
            return ScheduledTaskSnapshotResult.Rejected(ScheduledTaskRejection.TASK_NOT_FOUND)
        }
        val tasks = state.tasks.values.asSequence()
            .sortedBy { it.createdAt }
            .map { task -> task.toApi(state, now) }
            .toList()
        val runs = if (taskId == null) {
            emptyList()
        } else {
            state.runs.values.asSequence()
                .filter { it.taskId == taskId }
                .sortedByDescending(TaskRunRecord::triggeredAt)
                .take(RUN_HISTORY_LIMIT)
                .map { run -> run.toApi() }
                .toList()
        }
        return ScheduledTaskSnapshotResult.Visible(
            ScheduledTaskSnapshot(capturedAt = now, tasks = tasks, runs = runs),
        )
    }

    private fun uiState(
        taskId: String?,
        now: Instant,
    ): ScheduledTaskUiStateResult {
        val state = repository.snapshot()
        val snapshot = when (val result = snapshot(state, taskId, now)) {
            is ScheduledTaskSnapshotResult.Visible -> result.snapshot
            is ScheduledTaskSnapshotResult.Rejected -> return ScheduledTaskUiStateResult.Rejected(result.reason)
        }
        return ScheduledTaskUiStateResult.Visible(
            ScheduledTaskUiState(
                snapshot = snapshot,
                pendingConfirmations = emptyList(),
                firstTaskCreated = state.firstTaskCreated,
                guideSkipped = state.guideSkipped,
                dataRevision = repository.dataRevision.value,
            ),
        )
    }

    private fun uiAccessRejection(access: ScheduledTaskAccessContext): ScheduledTaskRejection? = when {
        closed -> ScheduledTaskRejection.INACTIVE_INSTALLATION
        access.installationIdentity != installationIdentity -> ScheduledTaskRejection.INACTIVE_INSTALLATION
        access.origin != ScheduledTaskAccessOrigin.APP_UI_MAIN -> ScheduledTaskRejection.UNAUTHORIZED
        access.sessionId != MAIN_SESSION_ID || access.userId != APP_USER_ID ||
            access.sessionScope != ToolScope.MAIN_SESSION ->
            ScheduledTaskRejection.UNAUTHORIZED
        else -> null
    }

    private suspend fun awaitUiChange(dataRevision: Long, observedUiRevision: Long) {
        combine(repository.dataRevision, uiRevision) { data, ui -> data to ui }
            .first { (data, ui) -> data != dataRevision || ui != observedUiRevision }
    }

    fun validationErrorForTool(action: ScheduledTaskAction, now: Instant): String? {
        return when (action) {
            is ScheduledTaskAction.Create -> TaskDraftValidator.validationError(action.draft.toDomain(), now)?.withTaskField()
            is ScheduledTaskAction.Update -> {
                val existing = repository.snapshot().tasks[action.taskId] ?: return null
                if (existing.revision != action.expectedRevision) return null
                TaskDraftValidator.validationError(action.draft.toDomain(), now, existing)?.withTaskField()
            }
            else -> null
        }
    }

    private fun String.withTaskField(): String {
        val field = when {
            startsWith("Task title") -> "title"
            startsWith("Task prompt") -> "prompt"
            startsWith("Task time must") || startsWith("The selected local time") ||
                startsWith("A new one-time task") -> "startLocalDateTime"
            startsWith("Task time zone") -> "timeZoneId"
            startsWith("This repeat rule") -> "repeatRule"
            startsWith("An interval") || startsWith("The interval") -> "repeatRule.hours"
            startsWith("One-time tasks") || startsWith("An end condition") -> "endCondition"
            startsWith("An end date") || startsWith("The end date") -> "endCondition.date"
            startsWith("An execution count") || startsWith("The execution count") -> "endCondition.count"
            else -> null
        }
        return if (field == null) this else "$field: $this"
    }

    fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            uiRevision.value += 1L
        }
    }

    fun apply(
        requestId: String,
        action: ScheduledTaskAction,
        creationSource: TaskCreationSource,
        now: Instant,
        readingPlan: ScheduledTaskReadingPlan? = null,
    ): ScheduledTaskActionResult {
        if (requestId.isBlank() || requestId.length > MAX_REQUEST_ID_LENGTH) {
            return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.INVALID_INPUT)
        }
        val fingerprint = action.fingerprint() + (readingPlan?.let { ":reading:" + it.toString() } ?: "")
        return repository.transact { state ->
            state.mutationReceipts[requestId]?.let { receipt ->
                val prior = resultFromReceipt(state, receipt, fingerprint)
                return@transact state to prior
            }

            val editedId = when (action) {
                is ScheduledTaskAction.Update -> action.taskId
                is ScheduledTaskAction.Resume -> action.taskId
                else -> null
            }
            if (readingPlan?.kind == ScheduledReadingKind.DAILY_BROWSING && state.tasks.values.any {
                    it.id != editedId && it.readingPlan?.kind == ScheduledReadingKind.DAILY_BROWSING &&
                        it.readingPlan.readGrant.installationIdentity == readingPlan.readGrant.installationIdentity &&
                        it.readingPlan.readGrant.accountId == readingPlan.readGrant.accountId
                }) return@transact state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.INVALID_INPUT)
            val outcome = when (action) {
                is ScheduledTaskAction.Create -> create(state, requestId, fingerprint, action.draft, creationSource, now)
                is ScheduledTaskAction.Update -> update(state, requestId, fingerprint, action, now)
                is ScheduledTaskAction.Pause -> setEnabled(state, requestId, fingerprint, action.taskId, action.expectedRevision, false, now)
                is ScheduledTaskAction.Resume -> resume(state, requestId, fingerprint, action, now)
                is ScheduledTaskAction.Complete -> complete(state, requestId, fingerprint, action, creationSource, now)
                is ScheduledTaskAction.Delete -> delete(state, requestId, fingerprint, action.taskId, action.expectedRevision)
                is ScheduledTaskAction.RunNow -> runNow(state, requestId, fingerprint, action, now)
            }
            val saved = outcome.second as? ScheduledTaskActionResult.Saved
            if (readingPlan == null || saved == null) outcome else {
                val task = outcome.first.tasks.getValue(saved.task.id)
                val previous = state.tasks[task.id]
                val sameAccount = previous?.readingPlan?.readGrant?.let {
                    it.installationIdentity == readingPlan.readGrant.installationIdentity && it.accountId == readingPlan.readGrant.accountId
                } == true
                val runs = if (previous?.readingPlan != null && !sameAccount) {
                    outcome.first.runs.mapValues { (_, run) ->
                        if (run.taskId == task.id) run.copy(
                            readingCounts = null, readingMatchedIds = emptySet(), claimedNotificationIds = emptySet(),
                        ) else run
                    }
                } else outcome.first.runs
                val next = outcome.first.copy(
                    tasks = outcome.first.tasks + (task.id to task.copy(
                        readingPlan = readingPlan, notifiedPostIds = if (sameAccount) previous?.notifiedPostIds.orEmpty() else emptySet(),
                    )),
                    runs = runs,
                )
                next to outcome.second
            }
        }
    }

    private fun create(
        state: TaskStoreState,
        requestId: String,
        fingerprint: String,
        draft: ApiTaskDraft,
        creationSource: TaskCreationSource,
        now: Instant,
    ): Pair<TaskStoreState, ScheduledTaskActionResult> {
        val domainDraft = draft.toDomain()
        if (TaskDraftValidator.validationError(domainDraft, now) != null) {
            return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.INVALID_INPUT)
        }
        val taskId = UUID.randomUUID().toString()
        val task = domainDraft.toTask(
            id = taskId,
            revision = 1,
            enabled = true,
            eligibleFrom = now,
            creationSource = creationSource,
            createdAt = now,
            updatedAt = now,
        )
        val receipt = MutationReceipt(requestId, fingerprint, MutationResultKind.CREATED, taskId, revision = 1)
        val nextState = state.copy(
            tasks = state.tasks + (taskId to task),
            mutationReceipts = state.mutationReceipts + (requestId to receipt),
            firstTaskCreated = true,
        )
        return nextState to ScheduledTaskActionResult.Saved(task.toApi(nextState, now))
    }

    private fun update(
        state: TaskStoreState,
        requestId: String,
        fingerprint: String,
        action: ScheduledTaskAction.Update,
        now: Instant,
    ): Pair<TaskStoreState, ScheduledTaskActionResult> {
        val existing = state.tasks[action.taskId]
            ?: return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.TASK_NOT_FOUND)
        if (existing.revision != action.expectedRevision) {
            return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.REVISION_CONFLICT)
        }
        val domainDraft = action.draft.toDomain()
        if (TaskDraftValidator.validationError(domainDraft, now, existing) != null) {
            return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.INVALID_INPUT)
        }
        val updated = domainDraft.toTask(
            id = existing.id,
            revision = existing.revision + 1,
            enabled = existing.enabled,
            eligibleFrom = now,
            creationSource = existing.creationSource,
            createdAt = existing.createdAt,
            updatedAt = now,
        )
        val preserved = updated.copy(
            state = existing.state,
            completedAt = existing.completedAt,
            completionReason = existing.completionReason,
            readingPlan = existing.readingPlan,
            notifiedPostIds = existing.notifiedPostIds,
        )
        val nextRuns = invalidateQueuedRuns(state.runs, existing.id, updated.revision, now)
        val receipt = MutationReceipt(requestId, fingerprint, MutationResultKind.UPDATED, updated.id, updated.revision)
        val nextState = state.copy(
            tasks = state.tasks + (preserved.id to preserved),
            runs = nextRuns,
            mutationReceipts = state.mutationReceipts + (requestId to receipt),
        )
        return nextState to ScheduledTaskActionResult.Saved(preserved.toApi(nextState, now))
    }

    private fun setEnabled(
        state: TaskStoreState,
        requestId: String,
        fingerprint: String,
        taskId: String,
        expectedRevision: Long,
        enabled: Boolean,
        now: Instant,
    ): Pair<TaskStoreState, ScheduledTaskActionResult> {
        val task = state.tasks[taskId]
            ?: return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.TASK_NOT_FOUND)
        if (task.revision != expectedRevision) {
            return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.REVISION_CONFLICT)
        }
        val kind = if (enabled) MutationResultKind.RESUMED else MutationResultKind.PAUSED
        val desiredState = if (enabled) ScheduledTaskState.RUNNING else ScheduledTaskState.PAUSED
        if (task.state == desiredState && task.enabled == enabled) {
            val receipt = MutationReceipt(requestId, fingerprint, kind, taskId, task.revision)
            val nextState = state.copy(mutationReceipts = state.mutationReceipts + (requestId to receipt))
            return nextState to ScheduledTaskActionResult.Saved(task.toApi(nextState, now))
        }
        val updated = task.copy(
            revision = task.revision + 1,
            enabled = enabled,
            eligibleFrom = now,
            updatedAt = now,
            state = desiredState,
            dependencyReason = null,
            monitorInitialized = false,
            monitorCursor = null,
            lastCheckedAt = null,
        )
        val nextRuns = invalidateQueuedRuns(state.runs, task.id, updated.revision, now)
        val receipt = MutationReceipt(requestId, fingerprint, kind, taskId, updated.revision)
        val nextState = state.copy(
            tasks = state.tasks + (taskId to updated),
            runs = nextRuns,
            mutationReceipts = state.mutationReceipts + (requestId to receipt),
        )
        return nextState to ScheduledTaskActionResult.Saved(updated.toApi(nextState, now))
    }

    private fun resume(
        state: TaskStoreState,
        requestId: String,
        fingerprint: String,
        action: ScheduledTaskAction.Resume,
        now: Instant,
    ): Pair<TaskStoreState, ScheduledTaskActionResult> {
        val task = state.tasks[action.taskId]
            ?: return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.TASK_NOT_FOUND)
        if (task.revision != action.expectedRevision) {
            return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.REVISION_CONFLICT)
        }
        if (!task.hasGrantProvenance() && action.draft == null) {
            return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.TASK_NOT_ENABLED)
        }
        if (task.state != ScheduledTaskState.COMPLETED && action.draft == null) {
            val future = ScheduleCalculator.nextOccurrenceAfter(task, now, task.acceptedCount)
            if (!task.enabled && future == null && task.monitor == null) {
                return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.INVALID_INPUT)
            }
            return setEnabled(state, requestId, fingerprint, task.id, task.revision, true, now)
        }
        val draft = action.draft?.toDomain()
            ?: return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.INVALID_INPUT)
        if (TaskDraftValidator.validationError(draft, now) != null) {
            return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.INVALID_INPUT)
        }
        val updated = draft.toTask(task.id, task.revision + 1, true, now, task.creationSource, task.createdAt, now)
        if (ScheduleCalculator.nextOccurrenceAfter(updated, now, 0) == null) {
            return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.INVALID_INPUT)
        }
        val receipt = MutationReceipt(requestId, fingerprint, MutationResultKind.RESUMED, task.id, updated.revision)
        val nextState = state.copy(tasks = state.tasks + (task.id to updated),
            runs = invalidateQueuedRuns(state.runs, task.id, updated.revision, now),
            mutationReceipts = state.mutationReceipts + (requestId to receipt))
        return nextState to ScheduledTaskActionResult.Saved(updated.toApi(nextState, now))
    }

    private fun complete(
        state: TaskStoreState,
        requestId: String,
        fingerprint: String,
        action: ScheduledTaskAction.Complete,
        source: TaskCreationSource,
        now: Instant,
    ): Pair<TaskStoreState, ScheduledTaskActionResult> {
        val task = state.tasks[action.taskId]
            ?: return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.TASK_NOT_FOUND)
        if (task.revision != action.expectedRevision) {
            return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.REVISION_CONFLICT)
        }
        if (source == TaskCreationSource.AGENT && task.agentCompletionCondition.isNullOrBlank()) {
            return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.UNAUTHORIZED)
        }
        val updated = if (task.state == ScheduledTaskState.COMPLETED) task else task.copy(
            revision = task.revision + 1, enabled = false, state = ScheduledTaskState.COMPLETED,
            completedAt = now, completionReason = if (source == TaskCreationSource.APP) "USER_COMPLETED" else "AGENT_COMPLETED", updatedAt = now,
        )
        val receipt = MutationReceipt(requestId, fingerprint, MutationResultKind.COMPLETED, task.id, updated.revision)
        val nextState = state.copy(tasks = state.tasks + (task.id to updated),
            runs = invalidateQueuedRuns(state.runs, task.id, updated.revision, now),
            mutationReceipts = state.mutationReceipts + (requestId to receipt))
        return nextState to ScheduledTaskActionResult.Saved(updated.toApi(nextState, now))
    }

    private fun delete(
        state: TaskStoreState,
        requestId: String,
        fingerprint: String,
        taskId: String,
        expectedRevision: Long,
    ): Pair<TaskStoreState, ScheduledTaskActionResult> {
        val task = state.tasks[taskId]
            ?: return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.TASK_NOT_FOUND)
        if (task.revision != expectedRevision) {
            return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.REVISION_CONFLICT)
        }
        val receipt = MutationReceipt(requestId, fingerprint, MutationResultKind.DELETED, taskId)
        val nextState = state.copy(
            tasks = state.tasks - taskId,
            runs = state.runs.filterValues { it.taskId != taskId },
            mutationReceipts = state.mutationReceipts + (requestId to receipt),
        )
        return nextState to ScheduledTaskActionResult.Deleted(taskId)
    }

    private fun runNow(
        state: TaskStoreState,
        requestId: String,
        fingerprint: String,
        action: ScheduledTaskAction.RunNow,
        now: Instant,
    ): Pair<TaskStoreState, ScheduledTaskActionResult> {
        val task = state.tasks[action.taskId]
            ?: return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.TASK_NOT_FOUND)
        if (task.revision != action.expectedRevision) {
            return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.REVISION_CONFLICT)
        }
        if (task.state == ScheduledTaskState.DEPENDENCY_MISSING || !task.hasGrantProvenance()) {
            return state to ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.TASK_NOT_ENABLED)
        }
        val runId = UUID.nameUUIDFromBytes(
            "${installationIdentity.pluginId}|${installationIdentity.instanceId}|manual|$requestId"
                .toByteArray(StandardCharsets.UTF_8),
        ).toString()
        val run = TaskRunRecord(
            taskId = task.id,
            runId = runId,
            occurrenceId = null,
            scheduleRevision = task.revision,
            plannedAt = null,
            triggeredAt = now,
            origin = TaskRunOrigin.MANUAL,
            installationIdentity = installationIdentity,
            requestId = requestId,
            status = TaskRunStatus.QUEUED,
            updatedAt = now,
        )
        val receipt = MutationReceipt(requestId, fingerprint, MutationResultKind.RUN_QUEUED, task.id, task.revision, runId)
        val nextState = state.copy(
            runs = state.runs + (runId to run),
            mutationReceipts = state.mutationReceipts + (requestId to receipt),
        )
        return nextState to ScheduledTaskActionResult.RunQueued(run.toApiRequest(task))
    }

    private fun invalidateQueuedRuns(
        runs: Map<String, TaskRunRecord>,
        taskId: String,
        currentRevision: Long,
        now: Instant,
    ): Map<String, TaskRunRecord> = runs.mapValues { (_, run) ->
        if (run.taskId == taskId && run.status == TaskRunStatus.QUEUED &&
            run.scheduleRevision != currentRevision
        ) {
            run.copy(status = TaskRunStatus.CANCELLED, updatedAt = now, failureKind = TaskRunFailureKind.TASK_CHANGED)
        } else {
            run
        }
    }

    private fun resultFromReceipt(
        state: TaskStoreState,
        receipt: MutationReceipt,
        actionFingerprint: String?,
    ): ScheduledTaskActionResult {
        if (actionFingerprint != null && actionFingerprint != receipt.fingerprint) {
            return ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.IDEMPOTENCY_CONFLICT)
        }
        return when (receipt.resultKind) {
            MutationResultKind.CREATED,
            MutationResultKind.UPDATED,
            MutationResultKind.PAUSED,
            MutationResultKind.RESUMED,
            MutationResultKind.COMPLETED -> state.tasks[receipt.taskId]?.let { task ->
                ScheduledTaskActionResult.Saved(task.toApi(state, clock.instant()))
            } ?: ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.TASK_NOT_FOUND)
            MutationResultKind.DELETED -> ScheduledTaskActionResult.Deleted(receipt.taskId)
            MutationResultKind.RUN_QUEUED -> {
                val run = receipt.runId?.let(state.runs::get)
                val task = state.tasks[receipt.taskId]
                if (run == null || task == null || run.scheduleRevision != task.revision) {
                    ScheduledTaskActionResult.Rejected(ScheduledTaskRejection.REVISION_CONFLICT)
                } else {
                    ScheduledTaskActionResult.RunQueued(run.toApiRequest(task))
                }
            }
        }
    }

    private fun TaskRecord.toApi(state: TaskStoreState, now: Instant): ScheduledTask = ScheduledTask(
        id = id,
        revision = revision,
        title = title,
        prompt = prompt,
        startLocalDateTime = startLocalDateTime,
        timeZoneId = timeZoneId,
        repeatRule = repeatRule.toApi(),
        endCondition = endCondition.toApi(),
        enabled = enabled,
        nextRunAt = if (!enabled) {
            null
        } else {
            state.runs.values.firstOrNull { run ->
                run.taskId == id && run.origin == TaskRunOrigin.SCHEDULED && run.status == TaskRunStatus.QUEUED &&
                    run.scheduleRevision == revision && run.installationIdentity == installationIdentity
            }?.plannedAt ?: ScheduleCalculator.nextOccurrenceAfter(
                this,
                now,
                acceptedCount,
            )?.plannedAt
        },
        creationSource = when (creationSource) {
            TaskCreationSource.APP -> ScheduledTaskCreationSource.APP
            TaskCreationSource.AGENT -> ScheduledTaskCreationSource.AGENT
        },
        createdAt = createdAt,
        updatedAt = updatedAt,
        state = if (this.state == ScheduledTaskState.DEPENDENCY_MISSING) ScheduledTaskState.PAUSED else this.state,
        completedAt = completedAt,
        completionReason = completionReason,
        target = target,
        monitor = monitor,
        grants = grants,
        agentCompletionCondition = agentCompletionCondition,
        dependencyReason = null,
    )

    private fun TaskRepeatRule.toApi(): ApiRepeatRule = when (kind) {
        TaskRepeatKind.ONCE -> ApiRepeatRule.Once
        TaskRepeatKind.DAILY -> ApiRepeatRule.Daily
        TaskRepeatKind.WEEKLY -> ApiRepeatRule.Weekly
        TaskRepeatKind.INTERVAL_HOURS -> ApiRepeatRule.IntervalHours(requireNotNull(intervalHours))
    }

    private fun ApiRepeatRule.toDomain(): TaskRepeatRule = when (this) {
        ApiRepeatRule.Once -> TaskRepeatRule(TaskRepeatKind.ONCE)
        ApiRepeatRule.Daily -> TaskRepeatRule(TaskRepeatKind.DAILY)
        ApiRepeatRule.Weekly -> TaskRepeatRule(TaskRepeatKind.WEEKLY)
        is ApiRepeatRule.IntervalHours -> TaskRepeatRule(TaskRepeatKind.INTERVAL_HOURS, hours)
    }

    private fun TaskEndCondition.toApi(): ApiEndCondition = when (kind) {
        TaskEndKind.NEVER -> ApiEndCondition.Never
        TaskEndKind.DATE -> ApiEndCondition.OnDate(requireNotNull(endDate))
        TaskEndKind.COUNT -> ApiEndCondition.AfterOccurrences(requireNotNull(occurrenceCount))
    }

    private fun ApiEndCondition.toDomain(): TaskEndCondition = when (this) {
        ApiEndCondition.Never -> TaskEndCondition(TaskEndKind.NEVER)
        is ApiEndCondition.OnDate -> TaskEndCondition(TaskEndKind.DATE, endDate = date)
        is ApiEndCondition.AfterOccurrences -> TaskEndCondition(TaskEndKind.COUNT, occurrenceCount = count)
    }

    private fun ApiTaskDraft.toDomain(): TaskDraft = TaskDraft(
        title = title.trim(),
        prompt = prompt.trim(),
        startLocalDateTime = startLocalDateTime,
        timeZoneId = timeZoneId,
        repeatRule = repeatRule.toDomain(),
        endCondition = endCondition.toDomain(),
        target = target,
        monitor = monitor,
        grants = grants,
        agentCompletionCondition = agentCompletionCondition,
    )

    private fun TaskDraft.toTask(
        id: String,
        revision: Long,
        enabled: Boolean,
        eligibleFrom: Instant,
        creationSource: TaskCreationSource,
        createdAt: Instant,
        updatedAt: Instant,
    ): TaskRecord = TaskRecord(
        id = id,
        revision = revision,
        title = title,
        prompt = prompt,
        startLocalDateTime = startLocalDateTime,
        timeZoneId = timeZoneId,
        repeatRule = repeatRule,
        endCondition = endCondition,
        enabled = enabled,
        eligibleFrom = eligibleFrom,
        creationSource = creationSource,
        createdAt = createdAt,
        updatedAt = updatedAt,
        target = target,
        monitor = monitor,
        grants = grants,
        agentCompletionCondition = agentCompletionCondition,
    )

    private fun TaskRunRecord.toApi(): ApiRunRecord = ApiRunRecord(
        taskId = taskId,
        runId = runId,
        occurrenceId = occurrenceId,
        scheduleRevision = scheduleRevision,
        plannedAt = plannedAt,
        triggeredAt = triggeredAt,
        origin = ApiRunOrigin.valueOf(origin.name),
        installationIdentity = installationIdentity,
        status = ApiRunStatus.valueOf(status.name),
        updatedAt = updatedAt,
        failureKind = failureKind?.let { ApiRunFailureKind.valueOf(it.name) },
        actionReceipts = actionReceipts,
    )

    private fun TaskRunRecord.toApiRequest(task: TaskRecord): ApiRunRequest = ApiRunRequest(
        taskId = taskId,
        runId = runId,
        occurrenceId = occurrenceId,
        scheduleRevision = scheduleRevision,
        plannedAt = plannedAt,
        triggeredAt = triggeredAt,
        title = task.title,
        prompt = task.prompt,
        timeZoneId = task.timeZoneId,
        origin = ApiRunOrigin.valueOf(origin.name),
        installationIdentity = installationIdentity,
        target = target ?: task.target,
        monitor = task.monitor,
        grants = task.grants,
        contentId = contentId,
        retryActionIds = retryActionIds,
    )

    private fun TaskRunRequest.toApi(): ApiRunRequest = ApiRunRequest(
        taskId = taskId,
        runId = runId,
        occurrenceId = occurrenceId,
        scheduleRevision = scheduleRevision,
        plannedAt = plannedAt,
        triggeredAt = triggeredAt,
        title = title,
        prompt = prompt,
        timeZoneId = timeZoneId,
        origin = ApiRunOrigin.valueOf(origin.name),
        installationIdentity = installationIdentity,
        target = target,
        monitor = monitor,
        grants = grants,
        contentId = contentId,
    )

    private fun ScheduledTaskAction.fingerprint(): String = MessageDigest.getInstance("SHA-256")
        .digest(toString().toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }

    private fun scheduledExecutionCount(state: TaskStoreState, taskId: String): Int =
        state.runs.values.count { run ->
            run.taskId == taskId && run.origin == TaskRunOrigin.SCHEDULED &&
                run.status != TaskRunStatus.MISSED && run.status != TaskRunStatus.STALE &&
                (run.status != TaskRunStatus.QUEUED || run.installationIdentity == installationIdentity)
        }

    private companion object {
        const val RUN_HISTORY_LIMIT = 6
        const val MAX_REQUEST_ID_LENGTH = 256
    }
}

private class ScheduledTasksToolSource(
    private val handle: ScheduledTasksPluginHandleImpl,
    private val systemZoneIdProvider: () -> ZoneId,
) : ToolSource {
    override val definition = ToolDefinition(
        id = SCHEDULED_TASKS_TOOL_ID,
        name = "ScheduledTasks",
        description = "For the App main session or a bound owner's authorized private platform conversation. list is read-only and returns the current local time and time zone. Authorized changes apply directly; reply from the action result and do not poll with list.",
        parametersJsonSchema = PARAMETERS_SCHEMA,
        scopes = setOf(ToolScope.MAIN_SESSION),
    )

    override suspend fun execute(
        call: ModelToolCall,
        context: ToolExecutionContext,
        onProgress: suspend (ToolProgress) -> Unit,
    ): ToolExecutionResult {
        val access = context.toTaskAccessContext()
            ?: return if (context.installationIdentity == null) {
                rejected(call.callId, "Tool plugin installation is inactive.")
            } else {
                rejected(call.callId, ScheduledTaskRejection.UNAUTHORIZED)
            }
        val args = try {
            Json.parseToJsonElement(call.argumentsJson).jsonObject
        } catch (_: Exception) {
            return rejected(call.callId, "arguments must be a valid JSON object.")
        }
        val actionName = args.string("action")
            ?: return rejected(call.callId, "action is required and must be a string.")
        onProgress(ToolProgress("Checking scheduled tasks"))
        if (actionName == "list") {
            if ("taskId" in args && args.string("taskId") == null) {
                return rejected(call.callId, "taskId must be a string when provided.")
            }
            return when (val result = handle.snapshot(access, args.string("taskId"))) {
                is ScheduledTaskSnapshotResult.Visible -> ToolExecutionResult(
                    callId = call.callId,
                    status = ToolResultStatus.SUCCESS,
                    content = result.snapshot.toJson(systemZoneIdProvider()).toString(),
                )
                is ScheduledTaskSnapshotResult.Rejected -> rejected(call.callId, result.reason)
            }
        }

        val action = try {
            args.toAction(actionName)
        } catch (error: ToolInputException) {
            return rejected(call.callId, error.message ?: "Invalid scheduled task input.")
        }
        val requestId = listOf(
            context.executionId,
            context.attemptId,
            context.toolStepOrdinal.toString(),
            context.toolCallOrdinal.toString(),
            call.callId,
        ).joinToString(":")
        val reading = try {
            (args["_reading"] as? JsonObject)?.toReadingPlan()
        } catch (error: ToolInputException) {
            return rejected(call.callId, error.message ?: "Invalid reading plan.")
        }
        if ("reading" in args && reading == null) return rejected(call.callId, ScheduledTaskRejection.UNAUTHORIZED)
        val result = if (reading != null) {
            if (access.origin != ScheduledTaskAccessOrigin.APP_AGENT_MAIN || action !is ScheduledTaskAction.Create &&
                action !is ScheduledTaskAction.Update && action !is ScheduledTaskAction.Resume) {
                return rejected(call.callId, ScheduledTaskRejection.UNAUTHORIZED)
            }
            handle.requestReadingAction(access, requestId, action, reading)
        } else handle.requestAction(access, requestId, action)
        return when (result) {
            is ScheduledTaskActionResult.Rejected -> {
                val validationError = if (result.reason == ScheduledTaskRejection.INVALID_INPUT) {
                    handle.validationErrorForTool(action)
                } else {
                    null
                }
                rejected(call.callId, validationError ?: result.reason.message())
            }
            is ScheduledTaskActionResult.ConfirmationRequired -> ToolExecutionResult(
                callId = call.callId, status = ToolResultStatus.SUCCESS,
                content = buildJsonObject {
                    put("status", "CONFIRMATION_REQUIRED")
                    put("confirmationId", result.confirmationId)
                    put("initiatingExecutionId", result.initiatingExecutionId)
                    put("expiresAt", result.expiresAt.toString())
                }.toString(),
            )
            else -> ToolExecutionResult(
                callId = call.callId,
                status = ToolResultStatus.SUCCESS,
                content = result.toJson().toString(),
            )
        }
    }

    private fun ToolExecutionContext.toTaskAccessContext(): ScheduledTaskAccessContext? {
        val identity = installationIdentity ?: return null
        val origin = when (scheduledTaskManagementOrigin) {
            ScheduledTaskManagementOrigin.APP_MAIN -> ScheduledTaskAccessOrigin.APP_AGENT_MAIN
            ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE -> ScheduledTaskAccessOrigin.BOUND_OWNER_QQ_PRIVATE
            ScheduledTaskManagementOrigin.BOUND_OWNER_PLATFORM_PRIVATE -> ScheduledTaskAccessOrigin.BOUND_OWNER_PLATFORM_PRIVATE
            null -> ScheduledTaskAccessOrigin.OTHER
        }
        return ScheduledTaskAccessContext(
            origin = origin,
            sessionId = sessionId,
            userId = APP_USER_ID,
            sessionScope = scope,
            installationIdentity = identity,
            executionId = executionId,
            authorizationRoute = scheduledTaskAuthorizationRoute,
        )
    }

    private class ToolInputException(message: String) : Exception(message)

    private fun JsonObject.toAction(actionName: String): ScheduledTaskAction = when (actionName) {
        "create" -> ScheduledTaskAction.Create(taskDraft("create"))
        "update" -> ScheduledTaskAction.Update(
            taskId = requiredString("taskId", "update"),
            expectedRevision = requiredPositiveLong("expectedRevision", "update"),
            draft = taskDraft("update"),
        )
        "pause" -> ScheduledTaskAction.Pause(
            taskId = requiredString("taskId", "pause"),
            expectedRevision = requiredPositiveLong("expectedRevision", "pause"),
        )
        "resume" -> ScheduledTaskAction.Resume(
            taskId = requiredString("taskId", "resume"),
            expectedRevision = requiredPositiveLong("expectedRevision", "resume"),
            draft = if ("startLocalDateTime" in this) taskDraft("resume") else null,
        )
        "complete" -> ScheduledTaskAction.Complete(
            taskId = requiredString("taskId", "complete"),
            expectedRevision = requiredPositiveLong("expectedRevision", "complete"),
        )
        "delete" -> ScheduledTaskAction.Delete(
            taskId = requiredString("taskId", "delete"),
            expectedRevision = requiredPositiveLong("expectedRevision", "delete"),
        )
        "run_now" -> ScheduledTaskAction.RunNow(
            taskId = requiredString("taskId", "run_now"),
            expectedRevision = requiredPositiveLong("expectedRevision", "run_now"),
        )
        else -> throw ToolInputException("action must be one of list, create, update, pause, resume, complete, delete, or run_now.")
    }

    private fun JsonObject.taskDraft(actionName: String): ApiTaskDraft {
        val title = requiredString("title", actionName)
        val prompt = requiredString("prompt", actionName)
        val startValue = requiredString("startLocalDateTime", actionName)
        if (!LOCAL_DATE_TIME_PATTERN.matches(startValue)) {
            throw ToolInputException("startLocalDateTime must use local minute precision in YYYY-MM-DDTHH:mm format, without an offset.")
        }
        val start = try {
            LocalDateTime.parse(startValue)
        } catch (_: Exception) {
            throw ToolInputException("startLocalDateTime must be a valid local date and time in YYYY-MM-DDTHH:mm format.")
        }
        val zone = requiredString("timeZoneId", actionName)
        if (zone !in ZoneId.getAvailableZoneIds()) {
            throw ToolInputException("timeZoneId must be a valid IANA time zone ID, such as Asia/Shanghai or UTC.")
        }
        val repeat = requiredObject("repeatRule", actionName).toRepeatRule()
        val end = if ("endCondition" in this) {
            requiredObject("endCondition", actionName).toEndCondition()
        } else {
            ApiEndCondition.Never
        }
        val target = (this["target"] as? JsonObject)?.toTarget()
        val monitor = (this["monitor"] as? JsonObject)?.toMonitor()
        val grants = (this["grants"] as? kotlinx.serialization.json.JsonArray)?.map {
            (it as? JsonObject ?: throw ToolInputException("Each grant must be an object.")).toGrant()
        }.orEmpty()
        return ApiTaskDraft(title, prompt, start, zone, repeat, end, target, monitor, grants, string("agentCompletionCondition"))
    }

    private fun JsonObject.toReadingPlan(): ScheduledTaskReadingPlan {
        val source = requiredObject("source", "reading")
        val parsed = when (source.requiredString("kind", "source")) {
            "SEARCH" -> ScheduledReadingSource.Search(source.string("theme").orEmpty(), source.string("tag"))
            "SECTION" -> ScheduledReadingSource.Section(source.requiredString("name", "source"))
            "AUTHOR" -> ScheduledReadingSource.Author(source.requiredString("profileUrl", "source"))
            else -> throw ToolInputException("Unsupported reading source.")
        }
        val delivery = requiredObject("delivery", "reading")
        val output = when (delivery.requiredString("kind", "delivery")) {
            "APP_LINK" -> ScheduledReadingDelivery.AppLink
            "PUBLIC_MENTION" -> ScheduledReadingDelivery.PublicMention(
                delivery.requiredString("accountId", "delivery"), requiredObject("writeGrant", "reading").toGrant())
            else -> throw ToolInputException("Select App links or a verified public mention target.")
        }
        return ScheduledTaskReadingPlan(ScheduledReadingKind.DELEGATION,
            requiredObject("readGrant", "reading").toGrant(), parsed, requiredInt("postsPerRun", "reading"), output)
    }

    private fun JsonObject.toIdentity(): ToolInstallationIdentity = ToolInstallationIdentity(
        requiredString("pluginId", "identity"), requiredString("instanceId", "identity"),
    )

    private fun JsonObject.toRoute(): MessageRoute {
        val identity = requiredObject("identity", "route").toIdentity()
        val scene = try {
            PlatformMessageScene.valueOf(requiredString("scene", "route"))
        } catch (_: IllegalArgumentException) {
            throw ToolInputException("route.scene must be a supported platform scene.")
        }
        return MessageRoute(requiredString("channelId", "route"), requiredString("conversationId", "route"),
            requiredString("accountId", "route"), string("actorId"), identity, scene, string("contentId"), string("threadId"))
    }

    private fun JsonObject.toTarget(): ScheduledTaskTarget {
        val route = requiredObject("route", "target").toRoute()
        return ScheduledTaskTarget(requireNotNull(route.installationIdentity), route, mentionAccountId = string("mentionAccountId"))
    }

    private fun JsonObject.toGrant(): ScheduledTaskToolGrant {
        if ("authorizationOrigin" in this || "authorizationRoute" in this) {
            throw ToolInputException("Grant authorization is supplied by the host.")
        }
        return ScheduledTaskToolGrant(requiredObject("identity", "grant").toIdentity(),
            requiredString("toolId", "grant"), string("accountId"))
    }

    private fun JsonObject.toMonitor(): ScheduledTaskMonitor {
        val mode = try {
            ScheduledTaskMonitorMode.valueOf(requiredString("mode", "monitor"))
        } catch (_: IllegalArgumentException) {
            throw ToolInputException("monitor.mode must be NEXT_CHANGE or EVERY_CHANGE.")
        }
        return ScheduledTaskMonitor(requiredObject("source", "monitor").toRoute(),
            requiredObject("checkTool", "monitor").toGrant(), requiredObject("actionTool", "monitor").toGrant(),
            mode, requiredObject("target", "monitor").toTarget())
    }

    private fun JsonObject.toRepeatRule(): ApiRepeatRule = when (requiredString("kind", "repeatRule")) {
        "ONCE" -> ApiRepeatRule.Once
        "DAILY" -> ApiRepeatRule.Daily
        "WEEKLY" -> ApiRepeatRule.Weekly
        "INTERVAL_HOURS" -> ApiRepeatRule.IntervalHours(requiredInt("hours", "repeatRule"))
        else -> throw ToolInputException("repeatRule.kind must be ONCE, DAILY, WEEKLY, or INTERVAL_HOURS.")
    }

    private fun JsonObject.toEndCondition(): ApiEndCondition = when (requiredString("kind", "endCondition")) {
        "NEVER" -> ApiEndCondition.Never
        "DATE" -> {
            val value = requiredString("date", "endCondition")
            val date = try {
                LocalDate.parse(value)
            } catch (_: Exception) {
                throw ToolInputException("endCondition.date must be a valid date in YYYY-MM-DD format.")
            }
            ApiEndCondition.OnDate(date)
        }
        "COUNT" -> ApiEndCondition.AfterOccurrences(requiredInt("count", "endCondition"))
        else -> throw ToolInputException("endCondition.kind must be NEVER, DATE, or COUNT.")
    }

    private fun JsonObject.requiredObject(name: String, actionName: String): JsonObject =
        this[name] as? JsonObject ?: throw ToolInputException("$name is required for $actionName and must be an object.")

    private fun JsonObject.requiredString(name: String, actionName: String): String =
        string(name) ?: throw ToolInputException("$name is required for $actionName and must be a string.")

    private fun JsonObject.requiredInt(name: String, actionName: String): Int =
        int(name) ?: throw ToolInputException("$name is required for $actionName and must be an integer.")

    private fun JsonObject.requiredPositiveLong(name: String, actionName: String): Long =
        long(name)?.takeIf { it > 0L }
            ?: throw ToolInputException("$name is required for $actionName and must be a positive integer.")

    private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)
        ?.takeIf(JsonPrimitive::isString)
        ?.contentOrNull

    private fun JsonObject.int(name: String): Int? = (this[name] as? JsonPrimitive)
        ?.takeIf { !it.isString }
        ?.intOrNull

    private fun JsonObject.long(name: String): Long? = (this[name] as? JsonPrimitive)
        ?.takeIf { !it.isString }
        ?.longOrNull

    private fun rejected(callId: String, reason: ScheduledTaskRejection) = rejected(callId, reason.message())

    private fun ScheduledTaskRejection.message(): String = when (this) {
        ScheduledTaskRejection.UNAUTHORIZED -> "Scheduled task access is limited to the App main session or the bound owner's private QQ conversation."
        ScheduledTaskRejection.INACTIVE_INSTALLATION -> "The scheduled tasks plugin is no longer active."
        ScheduledTaskRejection.TASK_NOT_FOUND -> "The requested task does not exist."
        ScheduledTaskRejection.REVISION_CONFLICT -> "The task changed; list it again before applying the change."
        ScheduledTaskRejection.INVALID_INPUT -> "The scheduled task input is invalid."
        ScheduledTaskRejection.TASK_NOT_ENABLED -> "The task is paused and cannot be run by its schedule."
        ScheduledTaskRejection.CONFIRMATION_EXPIRED -> "No pending scheduled task confirmation is available."
        ScheduledTaskRejection.CONFIRMATION_DECLINED -> "The requested change was declined."
        ScheduledTaskRejection.IDEMPOTENCY_CONFLICT -> "This request ID was already used for a different action."
        ScheduledTaskRejection.STORE_UNAVAILABLE -> "The scheduled task store is unavailable; no result was confirmed."
    }

    private fun rejected(callId: String, message: String) = ToolExecutionResult(
        callId = callId,
        status = ToolResultStatus.REJECTED,
        content = message,
    )

    private fun ScheduledTaskSnapshot.toJson(currentZone: ZoneId) = buildJsonObject {
        put("capturedAt", capturedAt.toString())
        put("currentTimeZoneId", currentZone.id)
        put("currentLocalDateTime", capturedAt.atZone(currentZone).format(LOCAL_DATE_TIME_FORMATTER))
        put("tasks", buildJsonArray { tasks.forEach { add(it.toJson()) } })
        put("runs", buildJsonArray { runs.forEach { add(it.toJson()) } })
    }

    private fun ScheduledTask.toJson() = buildJsonObject {
        put("id", id)
        put("revision", revision)
        put("title", title)
        put("prompt", prompt)
        put("startLocalDateTime", startLocalDateTime.toString())
        put("timeZoneId", timeZoneId)
        put("repeatRule", repeatRule.toString())
        put("endCondition", endCondition.toString())
        put("enabled", enabled)
        put("state", state.name)
        put("completedAt", completedAt?.toString())
        put("completionReason", completionReason)
        put("agentCompletionCondition", agentCompletionCondition)
        put("target", target?.toJson() ?: JsonNull)
        put("monitor", monitor?.let {
            buildJsonObject {
                put("source", it.source.toJson())
                put("checkTool", it.checkTool.toJson())
                put("actionTool", it.actionTool.toJson())
                put("mode", it.mode.name)
                put("target", it.target.toJson())
            }
        } ?: JsonNull)
        put("grants", buildJsonArray { grants.forEach { add(it.toJson()) } })
        put("nextRunAt", nextRunAt?.toString())
        put("creationSource", creationSource.name)
        put("createdAt", createdAt.toString())
        put("updatedAt", updatedAt.toString())
    }

    private fun ToolInstallationIdentity.toJson() = buildJsonObject {
        put("pluginId", pluginId)
        put("instanceId", instanceId)
    }

    private fun MessageRoute.toJson() = buildJsonObject {
        put("channelId", channelId)
        put("conversationId", conversationId)
        put("accountId", accountId)
        put("actorId", actorId)
        put("identity", installationIdentity?.toJson() ?: JsonNull)
        put("scene", scene.name)
        put("contentId", contentId)
        put("threadId", threadId)
    }

    private fun ScheduledTaskTarget.toJson() = buildJsonObject {
        put("route", route.toJson())
        put("mentionAccountId", mentionAccountId)
    }

    private fun ScheduledTaskToolGrant.toJson() = buildJsonObject {
        put("identity", installationIdentity.toJson())
        put("toolId", toolId)
        put("accountId", accountId)
    }

    private fun ApiRunRecord.toJson() = buildJsonObject {
        put("taskId", taskId)
        put("runId", runId)
        put("occurrenceId", occurrenceId)
        put("scheduleRevision", scheduleRevision)
        put("plannedAt", plannedAt?.toString())
        put("triggeredAt", triggeredAt.toString())
        put("origin", origin.name)
        put("status", status.name)
        put("updatedAt", updatedAt.toString())
        put("failureKind", failureKind?.name)
        put("actionReceipts", buildJsonArray {
            actionReceipts.forEach { receipt ->
                add(buildJsonObject {
                    put("contentId", receipt.contentId)
                    put("actionId", receipt.actionId)
                    put("status", receipt.status.name)
                })
            }
        })
    }

    private fun ScheduledTaskActionResult.toJson() = when (this) {
        is ScheduledTaskActionResult.Saved -> buildJsonObject {
            put("status", "SAVED")
            put("task", task.toJson())
        }
        is ScheduledTaskActionResult.Deleted -> buildJsonObject {
            put("status", "DELETED")
            put("taskId", taskId)
        }
        is ScheduledTaskActionResult.RunQueued -> buildJsonObject {
            put("status", "RUN_QUEUED")
            put("run", run.toJson())
        }
        is ScheduledTaskActionResult.ConfirmationRequired ->
            error("Direct scheduled task actions cannot require confirmation.")
        is ScheduledTaskActionResult.Rejected -> buildJsonObject {
            put("status", "REJECTED")
            put("reason", reason.name)
        }
    }

    private fun ApiRunRequest.toJson() = buildJsonObject {
        put("taskId", taskId)
        put("runId", runId)
        put("occurrenceId", occurrenceId)
        put("scheduleRevision", scheduleRevision)
        put("plannedAt", plannedAt?.toString())
        put("triggeredAt", triggeredAt.toString())
        put("title", title)
        put("prompt", prompt)
        put("timeZoneId", timeZoneId)
        put("origin", origin.name)
    }

    private companion object {
        val LOCAL_DATE_TIME_PATTERN = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}$")
        val LOCAL_DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm")
        private const val IDENTITY_SCHEMA = """{"type":"object","properties":{"pluginId":{"type":"string"},"instanceId":{"type":"string"}},"required":["pluginId","instanceId"],"additionalProperties":false}"""
        private const val ROUTE_SCHEMA = """{"type":"object","properties":{"identity":$IDENTITY_SCHEMA,"channelId":{"type":"string"},"conversationId":{"type":"string"},"accountId":{"type":"string"},"actorId":{"type":"string"},"scene":{"type":"string","enum":["PRIVATE","GROUP","CHANNEL","CONTENT","COMMENT","DISCUSSION"]},"contentId":{"type":"string"},"threadId":{"type":"string"}},"required":["identity","channelId","conversationId","accountId","scene"],"additionalProperties":false}"""
        private const val TARGET_SCHEMA = """{"type":"object","properties":{"route":$ROUTE_SCHEMA,"mentionAccountId":{"type":"string"}},"required":["route"],"additionalProperties":false}"""
        private const val GRANT_SCHEMA = """{"type":"object","properties":{"identity":$IDENTITY_SCHEMA,"toolId":{"type":"string"},"accountId":{"type":"string"}},"required":["identity","toolId"],"additionalProperties":false}"""
        private const val MONITOR_SCHEMA = """{"type":"object","properties":{"source":$ROUTE_SCHEMA,"checkTool":$GRANT_SCHEMA,"actionTool":$GRANT_SCHEMA,"target":$TARGET_SCHEMA,"mode":{"type":"string","enum":["NEXT_CHANGE","EVERY_CHANGE"]}},"required":["source","checkTool","actionTool","target","mode"],"additionalProperties":false}"""
        private const val PARAMETERS_SCHEMA = """
            {
              "type": "object",
              "description": "Use list with readingOptions=true to discover authorized reading platforms. A reading delegation requires an explicit delivery choice and confirmation. Authorized actions apply immediately. Required fields by action are enforced below; endCondition defaults to NEVER for create/update when omitted.",
              "properties": {
                "action": {"type":"string","enum":["list","create","update","pause","resume","complete","delete","run_now"],"description":"List tasks or manage one authorized task. Complete requires an explicitly authorized completion condition."},
                "readingOptions":{"type":"boolean","description":"For list, ask the host for authorized reading platforms."},
                "reading": {
                  "type":"object",
                  "description":"Optional reading delegation for create, update or resume. Explicitly choose delivery with the user. Never use a public mention without an explicit target and available write capability.",
                  "properties":{
                    "platformId":{"type":"string","description":"Use the host-provided platform ID from reading_options."},
                    "source":{"type":"object","properties":{"kind":{"type":"string","enum":["SEARCH","SECTION","AUTHOR"]},"theme":{"type":"string"},"tag":{"type":"string"},"name":{"type":"string"},"profileUrl":{"type":"string"}},"required":["kind"],"additionalProperties":false},
                    "postsPerRun":{"type":"integer","minimum":1,"maximum":8},
                    "delivery":{"type":"object","properties":{"kind":{"type":"string","enum":["APP_LINK","PUBLIC_MENTION"]},"accountId":{"type":"string"}},"required":["kind"],"additionalProperties":false}
                  },
                  "required":["platformId","source","postsPerRun","delivery"],"additionalProperties":false
                },
                "target": $TARGET_SCHEMA,
                "monitor": $MONITOR_SCHEMA,
                "grants": {"type":"array","items":$GRANT_SCHEMA,"maxItems":100},
                "agentCompletionCondition": {"type":"string","description":"Explicit user-authorized condition for Agent completion."},
                "taskId": {"type":"string","minLength":1,"description":"Required for update, pause, resume, delete, and run_now. Optional for list to request one task and its history."},
                "expectedRevision": {"type":"integer","minimum":1,"description":"Required for update, pause, resume, delete, and run_now."},
                "title": {"type":"string","minLength":1,"maxLength":40,"description":"Required for create and update; at most 40 characters."},
                "prompt": {"type":"string","minLength":1,"maxLength":1600,"description":"Required for create and update; at most 1600 characters."},
                "startLocalDateTime": {"type":"string","pattern":"^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}$","description":"Required for create and update. Local minute precision as YYYY-MM-DDTHH:mm, with no seconds or UTC offset. Values such as 09:00 are valid."},
                "timeZoneId": {"type":"string","description":"Required for create and update. Use an IANA time zone ID such as Asia/Shanghai or UTC."},
                "repeatRule": {
                  "type":"object",
                  "description":"Required for create and update. Use ONCE, DAILY, WEEKLY, or INTERVAL_HOURS with hours from 1 to 168.",
                  "properties": {
                    "kind":{"type":"string","enum":["ONCE","DAILY","WEEKLY","INTERVAL_HOURS"],"description":"The schedule frequency."},
                    "hours":{"type":"integer","minimum":1,"maximum":168,"description":"Required when kind is INTERVAL_HOURS."}
                  },
                  "required":["kind"],"additionalProperties":false,
                  "oneOf":[
                    {"properties":{"kind":{"const":"ONCE"}},"required":["kind"]},
                    {"properties":{"kind":{"const":"DAILY"}},"required":["kind"]},
                    {"properties":{"kind":{"const":"WEEKLY"}},"required":["kind"]},
                    {"properties":{"kind":{"const":"INTERVAL_HOURS"}},"required":["kind","hours"]}
                  ]
                },
                "endCondition": {
                  "type":"object",
                  "description":"Optional for create and update; defaults to NEVER. ONCE only supports NEVER. Repeating tasks support NEVER, DATE, or COUNT.",
                  "properties": {
                    "kind":{"type":"string","enum":["NEVER","DATE","COUNT"],"description":"When the repeating schedule ends."},
                    "date":{"type":"string","format":"date","description":"Required when kind is DATE; on or after the task start date."},
                    "count":{"type":"integer","minimum":1,"maximum":999,"description":"Required when kind is COUNT."}
                  },
                  "required":["kind"],"additionalProperties":false,
                  "oneOf":[
                    {"properties":{"kind":{"const":"NEVER"}},"required":["kind"]},
                    {"properties":{"kind":{"const":"DATE"}},"required":["kind","date"]},
                    {"properties":{"kind":{"const":"COUNT"}},"required":["kind","count"]}
                  ]
                }
              },
              "required":["action"],"additionalProperties":false,
              "oneOf":[
                {"properties":{"action":{"const":"list"}},"required":["action"]},
                {"properties":{"action":{"const":"create"}},"required":["action","title","prompt","startLocalDateTime","timeZoneId","repeatRule"]},
                {"properties":{"action":{"const":"update"}},"required":["action","taskId","expectedRevision","title","prompt","startLocalDateTime","timeZoneId","repeatRule"]},
                {"properties":{"action":{"const":"pause"}},"required":["action","taskId","expectedRevision"]},
                {"properties":{"action":{"const":"resume"}},"required":["action","taskId","expectedRevision"]},
                {"properties":{"action":{"const":"complete"}},"required":["action","taskId","expectedRevision"]},
                {"properties":{"action":{"const":"delete"}},"required":["action","taskId","expectedRevision"]},
                {"properties":{"action":{"const":"run_now"}},"required":["action","taskId","expectedRevision"]}
              ]
            }
        """
    }
}

private fun TaskRunRequest.toApi(): ApiRunRequest = ApiRunRequest(
    taskId = taskId,
    runId = runId,
    occurrenceId = occurrenceId,
    scheduleRevision = scheduleRevision,
    plannedAt = plannedAt,
    triggeredAt = triggeredAt,
    title = title,
    prompt = prompt,
    timeZoneId = timeZoneId,
    origin = ApiRunOrigin.valueOf(origin.name),
    installationIdentity = installationIdentity,
    target = target,
    monitor = monitor,
    grants = grants,
    contentId = contentId,
    retryActionIds = retryActionIds,
)
