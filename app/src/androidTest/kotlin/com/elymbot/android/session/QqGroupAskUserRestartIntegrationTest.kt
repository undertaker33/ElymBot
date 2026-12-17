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
import com.elymbot.android.ui.ModelRole
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.AgentContinuationSuspension
import com.elymbot.core.contract.AskUserReplyDeliveryLookup
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.QqPlatformSettingsHandle
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.ToolInstallationIdentity
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QqGroupAskUserRestartIntegrationTest {
    @Test
    fun restoredGroupQuestionAcceptsOnlyItsInitiatorAndStopRejectsLateAnswer() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        val root = File(context.cacheDir, "qq-ask-restart-${UUID.randomUUID()}")
        val firstJob = SupervisorJob()
        val secondJob = SupervisorJob()
        val identity = ToolInstallationIdentity("qq", "installation")
        val baseHandle = PlatformMessageNotificationProducerTest.FakeQqPlatformHandle(
            QqPlatformSettings(whitelistEnabled = false, publicGroupHistoryGroupIds = setOf("100")),
        )
        val sendEntered = CompletableDeferred<PlatformOutboundMessage>()
        val confirmSend = CompletableDeferred<Unit>()
        val sendCount = AtomicInteger()
        val handle = object : PlatformPluginHandle by baseHandle, QqPlatformSettingsHandle by baseHandle {
        override val toolDeclarations get() = emptyList<com.elymbot.core.contract.PluginToolDeclaration>()
            override val toolSources = baseHandle.toolSources
            override fun close() = baseHandle.close()
            override suspend fun send(request: PlatformOutboundMessage): PlatformDeliveryResult {
                sendCount.incrementAndGet()
                sendEntered.complete(request)
                confirmSend.await()
                return PlatformDeliveryResult.Delivered("test-receipt")
            }
        }
        val access = PlatformMessageNotificationProducerTest.FakePlatformInboundRuntimeAccess(identity, handle)
        val history = JsonlSessionHistoryStore(root)
        fun createService(
            repository: ElymBotDataRepository,
            gateway: ModelGateway,
            scope: CoroutineScope,
        ): ElymBotSessionService {
            val runtime = ReActAgentRuntime(
                gateway, ContextCompiler(history, history, gateway), history,
                continuationStore = repository.continuationStore,
            )
            return ElymBotSessionService(
                context = context, repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = gateway, agentRuntime = runtime, commandParser = DefaultSlashCommandParser(),
                scope = scope, platformInboundRuntimeAccess = access,
                replyTargetSnapshotProvider = AppReplyTargetSnapshotProvider(db, platformAccess = access),
            )
        }
        fun envelope(actor: String, id: String, text: String) = PlatformInboundEnvelope(
            message = AgentMessage(
                messageId = id,
                origin = MessageRoute("qq", "group:100:member:$actor", "bot-account", actor),
                target = MessageRoute("qq", "group:100", "bot-account", actor),
                segments = listOf(AgentMessageSegment.Text(text)),
            ),
            processing = PlatformInboundProcessing.TRIGGER_AGENT,
            historyVisibility = PlatformHistoryVisibility.GROUP_MEMBER,
        )
        try {
            db.personaDao().insert(
                PersonaEntity(
                    id = "persona", name = "Test", description = "", tagsValue = "", prompt = "",
                    favorite = false, coverPath = null, atlasTile = 0, coverX = 0f, coverY = 0f,
                    avatarX = 0f, avatarY = 0f, sortOrder = 0,
                ),
            )
            val repository = ElymBotDataRepository(context, db, historyStore = history)
            repository.initialize()
            db.modelConfigurationDao().upsertService(
                ModelServiceEntity("model-service", "test", "Test", "https://example.invalid/v1", "model", "[]"),
            )
            db.modelConfigurationDao().upsertAssignment(ModelAssignmentEntity(ModelRole.Text.name, "model-service", "model"))
            val initial = createService(
                repository, QuestionGateway(askFirst = true), CoroutineScope(firstJob + Dispatchers.IO),
            )
            val initialSink = initial.HostPlatformInboundSink(identity, "qq", handle.state)
            assertEquals(PlatformInboundResult.Accepted, initialSink.accept(envelope("1", "original", "A-question")))
            val routes = db.platformRouteDao()
            val original = requireNotNull(routes.getInbound("qq", "qq", "bot-account", "group:100:member:1", "original"))
            val session = original.sessionId
            suspend fun <T> stage(name: String, service: ElymBotSessionService, block: suspend () -> T): T = try {
                withTimeout(15_000) { block() }
            } catch (timeout: TimeoutCancellationException) {
                val turn = db.turnDao().latest(session)
                val slot = repository.continuationStore.summary(session)
                val submission = turn?.let {
                    db.replySubmissionDao().firstSubmissionForAttempt(session, it.sequence, it.executionId, it.attemptId)
                }
                val delivery = submission?.let { db.replyDeliveryDao().forMessage(it.messageId).firstOrNull() }
                val phase = service.executionSnapshots.first()[session]?.phase
                throw AssertionError(
                    "stage=$name turn=${turn?.status} failure=${turn?.failureKind} " +
                        "inbound=${routes.inboundById(original.id)?.status} phase=$phase " +
                        "suspension=${slot?.suspension} delivery=${delivery?.status}",
                    timeout,
                )
            }
            // Hold the fake platform response until the durable send has been claimed.
            val outbound = stage("platform-send", initial) { sendEntered.await() }
            assertEquals("group:100", outbound.target.conversationId)
            assertFalse(initial.executionSnapshots.first()[session]?.phase == AgentExecutionPhase.WAITING_FOR_ANSWER)
            stage("pending-checkpoint", initial) {
                while (repository.continuationStore.summary(session)?.suspension !=
                    AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING
                ) delay(20)
            }
            val pending = requireNotNull(repository.continuationStore.summary(session)).executionKey
            val pendingSubmission = requireNotNull(db.replySubmissionDao().firstSubmissionForAttempt(
                session, pending.turnSequence, pending.executionId, pending.attemptId,
            ))
            assertFalse((initial.replySubmitter as AskUserReplyDeliveryLookup).isReplyDelivered(pending, pendingSubmission.messageId))
            confirmSend.complete(Unit)
            stage("initial-waiting", initial) {
                initial.executionSnapshots.first { it[session]?.phase == AgentExecutionPhase.WAITING_FOR_ANSWER }
            }
            val slot = requireNotNull(repository.continuationStore.summary(session))
            val key = slot.executionKey
            val submission = requireNotNull(db.replySubmissionDao().firstSubmissionForAttempt(
                session, key.turnSequence, key.executionId, key.attemptId,
            ))
            val delivery = db.replyDeliveryDao().forMessage(submission.messageId).single()
            assertEquals("PLATFORM", delivery.targetKind)
            assertEquals("1", delivery.actorId)
            assertEquals("DELIVERED", delivery.status)
            assertEquals(AgentContinuationSuspension.WAITING_FOR_ANSWER, slot.suspension)
            firstJob.cancelAndJoin()

            val restoredRepository = ElymBotDataRepository(context, db, historyStore = history)
            val restoredGateway = QuestionGateway(askFirst = false)
            val restored = createService(
                restoredRepository, restoredGateway, CoroutineScope(secondJob + Dispatchers.IO),
            )
            val sink = restored.HostPlatformInboundSink(identity, "qq", handle.state)
            stage("restored-waiting", restored) {
                restored.executionSnapshots.first { it[session]?.phase == AgentExecutionPhase.WAITING_FOR_ANSWER }
            }
            assertEquals(key, restoredRepository.continuationStore.summary(session)?.executionKey)
            assertFalse(restoredGateway.request.isCompleted)
            assertEquals(1, sendCount.get())
            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("2", "other", "B-answer")))
            val other = requireNotNull(routes.getInbound("qq", "qq", "bot-account", "group:100:member:2", "other"))
            assertEquals("QUEUED", routes.inboundById(other.id)?.status)
            assertEquals(null, db.turnDao().latest(other.sessionId))
            assertTrue(db.sessionControlIntentDao().forSession(session).none { it.action == "ANSWER" })
            assertFalse(restoredGateway.request.isCompleted)

            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("1", "answer", "A-answer")))
            val request = stage("original-answer-resumed", restored) { restoredGateway.request.await() }
            val texts = request.messages.flatMap { it.content.filterIsInstance<ModelContentPart.Text>().map { part -> part.value } }
            assertTrue(texts.any { it.contains("A-answer") })
            assertFalse(texts.any { it.contains("B-answer") })
            val answer = db.sessionControlIntentDao().forSession(session).single { it.action == "ANSWER" }
            assertEquals(key.executionId, answer.executionId)
            assertEquals(key.attemptId, answer.attemptId)
            assertEquals("1", answer.principalActorId)
            assertEquals("QUEUED", routes.inboundById(other.id)?.status)
            restored.stop(session)
            stage("next-member-started", restored) {
                while (db.turnDao().latest(other.sessionId) == null) delay(20)
            }
            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("1", "late", "Late answer")))
            assertEquals("STOPPED", db.turnDao().get(session, key.turnSequence)?.status)
            assertEquals(1, db.sessionControlIntentDao().forSession(session).count {
                it.action == "ANSWER" && it.executionId == key.executionId && it.attemptId == key.attemptId
            })
            assertEquals(1, history.messages(session).count { it.id == submission.messageId })
            restored.stop(other.sessionId)
        } finally {
            firstJob.cancelAndJoin()
            secondJob.cancelAndJoin()
            db.close()
            root.deleteRecursively()
        }
    }

    private class QuestionGateway(private val askFirst: Boolean) : ModelGateway {
        val request = CompletableDeferred<ModelRequest>()

        override suspend fun listModels(serviceId: String): List<String> = emptyList()

        override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
            model = model, availability = CapabilityStatus.SUPPORTED,
            vision = CapabilityStatus.UNSUPPORTED, structuredToolCalls = CapabilityStatus.SUPPORTED,
        )

        override suspend fun complete(request: ModelRequest): ModelResponse {
            if (askFirst) {
                return ModelResponse(
                    "", ModelFinishReason.TOOL_CALLS,
                    listOf(ModelToolCall("ask", "AskUserQuestion", """{"question":"Choose a format.","options":["Short","Detailed"]}""")),
                )
            }
            this.request.complete(request)
            awaitCancellation()
        }
    }
}
