package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.R
import com.elymbot.android.data.CredentialVault
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.ui.ChatCommand
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.context.ContextInspectionAvailability
import com.elymbot.core.context.ContextInspectionResult
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentExecutionSnapshot
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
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
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class AppStatusCommandIntegrationTest {
    @Test
    fun statusCommandUsesAppHostSnapshotAndDoesNotCallModelOrWriteHistory() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val historyDirectory = File(context.cacheDir, "app-status-${UUID.randomUUID()}")
        val historyStore = JsonlSessionHistoryStore(historyDirectory)
        val credentialKeyAlias = "app-status-test-${UUID.randomUUID()}"
        val credentialMarker = "synthetic-status-credential-${UUID.randomUUID()}"
        val repository = ElymBotDataRepository(
            context,
            database,
            credentials = CredentialVault(database.credentialDao(), credentialKeyAlias),
            historyStore = historyStore,
        )
        val modelGateway = NoCallModelGateway()
        val runtime = ControlledStatusRuntime()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val personaId = "status-persona-${UUID.randomUUID()}"
        val modelServiceId = "status-service-${UUID.randomUUID()}"
        var service: ElymBotSessionService? = null

        try {
            database.personaDao().insert(
                PersonaEntity(
                    id = personaId,
                    name = "Status test persona",
                    description = "",
                    tagsValue = "",
                    prompt = "Status test prompt",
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
            database.modelConfigurationDao().upsertService(
                ModelServiceEntity(
                    id = modelServiceId,
                    provider = "test",
                    name = "Status test model service",
                    baseUrl = "https://status.invalid/v1",
                    modelId = "status-model",
                    catalogValue = "[]",
                ),
            )
            database.modelConfigurationDao().upsertAssignment(
                ModelAssignmentEntity("Text", modelServiceId, "status-model"),
            )
            repository.credentials.store(modelServiceId, credentialMarker)
            assertTrue(database.credentialDao().get(modelServiceId) != null)

            val contextCompiler = ContextCompiler(historyStore, historyStore, modelGateway)
            val sessionService = ElymBotSessionService(
                context = context,
                repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = modelGateway,
                agentRuntime = runtime,
                commandParser = DefaultSlashCommandParser(),
                scope = scope,
                contextCompiler = contextCompiler,
            )
            service = sessionService

            sessionService.send("main", "/status", null)
            val idleMessage = sessionService.conversation("main").first().messages.last { it.localReceipt }
            val idleReceipt = requireNotNull(idleMessage.statusReceipt)
            val idleStatus = idleMessage.text
            assertEquals(idleStatus, idleReceipt.text)
            assertEquals(context.getString(R.string.elym_command_status_phase_idle), idleReceipt.phase)
            assertEquals("Status test persona", idleReceipt.persona)
            assertTrue(idleReceipt.estimatedInputTokens != null)
            assertTrue(idleReceipt.effectiveInputWindowTokens != null)
            assertTrue(idleStatus.contains(context.getString(R.string.elym_command_status_phase_idle)))
            assertFalse(idleStatus.contains(credentialMarker))
            assertTrue(idleStatus.contains("Status test model service · status-model"))
            assertTrue(idleStatus.contains("Status test persona"))
            assertTrue(idleStatus.contains(context.getString(R.string.elym_command_status_context_source_local)))
            assertTrue(idleStatus.contains(context.getString(R.string.elym_command_status_checkpoint, 1)))

            val platformProjection = withTimeout(5_000) {
                sessionService.platformConnections("main").first { it.authorized }
            }
            assertTrue(platformProjection.connections.any { it.pluginId == "qq" })
            assertFalse(platformProjection.toString().contains(credentialMarker))

            assertEquals(null, database.turnDao().latest("main"))
            assertTrue(historyStore.observeMessages("main").first().isEmpty())
            assertEquals(0, runtime.runCount.get())

            val renamedCommands = ChatCommand.entries.associateWith { it.defaultName }.toMutableMap()
            renamedCommands[ChatCommand.Status] = "state"
            sessionService.saveCommandNames(renamedCommands)

            sessionService.send("main", "Hold this turn", null)
            val request = withTimeout(5_000) { runtime.started.await() }
            awaitPhase(sessionService, AgentExecutionPhase.RUNNING)

            val historyBeforeRunningStatus = historyStore.observeMessages("main").first().map { it.id to it.text }
            sessionService.send("main", "/state", null)
            val runningMessage = sessionService.conversation("main").first().messages.last { it.localReceipt }
            val runningReceipt = requireNotNull(runningMessage.statusReceipt)
            val runningStatus = runningMessage.text
            assertEquals(runningStatus, runningReceipt.text)
            assertEquals(context.getString(R.string.elym_command_status_phase_running), runningReceipt.phase)
            assertEquals("Status test model service · status-model", runningReceipt.model)
            assertTrue(runningStatus.contains(context.getString(R.string.elym_command_status_phase_running)))
            assertFalse(runningStatus.contains(credentialMarker))
            assertTrue(runningStatus.contains("Status test model service · status-model"))
            assertTrue(runningStatus.contains(context.getString(R.string.elym_command_status_context_source_local)))
            assertTrue(runningStatus.contains("208000"))
            assertTrue(runningStatus.contains("96000"))
            assertEquals(historyBeforeRunningStatus, historyStore.observeMessages("main").first().map { it.id to it.text })

            runtime.emitPhase(request, AgentExecutionPhase.PAUSED)
            awaitPhase(sessionService, AgentExecutionPhase.PAUSED)
            sessionService.send("main", "/state", null)
            val pausedMessage = sessionService.conversation("main").first().messages.last { it.localReceipt }
            val pausedStatus = pausedMessage.text
            assertEquals(context.getString(R.string.elym_command_status_phase_paused), requireNotNull(pausedMessage.statusReceipt).phase)
            assertTrue(pausedStatus.contains(context.getString(R.string.elym_command_status_phase_paused)))
            assertFalse(pausedStatus.contains(credentialMarker))

            runtime.emitPhase(request, AgentExecutionPhase.WAITING_FOR_ANSWER)
            awaitPhase(sessionService, AgentExecutionPhase.WAITING_FOR_ANSWER)
            sessionService.send("main", "/state", null)
            val waitingMessage = sessionService.conversation("main").first().messages.last { it.localReceipt }
            val waitingStatus = waitingMessage.text
            assertEquals(context.getString(R.string.elym_command_status_phase_waiting), requireNotNull(waitingMessage.statusReceipt).phase)
            assertTrue(waitingStatus.contains(context.getString(R.string.elym_command_status_phase_waiting)))
            assertFalse(waitingStatus.contains(credentialMarker))

            assertEquals(1, runtime.runCount.get())
            assertEquals(0, modelGateway.completionCount.get())
            assertFalse(historyStore.observeMessages("main").first().any { it.text.contains("/state") })
        } finally {
            service?.let {
                runCatching { it.stop("main") }
            }
            runtime.close()
            scope.cancel()
            try {
                repository.credentials.delete(modelServiceId)
            } finally {
                try {
                    KeyStore.getInstance("AndroidKeyStore").apply {
                        load(null)
                        deleteEntry(credentialKeyAlias)
                    }
                } finally {
                    database.close()
                    historyDirectory.deleteRecursively()
                }
            }
        }
    }

    @Test
    fun statusReceiptOmitsTokenCountsWhenInspectionIsUnavailable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = AndroidStatusCommandTextProvider(context)
        val receipt = provider.render(
            AppStatusReport(
                phase = AppStatusPhase.IDLE,
                modelName = null,
                personaName = null,
                contextInspection = ContextInspectionResult(
                    availability = ContextInspectionAvailability.UNAVAILABLE,
                    estimatedInputTokens = 123,
                    effectiveInputWindowTokens = 456,
                ),
                currentCheckpointNumber = null,
            ),
        )
        assertEquals(null, receipt.estimatedInputTokens)
        assertEquals(null, receipt.effectiveInputWindowTokens)
        assertTrue(receipt.text.contains(receipt.contextUsage))
    }

    private suspend fun awaitPhase(service: ElymBotSessionService, phase: AgentExecutionPhase) {
        withTimeout(5_000) {
            service.executionSnapshots.first { snapshots -> snapshots["main"]?.phase == phase }
        }
    }

    private class ControlledStatusRuntime : AgentRuntime {
        val started = CompletableDeferred<AgentRequest>()
        val runCount = AtomicInteger()
        private val events = Channel<AgentEvent>(Channel.UNLIMITED)

        override fun run(request: AgentRequest): Flow<AgentEvent> = flow {
            runCount.incrementAndGet()
            started.complete(request)
            emit(AgentEvent.Snapshot(AgentExecutionSnapshot(request.executionKey, AgentExecutionPhase.RUNNING)))
            for (event in events) {
                emit(event)
                if (event is AgentEvent.Finished) break
            }
        }

        suspend fun emitPhase(request: AgentRequest, phase: AgentExecutionPhase) {
            events.send(AgentEvent.Snapshot(AgentExecutionSnapshot(request.executionKey, phase)))
        }

        fun close() {
            events.close()
        }
    }

    private class NoCallModelGateway : ModelGateway {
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
            error("Status inspection must not call the model")
        }
    }
}
