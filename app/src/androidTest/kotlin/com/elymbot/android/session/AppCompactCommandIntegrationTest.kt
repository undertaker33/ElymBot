package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.R
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.SessionHistoryMessage
import com.elymbot.android.ui.ChatCommand
import com.elymbot.android.ui.UiIssue
import com.elymbot.android.ui.UiServiceException
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.context.ContextBudget
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.context.DefaultModelContextBudgetProvider
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentExecutionSnapshot
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.HistoryDirection
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.HistoryRole
import com.elymbot.core.contract.HistoryTurnRange
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class AppCompactCommandIntegrationTest {
    @Test
    fun appCompactCommitsStrictReductionAndHistoryReadRetainsOriginalTurns() = kotlinx.coroutines.runBlocking {
        val fixture = newFixture(
            context = ApplicationProvider.getApplicationContext<Context>(),
            completeTurns = 4,
        )
        try {
            val names = ChatCommand.entries.associateWith { it.defaultName }.toMutableMap()
            names[ChatCommand.Compact] = "shrink"
            fixture.service.saveCommandNames(names)

            withTimeout(15_000) { fixture.service.send("main", "/shrink", null) }

            val summaries = fixture.history.read("main", 100)
            assertEquals(1, summaries.size)
            val firstSummary = summaries.single()
            assertEquals(1, firstSummary.fromTurnInclusive)
            assertEquals(3, firstSummary.toTurnInclusive)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val committedPrefix = context.resources
                .getText(R.string.elym_command_compact_committed)
                .toString()
                .substringBefore("%")
            assertTrue(fixture.service.conversation("main").first().messages.any {
                it.localReceipt && it.text.startsWith(committedPrefix)
            })
            val page = fixture.history.read(
                HistoryReadRequest(
                    sessionId = "main",
                    upperBoundExclusive = 100,
                    turnRange = HistoryTurnRange(1, 1),
                    direction = HistoryDirection.OLDEST_TO_NEWEST,
                    pageSize = 10,
                    tokenBudget = 100_000,
                ),
            )
            assertEquals(
                "Original user fact for turn 1: " + "u".repeat(180),
                page.records.single { it.role == HistoryRole.USER }.text,
            )
            withTimeout(15_000) { fixture.service.send("main", "/shrink", null) }
            assertEquals(2, fixture.modelGateway.completionCount.get())
            assertEquals(listOf(firstSummary), fixture.history.read("main", 100))
            val conversation = fixture.service.conversation("main").first()
            assertFalse(conversation.compacting)
            assertFalse(conversation.canStopCompaction)
            assertTrue(conversation.messages.any {
                it.localReceipt && it.text.contains(
                    context.getString(R.string.elym_command_compact_no_reduction),
                )
            })
        } finally {
            fixture.close()
        }
    }

    @Test
    fun appCompactReturnsSuccessfulNoChangeWhenNoSafePrefixExists() = kotlinx.coroutines.runBlocking {
        val fixture = newFixture(
            context = ApplicationProvider.getApplicationContext<Context>(),
            completeTurns = 1,
        )
        try {
            withTimeout(15_000) { fixture.service.send("main", "/compact", null) }

            assertTrue(fixture.history.read("main", 100).isEmpty())
            assertEquals(0, fixture.modelGateway.completionCount.get())
            val receipt = fixture.service.conversation("main").first().messages
                .last { it.localReceipt }.text
            assertTrue(receipt.contains(ApplicationProvider.getApplicationContext<Context>()
                .getString(R.string.elym_command_compact_no_safe_prefix)))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun appCompactRejectsRunningTurnBeforeCallingSummaryModel() = kotlinx.coroutines.runBlocking {
        val runtime = BlockingAgentRuntime()
        val fixture = newFixture(
            context = ApplicationProvider.getApplicationContext<Context>(),
            completeTurns = 1,
            runtime = runtime,
        )
        try {
            fixture.service.send("main", "Keep this turn active", null)
            withTimeout(5_000) { runtime.started.await() }

            val failure = runCatching {
                withTimeout(5_000) { fixture.service.send("main", "/compact", null) }
            }.exceptionOrNull()
            assertTrue(failure is UiServiceException)
            assertEquals(UiIssue.Busy, (failure as UiServiceException).issue)
            assertEquals(0, fixture.modelGateway.completionCount.get())
            assertTrue(fixture.history.read("main", 100).isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun stopCancelsCompactionWithoutLockDeadlockAndStatusReportsCompacting() = kotlinx.coroutines.runBlocking {
        val started = CompletableDeferred<Unit>()
        val fixture = newFixture(
            context = ApplicationProvider.getApplicationContext<Context>(),
            completeTurns = 4,
            answer = {
                started.complete(Unit)
                awaitCancellation()
            },
        )
        try {
            val command = async { fixture.service.send("main", "/compact", null) }
            withTimeout(5_000) { started.await() }
            val during = withTimeout(5_000) {
                fixture.service.conversation("main").first { it.compacting }
            }
            assertTrue(during.canStopCompaction)

            val concurrentSendFailure = runCatching {
                withTimeout(5_000) { fixture.service.send("main", "New turn during compaction", null) }
            }.exceptionOrNull()
            assertTrue(concurrentSendFailure is UiServiceException)
            assertEquals(UiIssue.Busy, (concurrentSendFailure as UiServiceException).issue)
            val retryFailure = runCatching {
                withTimeout(5_000) { fixture.service.retry("main") }
            }.exceptionOrNull()
            assertTrue(retryFailure is UiServiceException)
            assertEquals(UiIssue.Busy, (retryFailure as UiServiceException).issue)

            withTimeout(5_000) { fixture.service.send("main", "/status", null) }
            val status = fixture.service.conversation("main").first { conversation ->
                conversation.messages.any {
                    it.localReceipt && it.text.contains(
                        ApplicationProvider.getApplicationContext<Context>()
                            .getString(R.string.elym_command_status_phase_compacting),
                    )
                }
            }
            assertTrue(status.compacting)

            withTimeout(5_000) { fixture.service.stop("main") }
            withTimeout(5_000) { command.await() }

            assertTrue(fixture.history.read("main", 100).isEmpty())
            assertFalse(fixture.service.conversation("main").first().compacting)
            assertTrue(fixture.service.conversation("main").first().messages.any {
                it.localReceipt && it.text.contains(
                    ApplicationProvider.getApplicationContext<Context>()
                        .getString(R.string.elym_command_compact_cancelled),
                )
            })
            assertEquals(1, fixture.modelGateway.completionCount.get())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun callerCancellationJoinsCompactionBeforeReturning() = kotlinx.coroutines.runBlocking {
        val started = CompletableDeferred<Unit>()
        val fixture = newFixture(
            context = ApplicationProvider.getApplicationContext<Context>(),
            completeTurns = 4,
            answer = {
                started.complete(Unit)
                awaitCancellation()
            },
        )
        try {
            val command = async { fixture.service.send("main", "/compact", null) }
            withTimeout(5_000) { started.await() }
            withTimeout(5_000) { fixture.service.conversation("main").first { it.compacting } }

            withTimeout(5_000) { command.cancelAndJoin() }

            assertTrue(command.isCancelled)
            assertTrue(fixture.history.read("main", 100).isEmpty())
            assertFalse(fixture.service.conversation("main").first().compacting)
        } finally {
            fixture.close()
        }
    }

    private suspend fun newFixture(
        context: Context,
        completeTurns: Int,
        runtime: AgentRuntime = UnusedAgentRuntime,
        answer: suspend (ModelRequest) -> ModelResponse = {
            ModelResponse("A shorter summary of prior facts.", ModelFinishReason.STOP)
        },
    ): Fixture {
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val historyDirectory = File(context.cacheDir, "app-compact-" + UUID.randomUUID())
        val history = JsonlSessionHistoryStore(historyDirectory)
        val repository = ElymBotDataRepository(context, database, historyStore = history)
        val modelGateway = FixtureModelGateway(answer)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val personaId = "compact-persona-" + UUID.randomUUID()
        val serviceId = "compact-service-" + UUID.randomUUID()

        database.personaDao().insert(
            PersonaEntity(
                id = personaId,
                name = "Compaction test persona",
                description = "",
                tagsValue = "",
                prompt = "Preserve important user facts.",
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
        for (turn in 1..completeTurns) {
            val userText = "Original user fact for turn $turn: " + "u".repeat(180)
            val assistantText = "Original assistant fact for turn $turn: " + "a".repeat(180)
            history.appendMessage(
                SessionHistoryMessage(
                    id = "u-$turn",
                    sessionId = "main",
                    turnSequence = turn.toLong(),
                    messageIndex = 0,
                    role = "USER",
                    category = "HISTORY",
                    text = userText,
                    createdAtEpochMillis = turn.toLong() * 1_000L,
                    status = "COMPLETED",
                ),
            )
            history.appendMessage(
                SessionHistoryMessage(
                    id = "a-$turn",
                    sessionId = "main",
                    turnSequence = turn.toLong(),
                    messageIndex = 1,
                    role = "ASSISTANT",
                    category = "HISTORY",
                    text = assistantText,
                    createdAtEpochMillis = turn.toLong() * 1_000L + 1L,
                    status = "COMPLETED",
                ),
            )
            history.appendTurnState("main", turn.toLong(), "COMPLETED")
        }
        repository.initialize()
        database.modelConfigurationDao().upsertService(
            ModelServiceEntity(
                id = serviceId,
                provider = "test",
                name = "Compaction test service",
                baseUrl = "https://compact.invalid/v1",
                modelId = "compact-model",
                catalogValue = "[]",
            ),
        )
        database.modelConfigurationDao().upsertAssignment(
            ModelAssignmentEntity("Text", serviceId, "compact-model"),
        )
        val compiler = ContextCompiler(
            history,
            history,
            modelGateway,
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)),
        )
        val service = ElymBotSessionService(
            context = context,
            repository = repository,
            connectionProvider = RoomModelServiceConnectionProvider(repository),
            modelGateway = modelGateway,
            agentRuntime = runtime,
            commandParser = DefaultSlashCommandParser(),
            scope = scope,
            contextCompiler = compiler,
        )
        return Fixture(service, history, modelGateway, scope, database, historyDirectory)
    }

    private class Fixture(
        val service: ElymBotSessionService,
        val history: JsonlSessionHistoryStore,
        val modelGateway: FixtureModelGateway,
        private val scope: CoroutineScope,
        private val database: ElymBotDatabase,
        private val historyDirectory: File,
    ) {
        suspend fun close() {
            runCatching { service.stop("main") }
            scope.cancel()
            database.close()
            historyDirectory.deleteRecursively()
        }
    }

    private class FixtureModelGateway(
        private val answer: suspend (ModelRequest) -> ModelResponse,
    ) : ModelGateway {
        val completionCount = AtomicInteger()

        override suspend fun listModels(serviceId: String): List<String> = emptyList()

        override suspend fun probe(model: ModelReference): ModelCapabilityReport = ModelCapabilityReport(
            model = model,
            availability = CapabilityStatus.UNKNOWN,
            vision = CapabilityStatus.UNKNOWN,
            structuredToolCalls = CapabilityStatus.UNKNOWN,
        )

        override suspend fun complete(request: ModelRequest): ModelResponse {
            completionCount.incrementAndGet()
            return answer(request)
        }
    }

    private object UnusedAgentRuntime : AgentRuntime {
        override fun run(request: AgentRequest): Flow<AgentEvent> = flow {
            error("This scenario does not start an Agent turn")
        }
    }

    private class BlockingAgentRuntime : AgentRuntime {
        val started = CompletableDeferred<Unit>()

        override fun run(request: AgentRequest): Flow<AgentEvent> = flow {
            emit(AgentEvent.Snapshot(AgentExecutionSnapshot(request.executionKey, AgentExecutionPhase.RUNNING)))
            started.complete(Unit)
            awaitCancellation()
        }
    }
}
