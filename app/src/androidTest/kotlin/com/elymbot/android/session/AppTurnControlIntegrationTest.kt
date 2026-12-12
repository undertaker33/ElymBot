package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.SESSION_CONTROL_ACTION_PAUSE
import com.elymbot.android.data.SESSION_CONTROL_ACTION_RESUME
import com.elymbot.android.data.SESSION_CONTROL_ACTION_STEER
import com.elymbot.android.data.SESSION_CONTROL_STATUS_OBSERVED
import com.elymbot.android.data.SESSION_CONTROL_STATUS_PROJECTED
import com.elymbot.android.ui.ModelRole as UiModelRole
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ModelToolCall
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppTurnControlIntegrationTest {
    @Test
    fun appPauseResumeAndSteerStayOnOneTurnAndProjectSteerOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val historyDirectory = File(context.cacheDir, "app-turn-controls-${UUID.randomUUID()}")
        val historyStore = JsonlSessionHistoryStore(historyDirectory)
        val repository = ElymBotDataRepository(context, database, historyStore = historyStore)
        val modelGateway = PausingTurnControlModelGateway()
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var service: ElymBotSessionService? = null

        try {
            database.personaDao().insert(
                PersonaEntity(
                    id = "turn-controls-persona-${UUID.randomUUID()}",
                    name = "Turn controls test persona",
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
            val serviceId = "turn-controls-model-service-${UUID.randomUUID()}"
            database.modelConfigurationDao().upsertService(
                ModelServiceEntity(
                    id = serviceId,
                    provider = "test",
                    name = "Turn controls test model",
                    baseUrl = "https://turn-controls.invalid/v1",
                    modelId = "turn-controls-model",
                    catalogValue = "[]",
                ),
            )
            database.modelConfigurationDao().upsertAssignment(
                ModelAssignmentEntity(UiModelRole.Text.name, serviceId, "turn-controls-model"),
            )

            val runtime = ReActAgentRuntime(
                modelGateway = modelGateway,
                contextCompiler = ContextCompiler(historyStore, historyStore, modelGateway),
                historyReader = historyStore,
            )
            val sessionService = ElymBotSessionService(
                context = context,
                repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = modelGateway,
                agentRuntime = runtime,
                commandParser = DefaultSlashCommandParser(),
                scope = serviceScope,
            )
            service = sessionService
            val sessionId = requireNotNull(database.conversationDao().getMain()).id

            sessionService.send(sessionId, "Original App turn input", null)
            withTimeout(10_000) { modelGateway.firstRequest.await() }
            withTimeout(10_000) { sessionService.conversation(sessionId).first { it.canPauseTurn } }

            sessionService.pauseTurn(sessionId)
            val paused = withTimeout(10_000) {
                sessionService.conversation(sessionId).first { it.canResumeTurn }
            }
            assertFalse(paused.canPauseTurn)
            assertEquals(1, database.turnDao().observeForSession(sessionId).first().size)
            assertEquals(
                SESSION_CONTROL_STATUS_OBSERVED,
                database.sessionControlIntentDao().forSession(sessionId).single { it.action == SESSION_CONTROL_ACTION_PAUSE }.status,
            )

            sessionService.resumeTurn(sessionId)
            withTimeout(10_000) { modelGateway.secondRequest.await() }
            withTimeout(10_000) { sessionService.conversation(sessionId).first { it.canPauseTurn } }
            val resumeIntent = database.sessionControlIntentDao().forSession(sessionId)
                .single { it.action == SESSION_CONTROL_ACTION_RESUME }
            assertEquals(SESSION_CONTROL_STATUS_OBSERVED, resumeIntent.status)

            sessionService.pauseTurn(sessionId)
            withTimeout(10_000) { sessionService.conversation(sessionId).first { it.canResumeTurn } }
            sessionService.steerTurn(sessionId, "Change direction for this same turn")

            val requests = withTimeout(10_000) { modelGateway.steeredRequest.await() }
            assertTrue(
                requests.messages.any { message ->
                    message.content.any { part ->
                        part is ModelContentPart.Text && part.value.contains("Change direction for this same turn")
                    }
                },
            )

            val steerIntent = database.sessionControlIntentDao().forSession(sessionId)
                .single { it.action == SESSION_CONTROL_ACTION_STEER }
            assertEquals(SESSION_CONTROL_STATUS_PROJECTED, steerIntent.status)
            assertEquals(1, historyStore.messages(sessionId).count { it.id == steerIntent.controlId })
            val steeringHistory = historyStore.message(sessionId, steerIntent.controlId)
            assertEquals("USER", steeringHistory?.role)
            assertEquals("Change direction for this same turn", steeringHistory?.text)
            assertEquals(1L, steeringHistory?.turnSequence)
            val originalInput = historyStore.messages(sessionId).single {
                it.role == "USER" && it.text == "Original App turn input"
            }
            assertEquals(originalInput.turnSequence, steeringHistory?.turnSequence)
            assertTrue(requireNotNull(steeringHistory).messageIndex > originalInput.messageIndex)
            val originalTurn = requireNotNull(database.turnDao().latest(sessionId))
            assertTrue(
                database.sessionControlIntentDao().forSession(sessionId).all {
                    it.executionId == originalTurn.executionId &&
                        it.attemptId == originalTurn.attemptId &&
                        it.turnSequence == originalTurn.sequence
                },
            )
            val reservedPosition = database.messageDao().get(steerIntent.controlId)
            assertEquals("ANCHOR", reservedPosition?.role)
            assertEquals("POSITION_ANCHOR", reservedPosition?.category)
            assertEquals("", reservedPosition?.text)

            withTimeout(15_000) {
                while (database.turnDao().latest(sessionId)?.status == "RUNNING") delay(20)
            }
            assertEquals("COMPLETED", database.turnDao().latest(sessionId)?.status)
            assertEquals(1, database.turnDao().observeForSession(sessionId).first().size)
            assertEquals(1, historyStore.messages(sessionId).count { it.text == "Change direction for this same turn" })
        } finally {
            service?.let { runCatching { it.stop("main") } }
            serviceScope.cancel()
            database.close()
            historyDirectory.deleteRecursively()
        }
    }

    private class PausingTurnControlModelGateway : ModelGateway {
        val firstRequest = CompletableDeferred<ModelRequest>()
        val secondRequest = CompletableDeferred<ModelRequest>()
        val steeredRequest = CompletableDeferred<ModelRequest>()
        private val completionCount = AtomicInteger()

        override suspend fun listModels(serviceId: String): List<String> = emptyList()

        override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
            model = model,
            availability = CapabilityStatus.SUPPORTED,
            vision = CapabilityStatus.UNSUPPORTED,
            structuredToolCalls = CapabilityStatus.SUPPORTED,
        )

        override suspend fun complete(request: ModelRequest): ModelResponse = when (completionCount.incrementAndGet()) {
            1 -> {
                firstRequest.complete(request)
                awaitCancellation()
            }

            2 -> {
                secondRequest.complete(request)
                awaitCancellation()
            }

            3 -> {
                steeredRequest.complete(request)
                ModelResponse(
                    text = "",
                    finishReason = ModelFinishReason.TOOL_CALLS,
                    toolCalls = listOf(
                        ModelToolCall(
                            callId = "turn-control-reply",
                            name = "reply",
                            argumentsJson = """{"messages":[{"text":"Turn control completed."}]}""",
                        ),
                    ),
                )
            }

            else -> ModelResponse(text = "", finishReason = ModelFinishReason.STOP)
        }
    }
}
