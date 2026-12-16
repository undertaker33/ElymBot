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
import com.elymbot.android.data.SessionToolTraceStep
import com.elymbot.android.ui.ChatToolTraceState
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentExecutionSnapshot
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentToolReceipt
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ToolResultStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ToolTraceHostIntegrationTest {
    @Test
    fun hostProjectsEventsAndSuspendedTurn() = runBlocking {
        withFixture { fixture ->
            val session = fixture.service.newSession(fixture.personaId)
            fixture.service.send(session, "test", null)
            val request = withTimeout(10_000) { fixture.runtime.started.await() }
            fixture.runtime.events.send(AgentEvent.ToolProgress(
                request.executionId, request.attemptId, true, "call", "ReadFile", 0, 0,
                progressText = "password=synthetic-secret",
            ))
            val running = withTimeout(10_000) {
                fixture.service.conversation(session).first {
                    it.messages.any { message -> message.toolTrace?.state == ChatToolTraceState.Running }
                }
            }
            assertTrue(running.messages.none { it.toolTrace.toString().contains("synthetic-secret") })
            fixture.runtime.events.send(AgentEvent.ToolProgress(
                request.executionId, request.attemptId, false, "call", "ReadFile", 0, 0,
                receipt = AgentToolReceipt(ToolResultStatus.SUCCESS),
            ))
            fixture.runtime.events.send(AgentEvent.Snapshot(
                AgentExecutionSnapshot(request.executionKey, AgentExecutionPhase.PAUSED),
            ))
            val paused = withTimeout(10_000) {
                fixture.service.conversation(session).first {
                    it.messages.any { message -> message.toolTrace?.state == ChatToolTraceState.Paused }
                }
            }
            assertEquals(ChatToolTraceState.Succeeded, paused.messages.first { it.toolTrace != null }.toolTrace!!.steps.single().state)
            assertEquals("Succeeded", fixture.history.toolTraces(session).single().state)
            fixture.runtime.events.send(AgentEvent.Snapshot(
                AgentExecutionSnapshot(request.executionKey, AgentExecutionPhase.RUNNING),
            ))
            withTimeout(10_000) {
                fixture.service.conversation(session).first {
                    it.messages.any { message -> message.toolTrace?.state == ChatToolTraceState.Succeeded }
                }
            }
        }
    }

    @Test
    fun traceOnlyHistoryHasBoundedTailAndPreviewRequiresRetainedSessionReference() = runBlocking {
        withFixture { fixture ->
            val session = fixture.service.newSession(fixture.personaId)
            val other = fixture.service.newSession(fixture.personaId)
            val reference = fixture.repository.toolResultFileStore.persist(session, 1, "safe preview")
            try {
                for (turn in 1L..52L) {
                    fixture.history.appendToolTrace(SessionToolTraceStep(
                        sessionId = session, turnSequence = turn, id = "trace-$turn",
                        executionId = "execution-$turn", attemptId = "attempt", stepOrdinal = 0,
                        callOrdinal = 0, toolName = "ReadFile", state = "Succeeded", createdAt = turn,
                        artifactRefId = reference.ref.takeIf { turn == 1L },
                    ))
                }
                val messages = withTimeout(10_000) {
                    fixture.service.conversation(session).first { it.messages.count { message -> message.toolTrace != null } == 50 }.messages
                }
                assertEquals(50, messages.count { it.toolTrace != null })
                assertNull(fixture.service.readToolArtifactPreview(other, reference.ref))
                assertEquals("safe preview", fixture.service.readToolArtifactPreview(session, reference.ref))
                fixture.history.truncateAfter(session, 0)
                assertNull(fixture.service.readToolArtifactPreview(session, reference.ref))
            } finally {
                fixture.repository.toolResultFileStore.reclaimAfterRestore(session, 0, emptySet())
            }
        }
    }

    private class Runtime : AgentRuntime {
        val started = CompletableDeferred<AgentRequest>()
        val events = Channel<AgentEvent>(Channel.UNLIMITED)
        override fun run(request: AgentRequest): Flow<AgentEvent> = flow {
            started.complete(request)
            emit(AgentEvent.Snapshot(AgentExecutionSnapshot(request.executionKey, AgentExecutionPhase.RUNNING)))
            for (event in events) emit(event)
        }
    }

    private class Gateway : ModelGateway {
        override suspend fun listModels(serviceId: String): List<String> = emptyList()
        override suspend fun probe(model: ModelReference): ModelCapabilityReport = error("Unexpected probe")
        override suspend fun complete(request: ModelRequest): ModelResponse = error("Unexpected model call")
    }

    private class Fixture(
        val service: ElymBotSessionService,
        val repository: ElymBotDataRepository,
        val history: JsonlSessionHistoryStore,
        val runtime: Runtime,
        val personaId: String,
    )

    private suspend fun withFixture(block: suspend (Fixture) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).allowMainThreadQueries().build()
        val root = File(context.cacheDir, "tool-trace-test-${UUID.randomUUID()}")
        val history = JsonlSessionHistoryStore(root)
        val repository = ElymBotDataRepository(context, database, historyStore = history)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val runtime = Runtime()
        val personaId = "trace-persona-${UUID.randomUUID()}"
        try {
            database.personaDao().insert(PersonaEntity(
                id = personaId, name = "Trace test", description = "", tagsValue = "", prompt = "",
                favorite = false, coverPath = null, atlasTile = 0, coverX = 0.5f, coverY = 0.5f,
                avatarX = 0.5f, avatarY = 0.5f, sortOrder = 0,
            ))
            repository.initialize()
            val serviceId = "trace-service-${UUID.randomUUID()}"
            database.modelConfigurationDao().upsertService(ModelServiceEntity(
                id = serviceId, provider = "test", name = "Trace test",
                baseUrl = "https://trace.invalid/v1", modelId = "test", catalogValue = "[]",
            ))
            database.modelConfigurationDao().upsertAssignment(ModelAssignmentEntity("Text", serviceId, "test"))
            val service = ElymBotSessionService(
                context = context, repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = Gateway(), agentRuntime = runtime, commandParser = DefaultSlashCommandParser(), scope = scope,
            )
            block(Fixture(service, repository, history, runtime, personaId))
        } finally {
            scope.cancel()
            scope.coroutineContext[Job]?.join()
            database.close()
            root.deleteRecursively()
        }
    }
}
