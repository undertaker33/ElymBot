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
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.contract.AgentControlAction
import com.elymbot.core.contract.AgentControlRequest
import com.elymbot.core.contract.AgentControlResult
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentExecutionSnapshot
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentRuntimeControl
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.ToolInstallationIdentity
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QqGroupQueueHostIntegrationTest {
    @Test
    fun otherMemberCannotSteerOrAnswerAndRunsAfterOriginalMember() = runBlocking {
        verifyMemberIsolation(AgentExecutionPhase.RUNNING)
        verifyMemberIsolation(AgentExecutionPhase.WAITING_FOR_ANSWER)
    }

    @Test
    fun revokedAndUnsharedQueuesRetireStaleInputsAndContinueCurrentInputs() = runBlocking {
        verifyMemberIsolation(AgentExecutionPhase.RUNNING, changePolicy = true)
        verifyMemberIsolation(AgentExecutionPhase.RUNNING, changePolicy = true, keepSharing = true)
    }

    @Test
    fun slashAndMediaInputsDoNotControlAnActiveMemberTurn() = runBlocking {
        verifyMemberIsolation(AgentExecutionPhase.RUNNING, checkNonTextControls = true)
    }

    @Test
    fun failedTurnFinishRetiresInboxAndUnblocksNextMember() = runBlocking {
        verifyMemberIsolation(AgentExecutionPhase.RUNNING, failFinish = true)
    }

    private suspend fun verifyMemberIsolation(
        phase: AgentExecutionPhase,
        changePolicy: Boolean = false,
        keepSharing: Boolean = false,
        checkNonTextControls: Boolean = false,
        failFinish: Boolean = false,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        val root = File(context.cacheDir, "qq-group-host-${UUID.randomUUID()}")
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            db.personaDao().insert(
                PersonaEntity(
                    id = "persona", name = "Test", description = "", tagsValue = "", prompt = "",
                    favorite = false, coverPath = null, atlasTile = 0, coverX = 0f, coverY = 0f,
                    avatarX = 0f, avatarY = 0f, sortOrder = 0,
                ),
            )
            val repository = ElymBotDataRepository(context, db, historyStore = JsonlSessionHistoryStore(root))
            repository.initialize()
            db.modelConfigurationDao().upsertService(
                ModelServiceEntity("model-service", "test", "Test", "https://example.invalid/v1", "model", "[]"),
            )
            db.modelConfigurationDao().upsertAssignment(ModelAssignmentEntity(ModelRole.Text.name, "model-service", "model"))
            val identity = ToolInstallationIdentity("qq", "installation")
            val handle = PlatformMessageNotificationProducerTest.FakeQqPlatformHandle(
                QqPlatformSettings(whitelistEnabled = false, publicGroupHistoryGroupIds = setOf("100")),
            )
            val runtime = ControlledGroupRuntime(phase)
            val service = ElymBotSessionService(
                context = context, repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = PlatformMessageNotificationProducerTest.FixtureModelGateway,
                agentRuntime = runtime, commandParser = DefaultSlashCommandParser(), scope = scope,
                platformInboundRuntimeAccess = PlatformMessageNotificationProducerTest.FakePlatformInboundRuntimeAccess(identity, handle),
            )
            val sink = service.HostPlatformInboundSink(identity, "qq", handle.state)
            fun envelope(actor: String, id: String, group: String = "100") = PlatformInboundEnvelope(
                message = AgentMessage(
                    messageId = id, origin = MessageRoute("qq", "group:$group:member:$actor", "bot-account", actor),
                    target = MessageRoute("qq", "group:$group", "bot-account", actor),
                    segments = listOf(AgentMessageSegment.Text(id)),
                ),
                processing = PlatformInboundProcessing.TRIGGER_AGENT,
                historyVisibility = PlatformHistoryVisibility.GROUP_MEMBER,
            )
            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("1", "original")))
            val a = requireNotNull(db.platformRouteDao().getInbound("qq", "qq", "bot-account", "group:100:member:1", "original"))
            withTimeout(10_000) { service.executionSnapshots.first { it[a.sessionId]?.phase == phase } }
            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("2", "other-member")))
            val b = requireNotNull(db.platformRouteDao().getInbound("qq", "qq", "bot-account", "group:100:member:2", "other-member"))
            assertTrue(a.sessionId != b.sessionId)
            assertEquals("QUEUED", b.status)
            assertTrue(runtime.controls.isEmpty())
            assertEquals(null, db.turnDao().latest(b.sessionId))

            if (failFinish) {
                db.openHelper.writableDatabase.execSQL(
                    """CREATE TRIGGER fail_original_finish BEFORE UPDATE ON turns
                        WHEN NEW.sessionId = '${a.sessionId}' AND NEW.status = 'COMPLETED'
                        BEGIN SELECT RAISE(ABORT, 'injected finish failure'); END""",
                )
                runtime.releaseOriginal()
                withTimeout(10_000) {
                    while (db.turnDao().latest(b.sessionId)?.status != "COMPLETED") delay(10)
                }
                assertEquals("INTERRUPTED", db.turnDao().latest(a.sessionId)?.status)
                assertEquals("FAILED_UNKNOWN", db.platformRouteDao().inboundById(a.id)?.status)
                assertEquals("COMPLETED", db.platformRouteDao().inboundById(b.id)?.status)
                return
            }

            if (checkNonTextControls) {
                val slash = envelope("1", "/unknown")
                val media = envelope("1", "media").let {
                    it.copy(message = it.message.copy(segments = listOf(
                        AgentMessageSegment.Text("caption"),
                        AgentMessageSegment.Audio(MediaResourceReference("audio", "audio/ogg")),
                    )))
                }
                assertEquals(PlatformInboundResult.Accepted, sink.accept(slash))
                assertEquals(PlatformInboundResult.Accepted, sink.accept(media))
                assertTrue(runtime.controls.isEmpty())
                assertEquals("QUEUED", db.platformRouteDao().getInbound("qq", "qq", "bot-account", "group:100:member:1", "/unknown")?.status)
                assertEquals("QUEUED", db.platformRouteDao().getInbound("qq", "qq", "bot-account", "group:100:member:1", "media")?.status)
                return
            }

            if (changePolicy) {
                handle.updateSettings(
                    handle.settings.value.revision,
                    QqPlatformSettings(
                        whitelistEnabled = true, allowedUserIds = setOf("1", "3"),
                        publicGroupHistoryGroupIds = if (keepSharing) setOf("100") else emptySet(),
                    ),
                )
                assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("3", "current")))
                val current = requireNotNull(db.platformRouteDao().getInbound("qq", "qq", "bot-account", "group:100:member:3", "current"))
                if (keepSharing) {
                    assertEquals("QUEUED", current.status)
                    runtime.releaseOriginal()
                }
                withTimeout(10_000) {
                    while (db.turnDao().latest(current.sessionId)?.status != "COMPLETED") delay(10)
                }
                if (!keepSharing) runtime.releaseOriginal()
                withTimeout(10_000) {
                    while (db.platformRouteDao().inboundById(b.id)?.status != "STALE") delay(10)
                }
                assertEquals(null, db.turnDao().latest(b.sessionId))
                assertTrue(runtime.controls.isEmpty())
                return
            }

            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("3", "independent", "200")))
            val other = requireNotNull(db.platformRouteDao().getInbound("qq", "qq", "bot-account", "group:200:member:3", "independent"))
            withTimeout(10_000) {
                while (db.turnDao().latest(other.sessionId)?.status != "COMPLETED") delay(10)
            }
            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("1", "follow-up")))
            val followUp = requireNotNull(db.platformRouteDao().getInbound("qq", "qq", "bot-account", "group:100:member:1", "follow-up"))
            assertEquals("CONTROLLED", followUp.status)
            val control = runtime.controls.single()
            assertEquals(a.sessionId, control.executionKey.sessionId)
            assertEquals("1", control.principal.actorId)
            assertTrue(
                if (phase == AgentExecutionPhase.RUNNING) control.action is AgentControlAction.Steer
                else control.action is AgentControlAction.Answer,
            )
            withTimeout(10_000) {
                while (db.turnDao().latest(b.sessionId)?.status != "COMPLETED") delay(10)
            }
            assertEquals("COMPLETED", db.turnDao().latest(a.sessionId)?.status)
            assertEquals("COMPLETED", db.platformRouteDao().inboundById(b.id)?.status)
            assertEquals(listOf("1", "3", "2"), runtime.startedActors.toList())
            assertEquals(1, runtime.controls.size)
            val aHistory = repository.historyStore.messages(a.sessionId)
            val bHistory = repository.historyStore.messages(b.sessionId)
            assertTrue(aHistory.none { it.text == "other-member" })
            assertTrue(bHistory.any { it.text == "other-member" })
            assertTrue(bHistory.none { it.text == "original" || it.text == "follow-up" })
        } finally {
            job.cancelAndJoin()
            db.close()
            root.deleteRecursively()
        }
    }

    /** A controllable runtime exercises the real host admission, queue and projection paths. */
    private class ControlledGroupRuntime(private val phase: AgentExecutionPhase) : AgentRuntime, AgentRuntimeControl {
        val controls = CopyOnWriteArrayList<AgentControlRequest>()
        val startedActors = CopyOnWriteArrayList<String>()
        private val release = Channel<Unit>(Channel.UNLIMITED)

        fun releaseOriginal() {
            release.trySend(Unit)
        }

        override fun run(request: AgentRequest) = flow {
            val actor = requireNotNull(request.turnInitiator?.route?.actorId)
            startedActors += actor
            emit(AgentEvent.Snapshot(AgentExecutionSnapshot(request.executionKey, if (actor == "1") phase else AgentExecutionPhase.RUNNING)))
            if (actor == "1") release.receive()
            emit(AgentEvent.Finished(request.executionId, request.attemptId, AgentTerminalStatus.COMPLETED))
        }

        override suspend fun control(request: AgentControlRequest): AgentControlResult {
            controls += request
            release.trySend(Unit)
            return AgentControlResult.Accepted
        }

        override suspend fun notifyAskUserReplyDelivered(
            executionKey: AgentExecutionKey,
            submissionMessageId: String,
        ): AgentControlResult = AgentControlResult.Rejected(com.elymbot.core.contract.AgentControlRejection.INVALID_STATE)
    }
}
