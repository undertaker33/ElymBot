package com.elymbot.android.session

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.CheckpointEntity
import com.elymbot.android.data.AgentMessageJson
import com.elymbot.android.data.ConversationEntity
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.PendingPlatformDelivery
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.android.data.PlatformConversationBindingEntity
import com.elymbot.android.data.platformConversationScopeId
import com.elymbot.android.data.PlatformTurnRouteEntity
import com.elymbot.android.data.ReplyDeliveryTargetKind
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.TurnEntity
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformCapabilities
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformSceneCapability
import com.elymbot.core.contract.PlatformSegmentType
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsHandle
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ToolInstallationIdentity
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.util.UUID
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OutboundRestartConsistencyTest {
    @Test
    fun sendPersistsClaimBeforeExternalCallAndRestartNeverResendsUnknown() = runBlocking {
        withFixture { fixture ->
            val enteredSend = CompletableDeferred<Unit>()
            var sends = 0
            val base = PlatformMessageNotificationProducerTest.FakeQqPlatformHandle(
                QqPlatformSettings(whitelistEnabled = true, allowedPrivateUserIds = setOf("owner")),
            )
            val handle = object : PlatformPluginHandle by base, QqPlatformSettingsHandle by base {
                override val capabilities = fixtureCapabilities()
                override val toolDeclarations get() = emptyList<com.elymbot.core.contract.PluginToolDeclaration>()
                override val toolSources = base.toolSources
                override fun close() = base.close()
                override suspend fun send(request: PlatformOutboundMessage): PlatformDeliveryResult {
                    sends++
                    assertEquals("SENDING", fixture.database.replyDeliveryDao().get(fixture.pending.delivery.id)?.status)
                    enteredSend.complete(Unit)
                    awaitCancellation()
                }
            }
            coroutineScope {
                val sending = async(Dispatchers.IO) { dispatch(fixture.service(fixture.database, handle), fixture.pending) }
                try {
                    withTimeout(10_000) { enteredSend.await() }
                    // Keep the original connection alive until the suspended send is cancelled.
                    val reopened = Room.databaseBuilder(fixture.context, ElymBotDatabase::class.java, fixture.name).build()
                    try {
                        val repository = ElymBotDataRepository(fixture.context, reopened, historyStore = fixture.history)
                        repository.initialize()
                        val dao = reopened.replyDeliveryDao()
                        assertEquals("UNKNOWN", dao.get(fixture.pending.delivery.id)?.status)
                        assertTrue(dao.pendingPlatformSnapshot().isEmpty())
                        assertEquals(0, dao.retryConfirmedFailure(
                            fixture.pending.delivery.messageId, fixture.pending.delivery.id, null,
                            fixture.pending.delivery.targetMessageJson, fixture.pending.delivery.targetMessageJson, 1,
                        ))
                        dispatch(fixture.service(reopened, handle), fixture.pending)
                        assertEquals(1, sends)
                        assertFalse(fixture.history.messages("session").any { it.id == fixture.pending.delivery.messageId })
                    } finally {
                        reopened.close()
                    }
                } finally {
                    sending.cancelAndJoin()
                }
            }
        }
    }

    @Test
    fun confirmedDeliveryBeforeHistoryAppendProjectsOnceOnRestart() = runBlocking {
        withFixture { fixture ->
            val dao = fixture.database.replyDeliveryDao()
            assertEquals(1, dao.markSending(fixture.pending.delivery.id, 1))
            assertEquals(1, dao.resolveAttempt(fixture.pending.delivery.id, "DELIVERED", "remote", null, 2))
            assertTrue(fixture.history.messages("session").isEmpty())
            fixture.database.turnDao().update(fixture.turn.copy(status = "COMPLETED", finishedAt = 2))
            fixture.database.close()
            val reopened = Room.databaseBuilder(fixture.context, ElymBotDatabase::class.java, fixture.name).build()
            try {
                val history = JsonlSessionHistoryStore(fixture.historyRoot)
                ElymBotDataRepository(fixture.context, reopened, historyStore = history).initialize()
                val messages = history.messages("session")
                assertEquals(listOf(fixture.pending.delivery.messageId), messages.map { it.id })
                assertTrue(messages.single().historyVisible)
                assertTrue(reopened.replyDeliveryDao().pendingPlatformSnapshot().isEmpty())
                assertEquals("PROJECTED_REPLY", reopened.messageDao().get(messages.single().id)?.category)
                ElymBotDataRepository(fixture.context, reopened, historyStore = JsonlSessionHistoryStore(fixture.historyRoot)).initialize()
                assertEquals(messages, history.messages("session"))
            } finally {
                reopened.close()
            }
        }
    }

    private suspend fun withFixture(block: suspend (Fixture) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = File(app.cacheDir, "outbound-fixture-${UUID.randomUUID()}").apply { mkdirs() }
        val files = File(root, "files").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
        }
        val name = "outbound-restart-${UUID.randomUUID()}.db"
        val historyRoot = File(root, "history")
        val database = Room.databaseBuilder(context, ElymBotDatabase::class.java, name).build()
        try {
            val persona = PersonaEntity("persona", "Test", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0)
            database.personaDao().insert(persona)
            database.conversationDao().insert(ConversationEntity("session", "DEDICATED", persona.id, "Test", null, "checkpoint", 2, false, 1, 1))
            database.checkpointDao().insert(CheckpointEntity("checkpoint", "session", 1, 0, 1, 1))
            val turn = TurnEntity("session", 1, "execution", "attempt", "RUNNING", 1, null, persona.id,
                persona.name, persona.prompt, null, null, null, null, null, false)
            database.turnDao().insert(turn)
            val identity = ToolInstallationIdentity("qq", "instance")
            val route = MessageRoute("qq", "private:owner", "bot-account", "owner", identity, PlatformMessageScene.PRIVATE)
            val scopeId = platformConversationScopeId(identity, route, false)
            val policies = PlatformAccountPolicyStore(database)
            val settings = platformAccountDefaults(PlatformAccountType.SHARED).copy(
                rules = PlatformAdmissionRules(privateUsers = setOf("owner")),
                hosting = PlatformHostingSettings(PlatformHostingMode.ALWAYS),
            )
            val policy = requireNotNull(policies.save(identity, "bot-account", null, settings))
            policies.saveHosting(
                PlatformHostingState(PlatformHostingKey(identity, "bot-account", "private:owner", actorId = "owner"), 1),
                route,
            )
            database.platformRouteDao().insertBinding(PlatformConversationBindingEntity(
                "qq", "instance", "qq", "bot-account", scopeId, "owner", turn.sessionId, "PRIVATE", 1, 1,
            ))
            database.platformRouteDao().insertTurnRoute(PlatformTurnRouteEntity(
                turn.sessionId, turn.sequence, "qq", "instance", "qq", "bot-account", "private:owner", "owner",
                "qq", "private:owner", "bot-account", "owner", null,
            ))
            database.platformRouteDao().insertInbound(PlatformInboundInboxEntity(
                id = "inbox", pluginId = "qq", installationInstanceId = "instance", channelId = "qq",
                accountId = "bot-account", conversationId = "private:owner", actorId = "owner", messageId = "inbound",
                sessionId = turn.sessionId, processing = "TRIGGER_AGENT", historyVisibility = "PRIVATE", policyRevision = policy.revision,
                status = "RUNNING", text = "input", targetChannelId = "qq", targetConversationId = "private:owner",
                targetAccountId = "bot-account", targetActorId = "owner", referenceMessageId = null,
                turnSequence = turn.sequence, receivedAtEpochMillis = 1, updatedAtEpochMillis = 1,
                normalizedRouteJson = AgentMessageJson.encode(AgentMessage(
                    messageId = "inbound", origin = route, target = route, segments = listOf(AgentMessageSegment.Text("input")),
                )).toString(),
                routeScopeId = scopeId,
            ))
            val submitter = RoomReplySubmitter(database, ReplyTargetSnapshotProvider {
                ReplyTargetSnapshot(listOf(ReplyDeliveryTarget("qq-target", ReplyDeliveryTargetKind.PLATFORM, route, identity)), "qq-target")
            })
            val submission = ReplySubmission(ReplySubmissionContext("session", "execution", "attempt", 1, 0, 0, "call"),
                listOf(ReplyMessage("reply", 0)))
            check(submitter.submit(submission) is ReplySubmissionResult.Accepted)
            val pending = database.replyDeliveryDao().pendingPlatformSnapshot().single()
            block(Fixture(context, name, database, JsonlSessionHistoryStore(historyRoot), historyRoot, turn, pending))
        } finally {
            database.close()
            context.deleteDatabase(name)
            check(!root.exists() || root.deleteRecursively())
        }
    }

    private data class Fixture(
        val context: Context, val name: String, val database: ElymBotDatabase,
        val history: JsonlSessionHistoryStore, val historyRoot: File, val turn: TurnEntity,
        val pending: PendingPlatformDelivery,
    ) {
        suspend fun service(db: ElymBotDatabase, handle: PlatformPluginHandle): ElymBotSessionService {
            val repository = ElymBotDataRepository(context, db, historyStore = history)
            val gateway = object : ModelGateway {
                override suspend fun listModels(serviceId: String) = emptyList<String>()
                override suspend fun probe(model: ModelReference): ModelCapabilityReport = error("Unexpected probe")
                override suspend fun complete(request: ModelRequest): ModelResponse = error("Unexpected model request")
            }
            val access = object : PlatformInboundRuntimeAccess {
                override fun isActive(identity: ToolInstallationIdentity) = identity == ToolInstallationIdentity("qq", "instance")
                override suspend fun <Result> withActivePlatformHandle(identity: ToolInstallationIdentity,
                    action: suspend (PlatformPluginHandle) -> Result): Result? = if (isActive(identity)) action(handle) else null
            }
            // Keep the outbox unavailable while the real account observer verifies the fixture.
            db.openHelper.writableDatabase.execSQL(
                "UPDATE reply_deliveries SET availableAtEpochMillis = ? WHERE id = ? AND status = 'PENDING'",
                arrayOf<Any>(Long.MAX_VALUE, pending.delivery.id),
            )
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val service = ElymBotSessionService(context = context, repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository), modelGateway = gateway,
                agentRuntime = AgentRuntime { error("Unexpected turn") }, commandParser = DefaultSlashCommandParser(),
                scope = scope, platformInboundRuntimeAccess = access)
            try {
                val identity = ToolInstallationIdentity("qq", "instance")
                service.observePlatformAccount(identity, handle.state)
                withTimeout(10_000) { service.awaitPlatformAccountVerification(identity, handle.state, "bot-account") }
            } finally {
                scope.coroutineContext[Job]?.cancelAndJoin()
                db.openHelper.writableDatabase.execSQL(
                    "UPDATE reply_deliveries SET availableAtEpochMillis = ? WHERE id = ? AND status = 'PENDING'",
                    arrayOf<Any>(pending.delivery.availableAtEpochMillis, pending.delivery.id),
                )
            }
            return service
        }
    }

    private fun fixtureCapabilities() = PlatformCapabilities(
        accountTypes = setOf(PlatformAccountType.SHARED),
        scenes = mapOf(PlatformMessageScene.PRIVATE to PlatformSceneCapability(
            receive = true, send = true, reply = true, segmentTypes = setOf(PlatformSegmentType.TEXT),
        )),
    )

    private suspend fun dispatch(service: ElymBotSessionService, item: PendingPlatformDelivery): Any? =
        suspendCoroutineUninterceptedOrReturn { continuation ->
            val method = service.javaClass.getDeclaredMethod("dispatchPlatformDelivery", PendingPlatformDelivery::class.java,
                Continuation::class.java).apply { isAccessible = true }
            try {
                method.invoke(service, item, continuation)
            } catch (exception: InvocationTargetException) {
                throw exception.targetException
            }
        }
}
