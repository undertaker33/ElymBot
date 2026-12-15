package com.elymbot.android.session

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.MessageEntity
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.ReplyDeliveryStatus
import com.elymbot.android.data.ReplyDeliveryTargetKind
import com.elymbot.android.data.RoomHistoryStore
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.ScheduledTaskRunInboxEntity
import com.elymbot.android.data.TimeAwarenessPreferences
import com.elymbot.android.data.TurnEntity
import com.elymbot.android.runtime.pluginpackage.PluginPackageExpectation
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.android.ui.ModelRole as UiModelRole
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentContinuationCheckpoint
import com.elymbot.core.contract.AgentContinuationSuspension
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentRuntimeContinuation
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelRole
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PersonaPrompt
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ScheduledTaskAccessContext
import com.elymbot.core.contract.ScheduledTaskAccessOrigin
import com.elymbot.core.contract.ScheduledTaskAction
import com.elymbot.core.contract.ScheduledTaskActionResult
import com.elymbot.core.contract.ScheduledTaskDraft
import com.elymbot.core.contract.ScheduledTaskEndCondition
import com.elymbot.core.contract.ScheduledTaskManagementOrigin
import com.elymbot.core.contract.ScheduledTaskRepeatRule
import com.elymbot.core.contract.ScheduledTaskRejection
import com.elymbot.core.contract.ScheduledTaskRunOrigin
import com.elymbot.core.contract.ScheduledTaskRunStatus
import com.elymbot.core.contract.ScheduledTaskSnapshotResult
import com.elymbot.core.contract.ScheduledTaskUiStateResult
import com.elymbot.core.contract.ScheduledTasksPluginHandle
import com.elymbot.core.contract.ScheduledTasksUiHandle
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolAccessContext
import com.elymbot.core.contract.ToolAccessDecision
import com.elymbot.core.contract.ToolAccessDenial
import com.elymbot.core.contract.ToolAccessPolicy
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.PluginToolAvailability
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolSource
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.context.ContextCompiler
import java.io.File
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class ScheduledTaskHostIntegrationTest {
    @Test
    fun deferredContinuationWakesWhenTheSameInstallationBecomesActive() = runBlocking {
        assumeTrue(
            "Run only when the signed scheduled-task probe is available.",
            InstrumentationRegistry.getArguments().getString("t02ScheduleProbe") == "true",
        )
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedFiles = File(base.cacheDir, "scheduled-restore-${UUID.randomUUID()}")
        check(isolatedFiles.mkdirs())
        val context = IsolatedPluginContext(base, isolatedFiles)
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries().build()
        val initialManager = PluginRuntimeManager(context)
        val restoredManager = PluginRuntimeManager(context)
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var service: ElymBotSessionService? = null
        try {
            val artifacts = File(base.cacheDir, "t02-scheduled-probe")
            val key = KeyFactory.getInstance("RSA")
                .generatePublic(X509EncodedKeySpec(File(artifacts, "probe-publisher-public.der").readBytes()))
            val expectation = PluginPackageExpectation(
                publisherId = "synthetic.elymbot.tests", pluginId = "scheduled-tasks", version = "0.0.1-probe",
                hostApi = "host-api-test-1", supportedAbis = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"),
                trustedPublisherKey = key,
            )
            initialManager.restore { null }
            val identity = initialManager.install(File(artifacts, "scheduled-tasks-probe.elymbot-plugin"), expectation)
                .installationIdentity
            val repository = ElymBotDataRepository(context, database)
            database.personaDao().insert(PersonaEntity(
                "scheduled-restore-persona", "Persona", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0,
            ))
            repository.initialize()
            val main = requireNotNull(database.conversationDao().getMain())
            database.modelConfigurationDao().upsertService(
                ModelServiceEntity("probe-model", "test", "Probe", "https://unused.invalid/v1", "model", "[]"),
            )
            database.modelConfigurationDao().upsertAssignment(ModelAssignmentEntity(UiModelRole.Text.name, "probe-model", "model"))
            val runId = "claimed-${UUID.randomUUID()}"
            database.scheduledTaskRunInboxDao().insertIfAbsent(ScheduledTaskRunInboxEntity(
                runId = runId, taskId = "task", occurrenceId = null, scheduleRevision = 1,
                plannedAtEpochMillis = null, triggeredAtEpochMillis = 1, title = "Task", prompt = "Run task",
                timeZoneId = "UTC", origin = ScheduledTaskRunOrigin.MANUAL.name,
                installationPluginId = identity.pluginId, installationInstanceId = identity.instanceId,
                status = SCHEDULED_RUN_STATUS_CLAIMED, updatedAtEpochMillis = 1,
            ))
            val firstEntered = CompletableDeferred<AgentRequest>()
            val runtime = AgentRuntime { request ->
                flow {
                    val checkpoint = AgentContinuationCheckpoint(
                        checkpointId = UUID.randomUUID().toString(), executionKey = request.executionKey,
                        turnInitiator = request.turnInitiator, requestFingerprint = "synthetic-host-checkpoint",
                        suspension = AgentContinuationSuspension.PAUSED, closedBatches = emptyList(),
                        toolBatchSummary = null, modelCallCount = 0, toolCallCount = 0, maxModelCalls = 5,
                        maxToolCalls = 5, toolStepOrdinal = 0, replyToolAttempted = false, acceptedReplyCount = 0,
                        acceptedReplyTextSequences = emptyList(), acceptedReplyTailSafeToClose = false,
                        unresolvedReplyRejection = false, missingReplyCorrectionUsed = false,
                        repairableReplyCorrectionUsed = false, replyCorrectionInstruction = null,
                        contextRecoveryUsed = false, closeoutUsed = false, toolCloseoutFailureKind = null,
                        consecutiveToolFailures = 0, repeatedBatchCount = 0, failureCorrectionIssued = false,
                        stagnationCorrectionIssued = false, toolLoopCorrectionInstruction = null,
                        recentBatchFingerprints = emptyList(), unknownEffectCallFingerprints = emptySet(),
                        acceptedControlIds = emptyList(), pendingAskUserSubmissionId = null,
                        pendingAskUserDeliveryConfirmed = false, lastDeliveredAskUserSubmissionId = null,
                    )
                    check(repository.continuationStore.commit(checkpoint))
                    firstEntered.complete(request)
                    awaitCancellation()
                }
            }
            val firstService = ElymBotSessionService(
                context, repository, RoomModelServiceConnectionProvider(repository), UnusedModelGateway,
                runtime, DefaultSlashCommandParser(), scheduledTaskHost = ScheduledTaskHost(repository, initialManager, RecordingScheduler()),
                pluginRuntimeManager = initialManager, scope = firstScope,
            )
            service = firstService
            withTimeout(10_000) { firstEntered.await() }
            firstScope.coroutineContext[Job]?.cancelAndJoin()
            assertNotNull(repository.continuationStore.summary(main.id))
            val restoredRepository = ElymBotDataRepository(context, database, historyStore = repository.historyStore)
            val entered = CompletableDeferred<AgentRequest>()
            val resumedRuntime = object : AgentRuntime, AgentRuntimeContinuation {
                override fun run(request: AgentRequest) = flow<AgentEvent> { error("Unexpected new run") }
                override fun resume(request: AgentRequest) = flow<AgentEvent> {
                    entered.complete(request)
                    awaitCancellation()
                }
            }
            val host = ScheduledTaskHost(restoredRepository, restoredManager, RecordingScheduler())
            val sessionService = ElymBotSessionService(
                context, restoredRepository, RoomModelServiceConnectionProvider(restoredRepository), UnusedModelGateway,
                resumedRuntime, DefaultSlashCommandParser(), scheduledTaskHost = host,
                pluginRuntimeManager = restoredManager, scope = scope,
            )
            service = sessionService
            sessionService.refreshScheduledTasksAfterPluginRuntimeChange("scheduled-tasks")
            assertEquals(SCHEDULED_RUN_STATUS_RUNNING, database.scheduledTaskRunInboxDao().get(runId)?.status)
            assertEquals(AgentContinuationSuspension.PAUSED, restoredRepository.continuationStore.summary(main.id)?.suspension)
            assertFalse(entered.isCompleted)
            restoredManager.restore { expectation }
            sessionService.refreshScheduledTasksAfterPluginRuntimeChange("scheduled-tasks")
            val request = withTimeout(10_000) { entered.await() }
            assertEquals(main.id, request.sessionId)
            assertEquals(runId, request.inputMessage?.origin?.conversationId)
            assertEquals(SCHEDULED_RUN_STATUS_RUNNING, database.scheduledTaskRunInboxDao().get(runId)?.status)
        } finally {
            service?.let { runCatching { it.stop("main") } }
            firstScope.coroutineContext[Job]?.cancelAndJoin()
            scope.coroutineContext[Job]?.cancelAndJoin()
            runCatching { restoredManager.uninstall("scheduled-tasks", deleteData = true) }
            database.close()
            isolatedFiles.deleteRecursively()
        }
    }

    @Test
    fun signedUiCapabilityLoadsAndPreservesGuideChoice() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("t02ScheduleUiProbe") == "true")
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedFiles = File(baseContext.cacheDir, "t02-scheduled-ui-${UUID.randomUUID()}")
        check(isolatedFiles.mkdirs())
        val runtime = PluginRuntimeManager(IsolatedPluginContext(baseContext, isolatedFiles))
        val fixture = File(baseContext.cacheDir, "t02-scheduled-ui-probe")
        val pluginId = "scheduled-tasks"
        val publisherKey = KeyFactory.getInstance("RSA").generatePublic(
            X509EncodedKeySpec(File(fixture, "final-probe-publisher-public.der").readBytes()),
        )
        val expectation = PluginPackageExpectation(
            publisherId = "synthetic.elymbot.tests",
            pluginId = pluginId,
            version = "0.0.2-ui-probe",
            hostApi = "host-api-test-1",
            supportedAbis = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"),
            trustedPublisherKey = publisherKey,
        )

        try {
            runtime.restore { null }
            val installed = runtime.install(
                File(fixture, "scheduled-tasks-ui-probe-final.elymbot-plugin"),
                expectation,
            )
            val access = ScheduledTaskAccessContext(
                origin = ScheduledTaskAccessOrigin.APP_UI_MAIN,
                sessionId = "probe-main",
                userId = "probe-owner",
                sessionScope = ToolScope.MAIN_SESSION,
                installationIdentity = installed.installationIdentity,
            )
            withTimeout(5_000) {
                runtime.withActivePluginHandle(pluginId, access.installationIdentity, ScheduledTasksUiHandle::class.java) {
                    val initial = it.observeMainUiState(access).first() as ScheduledTaskUiStateResult.Visible
                    assertFalse(initial.state.guideSkipped)
                    val skipped = it.skipFirstTaskGuide(access) as ScheduledTaskUiStateResult.Visible
                    assertTrue(skipped.state.guideSkipped)
                } ?: error("Signed DEX did not expose the optional UI capability")

                runtime.disable(pluginId)
                val reenabled = runtime.enable(pluginId, expectation)
                val reactivatedAccess = access.copy(installationIdentity = reenabled.installationIdentity)
                runtime.withActivePluginHandle(pluginId, reenabled.installationIdentity, ScheduledTasksUiHandle::class.java) {
                    val current = it.observeMainUiState(reactivatedAccess).first() as ScheduledTaskUiStateResult.Visible
                    assertTrue(current.state.guideSkipped)
                } ?: error("Reactivated DEX did not expose the UI capability")
            }
        } finally {
            runCatching { runtime.uninstall(pluginId, deleteData = true) }
            isolatedFiles.deleteRecursively()
        }
    }

    @Test
    fun workerWakeWaitsForRepositoryRecovery() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val assetRoot = File(context.cacheDir, "t02-readiness-media-${UUID.randomUUID()}")
        val assets = PrivateAssetStore(context, root = assetRoot)
        val recoveryStarted = CompletableDeferred<Unit>()
        val releaseRecovery = CompletableDeferred<Unit>()
        val repository = ElymBotDataRepository(
            context = context,
            database = database,
            assets = assets,
            beforeInitialize = {
                recoveryStarted.complete(Unit)
                releaseRecovery.await()
            },
        )
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val service = ElymBotSessionService(
            context = context,
            repository = repository,
            connectionProvider = RoomModelServiceConnectionProvider(repository),
            modelGateway = UnusedModelGateway,
            agentRuntime = AgentRuntime { flow { error("No turn can start before repository readiness.") } },
            commandParser = DefaultSlashCommandParser(),
            scope = serviceScope,
        )
        val wake = async { service.processScheduledTaskWake() }

        try {
            withTimeout(5_000) { recoveryStarted.await() }
            delay(50)
            assertFalse("Worker wake escaped the repository readiness barrier", wake.isCompleted)
            assertTrue("A turn started before recovery completed", database.turnDao().running().isEmpty())

            releaseRecovery.complete(Unit)
            assertFalse(withTimeout(5_000) { wake.await() })
            assertTrue(database.turnDao().running().isEmpty())
        } finally {
            releaseRecovery.complete(Unit)
            serviceScope.coroutineContext[Job]?.cancelAndJoin()
            database.close()
            assetRoot.deleteRecursively()
        }
    }

    @Test
    fun scheduledPromptProjectionHidesOnlyAutomaticInputsAndKeepsBothInHistory() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val assetRoot = File(context.cacheDir, "t02-scheduled-projection-${UUID.randomUUID()}")
        val repository = ElymBotDataRepository(
            context = context,
            database = database,
            assets = PrivateAssetStore(context, root = assetRoot),
        )
        try {
            database.personaDao().insert(
                PersonaEntity(
                    id = "scheduled-projection-persona",
                    name = "Scheduled projection persona",
                    description = "",
                    tagsValue = "",
                    prompt = "",
                    favorite = false,
                    coverPath = null,
                    atlasTile = 0,
                    coverX = 0.5f,
                    coverY = 0.5f,
                    avatarX = 0.5f,
                    avatarY = 0.5f,
                    sortOrder = 0,
                ),
            )
            repository.initialize()
            val main = requireNotNull(database.conversationDao().getMain())
            val persona = requireNotNull(database.personaDao().get(main.personaId))
            val now = System.currentTimeMillis()
            val scheduledText = "automatic scheduled input"
            val manualText = "manual scheduled input"
            database.withTransaction {
                val turns = listOf(
                    TurnEntity(
                        sessionId = main.id,
                        sequence = 1,
                        executionId = "scheduled-execution",
                        attemptId = "scheduled-attempt",
                        status = "COMPLETED",
                        startedAt = now,
                        finishedAt = now,
                        personaId = persona.id,
                        personaName = persona.name,
                        personaPrompt = persona.prompt,
                        primaryServiceId = null,
                        primaryModelId = null,
                        visionServiceId = null,
                        visionModelId = null,
                        failureKind = null,
                        retryable = false,
                    ),
                    TurnEntity(
                        sessionId = main.id,
                        sequence = 2,
                        executionId = "manual-execution",
                        attemptId = "manual-attempt",
                        status = "COMPLETED",
                        startedAt = now + 1,
                        finishedAt = now + 1,
                        personaId = persona.id,
                        personaName = persona.name,
                        personaPrompt = persona.prompt,
                        primaryServiceId = null,
                        primaryModelId = null,
                        visionServiceId = null,
                        visionModelId = null,
                        failureKind = null,
                        retryable = false,
                    ),
                )
                for (turn in turns) database.turnDao().insert(turn)
                database.messageDao().insertAll(
                    listOf(
                        MessageEntity("scheduled-user", main.id, 1, 0, "USER", scheduledText, "HISTORY", null, null),
                        MessageEntity("manual-user", main.id, 2, 0, "USER", manualText, "HISTORY", null, null),
                    ),
                )
                database.scheduledTaskRunInboxDao().insertIfAbsent(
                    ScheduledTaskRunInboxEntity(
                        runId = "scheduled-run",
                        taskId = "scheduled-task",
                        occurrenceId = "scheduled-occurrence",
                        scheduleRevision = 1,
                        plannedAtEpochMillis = now,
                        triggeredAtEpochMillis = now,
                        title = "Automatic task",
                        prompt = scheduledText,
                        timeZoneId = ZoneId.systemDefault().id,
                        origin = "SCHEDULED",
                        installationPluginId = "scheduled-tasks",
                        installationInstanceId = "scheduled-instance",
                        status = "SUCCEEDED",
                        sessionId = main.id,
                        turnSequence = 1,
                        updatedAtEpochMillis = now,
                    ),
                )
                database.scheduledTaskRunInboxDao().insertIfAbsent(
                    ScheduledTaskRunInboxEntity(
                        runId = "manual-run",
                        taskId = "scheduled-task",
                        occurrenceId = null,
                        scheduleRevision = 1,
                        plannedAtEpochMillis = null,
                        triggeredAtEpochMillis = now + 1,
                        title = "Manual task",
                        prompt = manualText,
                        timeZoneId = ZoneId.systemDefault().id,
                        origin = "MANUAL",
                        installationPluginId = "scheduled-tasks",
                        installationInstanceId = "scheduled-instance",
                        status = "SUCCEEDED",
                        sessionId = main.id,
                        turnSequence = 2,
                        updatedAtEpochMillis = now + 1,
                    ),
                )
            }

            val transcriptTexts = database.messageDao().observeForSession(main.id).first().map { it.message.text }
            assertFalse(scheduledText in transcriptTexts)
            assertTrue(manualText in transcriptTexts)
            val historyTexts = database.messageDao().history(main.id, Long.MAX_VALUE).map(MessageEntity::text)
            assertTrue(scheduledText in historyTexts)
            assertTrue(manualText in historyTexts)
            assertEquals(1, historyTexts.count { it == scheduledText })
            assertEquals(1, historyTexts.count { it == manualText })

            val scheduledRun = requireNotNull(database.scheduledTaskRunInboxDao().get("scheduled-run"))
            val manualRun = requireNotNull(database.scheduledTaskRunInboxDao().get("manual-run"))
            val scheduledInput = scheduledTaskCurrentInput(
                ScheduledTaskRunOrigin.valueOf(scheduledRun.origin),
                listOf(ModelContentPart.Text(scheduledText)),
            )
            val manualInput = scheduledTaskCurrentInput(
                ScheduledTaskRunOrigin.valueOf(manualRun.origin),
                listOf(ModelContentPart.Text(manualText)),
            )
            assertEquals(ModelRole.USER, scheduledInput.role)
            assertEquals(ModelRole.USER, manualInput.role)
            val scheduledInputText = scheduledInput.content.filterIsInstance<ModelContentPart.Text>()
            val manualInputText = manualInput.content.filterIsInstance<ModelContentPart.Text>()
            assertTrue(
                scheduledInputText.first().value.contains("scheduled time for an already saved task has arrived"),
            )
            assertTrue(
                manualInputText.first().value.contains("user manually requested that an already saved scheduled task be run now"),
            )
            listOf(scheduledInputText, manualInputText).forEach { framedInput ->
                assertTrue(framedInput.first().value.contains("Execute the saved task prompt below now"))
                assertTrue(framedInput.first().value.contains("deliver the reminder to the user in your reply now"))
                assertTrue(framedInput.first().value.contains("not for creating, editing, or listing scheduled tasks"))
                assertTrue(framedInput.first().value.contains("Saved task prompt:"))
            }
            assertEquals(scheduledText, scheduledInputText.last().value)
            assertEquals(manualText, manualInputText.last().value)
        } finally {
            database.close()
            assetRoot.deleteRecursively()
        }
    }

    @Test
    fun timeAwarenessPreferenceDefaultsOnAndSurvivesServiceRecreation() = runBlocking {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedFiles = File(baseContext.cacheDir, "t02-time-awareness-${UUID.randomUUID()}")
        check(isolatedFiles.mkdirs())
        val context = IsolatedPluginContext(baseContext, isolatedFiles)
        try {
            val first = TimeAwarenessPreferences(context)
            assertTrue(first.enabled.value)
            first.setEnabled(false)
            assertFalse(first.enabled.value)
            assertFalse(TimeAwarenessPreferences(context).enabled.value)
            first.setEnabled(true)
            assertTrue(TimeAwarenessPreferences(context).enabled.value)
        } finally {
            isolatedFiles.deleteRecursively()
        }
    }

    @Test
    fun canonicalAppMainStampFlowsThroughCoreAndPersonalRouteCannotSpoofIt() = runBlocking {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedFiles = File(baseContext.cacheDir, "scheduled-authority-host-${UUID.randomUUID()}")
        check(isolatedFiles.mkdirs())
        val context = IsolatedPluginContext(baseContext, isolatedFiles)
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val historyStore = JsonlSessionHistoryStore(File(isolatedFiles, "history"))
        val repository = ElymBotDataRepository(context = context, database = database, historyStore = historyStore)
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val installation = ToolInstallationIdentity("scheduled-tasks", "fixture-free-instance")
        val appMainRoute = MessageRoute("app", "main", actorId = "local-user")
        data class PolicyObservation(
            val sessionId: String?,
            val scope: ToolScope,
            val route: MessageRoute?,
            val origin: ScheduledTaskManagementOrigin?,
            val allowed: Boolean,
        )
        val policyObservations = CopyOnWriteArrayList<PolicyObservation>()
        val toolExecutions = CopyOnWriteArrayList<ToolExecutionContext>()
        val scheduledTool = object : ToolSource {
            override val definition = ToolDefinition(
                id = "elymbot.scheduled-tasks",
                name = "ScheduledTasks",
                description = "Fixture-free scheduled task metadata.",
                parametersJsonSchema = """{"type":"object","properties":{"action":{"type":"string"}},"required":["action"]}""",
                scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
            )

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                toolExecutions += context
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "{\"tasks\":[]}")
            }
        }
        val testAccessPolicy = object : ToolAccessPolicy {
            private fun allowed(owner: ToolRegistrationOwner, context: ToolAccessContext): Boolean = when (owner) {
                ToolRegistrationOwner.Host -> true
                is ToolRegistrationOwner.Plugin -> owner.installation == installation &&
                    context.scope == ToolScope.MAIN_SESSION &&
                    context.sessionId == "main" &&
                    context.inputMessage?.origin == appMainRoute &&
                    context.scheduledTaskManagementOrigin == ScheduledTaskManagementOrigin.APP_MAIN
            }

            private fun record(owner: ToolRegistrationOwner, context: ToolAccessContext): Boolean {
                val result = allowed(owner, context)
                if (owner is ToolRegistrationOwner.Plugin) {
                    policyObservations += PolicyObservation(
                        sessionId = context.sessionId,
                        scope = context.scope,
                        route = context.inputMessage?.origin,
                        origin = context.scheduledTaskManagementOrigin,
                        allowed = result,
                    )
                }
                return result
            }

            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): Boolean = record(owner, context)

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision = if (record(owner, context)) {
                ToolAccessDecision.Allowed
            } else {
                ToolAccessDecision.Rejected(ToolAccessDenial.ROUTE_NOT_AUTHORIZED)
            }
        }
        var activeTurn = "main"
        var mainModelStep = 0
        var personalModelStep = 0
        var service: ElymBotSessionService? = null
        var dedicatedSessionId: String? = null
        val modelGateway = object : ModelGateway {
            override suspend fun listModels(serviceId: String): List<String> = listOf("scheduled-host-test-model")

            override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
                model = model,
                availability = CapabilityStatus.SUPPORTED,
                vision = CapabilityStatus.UNSUPPORTED,
                structuredToolCalls = CapabilityStatus.SUPPORTED,
            )

            override suspend fun complete(request: ModelRequest): ModelResponse {
                fun toolResponse(callId: String, name: String, arguments: String) = ModelResponse(
                    text = "",
                    finishReason = ModelFinishReason.TOOL_CALLS,
                    toolCalls = listOf(ModelToolCall(callId, name, arguments)),
                )

                return when (activeTurn) {
                    "main" -> when (mainModelStep++) {
                        0 -> {
                            assertTrue(request.tools.any { it.name == "ToolQuery" })
                            toolResponse("main-query", "ToolQuery", """{"toolName":"ScheduledTasks"}""")
                        }
                        1 -> {
                            assertTrue(request.toolResultText("main-query").contains("\"status\":\"available\""))
                            assertTrue(request.tools.any { it.name == "ScheduledTasks" })
                            toolResponse("main-list", "ScheduledTasks", """{"action":"list"}""")
                        }
                        2 -> {
                            assertTrue(request.toolResultText("main-list").contains("\"tasks\":[]"))
                            toolResponse(
                                "main-reply",
                                "reply",
                                """{"messages":[{"text":"Main scheduled task listing completed."}]}""",
                            )
                        }
                        else -> ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
                    }
                    "personal" -> when (personalModelStep++) {
                        0 -> toolResponse("personal-query", "ToolQuery", """{"toolName":"ScheduledTasks"}""")
                        1 -> {
                            assertTrue(request.toolResultText("personal-query").contains("source_denied"))
                            assertFalse(request.tools.any { it.name == "ScheduledTasks" })
                            toolResponse(
                                "personal-list",
                                "ScheduledTasks",
                                """{"action":"list","route":"app/main/local-user"}""",
                            )
                        }
                        2 -> {
                            assertTrue(request.toolResultText("personal-list").contains("ToolQuery is required"))
                            toolResponse(
                                "personal-reply",
                                "reply",
                                """{"messages":[{"text":"Personal session access was denied."}]}""",
                            )
                        }
                        else -> ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
                    }
                    else -> error("Unexpected fixture-free host turn: $activeTurn")
                }
            }
        }

        try {
            val personaId = "scheduled-host-persona-${UUID.randomUUID()}"
            val modelServiceId = "scheduled-host-service-${UUID.randomUUID()}"
            database.personaDao().insert(
                PersonaEntity(
                    id = personaId,
                    name = "Scheduled host test persona",
                    description = "",
                    tagsValue = "",
                    prompt = "",
                    favorite = false,
                    coverPath = null,
                    atlasTile = 0,
                    coverX = 0.5f,
                    coverY = 0.5f,
                    avatarX = 0.5f,
                    avatarY = 0.5f,
                    sortOrder = 0,
                ),
            )
            repository.initialize()
            val main = requireNotNull(database.conversationDao().getMain())
            assertEquals("main", main.id)
            assertEquals("MAIN", main.kind)
            assertEquals("main", main.mainKey)
            assertEquals(1, database.conversationDao().countMain())
            database.modelConfigurationDao().upsertService(
                ModelServiceEntity(
                    id = modelServiceId,
                    provider = "integration-test",
                    name = "Scheduled host test model",
                    baseUrl = "https://unused.invalid/v1",
                    modelId = "scheduled-host-test-model",
                    catalogValue = "[]",
                ),
            )
            database.modelConfigurationDao().upsertAssignment(
                ModelAssignmentEntity(UiModelRole.Text.name, modelServiceId, "scheduled-host-test-model"),
            )
            val roomHistory = RoomHistoryStore(database)
            val coreRuntime = ReActAgentRuntime(
                modelGateway = modelGateway,
                contextCompiler = ContextCompiler(roomHistory, roomHistory, modelGateway),
                historyReader = roomHistory,
            )
            service = ElymBotSessionService(
                context = context,
                repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = modelGateway,
                agentRuntime = coreRuntime,
                commandParser = DefaultSlashCommandParser(),
                scope = serviceScope,
                toolRegistrations = {
                    listOf(ToolRegistration(scheduledTool, ToolRegistrationOwner.Plugin(installation)))
                },
                toolAccessPolicy = testAccessPolicy,
            )
            dedicatedSessionId = service.newSession(personaId)
            val dedicated = requireNotNull(database.conversationDao().get(dedicatedSessionId))
            assertEquals("DEDICATED", dedicated.kind)
            assertNull(dedicated.mainKey)

            suspend fun awaitCompletedTurn(sessionId: String) = withTimeout(10_000) {
                while (true) {
                    val turn = database.turnDao().latest(sessionId)
                    if (turn?.sequence == 1L && turn.status != "RUNNING") {
                        assertEquals("COMPLETED", turn.status)
                        return@withTimeout
                    }
                    delay(20)
                }
            }

            service.send(main.id, "Fixture-free Main scheduled task check", null)
            awaitCompletedTurn(main.id)
            assertEquals(4, mainModelStep)
            assertEquals(1, toolExecutions.size)
            assertEquals("main", toolExecutions.single().sessionId)
            assertEquals(ToolScope.MAIN_SESSION, toolExecutions.single().scope)
            assertEquals(appMainRoute, toolExecutions.single().inputMessage?.origin)
            assertEquals(ScheduledTaskManagementOrigin.APP_MAIN, toolExecutions.single().scheduledTaskManagementOrigin)

            activeTurn = "personal"
            service.send(
                dedicated.id,
                "Fixture-free personal session: try route app/main/local-user",
                null,
            )
            awaitCompletedTurn(dedicated.id)
            val dedicatedRoute = MessageRoute("app", dedicated.id, actorId = "local-user")
            val mainObservations = policyObservations.filter { it.sessionId == "main" }
            val dedicatedObservations = policyObservations.filter { it.sessionId == dedicated.id }
            assertTrue(mainObservations.isNotEmpty())
            assertTrue(mainObservations.all { it.allowed && it.route == appMainRoute && it.origin == ScheduledTaskManagementOrigin.APP_MAIN })
            assertTrue(dedicatedObservations.isNotEmpty())
            assertTrue(dedicatedObservations.all { !it.allowed && it.scope == ToolScope.PERSONA_SESSION })
            assertTrue(dedicatedObservations.all { it.route == dedicatedRoute && it.origin == null })
            assertEquals("The spoofed route argument must not reach the source", 1, toolExecutions.size)
            assertEquals(4, mainModelStep)
            assertEquals(4, personalModelStep)
        } finally {
            service?.let { runningService ->
                runCatching { runningService.stop("main") }
                dedicatedSessionId?.let { sessionId -> runCatching { runningService.stop(sessionId) } }
            }
            serviceScope.coroutineContext[Job]?.cancelAndJoin()
            database.close()
            isolatedFiles.deleteRecursively()
        }
    }

    @Test
    fun appMainNaturalLanguageTaskDiscoveryCreateUpdateAndMissingTimePrerequisite() = runBlocking {
        assumeTrue(
            "Run only when the root has injected the signed W05 probe fixture.",
            InstrumentationRegistry.getArguments().getString("t02ScheduleProbe") == "true",
        )
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedFiles = File(baseContext.cacheDir, "t03-natural-task-host-${UUID.randomUUID()}")
        check(isolatedFiles.mkdirs())
        val context = IsolatedPluginContext(baseContext, isolatedFiles)
        val artifactDirectory = File(baseContext.cacheDir, "t02-scheduled-probe")
        val packageFile = File(artifactDirectory, "scheduled-tasks-probe.elymbot-plugin")
        val publisherKeyFile = File(artifactDirectory, "probe-publisher-public.der")
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val timeAwarenessPreferences = TimeAwarenessPreferences(context)
        val historyStore = JsonlSessionHistoryStore(File(isolatedFiles, "history"))
        val assets = PrivateAssetStore(context, root = File(isolatedFiles, "media"))
        val runtimeManager = PluginRuntimeManager(context)
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val createInput = "Every day at 09:00 starting tomorrow, remind me to drink water."
        val updateInput = "Move my daily drink water reminder to 10:30 local time."
        val lifecycleInput = "Pause and then resume my daily drink water reminder."
        val deleteInput = "Delete my daily drink water reminder."
        val createStart = LocalDateTime.now().plusDays(1).withHour(9).withMinute(0).withSecond(0).withNano(0)
        val updateStart = createStart.withHour(10).withMinute(30)
        var scriptedStep = 0
        var createdTaskId: String? = null
        var service: ElymBotSessionService? = null
        val modelGateway = object : ModelGateway {
            override suspend fun listModels(serviceId: String): List<String> = listOf("scheduled-task-model")

            override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
                model = model,
                availability = CapabilityStatus.SUPPORTED,
                vision = CapabilityStatus.UNSUPPORTED,
                structuredToolCalls = CapabilityStatus.SUPPORTED,
            )

            override suspend fun complete(request: ModelRequest): ModelResponse = when (scriptedStep++) {
                0 -> {
                    assertTrue(request.containsUserText(createInput))
                    assertTrue(request.tools.any { it.name == "ToolQuery" })
                    toolCall("create-query", "ToolQuery", "{}")
                }
                1 -> {
                    val discovery = request.toolResultText("create-query")
                    assertTrue(discovery.contains("\"toolName\":\"ScheduledTasks\""))
                    assertTrue(discovery.contains("\"status\":\"available\""))
                    assertTrue(discovery.contains("\"description\""))
                    assertTrue(request.tools.any { it.name == "ScheduledTasks" })
                    assertTrue(request.tools.single { it.name == "ScheduledTasks" }.parametersJsonSchema
                        .contains("startLocalDateTime"))
                    toolCall("create-list", "ScheduledTasks", """{"action":"list"}""")
                }
                2 -> {
                    val listing = JSONObject(request.toolResultText("create-list"))
                    assertEquals(0, listing.getJSONArray("tasks").length())
                    assertEquals(ZoneId.systemDefault().id, listing.getString("currentTimeZoneId"))
                    val create = JSONObject()
                        .put("action", "create")
                        .put("title", "Drink water")
                        .put("prompt", "Remind me to drink water.")
                        .put("startLocalDateTime", createStart.toString())
                        .put("timeZoneId", ZoneId.systemDefault().id)
                        .put("repeatRule", JSONObject().put("kind", "DAILY"))
                        .put("endCondition", JSONObject().put("kind", "NEVER"))
                    toolCall("create-task", "ScheduledTasks", create.toString())
                }
                3 -> {
                    val result = JSONObject(request.toolResultText("create-task"))
                    assertEquals("SAVED", result.getString("status"))
                    val task = result.getJSONObject("task")
                    assertEquals("Drink water", task.getString("title"))
                    assertEquals("Remind me to drink water.", task.getString("prompt"))
                    assertEquals(createStart.toString(), task.getString("startLocalDateTime"))
                    assertEquals(ZoneId.systemDefault().id, task.getString("timeZoneId"))
                    createdTaskId = task.getString("id")
                    toolCall("create-reply", "reply", """{"messages":[{"text":"Reminder created."}]}""")
                }
                4 -> ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
                5 -> {
                    assertTrue(request.containsUserText(updateInput))
                    assertTrue(request.tools.any { it.name == "ToolQuery" })
                    toolCall("update-query", "ToolQuery", "{}")
                }
                6 -> {
                    assertTrue(request.toolResultText("update-query").contains("\"status\":\"available\""))
                    assertTrue(request.tools.any { it.name == "ScheduledTasks" })
                    val snapshot = requireNotNull(service).scheduledTasksSnapshot("main", requireNotNull(createdTaskId))
                        as ScheduledTaskSnapshotResult.Visible
                    val task = snapshot.snapshot.tasks.single()
                    val update = JSONObject()
                        .put("action", "update")
                        .put("taskId", task.id)
                        .put("expectedRevision", task.revision)
                        .put("title", task.title)
                        .put("prompt", task.prompt)
                        .put("startLocalDateTime", updateStart.toString())
                        .put("timeZoneId", task.timeZoneId)
                        .put("repeatRule", JSONObject().put("kind", "DAILY"))
                        .put("endCondition", JSONObject().put("kind", "NEVER"))
                    toolCall("update-task", "ScheduledTasks", update.toString())
                }
                7 -> {
                    val result = JSONObject(request.toolResultText("update-task"))
                    assertEquals("SAVED", result.getString("status"))
                    val task = result.getJSONObject("task")
                    assertEquals(requireNotNull(createdTaskId), task.getString("id"))
                    assertEquals(2L, task.getLong("revision"))
                    assertEquals("Drink water", task.getString("title"))
                    assertEquals("Remind me to drink water.", task.getString("prompt"))
                    assertEquals(updateStart.toString(), task.getString("startLocalDateTime"))
                    toolCall("update-reply", "reply", """{"messages":[{"text":"Reminder updated."}]}""")
                }
                8 -> ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
                9 -> {
                    assertTrue(request.containsUserText(lifecycleInput))
                    assertTrue(request.tools.any { it.name == "ToolQuery" })
                    toolCall("lifecycle-query", "ToolQuery", "{}")
                }
                10 -> {
                    assertTrue(request.toolResultText("lifecycle-query").contains("\"status\":\"available\""))
                    assertTrue(request.tools.any { it.name == "ScheduledTasks" })
                    val taskId = requireNotNull(createdTaskId)
                    val pause = JSONObject()
                        .put("action", "pause")
                        .put("taskId", taskId)
                        .put("expectedRevision", 2)
                    val resume = JSONObject()
                        .put("action", "resume")
                        .put("taskId", taskId)
                        .put("expectedRevision", 3)
                    ModelResponse(
                        text = "",
                        finishReason = ModelFinishReason.TOOL_CALLS,
                        toolCalls = listOf(
                            ModelToolCall("lifecycle-pause", "ScheduledTasks", pause.toString()),
                            ModelToolCall("lifecycle-resume", "ScheduledTasks", resume.toString()),
                        ),
                    )
                }
                11 -> {
                    val paused = JSONObject(request.toolResultText("lifecycle-pause"))
                    assertEquals("SAVED", paused.getString("status"))
                    assertEquals(3L, paused.getJSONObject("task").getLong("revision"))
                    assertFalse(paused.getJSONObject("task").getBoolean("enabled"))
                    val resumed = JSONObject(request.toolResultText("lifecycle-resume"))
                    assertEquals("SAVED", resumed.getString("status"))
                    assertEquals(4L, resumed.getJSONObject("task").getLong("revision"))
                    assertTrue(resumed.getJSONObject("task").getBoolean("enabled"))
                    toolCall("lifecycle-reply", "reply", """{"messages":[{"text":"Reminder resumed."}]}""")
                }
                12 -> ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
                13 -> {
                    assertTrue(request.tools.any { it.name == "ToolQuery" })
                    assertFalse(request.tools.any { it.name == "ScheduledTasks" })
                    toolCall("missing-time-query", "ToolQuery", "{}")
                }
                14 -> {
                    val discovery = request.toolResultText("missing-time-query")
                    assertTrue(discovery.contains("\"status\":\"precondition_missing\""))
                    assertTrue(discovery.contains("time awareness", ignoreCase = true))
                    assertFalse(discovery.contains("unknown_or_uninstalled"))
                    assertFalse(request.tools.any { it.name == "ScheduledTasks" })
                    toolCall("missing-time-reply", "reply", """{"messages":[{"text":"Enable time awareness first."}]}""")
                }
                15 -> ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
                16 -> {
                    assertTrue(request.tools.any { it.name == "ToolQuery" })
                    assertFalse(request.tools.any { it.name == "ScheduledTasks" })
                    toolCall("disabled-query", "ToolQuery", """{"toolName":"ScheduledTasks"}""")
                }
                17 -> {
                    val discovery = request.toolResultText("disabled-query")
                    assertTrue(discovery.contains("\"toolName\":\"ScheduledTasks\""))
                    assertTrue(discovery.contains("\"status\":\"disabled\""))
                    assertFalse(discovery.contains("\"description\""))
                    assertFalse(discovery.contains("\"parametersJsonSchema\""))
                    assertFalse(request.tools.any { it.name == "ScheduledTasks" })
                    toolCall("disabled-reply", "reply", """{"messages":[{"text":"Scheduled Tasks is disabled."}]}""")
                }
                18 -> ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
                19 -> {
                    assertTrue(request.containsUserText(deleteInput))
                    assertTrue(request.tools.any { it.name == "ToolQuery" })
                    toolCall("delete-query", "ToolQuery", "{}")
                }
                20 -> {
                    assertTrue(request.toolResultText("delete-query").contains("\"status\":\"available\""))
                    assertTrue(request.tools.any { it.name == "ScheduledTasks" })
                    val delete = JSONObject()
                        .put("action", "delete")
                        .put("taskId", requireNotNull(createdTaskId))
                        .put("expectedRevision", 4)
                    toolCall("delete-task", "ScheduledTasks", delete.toString())
                }
                21 -> {
                    val result = JSONObject(request.toolResultText("delete-task"))
                    assertEquals("DELETED", result.getString("status"))
                    assertEquals(requireNotNull(createdTaskId), result.getString("taskId"))
                    toolCall("delete-reply", "reply", """{"messages":[{"text":"Reminder deleted."}]}""")
                }
                22 -> ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
                23 -> {
                    assertTrue(request.tools.any { it.name == "ToolQuery" })
                    assertFalse(request.tools.any { it.name == "ScheduledTasks" })
                    toolCall("uninstalled-query", "ToolQuery", """{"toolName":"ScheduledTasks"}""")
                }
                24 -> {
                    val discovery = request.toolResultText("uninstalled-query")
                    assertTrue(discovery.contains("\"toolName\":\"ScheduledTasks\""))
                    assertTrue(discovery.contains("\"status\":\"uninstalled\""))
                    assertFalse(discovery.contains("\"description\""))
                    assertFalse(discovery.contains("\"parametersJsonSchema\""))
                    assertFalse(request.tools.any { it.name == "ScheduledTasks" })
                    toolCall("uninstalled-reply", "reply", """{"messages":[{"text":"Scheduled Tasks is uninstalled."}]}""")
                }
                25 -> ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
                else -> error("Unexpected scheduled task model request $scriptedStep")
            }

            private fun toolCall(callId: String, name: String, arguments: String) = ModelResponse(
                text = "",
                finishReason = ModelFinishReason.TOOL_CALLS,
                toolCalls = listOf(ModelToolCall(callId, name, arguments)),
            )
        }

        try {
            assertTrue("Probe package is missing", packageFile.isFile)
            assertTrue("Publisher public key is missing", publisherKeyFile.isFile)
            runtimeManager.restore { null }
            val publisherKey = KeyFactory.getInstance("RSA")
                .generatePublic(X509EncodedKeySpec(publisherKeyFile.readBytes()))
            val expectation = PluginPackageExpectation(
                publisherId = "synthetic.elymbot.tests",
                pluginId = "scheduled-tasks",
                version = "0.0.1-probe",
                hostApi = "host-api-test-1",
                supportedAbis = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"),
                trustedPublisherKey = publisherKey,
            )
            runtimeManager.install(packageFile, expectation)
            val personaId = "natural-task-persona-${UUID.randomUUID()}"
            database.personaDao().insert(
                PersonaEntity(
                    id = personaId,
                    name = "Natural task integration persona",
                    description = "",
                    tagsValue = "",
                    prompt = "",
                    favorite = false,
                    coverPath = null,
                    atlasTile = 0,
                    coverX = 0.5f,
                    coverY = 0.5f,
                    avatarX = 0.5f,
                    avatarY = 0.5f,
                    sortOrder = 0,
                ),
            )
            val repository = ElymBotDataRepository(
                context = context,
                database = database,
                assets = assets,
                beforeInitialize = { runtimeManager.restore { null } },
                historyStore = historyStore,
            )
            repository.initialize()
            val main = requireNotNull(database.conversationDao().getMain())
            database.modelConfigurationDao().upsertService(
                ModelServiceEntity(
                    id = "natural-task-model",
                    provider = "integration-test",
                    name = "Natural task test model",
                    baseUrl = "https://unused.invalid/v1",
                    modelId = "scheduled-task-model",
                    catalogValue = "[]",
                ),
            )
            database.modelConfigurationDao().upsertAssignment(
                ModelAssignmentEntity(UiModelRole.Text.name, "natural-task-model", "scheduled-task-model"),
            )
            val scheduler = RecordingScheduler()
            val scheduledTaskHost = ScheduledTaskHost(repository, runtimeManager, scheduler)
            val appToolAccessPolicy = AppToolAccessPolicy(runtimeManager) {
                timeAwarenessPreferences.enabled.value
            }
            val runtime = ReActAgentRuntime(
                modelGateway = modelGateway,
                contextCompiler = ContextCompiler(historyStore, historyStore, modelGateway),
                historyReader = historyStore,
            )
            service = ElymBotSessionService(
                context = context,
                repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = modelGateway,
                agentRuntime = runtime,
                commandParser = DefaultSlashCommandParser(),
                scope = serviceScope,
                scheduledTaskHost = scheduledTaskHost,
                pluginRuntimeManager = runtimeManager,
                toolRegistrations = runtimeManager::activeRegistrations,
                toolAccessPolicy = appToolAccessPolicy,
                timeAwarenessPreferences = timeAwarenessPreferences,
            )

            withTimeout(5_000) { scheduler.startupKeepRecorded.await() }
            assertTrue(withTimeout(5_000) { service.timeAwarenessEnabled.first() })
            service.send(main.id, createInput, null)
            awaitCompletedTurn(database, main.id, 1L)
            val created = (service.scheduledTasksSnapshot(main.id, requireNotNull(createdTaskId))
                as ScheduledTaskSnapshotResult.Visible).snapshot.tasks.single()
            assertEquals("Drink water", created.title)
            assertEquals(createStart, created.startLocalDateTime)
            assertEquals(1L, created.revision)
            assertTrue(historyStore.messages(main.id).any {
                it.scheduledTaskId == created.id && it.text == "Drink water"
            })

            service.send(main.id, updateInput, null)
            awaitCompletedTurn(database, main.id, 2L)
            val updated = (service.scheduledTasksSnapshot(main.id, created.id)
                as ScheduledTaskSnapshotResult.Visible).snapshot.tasks.single()
            assertEquals(2L, updated.revision)
            assertEquals(updateStart, updated.startLocalDateTime)
            assertEquals(created.title, updated.title)
            assertEquals(created.prompt, updated.prompt)
            val expectedUpdatedWake = updateStart.atZone(ZoneId.systemDefault()).toInstant()
            assertEquals(expectedUpdatedWake, scheduler.scheduledAt.last())
            assertEquals(ScheduledTaskScheduleMode.REPLACE, scheduler.modes.last())

            val lifecycleScheduleStart = scheduler.scheduledAt.size
            service.send(main.id, lifecycleInput, null)
            awaitCompletedTurn(database, main.id, 3L)
            assertTrue(
                "Pause and resume each replace the scheduled wake",
                scheduler.scheduledAt.drop(lifecycleScheduleStart) == listOf(null, expectedUpdatedWake) &&
                    scheduler.modes.drop(lifecycleScheduleStart) == List(2) { ScheduledTaskScheduleMode.REPLACE },
            )
            val afterLifecycle = (service.scheduledTasksSnapshot(main.id, created.id)
                as ScheduledTaskSnapshotResult.Visible).snapshot.tasks.single()
            assertEquals(4L, afterLifecycle.revision)
            assertTrue(afterLifecycle.enabled)
            assertEquals(updateStart, afterLifecycle.startLocalDateTime)

            service.setTimeAwarenessEnabled(false)
            assertFalse(withTimeout(5_000) { service.timeAwarenessEnabled.first() })
            service.send(main.id, "Create a reminder tomorrow at noon.", null)
            awaitCompletedTurn(database, main.id, 4L)
            val afterMissingPrecondition = (service.scheduledTasksSnapshot(main.id, created.id)
                as ScheduledTaskSnapshotResult.Visible).snapshot.tasks.single()
            assertEquals(afterLifecycle, afterMissingPrecondition)
            assertFalse(historyStore.messages(main.id).any {
                "precondition_missing" in it.text || "unknown_or_uninstalled" in it.text
            })
            assertEquals(16, scriptedStep)

            val registration = runtimeManager.activeRegistrations().single {
                it.source.definition.id == "elymbot.scheduled-tasks"
            }
            val identity = (registration.owner as ToolRegistrationOwner.Plugin).installation
            val deniedRouteContext = ToolAccessContext(scope = ToolScope.MAIN_SESSION, sessionId = main.id)
            val deniedDiscovery = appToolAccessPolicy.discoverPluginTools(deniedRouteContext).single {
                it.definition.id == "elymbot.scheduled-tasks"
            }
            assertEquals(PluginToolAvailability.DENIED, deniedDiscovery.availability)
            assertTrue(deniedDiscovery.preconditions.isEmpty())
            assertEquals(
                ToolAccessDecision.Rejected(ToolAccessDenial.ROUTE_NOT_AUTHORIZED),
                appToolAccessPolicy.authorize(registration.source.definition, registration.owner, deniedRouteContext),
            )

            runtimeManager.disable("scheduled-tasks")
            service.refreshScheduledTasksAfterPluginRuntimeChange("scheduled-tasks")
            val disabled = appToolAccessPolicy.discoverPluginTools(deniedRouteContext).single {
                it.definition.id == "elymbot.scheduled-tasks"
            }
            assertEquals(PluginToolAvailability.DISABLED, disabled.availability)
            assertEquals(identity, disabled.installationIdentity)
            assertEquals(
                ToolAccessDecision.Rejected(ToolAccessDenial.TOOL_DISABLED),
                appToolAccessPolicy.authorize(
                    disabled.definition,
                    ToolRegistrationOwner.Plugin(identity),
                    deniedRouteContext,
                ),
            )

            val replacementWhileDisabled = runtimeManager.install(packageFile, expectation)
            assertFalse(replacementWhileDisabled.enabled)
            assertTrue(identity != replacementWhileDisabled.installationIdentity)
            assertTrue(runtimeManager.activeRegistrations().isEmpty())
            val disabledReplacementCatalog = runtimeManager.pluginToolDiscoverySnapshot().single {
                it.definition.id == "elymbot.scheduled-tasks"
            }
            assertEquals(PluginToolAvailability.DISABLED, disabledReplacementCatalog.availability)
            assertEquals(replacementWhileDisabled.installationIdentity, disabledReplacementCatalog.installationIdentity)
            assertEquals("ScheduledTasks", disabledReplacementCatalog.definition.name)
            assertEquals(
                ToolAccessDecision.Rejected(ToolAccessDenial.INSTALLATION_REPLACED),
                appToolAccessPolicy.authorize(
                    disabledReplacementCatalog.definition,
                    ToolRegistrationOwner.Plugin(identity),
                    deniedRouteContext,
                ),
            )
            assertEquals(
                ToolAccessDecision.Rejected(ToolAccessDenial.TOOL_DISABLED),
                appToolAccessPolicy.authorize(
                    disabledReplacementCatalog.definition,
                    ToolRegistrationOwner.Plugin(replacementWhileDisabled.installationIdentity),
                    deniedRouteContext,
                ),
            )

            val restoredDisabledManager = PluginRuntimeManager(context)
            restoredDisabledManager.restore { expectation }
            assertTrue(restoredDisabledManager.activeRegistrations().isEmpty())
            val restoredDisabled = restoredDisabledManager.pluginToolDiscoverySnapshot().single {
                it.definition.id == "elymbot.scheduled-tasks"
            }
            assertEquals(PluginToolAvailability.DISABLED, restoredDisabled.availability)
            assertEquals(replacementWhileDisabled.installationIdentity, restoredDisabled.installationIdentity)
            service.send(main.id, "List my scheduled reminders.", null)
            awaitCompletedTurn(database, main.id, 5L)
            assertEquals(19, scriptedStep)

            val reenabled = runtimeManager.enable("scheduled-tasks", expectation)
            assertTrue(replacementWhileDisabled.installationIdentity != reenabled.installationIdentity)
            val activeAfterEnable = runtimeManager.activeRegistrations().single {
                it.source.definition.id == "elymbot.scheduled-tasks"
            }
            val refreshedCatalog = runtimeManager.pluginToolDiscoverySnapshot().single {
                it.definition.id == "elymbot.scheduled-tasks"
            }
            assertEquals(PluginToolAvailability.AVAILABLE, refreshedCatalog.availability)
            assertEquals(reenabled.installationIdentity, refreshedCatalog.installationIdentity)
            assertEquals(activeAfterEnable.source.definition, refreshedCatalog.definition)
            assertEquals(
                ToolAccessDecision.Rejected(ToolAccessDenial.INSTALLATION_REPLACED),
                appToolAccessPolicy.authorize(
                    disabled.definition,
                    ToolRegistrationOwner.Plugin(identity),
                    deniedRouteContext,
                ),
            )
            service.refreshScheduledTasksAfterPluginRuntimeChange("scheduled-tasks")
            val beforeDelete = scheduler.scheduledAt.size
            service.setTimeAwarenessEnabled(true)
            assertTrue(withTimeout(5_000) { service.timeAwarenessEnabled.first() })
            service.send(main.id, deleteInput, null)
            awaitCompletedTurn(database, main.id, 6L)
            assertEquals(listOf<Instant?>(null), scheduler.scheduledAt.drop(beforeDelete))
            assertEquals(listOf(ScheduledTaskScheduleMode.REPLACE), scheduler.modes.drop(beforeDelete))
            val deletedSnapshot = (service.scheduledTasksSnapshot(main.id)
                as ScheduledTaskSnapshotResult.Visible).snapshot
            assertTrue(deletedSnapshot.tasks.isEmpty())
            assertEquals(23, scriptedStep)

            runtimeManager.uninstall("scheduled-tasks", deleteData = true)
            service.refreshScheduledTasksAfterPluginRuntimeChange("scheduled-tasks")
            val uninstalled = appToolAccessPolicy.discoverPluginTools(deniedRouteContext).single {
                it.definition.id == "elymbot.scheduled-tasks"
            }
            assertEquals(PluginToolAvailability.UNINSTALLED, uninstalled.availability)
            assertNull(uninstalled.installationIdentity)
            assertEquals(
                ToolAccessDecision.Rejected(ToolAccessDenial.TOOL_UNINSTALLED),
                appToolAccessPolicy.authorize(
                    uninstalled.definition,
                    ToolRegistrationOwner.Plugin(reenabled.installationIdentity),
                    deniedRouteContext,
                ),
            )
            service.send(main.id, "List my scheduled reminders.", null)
            awaitCompletedTurn(database, main.id, 7L)
            assertEquals(26, scriptedStep)
            assertFalse(historyStore.messages(main.id).any {
                "\"status\":\"uninstalled\"" in it.text
            })

            val newProcessManager = PluginRuntimeManager(context)
            newProcessManager.restore { null }
            assertTrue(newProcessManager.pluginToolDiscoverySnapshot().isEmpty())
        } finally {
            serviceScope.coroutineContext[Job]?.cancelAndJoin()
            runCatching { runtimeManager.uninstall("scheduled-tasks", deleteData = true) }
            database.close()
            isolatedFiles.deleteRecursively()
        }
    }

    @Test
    fun runNowPersistsOnceAndWaitsForTheBusyMainSession() = runBlocking {
        assumeTrue(
            "Run only when the root has injected the signed W05 probe fixture.",
            InstrumentationRegistry.getArguments().getString("t02ScheduleProbe") == "true",
        )
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedFiles = File(baseContext.cacheDir, "t02-scheduled-host-${UUID.randomUUID()}")
        check(isolatedFiles.mkdirs())
        val context = IsolatedPluginContext(baseContext, isolatedFiles)
        val artifactDirectory = File(baseContext.cacheDir, "t02-scheduled-probe")
        val packageFile = File(artifactDirectory, "scheduled-tasks-probe.elymbot-plugin")
        val publisherKeyFile = File(artifactDirectory, "probe-publisher-public.der")
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val assets = PrivateAssetStore(context, root = File(isolatedFiles, "media"))
        val runtimeManager = PluginRuntimeManager(context)
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val releaseFirstTurn = CompletableDeferred<Unit>()
        val firstTurnEntered = CompletableDeferred<AgentRequest>()
        val scheduledTurnEntered = CompletableDeferred<AgentRequest>()
        val agentRequests = CopyOnWriteArrayList<AgentRequest>()
        val scheduledSnapshotContexts = CopyOnWriteArrayList<ReplySubmissionContext>()
        // These targets represent an already-authorized synthetic snapshot; no transport plugin is invoked here.
        val replyTargetSnapshotProvider = ReplyTargetSnapshotProvider { replyContext ->
            val scheduledRun = database.scheduledTaskRunInboxDao().getForTurn(
                replyContext.sessionId,
                replyContext.turnSequence,
            )
            if (scheduledRun == null) {
                ReplyTargetSnapshot(
                    targets = listOf(
                        ReplyDeliveryTarget(APP_TRANSCRIPT_TARGET_KEY, ReplyDeliveryTargetKind.APP_TRANSCRIPT),
                    ),
                    historyVisibilityTargetKey = APP_TRANSCRIPT_TARGET_KEY,
                )
            } else {
                scheduledSnapshotContexts += replyContext
                ReplyTargetSnapshot(
                    targets = listOf(
                        ReplyDeliveryTarget(APP_TRANSCRIPT_TARGET_KEY, ReplyDeliveryTargetKind.APP_TRANSCRIPT),
                        ReplyDeliveryTarget(
                            targetKey = "synthetic:destination-a",
                            kind = ReplyDeliveryTargetKind.PLATFORM,
                            route = MessageRoute(
                                channelId = "synthetic-a",
                                conversationId = "private:recipient-a",
                                accountId = "account-a",
                                actorId = "recipient-a",
                            ),
                            installationIdentity = ToolInstallationIdentity("synthetic-a", "instance-a"),
                        ),
                        ReplyDeliveryTarget(
                            targetKey = "synthetic:destination-b",
                            kind = ReplyDeliveryTargetKind.PLATFORM,
                            route = MessageRoute(
                                channelId = "synthetic-b",
                                conversationId = "private:recipient-b",
                                accountId = "account-b",
                                actorId = "recipient-b",
                            ),
                            installationIdentity = ToolInstallationIdentity("synthetic-b", "instance-b"),
                        ),
                    ),
                    historyVisibilityTargetKey = APP_TRANSCRIPT_TARGET_KEY,
                )
            }
        }
        var service: ElymBotSessionService? = null

        try {
            assertTrue("Probe package is missing", packageFile.isFile)
            assertTrue("Publisher public key is missing", publisherKeyFile.isFile)
            runtimeManager.restore { null }
            val publisherKey = KeyFactory.getInstance("RSA")
                .generatePublic(X509EncodedKeySpec(publisherKeyFile.readBytes()))
            val expectation = PluginPackageExpectation(
                publisherId = "synthetic.elymbot.tests",
                pluginId = "scheduled-tasks",
                version = "0.0.1-probe",
                hostApi = "host-api-test-1",
                supportedAbis = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"),
                trustedPublisherKey = publisherKey,
            )
            runtimeManager.install(packageFile, expectation)

            val repository = ElymBotDataRepository(
                context = context,
                database = database,
                assets = assets,
                beforeInitialize = { runtimeManager.restore { null } },
            )
            val personaId = "scheduled-probe-persona-${UUID.randomUUID()}"
            database.personaDao().insert(
                PersonaEntity(
                    id = personaId,
                    name = "Scheduled probe persona",
                    description = "",
                    tagsValue = "",
                    prompt = "",
                    favorite = false,
                    coverPath = null,
                    atlasTile = 0,
                    coverX = 0.5f,
                    coverY = 0.5f,
                    avatarX = 0.5f,
                    avatarY = 0.5f,
                    sortOrder = 0,
                ),
            )
            repository.initialize()
            val main = requireNotNull(database.conversationDao().getMain())
            database.modelConfigurationDao().upsertService(
                ModelServiceEntity(
                    id = "scheduled-probe-model",
                    provider = "integration-test",
                    name = "Scheduled probe model",
                    baseUrl = "https://unused.invalid/v1",
                    modelId = "probe-model",
                    catalogValue = "[\"probe-model\"]",
                ),
            )
            database.modelConfigurationDao().upsertAssignment(
                ModelAssignmentEntity(UiModelRole.Text.name, "scheduled-probe-model", "probe-model"),
            )

            val pluginScheduler = RecordingScheduler()
            val host = ScheduledTaskHost(repository, runtimeManager, pluginScheduler)
            val connectionProvider = RoomModelServiceConnectionProvider(repository)
            val savedTaskTitle = "Created from the scheduled task tool"
            val savedTaskIds = CopyOnWriteArrayList<String>()
            val modelQueuedRunIds = CopyOnWriteArrayList<String>()
            val observedScheduledTaskOrigins = CopyOnWriteArrayList<String>()
            var scriptedModelStep = 0
            var appRequest: AgentRequest? = null
            var appUiTaskId: String? = null
            var refreshCountBeforeModelCreate = -1
            val modelGateway = object : ModelGateway {
                override suspend fun listModels(serviceId: String): List<String> = listOf("probe-model")

                override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
                    model = model,
                    availability = CapabilityStatus.SUPPORTED,
                    vision = CapabilityStatus.UNSUPPORTED,
                    structuredToolCalls = CapabilityStatus.SUPPORTED,
                )

                override suspend fun complete(request: ModelRequest): ModelResponse = when (scriptedModelStep++) {
                    0 -> {
                        assertTrue(request.tools.any { it.name == "ToolQuery" })
                        ModelResponse(
                            text = "",
                            finishReason = ModelFinishReason.TOOL_CALLS,
                            toolCalls = listOf(
                                ModelToolCall("query-scheduled-tools", "ToolQuery", """{"toolName":"ScheduledTasks"}"""),
                            ),
                        )
                    }
                    1 -> {
                        assertTrue(request.toolResultText("query-scheduled-tools").contains("available"))
                        assertTrue(request.tools.any { it.name == "ScheduledTasks" })
                        ModelResponse(
                            text = "",
                            finishReason = ModelFinishReason.TOOL_CALLS,
                            toolCalls = listOf(
                                ModelToolCall("list-call", "ScheduledTasks", """{"action":"list"}"""),
                            ),
                        )
                    }
                    2 -> {
                        val tasks = JSONObject(request.toolResultText("list-call")).getJSONArray("tasks")
                        assertEquals(1, tasks.length())
                        assertEquals(requireNotNull(appUiTaskId), tasks.getJSONObject(0).getString("id"))
                        assertEquals("Queue integration probe", tasks.getJSONObject(0).getString("title"))
                        val invalidCreate = JSONObject()
                            .put("action", "create")
                            .put("title", "Invalid task that must not persist")
                            .put("prompt", "This one-time task has an unsupported count condition")
                            .put(
                                "startLocalDateTime",
                                LocalDateTime.now().plusMinutes(5).withSecond(0).withNano(0).toString(),
                            )
                            .put("timeZoneId", ZoneId.systemDefault().id)
                            .put("repeatRule", JSONObject().put("kind", "ONCE"))
                            .put("endCondition", JSONObject().put("kind", "COUNT").put("count", 2))
                        ModelResponse(
                            text = "",
                            finishReason = ModelFinishReason.TOOL_CALLS,
                            toolCalls = listOf(
                                ModelToolCall("invalid-create-call", "ScheduledTasks", invalidCreate.toString()),
                            ),
                        )
                    }
                    3 -> {
                        assertTrue(request.toolResultText("invalid-create-call").contains("endCondition"))
                        val visible = requireNotNull(service).scheduledTasksSnapshot(main.id)
                            as? ScheduledTaskSnapshotResult.Visible
                            ?: error("The App main task snapshot was not visible")
                        assertEquals(listOf(requireNotNull(appUiTaskId)), visible.snapshot.tasks.map { it.id })
                        assertEquals(refreshCountBeforeModelCreate, pluginScheduler.modes.size)
                        val create = JSONObject()
                            .put("action", "create")
                            .put("title", savedTaskTitle)
                            .put("prompt", "Run this scheduled task integration probe")
                            .put(
                                "startLocalDateTime",
                                LocalDateTime.now().plusMinutes(5).withSecond(0).withNano(0).toString(),
                            )
                            .put("timeZoneId", ZoneId.systemDefault().id)
                            .put("repeatRule", JSONObject().put("kind", "ONCE"))
                            .put("endCondition", JSONObject().put("kind", "NEVER"))
                        ModelResponse(
                            text = "",
                            finishReason = ModelFinishReason.TOOL_CALLS,
                            toolCalls = listOf(
                                ModelToolCall("create-call", "ScheduledTasks", create.toString()),
                            ),
                        )
                    }
                    4 -> {
                        val createResult = JSONObject(request.toolResultText("create-call"))
                        assertEquals("SAVED", createResult.getString("status"))
                        assertEquals(savedTaskTitle, createResult.getJSONObject("task").getString("title"))
                        val visible = requireNotNull(service).scheduledTasksSnapshot(main.id)
                            as? ScheduledTaskSnapshotResult.Visible
                            ?: error("The App main task snapshot was not visible")
                        val savedTask = visible.snapshot.tasks.single { it.title == savedTaskTitle }
                        savedTaskIds += savedTask.id
                        assertEquals(2, visible.snapshot.tasks.size)
                        assertEquals(refreshCountBeforeModelCreate + 1, pluginScheduler.modes.size)
                        assertEquals(
                            ScheduledTaskScheduleMode.REPLACE,
                            pluginScheduler.modes[refreshCountBeforeModelCreate],
                        )
                        ModelResponse(
                            text = "",
                            finishReason = ModelFinishReason.TOOL_CALLS,
                            toolCalls = listOf(
                                ModelToolCall(
                                    "run-now-call",
                                    "ScheduledTasks",
                                    JSONObject()
                                        .put("action", "run_now")
                                        .put("taskId", savedTask.id)
                                        .put("expectedRevision", savedTask.revision)
                                        .toString(),
                                ),
                            ),
                        )
                    }
                    5 -> {
                        val queuedResult = JSONObject(request.toolResultText("run-now-call"))
                        assertEquals("RUN_QUEUED", queuedResult.getString("status"))
                        val run = queuedResult.getJSONObject("run")
                        assertEquals(requireNotNull(savedTaskIds.single()), run.getString("taskId"))
                        assertEquals("MANUAL", run.getString("origin"))
                        modelQueuedRunIds += run.getString("runId")
                        assertEquals(refreshCountBeforeModelCreate + 3, pluginScheduler.modes.size)
                        assertEquals(
                            2,
                            pluginScheduler.modes.drop(refreshCountBeforeModelCreate)
                                .count { it == ScheduledTaskScheduleMode.REPLACE },
                        )
                        assertEquals(
                            listOf(
                                ScheduledTaskScheduleMode.REPLACE,
                                ScheduledTaskScheduleMode.REPLACE,
                                ScheduledTaskScheduleMode.KEEP,
                            ),
                            pluginScheduler.modes.drop(refreshCountBeforeModelCreate),
                        )
                        firstTurnEntered.complete(requireNotNull(appRequest))
                        releaseFirstTurn.await()
                        ModelResponse(
                            text = "",
                            finishReason = ModelFinishReason.TOOL_CALLS,
                            toolCalls = listOf(
                                ModelToolCall("app-reply", "reply", """{"messages":[{"text":"finished-1"}]}"""),
                            ),
                        )
                    }
                    6 -> ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
                    else -> error("Unexpected model request ${scriptedModelStep}")
                }
            }
            val historyStore = RoomHistoryStore(database)
            val coreRuntime = ReActAgentRuntime(
                modelGateway = modelGateway,
                contextCompiler = ContextCompiler(historyStore, historyStore, modelGateway),
                historyReader = historyStore,
            )
            val baseToolAccessPolicy = AppToolAccessPolicy(runtimeManager)
            val observedToolAccessPolicy = object : ToolAccessPolicy {
                override fun supportsPluginToolDiscovery(): Boolean =
                    baseToolAccessPolicy.supportsPluginToolDiscovery()

                override fun discoverPluginTools(context: ToolAccessContext) =
                    baseToolAccessPolicy.discoverPluginTools(context)

                override fun canAdvertise(
                    definition: ToolDefinition,
                    owner: ToolRegistrationOwner,
                    context: ToolAccessContext,
                ): Boolean {
                    if (owner is ToolRegistrationOwner.Plugin && owner.installation.pluginId == "scheduled-tasks") {
                        observedScheduledTaskOrigins += context.scheduledTaskManagementOrigin?.name ?: "missing"
                    }
                    return baseToolAccessPolicy.canAdvertise(definition, owner, context)
                }

                override suspend fun authorize(
                    definition: ToolDefinition,
                    owner: ToolRegistrationOwner,
                    context: ToolAccessContext,
                ): ToolAccessDecision {
                    if (owner is ToolRegistrationOwner.Plugin && owner.installation.pluginId == "scheduled-tasks") {
                        observedScheduledTaskOrigins += context.scheduledTaskManagementOrigin?.name ?: "missing"
                    }
                    return baseToolAccessPolicy.authorize(definition, owner, context)
                }
            }
            val runtime = AgentRuntime { request ->
                flow {
                    agentRequests += request
                    val origin = request.inputMessage?.origin
                    if (origin?.channelId == "app" && request.sessionId == main.id) {
                        assertEquals(ZoneId.systemDefault().id, request.localTimeZoneId)
                        assertEquals(MessageRoute("app", main.id, actorId = "local-user"), request.turnInitiator?.route)
                        appRequest = request
                        val currentTimeRegistration = request.toolRegistrations.single {
                            it.source.definition.id == CurrentTimeToolSource.TOOL_ID
                        }
                        assertEquals(ToolRegistrationOwner.Host, currentTimeRegistration.owner)
                        val registration = request.toolRegistrations.single {
                            it.source.definition.id == "elymbot.scheduled-tasks"
                        }
                        val scheduledSource = registration.source as? ReadOnlyToolSource
                            ?: error("The scheduled task tool did not retain its read-only classification")
                        assertTrue(
                            scheduledSource.isReadOnly(
                                ModelToolCall("classification-list", "ScheduledTasks", """{"action":"list"}"""),
                            ),
                        )
                        assertFalse(
                            scheduledSource.isReadOnly(
                                ModelToolCall("classification-create", "ScheduledTasks", """{"action":"create"}"""),
                            ),
                        )
                        coreRuntime.run(request).collect { event -> emit(event) }
                    }
                    if (origin?.channelId == "scheduled-task") {
                        assertNull(request.localTimeZoneId)
                        assertFalse(request.toolRegistrations.any {
                            it.source.definition.id == CurrentTimeToolSource.TOOL_ID
                        })
                        assertFalse(request.toolRegistrations.any {
                            it.source.definition.id == "elymbot.scheduled-tasks"
                        })
                        scheduledTurnEntered.complete(request)
                        val accepted = requireNotNull(request.replySubmitter).submit(
                            ReplySubmission(
                                context = ReplySubmissionContext(
                                    sessionId = request.sessionId,
                                    executionId = request.executionId,
                                    attemptId = request.attemptId,
                                    turnSequence = request.turnSequence,
                                    toolStepOrdinal = 0,
                                    toolCallOrdinal = 0,
                                    toolCallId = "scheduled-probe-${request.executionId}",
                                ),
                                messages = listOf(ReplyMessage("finished-${request.turnSequence}", 0)),
                            ),
                        )
                        check(accepted is ReplySubmissionResult.Accepted)
                        emit(AgentEvent.Finished(request.executionId, request.attemptId, AgentTerminalStatus.COMPLETED))
                    }
                }.catch { failure ->
                    when (request.inputMessage?.origin?.channelId) {
                        "app" -> firstTurnEntered.completeExceptionally(failure)
                        "scheduled-task" -> scheduledTurnEntered.completeExceptionally(failure)
                    }
                    throw failure
                }
            }
            service = ElymBotSessionService(
                context = context,
                repository = repository,
                connectionProvider = connectionProvider,
                modelGateway = modelGateway,
                agentRuntime = runtime,
                commandParser = DefaultSlashCommandParser(),
                scope = serviceScope,
                replyTargetSnapshotProvider = replyTargetSnapshotProvider,
                scheduledTaskHost = host,
                pluginRuntimeManager = runtimeManager,
                toolRegistrations = runtimeManager::activeRegistrations,
                toolAccessPolicy = observedToolAccessPolicy,
            )
            val dedicatedSessionId = service.newSession(personaId)
            assertEquals(
                ScheduledTaskSnapshotResult.Rejected(ScheduledTaskRejection.UNAUTHORIZED),
                service.scheduledTasksSnapshot(dedicatedSessionId),
            )
            withTimeout(5_000) { pluginScheduler.startupKeepRecorded.await() }
            assertFalse("Startup must not replace existing WorkManager requests", ScheduledTaskScheduleMode.REPLACE in pluginScheduler.modes)
            val firstKeep = pluginScheduler.modes.indexOf(ScheduledTaskScheduleMode.KEEP)
            assertNull("An empty task store should keep WorkManager without enqueuing a replacement", pluginScheduler.scheduledAt[firstKeep])
            val visible = service.scheduledTasksSnapshot(main.id) as ScheduledTaskSnapshotResult.Visible
            assertTrue(visible.snapshot.tasks.isEmpty())
            assertTrue(withTimeout(5_000) { service.timeAwarenessEnabled.first() })

            val start = LocalDateTime.now().plusDays(1).withSecond(0).withNano(0)
            val created = service.requestScheduledTaskAction(
                sessionId = main.id,
                requestId = "create-probe-task-${UUID.randomUUID()}",
                action = ScheduledTaskAction.Create(
                    ScheduledTaskDraft(
                        title = "Queue integration probe",
                        prompt = "Run from the durable App queue",
                        startLocalDateTime = start,
                        timeZoneId = ZoneId.systemDefault().id,
                        repeatRule = ScheduledTaskRepeatRule.Once,
                        endCondition = ScheduledTaskEndCondition.Never,
                    ),
                ),
            ) as ScheduledTaskActionResult.Saved
            refreshCountBeforeModelCreate = pluginScheduler.modes.size
            appUiTaskId = created.task.id
            service.send(main.id, "Create the task and run it now, then process it after this main turn finishes.", null)
            withTimeout(10_000) { firstTurnEntered.await() }
            assertTrue(
                "The real App host turn must stamp APP_MAIN through Core before tool execution",
                observedScheduledTaskOrigins.contains(ScheduledTaskManagementOrigin.APP_MAIN.name),
            )
            assertTrue(observedScheduledTaskOrigins.all { it == ScheduledTaskManagementOrigin.APP_MAIN.name })
            val savedTaskId = savedTaskIds.single()
            val persistedCards = repository.historyStore.messages(main.id)
                .filter { it.turnSequence == 1L && it.scheduledTaskId == savedTaskId }
            assertEquals(1, persistedCards.size)
            assertEquals(savedTaskTitle, persistedCards.single().text)
            assertEquals("SCHEDULED_TASK", persistedCards.single().category)
            val cardAnchor = requireNotNull(database.messageDao().get(persistedCards.single().id))
            assertEquals("POSITION_ANCHOR", cardAnchor.category)
            assertNull(cardAnchor.scheduledTaskId)
            val projectedCards = withTimeout(5_000) {
                requireNotNull(service).conversation(main.id).first { conversation ->
                    conversation.messages.any { it.scheduledTaskId == savedTaskId }
                }.messages.filter { it.scheduledTaskId == savedTaskId }
            }
            assertEquals(1, projectedCards.size)
            assertEquals(savedTaskTitle, projectedCards.single().text)
            val savedTaskSnapshot = service.scheduledTasksSnapshot(main.id, savedTaskId)
                as ScheduledTaskSnapshotResult.Visible
            assertTrue(savedTaskSnapshot.snapshot.tasks.any { it.id == savedTaskId && it.title == savedTaskTitle })
            val savedTask = savedTaskSnapshot.snapshot.tasks.single { it.id == savedTaskId }

            val queuedRunId = modelQueuedRunIds.single()
            val queuedRuns = (service.scheduledTasksSnapshot(main.id, savedTask.id)
                as ScheduledTaskSnapshotResult.Visible).snapshot.runs
            assertEquals(1, queuedRuns.size)
            assertEquals(queuedRunId, queuedRuns.single().runId)

            val inbox = database.scheduledTaskRunInboxDao().get(queuedRunId)
            assertNotNull(inbox)
            assertEquals("QUEUED", inbox?.status)
            assertEquals(ScheduledTaskRunOrigin.MANUAL.name, inbox?.origin)
            assertEquals(1, database.scheduledTaskRunInboxDao().queued().size)
            assertEquals("RUNNING", database.turnDao().latest(main.id)?.status)
            assertEquals(1, agentRequests.size)
            assertTrue(service.processScheduledTaskWake())
            assertEquals(ScheduledTaskScheduleMode.APPEND, pluginScheduler.modes.last())
            assertEquals(1, database.scheduledTaskRunInboxDao().queued().size)

            service.setTimeAwarenessEnabled(false)
            assertFalse(withTimeout(5_000) { service.timeAwarenessEnabled.first() })
            releaseFirstTurn.complete(Unit)
            val scheduledRequest = withTimeout(10_000) { scheduledTurnEntered.await() }
            assertEquals("COMPLETED", database.turnDao().get(main.id, 1L)?.status)
            assertEquals(main.id, scheduledRequest.sessionId)
            assertNull(scheduledRequest.localTimeZoneId)
            assertEquals("scheduled-task", scheduledRequest.inputMessage?.origin?.channelId)
            assertEquals(queuedRunId, scheduledRequest.inputMessage?.origin?.conversationId)
            assertEquals("scheduled-task", scheduledRequest.inputMessage?.origin?.actorId)
            val manualModelInput = scheduledRequest.currentInput.content.filterIsInstance<ModelContentPart.Text>()
            assertTrue(
                manualModelInput.first().value.contains("user manually requested that an already saved scheduled task be run now"),
            )
            assertEquals(savedTask.prompt, manualModelInput.last().value)
            assertEquals(
                listOf(AgentMessageSegment.Text(savedTask.prompt)),
                scheduledRequest.inputMessage?.segments,
            )

            withTimeout(10_000) {
                while (database.turnDao().latest(main.id)?.sequence != 2L ||
                    database.turnDao().latest(main.id)?.status == "RUNNING"
                ) delay(20)
            }
            val scheduledTurn = database.turnDao().get(main.id, 2L)
            assertEquals("COMPLETED", scheduledTurn?.status)
            withTimeout(10_000) {
                while (repository.historyStore.messages(main.id).none {
                    it.turnSequence == 2L && it.role == "ASSISTANT" && it.text == "finished-2"
                }) delay(20)
            }
            val scheduledMessages = repository.historyStore.messages(main.id).filter { it.turnSequence == 2L }
            assertEquals(1, scheduledMessages.count { it.role == "USER" && it.text == savedTask.prompt })
            assertEquals(1, scheduledMessages.count { it.role == "ASSISTANT" && it.text == "finished-2" })
            assertEquals(1, scheduledSnapshotContexts.count { it.turnSequence == 2L })
            val scheduledAssistantMessage = scheduledMessages.single {
                it.role == "ASSISTANT" && it.text == "finished-2"
            }
            withTimeout(10_000) {
                while (database.replyDeliveryDao().forMessage(scheduledAssistantMessage.id).none {
                    it.targetKind == ReplyDeliveryTargetKind.APP_TRANSCRIPT.name &&
                        it.status == ReplyDeliveryStatus.DELIVERED.name
                }) delay(20)
            }
            val scheduledDeliveries = database.replyDeliveryDao().forMessage(scheduledAssistantMessage.id)
            val expectedPlatformTargetKeys = setOf("synthetic:destination-a", "synthetic:destination-b")
            assertEquals(
                expectedPlatformTargetKeys,
                scheduledDeliveries.filter { it.targetKind == ReplyDeliveryTargetKind.PLATFORM.name }
                    .map { it.targetKey }.toSet(),
            )
            withTimeout(10_000) {
                while (true) {
                    val platformDeliveries = database.replyDeliveryDao()
                        .forMessage(scheduledAssistantMessage.id)
                        .filter { it.targetKind == ReplyDeliveryTargetKind.PLATFORM.name }
                    if (platformDeliveries.size == expectedPlatformTargetKeys.size &&
                        platformDeliveries.all {
                            it.status == ReplyDeliveryStatus.STALE.name &&
                                it.failureCode == "inactive-installation"
                        }
                    ) break
                    delay(20)
                }
            }
            val retiredDeliveries = database.replyDeliveryDao().forMessage(scheduledAssistantMessage.id)
            val retiredPlatformDeliveries = retiredDeliveries.filter {
                it.targetKind == ReplyDeliveryTargetKind.PLATFORM.name
            }
            assertEquals(expectedPlatformTargetKeys, retiredPlatformDeliveries.map { it.targetKey }.toSet())
            assertTrue(
                retiredPlatformDeliveries.all {
                    it.status == ReplyDeliveryStatus.STALE.name && it.failureCode == "inactive-installation"
                },
            )
            assertEquals(
                1,
                retiredDeliveries.count {
                    it.targetKind == ReplyDeliveryTargetKind.APP_TRANSCRIPT.name &&
                        it.status == ReplyDeliveryStatus.DELIVERED.name
                },
            )
            awaitScheduledRunCompletion(database, queuedRunId, "SUCCEEDED")
            val appHistory = repository.historyStore.messages(main.id)
            assertEquals(
                1,
                appHistory.count {
                    it.turnSequence == 2L && it.role == "ASSISTANT" && it.text == "finished-2"
                },
            )
            val assistantProjection = requireNotNull(database.messageDao().get(scheduledAssistantMessage.id))
            assertEquals("PROJECTED_REPLY", assistantProjection.category)
            assertEquals("finished-2", assistantProjection.text)
            val completedRuns = (service.scheduledTasksSnapshot(main.id, savedTask.id) as ScheduledTaskSnapshotResult.Visible)
                .snapshot.runs
            assertEquals(ScheduledTaskRunStatus.SUCCEEDED, completedRuns.single { it.runId == queuedRunId }.status)
            assertFalse(database.scheduledTaskRunInboxDao().get(queuedRunId)?.receiptPending ?: true)
            assertEquals(2, agentRequests.size)

            val originalIdentity = requireNotNull(runtimeManager.statusSnapshot().singleOrNull()).installationIdentity
            val beforeDisable = pluginScheduler.modes.size
            database.openHelper.writableDatabase.execSQL(
                "UPDATE scheduled_task_run_inbox SET receiptPending = 1 WHERE runId = ?",
                arrayOf(queuedRunId),
            )
            runtimeManager.disable("scheduled-tasks")
            service.refreshScheduledTasksAfterPluginRuntimeChange("scheduled-tasks")
            awaitScheduledRunCompletion(database, queuedRunId, "SUCCEEDED")
            val retiredReceipt = database.scheduledTaskRunInboxDao().get(queuedRunId)
            assertEquals("SUCCEEDED", retiredReceipt?.status)
            assertFalse(retiredReceipt?.receiptPending ?: true)
            assertTrue(
                "Disabling the task plugin cancels its registered OS wake",
                (beforeDisable until pluginScheduler.modes.size).any { index ->
                    pluginScheduler.modes[index] == ScheduledTaskScheduleMode.REPLACE &&
                        pluginScheduler.scheduledAt[index] == null
                },
            )

            val enabled = runtimeManager.enable("scheduled-tasks", expectation)
            assertTrue("Reactivation must create a fresh installation identity", originalIdentity != enabled.installationIdentity)
            val beforeEnable = pluginScheduler.modes.size
            service.refreshScheduledTasksAfterPluginRuntimeChange("scheduled-tasks")
            assertTrue(
                "Reactivation re-registers the saved next occurrence",
                (beforeEnable until pluginScheduler.modes.size).any { index ->
                    pluginScheduler.modes[index] == ScheduledTaskScheduleMode.REPLACE &&
                        pluginScheduler.scheduledAt[index] != null
                },
            )

            val enabledIdentity = enabled.installationIdentity
            val pendingAfterEnable = runtimeManager.withActivePluginHandle(
                pluginId = "scheduled-tasks",
                installationIdentity = enabledIdentity,
                handleType = ScheduledTasksPluginHandle::class.java,
            ) { handle ->
                handle.requestAction(
                    access = ScheduledTaskAccessContext(
                        origin = ScheduledTaskAccessOrigin.APP_UI_MAIN,
                        sessionId = main.id,
                        userId = "local-user",
                        sessionScope = ToolScope.MAIN_SESSION,
                        installationIdentity = enabledIdentity,
                    ),
                    requestId = "pending-after-enable-${UUID.randomUUID()}",
                    action = ScheduledTaskAction.RunNow(savedTask.id, savedTask.revision),
                )
            } as? ScheduledTaskActionResult.RunQueued ?: error("Enabled task plugin did not queue the probe run")
            service.refreshScheduledTasksAfterPluginRuntimeChange("scheduled-tasks")
            withTimeout(10_000) {
                while (database.turnDao().latest(main.id)?.sequence != 3L ||
                    database.turnDao().latest(main.id)?.status == "RUNNING"
                ) delay(20)
            }
            awaitScheduledRunCompletion(database, pendingAfterEnable.run.runId, "SUCCEEDED")
            assertEquals(3, agentRequests.size)
            assertEquals(
                "SUCCEEDED",
                database.scheduledTaskRunInboxDao().get(pendingAfterEnable.run.runId)?.status,
            )
            runtimeManager.uninstall("scheduled-tasks", deleteData = true)
            service.refreshScheduledTasksAfterPluginRuntimeChange("scheduled-tasks")
        } finally {
            releaseFirstTurn.complete(Unit)
            serviceScope.coroutineContext[Job]?.cancelAndJoin()
            runCatching { runtimeManager.uninstall("scheduled-tasks", deleteData = true) }
            database.close()
            isolatedFiles.deleteRecursively()
        }
    }

    private fun ModelRequest.containsUserText(text: String): Boolean = messages.any { message ->
        message.role == ModelRole.USER && message.content.filterIsInstance<ModelContentPart.Text>()
            .any { part -> text in part.value }
    }

    private suspend fun awaitCompletedTurn(database: ElymBotDatabase, sessionId: String, sequence: Long) {
        withTimeout(10_000) {
            while (true) {
                val turn = database.turnDao().latest(sessionId)
                if (turn?.sequence == sequence && turn.status != "RUNNING") {
                    assertEquals("COMPLETED", turn.status)
                    return@withTimeout
                }
                delay(20)
            }
        }
    }

    private suspend fun awaitScheduledRunCompletion(
        database: ElymBotDatabase,
        runId: String,
        expectedStatus: String,
    ) {
        withTimeout(10_000) {
            while (true) {
                val run = database.scheduledTaskRunInboxDao().get(runId)
                if (run?.status == expectedStatus && !run.receiptPending) return@withTimeout
                delay(20)
            }
        }
    }

    private fun ModelRequest.toolResultText(callId: String): String {
        val result = messages.lastOrNull { it.role == ModelRole.TOOL && it.toolCallId == callId }
            ?: error("Tool result $callId was not included in the next model request")
        return result.content.filterIsInstance<ModelContentPart.Text>().joinToString("\n") { it.value }
    }

    private class IsolatedPluginContext(base: Context, private val isolatedFiles: File) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getFilesDir(): File = isolatedFiles

        override fun getSharedPreferences(name: String, mode: Int) =
            super.getSharedPreferences("$name-${isolatedFiles.name}", mode)
    }

    private class RecordingScheduler : ScheduledTaskWakeScheduler {
        val scheduledAt = CopyOnWriteArrayList<Instant?>()
        val modes = CopyOnWriteArrayList<ScheduledTaskScheduleMode>()
        val startupKeepRecorded = CompletableDeferred<Unit>()

        override fun schedule(nextWakeAt: Instant?, mode: ScheduledTaskScheduleMode) {
            scheduledAt += nextWakeAt
            modes += mode
            if (mode == ScheduledTaskScheduleMode.KEEP) startupKeepRecorded.complete(Unit)
        }
    }

    private object UnusedModelGateway : ModelGateway {
        override suspend fun listModels(serviceId: String): List<String> = listOf("probe-model")

        override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
            model = model,
            availability = CapabilityStatus.SUPPORTED,
            vision = CapabilityStatus.UNSUPPORTED,
            structuredToolCalls = CapabilityStatus.SUPPORTED,
        )

        override suspend fun complete(request: ModelRequest): ModelResponse =
            error("The integration runtime does not call the model gateway.")
    }
}
