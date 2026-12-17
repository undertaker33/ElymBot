package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.ConversationEntity
import com.elymbot.android.data.CheckpointEntity
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.PendingPlatformDelivery
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.android.data.PlatformTurnRouteEntity
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.TurnEntity
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsHandle
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.ReplyRejectionCode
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
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlatformDeliveryLockOrderTest {
    @Test
    fun platformLockIsReleasedBeforeDeliveredHistoryWaitsForSessionLock() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        val historyRoot = File(context.cacheDir, "delivery-lock-${UUID.randomUUID()}")
        val scope = CoroutineScope(Job().apply { cancel() } + Dispatchers.IO)
        try {
            val turn = seedTurn(database)
            val identity = ToolInstallationIdentity("qq", "instance")
            val route = MessageRoute("qq", "private:owner", "bot-account", "owner")
            database.platformRouteDao().insertTurnRoute(
                PlatformTurnRouteEntity(
                    turn.sessionId, turn.sequence, "qq", "instance", "qq", "bot-account",
                    "private:owner", "owner", "qq", "private:owner", "bot-account", "owner", null,
                ),
            )
            database.platformRouteDao().insertInbound(
                PlatformInboundInboxEntity(
                    id = "inbox", pluginId = "qq", installationInstanceId = "instance",
                    channelId = "qq", accountId = "bot-account", conversationId = "private:owner",
                    actorId = "owner", messageId = "inbound", sessionId = turn.sessionId,
                    processing = "TRIGGER_AGENT", historyVisibility = "PRIVATE", policyRevision = 1,
                    status = "RUNNING", text = "input", targetChannelId = "qq",
                    targetConversationId = "private:owner", targetAccountId = "bot-account",
                    targetActorId = "owner", referenceMessageId = null, turnSequence = turn.sequence,
                    receivedAtEpochMillis = 1, updatedAtEpochMillis = 1,
                ),
            )
            val submission = submission(turn)
            val submitter = RoomReplySubmitter(database, ReplyTargetSnapshotProvider {
                ReplyTargetSnapshot(
                    listOf(ReplyDeliveryTarget("qq-target", com.elymbot.android.data.ReplyDeliveryTargetKind.PLATFORM, route, identity)),
                    "qq-target",
                )
            })
            check(submitter.submit(submission) is ReplySubmissionResult.Accepted)
            val pending = database.replyDeliveryDao().pendingPlatformSnapshot().single()
            val base = PlatformMessageNotificationProducerTest.FakeQqPlatformHandle(
                QqPlatformSettings(whitelistEnabled = true, allowedPrivateUserIds = setOf("owner")),
            )
            val sent = CompletableDeferred<Unit>()
            val handle = object : PlatformPluginHandle by base, QqPlatformSettingsHandle by base {
        override val toolDeclarations get() = emptyList<com.elymbot.core.contract.PluginToolDeclaration>()
                override val toolSources = base.toolSources
                override fun close() = base.close()
                override suspend fun send(request: PlatformOutboundMessage): PlatformDeliveryResult {
                    sent.complete(Unit)
                    return PlatformDeliveryResult.Delivered()
                }
            }
            val operationLock = Mutex()
            val released = CompletableDeferred<Unit>()
            val access = object : PlatformInboundRuntimeAccess {
                override fun isActive(identity: ToolInstallationIdentity) = identity == ToolInstallationIdentity("qq", "instance")
                override suspend fun <Result> withActivePlatformHandle(
                    identity: ToolInstallationIdentity,
                    action: suspend (PlatformPluginHandle) -> Result,
                ): Result? {
                    if (!isActive(identity)) return null
                    return operationLock.withLock { action(handle) }.also { released.complete(Unit) }
                }
            }
            val repository = ElymBotDataRepository(context, database, historyStore = JsonlSessionHistoryStore(historyRoot))
            val gateway = object : ModelGateway {
                override suspend fun listModels(serviceId: String) = emptyList<String>()
                override suspend fun probe(model: ModelReference): ModelCapabilityReport = error("Unexpected probe")
                override suspend fun complete(request: ModelRequest): ModelResponse = error("Unexpected model request")
            }
            val service = ElymBotSessionService(
                context = context, repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = gateway, agentRuntime = AgentRuntime { error("Unexpected turn") },
                commandParser = DefaultSlashCommandParser(), scope = scope, platformInboundRuntimeAccess = access,
            )
            val sessionLock = service.javaClass.getDeclaredMethod("sessionLock", String::class.java)
                .apply { isAccessible = true }.invoke(service, turn.sessionId) as Mutex
            coroutineScope {
                sessionLock.lock()
                val dispatch = async(Dispatchers.IO) { dispatch(service, pending) }
                try {
                    withTimeout(10_000) { sent.await(); released.await() }
                    assertFalse(operationLock.isLocked)
                } finally {
                    sessionLock.unlock()
                }
                withTimeout(10_000) { dispatch.await() }
            }
            assertEquals("DELIVERED", database.replyDeliveryDao().forMessage(pending.delivery.messageId).single().status)
        } finally {
            scope.cancel()
            database.close()
            historyRoot.deleteRecursively()
        }
    }

    @Test
    fun staleAttemptIsRejectedBeforeReadingPlatformSnapshot() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        try {
            val turn = seedTurn(database)
            var inspected = false
            val submitter = RoomReplySubmitter(database, ReplyTargetSnapshotProvider {
                inspected = true
                error("Stale attempt must not inspect the platform")
            })
            val stale = submission(turn).let { it.copy(context = it.context.copy(attemptId = "old-attempt")) }
            assertEquals(ReplySubmissionResult.Rejected(ReplyRejectionCode.STALE_ATTEMPT), submitter.submit(stale))
            assertFalse(inspected)
        } finally {
            database.close()
        }
    }

    @Test
    fun missingSessionIsRejectedBeforeReadingPlatformSnapshot() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        try {
            var inspected = false
            val submitter = RoomReplySubmitter(database, ReplyTargetSnapshotProvider {
                inspected = true
                error("Missing session must not inspect the platform")
            })
            val request = ReplySubmission(
                ReplySubmissionContext("missing", "execution", "attempt", 1, 0, 0, "call"),
                listOf(ReplyMessage("reply", 0)),
            )
            assertEquals(ReplySubmissionResult.Rejected(ReplyRejectionCode.SESSION_NOT_AVAILABLE), submitter.submit(request))
            assertFalse(inspected)
        } finally {
            database.close()
        }
    }

    private suspend fun dispatch(service: ElymBotSessionService, item: PendingPlatformDelivery): Any? =
        suspendCoroutineUninterceptedOrReturn { continuation ->
            val method = service.javaClass.getDeclaredMethod(
                "dispatchPlatformDelivery", PendingPlatformDelivery::class.java, Continuation::class.java,
            ).apply { isAccessible = true }
            try {
                method.invoke(service, item, continuation)
            } catch (exception: InvocationTargetException) {
                throw exception.targetException
            }
        }

    private fun submission(turn: TurnEntity) = ReplySubmission(
        ReplySubmissionContext(turn.sessionId, turn.executionId, turn.attemptId, turn.sequence, 0, 0, "call"),
        listOf(ReplyMessage("reply", 0)),
    )

    private suspend fun seedTurn(database: ElymBotDatabase): TurnEntity {
        val now = System.currentTimeMillis()
        val persona = PersonaEntity(
            id = "persona", name = "Test", description = "", tagsValue = "", prompt = "",
            favorite = false, coverPath = null, atlasTile = 0, coverX = 0.5f, coverY = 0.5f,
            avatarX = 0.5f, avatarY = 0.5f, sortOrder = 0,
        )
        database.personaDao().insert(persona)
        database.conversationDao().insert(
            ConversationEntity("session", "DEDICATED", persona.id, "Test", null, "checkpoint", 2, false, now, now),
        )
        database.checkpointDao().insert(CheckpointEntity("checkpoint", "session", 1, 0, 1, now))
        val turn = TurnEntity(
            sessionId = "session", sequence = 1, executionId = "execution", attemptId = "attempt",
            status = "RUNNING", startedAt = now, finishedAt = null, personaId = persona.id,
            personaName = persona.name, personaPrompt = "", primaryServiceId = null, primaryModelId = null,
            visionServiceId = null, visionModelId = null, failureKind = null, retryable = false,
        )
        database.turnDao().insert(turn)
        return turn
    }
}
