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
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.HistoryDirection
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.HistoryRole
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
                    5 -> ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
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
                            scheduledSource.isReadOnly(ModelToolCall("classification-list", "ScheduledTasks", """{"action":"list"}""")),
                        )
                        assertFalse(
                            scheduledSource.isReadOnly(ModelToolCall("classification-create", "ScheduledTasks", """{"action":"create"}""")),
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
            service.send(main.id, "Hold the main session", null)
            withTimeout(10_000) { firstTurnEntered.await() }
            assertEquals(refreshCountBeforeModelCreate + 1, pluginScheduler.modes.size)
            assertTrue(
                "The real App host turn must stamp APP_MAIN through Core before tool execution",
                observedScheduledTaskOrigins.contains(ScheduledTaskManagementOrigin.APP_MAIN.name),
            )
            assertTrue(observedScheduledTaskOrigins.all { it == ScheduledTaskManagementOrigin.APP_MAIN.name })
            val savedTaskId = savedTaskIds.single()
            val persistedCards = database.messageDao().forTurn(main.id, 1L).map { it.message }
                .filter { it.scheduledTaskId == savedTaskId }
            assertEquals(1, persistedCards.size)
            assertEquals(savedTaskTitle, persistedCards.single().text)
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
            service.setTimeAwarenessEnabled(false)
            assertFalse(withTimeout(5_000) { service.timeAwarenessEnabled.first() })

            val requestId = "run-probe-${UUID.randomUUID()}"
            val runAction = ScheduledTaskAction.RunNow(created.task.id, created.task.revision)
            val firstQueued = service.requestScheduledTaskAction(main.id, requestId, runAction)
                as ScheduledTaskActionResult.RunQueued
            val replayed = service.requestScheduledTaskAction(main.id, requestId, runAction)
                as ScheduledTaskActionResult.RunQueued
            assertEquals(firstQueued.run.runId, replayed.run.runId)

            val inbox = database.scheduledTaskRunInboxDao().get(firstQueued.run.runId)
            assertNotNull(inbox)
            assertEquals("QUEUED", inbox?.status)
            assertEquals(ScheduledTaskRunOrigin.MANUAL.name, inbox?.origin)
            assertEquals(1, database.scheduledTaskRunInboxDao().queued().size)
            assertEquals("RUNNING", database.turnDao().latest(main.id)?.status)
            assertEquals(1, agentRequests.size)
            assertTrue(service.processScheduledTaskWake())
            assertEquals(ScheduledTaskScheduleMode.APPEND, pluginScheduler.modes.last())
            assertEquals(1, database.scheduledTaskRunInboxDao().queued().size)

            releaseFirstTurn.complete(Unit)
            val scheduledRequest = withTimeout(10_000) { scheduledTurnEntered.await() }
            assertEquals("COMPLETED", database.turnDao().get(main.id, 1L)?.status)
            assertEquals(main.id, scheduledRequest.sessionId)
            assertNull(scheduledRequest.localTimeZoneId)
            assertEquals("scheduled-task", scheduledRequest.inputMessage?.origin?.channelId)
            assertEquals(firstQueued.run.runId, scheduledRequest.inputMessage?.origin?.conversationId)
            assertEquals("scheduled-task", scheduledRequest.inputMessage?.origin?.actorId)
            val manualModelInput = scheduledRequest.currentInput.content.filterIsInstance<ModelContentPart.Text>()
            assertTrue(
                manualModelInput.first().value.contains("user manually requested that an already saved scheduled task be run now"),
            )
            assertEquals(created.task.prompt, manualModelInput.last().value)
            assertEquals(
                listOf(AgentMessageSegment.Text(created.task.prompt)),
                scheduledRequest.inputMessage?.segments,
            )

            withTimeout(10_000) {
                while (database.turnDao().latest(main.id)?.sequence != 2L ||
                    database.turnDao().latest(main.id)?.status == "RUNNING"
                ) delay(20)
            }
            val scheduledTurn = database.turnDao().get(main.id, 2L)
            assertEquals("COMPLETED", scheduledTurn?.status)
            val scheduledMessages = database.messageDao().forTurn(main.id, 2L)
            assertEquals(1, scheduledMessages.count { it.message.role == "USER" && it.message.text == created.task.prompt })
            assertEquals(1, scheduledMessages.count { it.message.role == "ASSISTANT" && it.message.text == "finished-2" })
            assertEquals(1, scheduledSnapshotContexts.count { it.turnSequence == 2L })
            val scheduledAssistantMessage = scheduledMessages.single {
                it.message.role == "ASSISTANT" && it.message.text == "finished-2"
            }.message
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
            val appHistory = RoomHistoryStore(database).read(
                HistoryReadRequest(
                    sessionId = main.id,
                    upperBoundExclusive = Long.MAX_VALUE,
                    direction = HistoryDirection.OLDEST_TO_NEWEST,
                    pageSize = 20,
                    tokenBudget = 2_000,
                ),
            )
            assertEquals(
                1,
                appHistory.records.count {
                    it.turnSequence == 2L && it.role == HistoryRole.ASSISTANT
                },
            )
            val completedRuns = (service.scheduledTasksSnapshot(main.id, created.task.id) as ScheduledTaskSnapshotResult.Visible)
                .snapshot.runs
            assertEquals(ScheduledTaskRunStatus.SUCCEEDED, completedRuns.single { it.runId == firstQueued.run.runId }.status)
            assertFalse(database.scheduledTaskRunInboxDao().get(firstQueued.run.runId)?.receiptPending ?: true)
            assertEquals(2, agentRequests.size)

            val originalIdentity = requireNotNull(runtimeManager.statusSnapshot().singleOrNull()).installationIdentity
            val beforeDisable = pluginScheduler.modes.size
            database.openHelper.writableDatabase.execSQL(
                "UPDATE scheduled_task_run_inbox SET receiptPending = 1 WHERE runId = ?",
                arrayOf(firstQueued.run.runId),
            )
            runtimeManager.disable("scheduled-tasks")
            service.refreshScheduledTasksAfterPluginRuntimeChange("scheduled-tasks")
            val retiredReceipt = database.scheduledTaskRunInboxDao().get(firstQueued.run.runId)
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
                    action = ScheduledTaskAction.RunNow(created.task.id, created.task.revision),
                )
            } as? ScheduledTaskActionResult.RunQueued ?: error("Enabled task plugin did not queue the probe run")
            service.refreshScheduledTasksAfterPluginRuntimeChange("scheduled-tasks")
            withTimeout(10_000) {
                while (database.turnDao().latest(main.id)?.sequence != 3L ||
                    database.turnDao().latest(main.id)?.status == "RUNNING"
                ) delay(20)
            }
            assertEquals(3, agentRequests.size)
            assertEquals(
                "SUCCEEDED",
                database.scheduledTaskRunInboxDao().get(pendingAfterEnable.run.runId)?.status,
            )
        } finally {
            releaseFirstTurn.complete(Unit)
            serviceScope.coroutineContext[Job]?.cancelAndJoin()
            runCatching { runtimeManager.uninstall("scheduled-tasks", deleteData = true) }
            database.close()
            isolatedFiles.deleteRecursively()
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
