package com.elymbot.android.session

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelProbeEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.TimeAwarenessPreferences
import com.elymbot.android.runtime.pluginpackage.PluginPackageExpectation
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.android.ui.ModelRole as UiModelRole
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelProbeTarget
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelRequestException
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ScheduledTaskRepeatRule
import com.elymbot.core.contract.ScheduledTaskSnapshotResult
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.model.OpenAiCompatibleModelGateway
import java.io.File
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveTaskDiscoveryTest {
    @Test
    fun createsAndUpdatesReminderWithLiveModel() = runBlocking {
        assumeTrue(
            "Live model requests require the explicit t03A2Live instrumentation argument.",
            InstrumentationRegistry.getArguments().getString("t03A2Live") == "true",
        )
        assumeTrue(
            "The signed W05 fixture must be explicitly enabled and injected.",
            InstrumentationRegistry.getArguments().getString("t02ScheduleProbe") == "true",
        )

        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedFiles = File(baseContext.cacheDir, "t03-a2-live-${UUID.randomUUID()}")
        check(isolatedFiles.mkdirs())
        val context = IsolatedPluginContext(baseContext, isolatedFiles)
        val fixtureDirectory = File(baseContext.cacheDir, "t02-scheduled-probe")
        val packageFile = File(fixtureDirectory, "scheduled-tasks-probe.elymbot-plugin")
        val publisherKeyFile = File(fixtureDirectory, "probe-publisher-public.der")
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val historyStore = JsonlSessionHistoryStore(File(isolatedFiles, "history"))
        val assets = PrivateAssetStore(context, root = File(isolatedFiles, "media"))
        val repository = ElymBotDataRepository(
            context = context,
            database = database,
            assets = assets,
            historyStore = historyStore,
        )
        val runtimeManager = PluginRuntimeManager(context)
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val timeAwareness = TimeAwarenessPreferences(context)
        val serviceId = "t03-a2-live-${UUID.randomUUID()}"
        val modelId = "deepseek-flash"
        val baseUrl = "http://127.0.0.1:18463/v1"
        val fakeToken = "elymbot-t03-a2-live-test-only"
        val syntheticMarker = "ELYMBOT_T03_A2_SYNTHETIC_TEST"
        val zone = ZoneId.systemDefault()
        val createAt = LocalDateTime.now(zone).plusDays(1).withHour(15).withMinute(0).withSecond(0).withNano(0)
        val updateAt = createAt.withHour(16)
        val createInput = "明天下午 3 点提醒我给阳台的薄荷浇水，只在 App 内保留这条提醒。"
        val updateInput = "把刚才给阳台薄荷浇水的提醒改到明天下午 4 点。"
        val activeTurnSequence = AtomicInteger(0)
        val gatewayInvocations = AtomicInteger()
        val gatewayInvocationsByTurn = ConcurrentHashMap<Int, AtomicInteger>()
        val gatewayFailureTypeByTurn = ConcurrentHashMap<Int, String>()
        val advertisedToolNamesByTurn = ConcurrentHashMap<Int, CopyOnWriteArrayList<String>>()
        val returnedToolCallNamesByTurn = ConcurrentHashMap<Int, CopyOnWriteArrayList<String>>()
        val connectionProvider = RoomModelServiceConnectionProvider(repository)
        val transport = OpenAiCompatibleModelGateway(connectionProvider)
        val modelGateway = object : ModelGateway {
            private fun reserveRequest() {
                val sequence = activeTurnSequence.get()
                val cumulativeCount = gatewayInvocations.incrementAndGet()
                val turnCount = gatewayInvocationsByTurn.computeIfAbsent(sequence) { AtomicInteger() }.incrementAndGet()
                if (cumulativeCount > MAX_LIVE_MODEL_REQUESTS) {
                    gatewayFailureTypeByTurn[sequence] = "RequestBudgetExceeded"
                    throw ModelRequestException.Protocol("The synthetic live model request limit was reached.")
                }
                check(turnCount <= MAX_LIVE_MODEL_REQUESTS) { "The per-turn model request limit was exceeded." }
            }

            private suspend fun <T> trackFailure(block: suspend () -> T): T = try {
                block()
            } catch (failure: Throwable) {
                gatewayFailureTypeByTurn[activeTurnSequence.get()] = failure.safeDiagnosticType()
                throw failure
            }

            private fun recordNames(
                byTurn: ConcurrentHashMap<Int, CopyOnWriteArrayList<String>>,
                names: List<String>,
            ) {
                val recorded = byTurn.computeIfAbsent(activeTurnSequence.get()) { CopyOnWriteArrayList() }
                names.distinct().take(MAX_DIAGNOSTIC_TOOL_NAMES).forEach { name ->
                    if (name !in recorded && recorded.size < MAX_DIAGNOSTIC_TOOL_NAMES) recorded += name
                }
            }

            override suspend fun listModels(serviceId: String): List<String> {
                reserveRequest()
                return trackFailure { transport.listModels(serviceId) }
            }

            override suspend fun probe(model: ModelReference): ModelCapabilityReport {
                reserveRequest()
                return trackFailure { transport.probe(model) }
            }

            override suspend fun probeVision(model: ModelReference): ModelCapabilityReport {
                reserveRequest()
                return trackFailure { transport.probeVision(model) }
            }

            override suspend fun complete(request: ModelRequest): ModelResponse {
                reserveRequest()
                recordNames(advertisedToolNamesByTurn, request.tools.map { it.name })
                return trackFailure {
                    transport.complete(request).also { response ->
                        recordNames(returnedToolCallNamesByTurn, response.toolCalls.map { it.name })
                    }
                }
            }
        }
        var service: ElymBotSessionService? = null

        try {
            assertTrue("The injected signed scheduled-task package is missing.", packageFile.isFile)
            assertTrue("The injected synthetic publisher key is missing.", publisherKeyFile.isFile)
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

            val personaId = "t03-a2-live-persona-${UUID.randomUUID()}"
            database.personaDao().insert(
                PersonaEntity(
                    id = personaId,
                    name = "Synthetic reminder test",
                    description = "",
                    tagsValue = "",
                    prompt = "Synthetic QA context marker: $syntheticMarker. Help with the requested local reminder. Use only tools discovered by the current session, and confirm actions only after their results succeed.",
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
                    id = serviceId,
                    provider = "openai-compatible",
                    name = "Synthetic live test model",
                    baseUrl = baseUrl,
                    modelId = modelId,
                    catalogValue = "[]",
                ),
            )
            database.modelConfigurationDao().upsertAssignment(
                ModelAssignmentEntity(UiModelRole.Text.name, serviceId, modelId),
            )
            // Avoid an unrelated vision capability probe; this test sends text only.
            database.modelConfigurationDao().upsertProbe(
                ModelProbeEntity(
                    serviceId = serviceId,
                    modelId = modelId,
                    baseUrl = baseUrl,
                    target = ModelProbeTarget.VISION.name,
                    status = CapabilityStatus.UNSUPPORTED.name,
                    failureKind = null,
                    httpStatusCode = null,
                ),
            )
            repository.credentials.store(serviceId, fakeToken)
            timeAwareness.setEnabled(true)

            val scheduler = RecordingScheduler()
            val scheduledTaskHost = ScheduledTaskHost(repository, runtimeManager, scheduler)
            val policy = AppToolAccessPolicy(runtimeManager) { timeAwareness.enabled.value }
            val runtime = ReActAgentRuntime(
                modelGateway = modelGateway,
                contextCompiler = ContextCompiler(historyStore, historyStore, modelGateway),
                historyReader = historyStore,
            )
            service = ElymBotSessionService(
                context = context,
                repository = repository,
                connectionProvider = connectionProvider,
                modelGateway = modelGateway,
                agentRuntime = runtime,
                commandParser = DefaultSlashCommandParser(),
                scope = serviceScope,
                scheduledTaskHost = scheduledTaskHost,
                pluginRuntimeManager = runtimeManager,
                toolRegistrations = runtimeManager::activeRegistrations,
                toolAccessPolicy = policy,
                timeAwarenessPreferences = timeAwareness,
            )

            sendAndAwaitCompletedTurn(
                service = service,
                database = database,
                sessionId = main.id,
                input = createInput,
                sequence = 1L,
                expectedTaskId = null,
                expectedStart = createAt,
                expectedRevision = 1L,
                zone = zone,
                activeTurnSequence = activeTurnSequence,
                cumulativeModelCalls = gatewayInvocations,
                modelCallsByTurn = gatewayInvocationsByTurn,
                failureTypeByTurn = gatewayFailureTypeByTurn,
                advertisedToolsByTurn = advertisedToolNamesByTurn,
                calledToolsByTurn = returnedToolCallNamesByTurn,
            )
            val afterCreate = requireVisibleTasks(service.scheduledTasksSnapshot(main.id))
            val created = afterCreate.single()
            assertEquals(createAt, created.startLocalDateTime)
            assertEquals(zone.id, created.timeZoneId)
            assertEquals(ScheduledTaskRepeatRule.Once, created.repeatRule)
            assertTrue(created.title.contains("薄荷"))
            assertTrue(created.prompt.contains("薄荷"))
            assertTrue(created.prompt.contains("浇水"))

            sendAndAwaitCompletedTurn(
                service = service,
                database = database,
                sessionId = main.id,
                input = updateInput,
                sequence = 2L,
                expectedTaskId = created.id,
                expectedStart = updateAt,
                expectedRevision = 2L,
                zone = zone,
                activeTurnSequence = activeTurnSequence,
                cumulativeModelCalls = gatewayInvocations,
                modelCallsByTurn = gatewayInvocationsByTurn,
                failureTypeByTurn = gatewayFailureTypeByTurn,
                advertisedToolsByTurn = advertisedToolNamesByTurn,
                calledToolsByTurn = returnedToolCallNamesByTurn,
            )
            val updatedTasks = requireVisibleTasks(service.scheduledTasksSnapshot(main.id))
            val updated = updatedTasks.single()
            assertEquals(created.id, updated.id)
            assertEquals(2L, updated.revision)
            assertEquals(updateAt, updated.startLocalDateTime)
            assertEquals(zone.id, updated.timeZoneId)
            assertEquals(ScheduledTaskRepeatRule.Once, updated.repeatRule)
            assertTrue(updated.title.contains("薄荷"))
            assertTrue(updated.prompt.contains("浇水"))
            assertTrue("At least one live DeepSeek request must run.", gatewayInvocations.get() in 1..MAX_LIVE_MODEL_REQUESTS)
            assertEquals(
                updateAt.atZone(zone).toInstant(),
                synchronized(scheduler.scheduledAt) { scheduler.scheduledAt.last() },
            )
        } finally {
            service?.let { runCatching { it.stop("main") } }
            serviceScope.coroutineContext[Job]?.cancelAndJoin()
            runCatching { runtimeManager.uninstall("scheduled-tasks", deleteData = true) }
            runCatching { repository.credentials.delete(serviceId) }
            runCatching {
                context.getSharedPreferences("elymbot_time_awareness_preferences", Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
            }
            database.close()
            isolatedFiles.deleteRecursively()
        }
    }

    private suspend fun sendAndAwaitCompletedTurn(
        service: ElymBotSessionService,
        database: ElymBotDatabase,
        sessionId: String,
        input: String,
        sequence: Long,
        expectedTaskId: String?,
        expectedStart: LocalDateTime,
        expectedRevision: Long,
        zone: ZoneId,
        activeTurnSequence: AtomicInteger,
        cumulativeModelCalls: AtomicInteger,
        modelCallsByTurn: Map<Int, AtomicInteger>,
        failureTypeByTurn: Map<Int, String>,
        advertisedToolsByTurn: Map<Int, List<String>>,
        calledToolsByTurn: Map<Int, List<String>>,
    ) {
        val turnIndex = sequence.toInt()
        activeTurnSequence.set(turnIndex)
        try {
            withTimeout(TURN_TIMEOUT_MILLIS) {
                service.send(sessionId, input, null)
                while (true) {
                    val turn = database.turnDao().latest(sessionId)
                    if (turn?.sequence == sequence && turn.status != "RUNNING") {
                        val diagnostic = liveTurnDiagnostic(
                            service = service,
                            sessionId = sessionId,
                            sequence = sequence,
                            expectedTaskId = expectedTaskId,
                            expectedStart = expectedStart,
                            expectedRevision = expectedRevision,
                            zone = zone,
                            cumulativeModelCalls = cumulativeModelCalls,
                            modelCallsByTurn = modelCallsByTurn,
                            failureTypeByTurn = failureTypeByTurn,
                            advertisedToolsByTurn = advertisedToolsByTurn,
                            calledToolsByTurn = calledToolsByTurn,
                            turnStatus = turn.status,
                            turnFailureKind = turn.failureKind,
                            turnRetryable = turn.retryable,
                        )
                        assertEquals(
                            "Synthetic natural-language turn failed ($diagnostic).",
                            "COMPLETED",
                            turn.status,
                        )
                        return@withTimeout
                    }
                    delay(100)
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            val turn = database.turnDao().latest(sessionId)
            val diagnostic = liveTurnDiagnostic(
                service = service,
                sessionId = sessionId,
                sequence = sequence,
                expectedTaskId = expectedTaskId,
                expectedStart = expectedStart,
                expectedRevision = expectedRevision,
                zone = zone,
                cumulativeModelCalls = cumulativeModelCalls,
                modelCallsByTurn = modelCallsByTurn,
                failureTypeByTurn = failureTypeByTurn,
                advertisedToolsByTurn = advertisedToolsByTurn,
                calledToolsByTurn = calledToolsByTurn,
                turnStatus = turn?.status ?: "missing",
                turnFailureKind = turn?.failureKind,
                turnRetryable = turn?.retryable ?: false,
            )
            throw AssertionError("Synthetic natural-language turn timed out ($diagnostic).", timeout)
        }
    }

    private suspend fun liveTurnDiagnostic(
        service: ElymBotSessionService,
        sessionId: String,
        sequence: Long,
        expectedTaskId: String?,
        expectedStart: LocalDateTime,
        expectedRevision: Long,
        zone: ZoneId,
        cumulativeModelCalls: AtomicInteger,
        modelCallsByTurn: Map<Int, AtomicInteger>,
        failureTypeByTurn: Map<Int, String>,
        advertisedToolsByTurn: Map<Int, List<String>>,
        calledToolsByTurn: Map<Int, List<String>>,
        turnStatus: String,
        turnFailureKind: String?,
        turnRetryable: Boolean,
    ): String {
        val taskState = observeTaskState(
            service = service,
            sessionId = sessionId,
            expectedTaskId = expectedTaskId,
            expectedStart = expectedStart,
            expectedRevision = expectedRevision,
            zoneId = zone.id,
        )
        val turnIndex = sequence.toInt()
        return listOf(
            "turnSequence=$sequence",
            "turnStatus=$turnStatus",
            "turnFailureKind=${turnFailureKind ?: "none"}",
            "turnRetryable=$turnRetryable",
            "cumulativeModelCalls=${cumulativeModelCalls.get()}",
            "turnModelCalls=${modelCallsByTurn[turnIndex]?.get() ?: 0}",
            "lastModelFailureType=${failureTypeByTurn[turnIndex] ?: "none"}",
            "advertisedTools=${advertisedToolsByTurn[turnIndex].orEmpty().take(MAX_DIAGNOSTIC_TOOL_NAMES).joinToString(",")}",
            "modelToolCalls=${calledToolsByTurn[turnIndex].orEmpty().take(MAX_DIAGNOSTIC_TOOL_NAMES).joinToString(",")}",
            "taskSnapshot=${taskState.snapshotStatus}",
            "taskCount=${taskState.taskCount}",
            "taskPersisted=${taskState.taskPersisted}",
            "taskIdentityMatches=${taskState.taskIdentityMatches}",
            "timeMatches=${taskState.timeMatches}",
            "revisionMatches=${taskState.revisionMatches}",
        ).joinToString(" ")
    }

    private suspend fun observeTaskState(
        service: ElymBotSessionService,
        sessionId: String,
        expectedTaskId: String?,
        expectedStart: LocalDateTime,
        expectedRevision: Long,
        zoneId: String,
    ): TaskStateDiagnostic = try {
        withTimeout(TASK_DIAGNOSTIC_TIMEOUT_MILLIS) {
            when (val result = service.scheduledTasksSnapshot(sessionId)) {
                is ScheduledTaskSnapshotResult.Visible -> {
                    val tasks = result.snapshot.tasks
                    val expectedContentTasks = tasks.filter {
                        it.title.contains("薄荷") && it.prompt.contains("浇水")
                    }
                    val matchingTask = expectedContentTasks.singleOrNull()
                    TaskStateDiagnostic(
                        snapshotStatus = "visible",
                        taskCount = tasks.size,
                        taskPersisted = matchingTask != null,
                        taskIdentityMatches = matchingTask != null &&
                            (expectedTaskId == null || matchingTask.id == expectedTaskId),
                        timeMatches = matchingTask?.let {
                            it.startLocalDateTime == expectedStart &&
                                it.timeZoneId == zoneId &&
                                it.repeatRule == ScheduledTaskRepeatRule.Once
                        } ?: false,
                        revisionMatches = matchingTask?.revision == expectedRevision,
                    )
                }

                is ScheduledTaskSnapshotResult.Rejected -> TaskStateDiagnostic(
                    snapshotStatus = "rejected",
                    taskCount = 0,
                    taskPersisted = false,
                    taskIdentityMatches = false,
                    timeMatches = false,
                    revisionMatches = false,
                )
            }
        }
    } catch (_: TimeoutCancellationException) {
        TaskStateDiagnostic.unavailable("timeout")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        TaskStateDiagnostic.unavailable("error_${failure.safeDiagnosticType()}")
    }

    private data class TaskStateDiagnostic(
        val snapshotStatus: String,
        val taskCount: Int,
        val taskPersisted: Boolean,
        val taskIdentityMatches: Boolean,
        val timeMatches: Boolean,
        val revisionMatches: Boolean,
    ) {
        companion object {
            fun unavailable(status: String) = TaskStateDiagnostic(
                snapshotStatus = status,
                taskCount = -1,
                taskPersisted = false,
                taskIdentityMatches = false,
                timeMatches = false,
                revisionMatches = false,
            )
        }
    }

    private fun requireVisibleTasks(result: ScheduledTaskSnapshotResult): List<com.elymbot.core.contract.ScheduledTask> =
        (result as? ScheduledTaskSnapshotResult.Visible)?.snapshot?.tasks
            ?: error("The signed scheduled-task plugin did not expose its real task state.")

    private class IsolatedPluginContext(base: Context, private val isolatedFiles: File) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getFilesDir(): File = isolatedFiles

        override fun getSharedPreferences(name: String, mode: Int) =
            super.getSharedPreferences("$name-${isolatedFiles.name}", mode)
    }

    private class RecordingScheduler : ScheduledTaskWakeScheduler {
        val scheduledAt = mutableListOf<java.time.Instant?>()

        override fun schedule(nextWakeAt: java.time.Instant?, mode: ScheduledTaskScheduleMode) {
            synchronized(scheduledAt) { scheduledAt += nextWakeAt }
        }
    }

    private companion object {
        const val MAX_LIVE_MODEL_REQUESTS = 16
        const val MAX_DIAGNOSTIC_TOOL_NAMES = 24
        const val TURN_TIMEOUT_MILLIS = 180_000L
        const val TASK_DIAGNOSTIC_TIMEOUT_MILLIS = 3_000L
    }
}

private fun Throwable.safeDiagnosticType(): String = when (this) {
    is ModelRequestException.Network -> "Network"
    is ModelRequestException.HttpStatus -> "HttpStatus($statusCode)"
    is ModelRequestException.ApiRejected -> "ApiRejected(${httpStatusCode ?: "unknown"})"
    is ModelRequestException.ContextLimit -> "ContextLimit(${httpStatusCode ?: "unknown"})"
    is ModelRequestException.TimedOut -> "TimedOut"
    is ModelRequestException.Protocol -> "Protocol"
    else -> javaClass.simpleName.take(64)
}
