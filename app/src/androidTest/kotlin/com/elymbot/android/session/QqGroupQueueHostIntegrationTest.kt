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
import com.elymbot.android.ui.PlatformUiActionResult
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
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformCapabilities
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformMessageAuthorship
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PlatformSceneCapability
import com.elymbot.core.contract.PlatformSegmentType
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
            val qqHandle = PlatformMessageNotificationProducerTest.FakeQqPlatformHandle(QqPlatformSettings(whitelistEnabled = false))
            val handle = object : PlatformPluginHandle by qqHandle {
                override val capabilities = PlatformCapabilities(
                    accountTypes = setOf(PlatformAccountType.SHARED, PlatformAccountType.BOT),
                    scenes = listOf(PlatformMessageScene.PRIVATE, PlatformMessageScene.GROUP).associateWith {
                        PlatformSceneCapability(
                            receive = true, send = true, history = true, reply = true,
                            segmentTypes = setOf(PlatformSegmentType.TEXT, PlatformSegmentType.MENTION),
                        )
                    },
                )
            }
            val policies = PlatformAccountPolicyStore(db)
            val settings = platformAccountDefaults(PlatformAccountType.BOT).copy(
                rules = PlatformAdmissionRules(
                    whitelistEnabled = false, publicGroupHistory = setOf("group:100"),
                    wakeWords = listOf("follow-up"), commandsTrigger = true, commandsAdminOnly = false,
                ),
            )
            checkNotNull(policies.save(identity, "bot-account", null, settings))
            val runtime = ControlledGroupRuntime(phase)
            val service = ElymBotSessionService(
                context = context, repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = PlatformMessageNotificationProducerTest.FixtureModelGateway,
                agentRuntime = runtime, commandParser = DefaultSlashCommandParser(), scope = scope,
                platformInboundRuntimeAccess = PlatformMessageNotificationProducerTest.FakePlatformInboundRuntimeAccess(identity, handle),
            )
            service.observePlatformAccount(identity, handle.state)
            withTimeout(15_000) { service.awaitPlatformAccountVerification(identity, handle.state, "bot-account") }
            val sink = service.HostPlatformInboundSink(identity, "qq", handle.state)
            fun envelope(actor: String, id: String, group: String = "100") = PlatformInboundEnvelope(
                message = AgentMessage(
                    messageId = id,
                    origin = MessageRoute("qq", "group:$group", "bot-account", actor, identity, PlatformMessageScene.GROUP),
                    segments = buildList {
                        add(AgentMessageSegment.Text(id))
                        if (id != "/unknown" && id != "follow-up") add(AgentMessageSegment.Mention("bot-account"))
                    },
                ),
                processing = PlatformInboundProcessing.TRIGGER_AGENT,
                historyVisibility = PlatformHistoryVisibility.GROUP_MEMBER,
                authorship = PlatformMessageAuthorship.OTHER,
            )
            suspend fun inbound(actor: String, id: String, group: String = "100") =
                requireNotNull(db.platformRouteDao().getInbound("qq", "qq", "bot-account", "group:$group", id))
                    .also { assertEquals(actor, it.actorId) }
            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("1", "original")))
            val a = inbound("1", "original")
            withTimeout(10_000) { service.executionSnapshots.first { it[a.sessionId]?.phase == phase } }
            val originalTurn = requireNotNull(db.turnDao().latest(a.sessionId))
            assertEquals("RUNNING", originalTurn.status)
            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("2", "other-member")))
            val b = inbound("2", "other-member")
            assertEquals(a.sessionId, b.sessionId)
            assertEquals("QUEUED", b.status)
            assertTrue(runtime.controls.isEmpty())
            assertEquals(null, b.turnSequence)
            assertEquals(1, db.turnDao().observeForSession(a.sessionId).first().size)

            if (failFinish) {
                db.openHelper.writableDatabase.execSQL(
                    """CREATE TRIGGER fail_original_finish BEFORE UPDATE ON turns
                        WHEN NEW.sessionId = '${a.sessionId}' AND NEW.sequence = ${originalTurn.sequence}
                            AND NEW.status = 'COMPLETED'
                        BEGIN SELECT RAISE(ABORT, 'injected finish failure'); END""",
                )
                runtime.releaseOriginal()
                withTimeout(10_000) {
                    while (db.platformRouteDao().inboundById(b.id)?.status != "COMPLETED") delay(10)
                }
                val completedOtherMember = requireNotNull(db.platformRouteDao().inboundById(b.id))
                val otherMemberTurnSequence = requireNotNull(completedOtherMember.turnSequence)
                assertEquals(
                    "INTERRUPTED",
                    db.turnDao().get(a.sessionId, originalTurn.sequence)?.status,
                )
                assertEquals(
                    "COMPLETED",
                    db.turnDao().get(b.sessionId, otherMemberTurnSequence)?.status,
                )
                assertEquals("FAILED_UNKNOWN", db.platformRouteDao().inboundById(a.id)?.status)
                assertEquals("COMPLETED", completedOtherMember.status)
                return
            }

            if (checkNonTextControls) {
                val slash = envelope("1", "/unknown")
                val media = envelope("1", "media").let {
                    it.copy(message = it.message.copy(segments = listOf(
                        AgentMessageSegment.Text("caption"),
                        AgentMessageSegment.Audio(MediaResourceReference("audio", "audio/ogg")),
                        AgentMessageSegment.Mention("bot-account"),
                    )))
                }
                assertEquals(PlatformInboundResult.Accepted, sink.accept(slash))
                assertEquals(PlatformInboundResult.Accepted, sink.accept(media))
                assertTrue(runtime.controls.isEmpty())
                assertEquals("QUEUED", inbound("1", "/unknown").status)
                assertEquals("QUEUED", inbound("1", "media").status)
                return
            }

            if (changePolicy) {
                val currentPolicy = requireNotNull(policies.read(identity, "bot-account"))
                val updated = currentPolicy.settings.copy(rules = currentPolicy.settings.rules.copy(
                    whitelistEnabled = true, users = setOf("1", "3"),
                    publicGroupHistory = if (keepSharing) setOf("group:100") else emptySet(),
                ))
                assertEquals(PlatformUiActionResult.Completed, service.savePlatformAccountSettings(
                    "main", identity, "bot-account", currentPolicy.revision, updated,
                ))
                assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("3", "current")))
                val current = inbound("3", "current")
                if (keepSharing) assertEquals(a.sessionId, current.sessionId)
                else assertTrue(a.sessionId != current.sessionId)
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
                assertEquals(null, db.platformRouteDao().inboundById(b.id)?.turnSequence)
                if (!keepSharing) {
                    val isolatedHistory = repository.historyStore.messages(current.sessionId)
                    assertTrue(isolatedHistory.any { it.text.contains("current") })
                    assertTrue(isolatedHistory.none {
                        it.text.contains("original") || it.text.contains("other-member")
                    })
                }
                assertTrue(runtime.controls.isEmpty())
                return
            }

            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("3", "independent", "200")))
            val other = inbound("3", "independent", "200")
            assertTrue(a.sessionId != other.sessionId)
            withTimeout(10_000) {
                while (db.turnDao().latest(other.sessionId)?.status != "COMPLETED") delay(10)
            }
            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope("1", "follow-up")))
            val followUp = inbound("1", "follow-up")
            withTimeout(10_000) {
                while (db.platformRouteDao().inboundById(followUp.id)?.status != "CONTROLLED") delay(10)
            }
            val control = runtime.controls.single()
            assertEquals(a.sessionId, control.executionKey.sessionId)
            assertEquals("1", control.principal.actorId)
            assertTrue(
                if (phase == AgentExecutionPhase.RUNNING) control.action is AgentControlAction.Steer
                else control.action is AgentControlAction.Answer,
            )
            withTimeout(10_000) {
                while (db.platformRouteDao().inboundById(b.id)?.status != "COMPLETED") delay(10)
            }
            assertEquals("COMPLETED", db.turnDao().latest(a.sessionId)?.status)
            assertEquals("COMPLETED", db.platformRouteDao().inboundById(b.id)?.status)
            assertEquals(listOf("1", "3", "2"), runtime.startedActors.toList())
            assertEquals(1, runtime.controls.size)
            val aHistory = repository.historyStore.messages(a.sessionId)
            val otherHistory = repository.historyStore.messages(other.sessionId)
            assertTrue(aHistory.any { it.text.contains("original") })
            assertTrue(aHistory.any { it.text.contains("other-member") })
            assertTrue(otherHistory.none {
                it.text.contains("original") || it.text.contains("other-member") || it.text.contains("follow-up")
            })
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
