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
import com.elymbot.android.data.PlatformConversationBindingEntity
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.ScheduledTaskRunInboxEntity
import com.elymbot.android.runtime.background.PlatformMessageNotificationEvent
import com.elymbot.android.runtime.background.PlatformNotificationEventOrigin
import com.elymbot.android.runtime.background.PlatformNotificationEventState
import com.elymbot.android.ui.ModelRole
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.CommandParseResult
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PlatformRuntimeHost
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsHandle
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import com.elymbot.core.contract.QqPlatformSettingsUpdateResult
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ScheduledTaskRunOrigin
import com.elymbot.core.contract.ScheduledTaskRunStatus
import com.elymbot.core.contract.SlashCommandParser
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolSource
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlatformMessageNotificationProducerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun notificationProducerAppliesLiveInboundGatesAndProjectsDeliveredRepliesOnce() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val token = UUID.randomUUID().toString()
        val historyRoot = File(context.cacheDir, "notification-history-$token")
        val assetsRoot = File(context.cacheDir, "notification-assets-$token")
        val serviceJob = SupervisorJob()
        val serviceScope = CoroutineScope(serviceJob + Dispatchers.IO)
        val events = MutableStateFlow<List<PlatformMessageNotificationEvent>>(emptyList())
        val liveMessageId = "notification-live-$token"
        val platformIdentity = ToolInstallationIdentity("qq", "notification-instance-$token")
        val inboundHandle = FakeQqPlatformHandle(
            QqPlatformSettings(
                whitelistEnabled = false,
                publicGroupHistoryGroupIds = setOf("group-1"),
            ),
        )
        val inboundRuntimeAccess = FakePlatformInboundRuntimeAccess(platformIdentity, inboundHandle)
        val committedSnapshotsAtEmission = mutableListOf<
            Pair<PlatformInboundInboxEntity?, PlatformConversationBindingEntity?>
        >()
        val runCount = AtomicInteger()

        try {
            database.personaDao().insert(testPersona())
            val history = JsonlSessionHistoryStore(historyRoot)
            val repository = ElymBotDataRepository(
                context = context,
                database = database,
                assets = PrivateAssetStore(context, root = assetsRoot),
                historyStore = history,
            )
            repository.initialize()
            val session = requireNotNull(database.conversationDao().getMain())
            database.modelConfigurationDao().upsertService(
                ModelServiceEntity(
                    id = "notification-test-model-service",
                    provider = "fixture",
                    name = "Notification fixture",
                    baseUrl = "http://127.0.0.1:1",
                    modelId = "notification-fixture",
                    catalogValue = "",
                ),
            )
            database.modelConfigurationDao().upsertAssignment(
                ModelAssignmentEntity(ModelRole.Text.name, "notification-test-model-service", "notification-fixture"),
            )

            val runtime = AgentRuntime { request ->
                flow {
                    val ordinal = runCount.incrementAndGet()
                    if (ordinal == 2) {
                        val now = System.currentTimeMillis()
                        database.scheduledTaskRunInboxDao().insertIfAbsent(
                            ScheduledTaskRunInboxEntity(
                                runId = "notification-scheduled-$token",
                                taskId = "notification-task-$token",
                                occurrenceId = null,
                                scheduleRevision = 1,
                                plannedAtEpochMillis = null,
                                triggeredAtEpochMillis = now,
                                title = "fixture",
                                prompt = "fixture",
                                timeZoneId = "UTC",
                                origin = ScheduledTaskRunOrigin.SCHEDULED.name,
                                installationPluginId = "scheduled",
                                installationInstanceId = "scheduled-instance",
                                status = ScheduledTaskRunStatus.SUCCEEDED.name,
                                sessionId = request.sessionId,
                                turnSequence = request.turnSequence,
                                updatedAtEpochMillis = now,
                            ),
                        )
                    }
                    val submitted = request.replySubmitter.submit(
                        ReplySubmission(
                            context = ReplySubmissionContext(
                                sessionId = request.sessionId,
                                executionId = request.executionId,
                                attemptId = request.attemptId,
                                turnSequence = request.turnSequence,
                                toolStepOrdinal = 0,
                                toolCallOrdinal = 0,
                                toolCallId = "notification-reply-$ordinal",
                            ),
                            messages = listOf(ReplyMessage("notification reply $ordinal", suggestedDelayMillis = 0)),
                        ),
                    )
                    check(submitted is ReplySubmissionResult.Accepted)
                    emit(AgentEvent.Finished(request.executionId, request.attemptId, AgentTerminalStatus.COMPLETED))
                }
            }
            val service = ElymBotSessionService(
                context = context,
                repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = FixtureModelGateway,
                agentRuntime = runtime,
                commandParser = SlashCommandParser { _, _ -> CommandParseResult.NotCommand },
                scope = serviceScope,
                platformInboundRuntimeAccess = inboundRuntimeAccess,
                notificationEventSink = { event ->
                    if (event.origin == PlatformNotificationEventOrigin.LIVE_INBOUND) {
                        committedSnapshotsAtEmission += runBlocking {
                            val row = database.platformRouteDao().getInbound(
                                pluginId = "qq",
                                channelId = "qq",
                                accountId = "bot-account",
                                conversationId = "private:owner",
                                messageId = liveMessageId,
                            )
                            val binding = database.platformRouteDao().getBinding(
                                pluginId = "qq",
                                channelId = "qq",
                                accountId = "bot-account",
                                conversationId = "private:owner",
                            )
                            row to binding
                        }
                    }
                    events.update { it + event }
                },
            )

            val viewed = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                service.setViewedConversation(session.id)
            }
            assertEquals(session.id, service.viewedConversation.value)
            viewed.await()

            val inboundSink: PlatformInboundSink = service.HostPlatformInboundSink(
                platformIdentity,
                inboundHandle.platformId,
                inboundHandle.state,
            )
            val inbound = liveEnvelope(liveMessageId, listOf(AgentMessageSegment.Text("hello")))
            assertEquals(PlatformInboundResult.Accepted, inboundSink.accept(inbound))
            val persistedInbound = requireNotNull(
                database.platformRouteDao().getInbound(
                    pluginId = "qq",
                    channelId = "qq",
                    accountId = "bot-account",
                    conversationId = "private:owner",
                    messageId = liveMessageId,
                ),
            )
            val committedEvent = events.value.single()
            assertEquals(PlatformNotificationEventOrigin.LIVE_INBOUND, committedEvent.origin)
            assertEquals(PlatformNotificationEventState.COMMITTED, committedEvent.state)
            assertEquals(persistedInbound.id, committedEvent.eventId)
            assertEquals(persistedInbound.sessionId, committedEvent.sessionId)
            assertEquals("DEDICATED", database.conversationDao().get(persistedInbound.sessionId)?.kind)
            val binding = requireNotNull(database.platformRouteDao().getBinding(
                pluginId = "qq",
                channelId = "qq",
                accountId = "bot-account",
                conversationId = "private:owner",
            ))
            assertEquals(persistedInbound.sessionId, binding.sessionId)
            val atEmission = committedSnapshotsAtEmission.single()
            assertEquals(persistedInbound.id, requireNotNull(atEmission.first).id)
            assertEquals(persistedInbound.sessionId, requireNotNull(atEmission.second).sessionId)

            assertEquals(
                PlatformInboundResult.Duplicate,
                inboundSink.accept(inbound),
            )
            val wrongAccount = liveEnvelope(
                "notification-wrong-account-$token",
                listOf(AgentMessageSegment.Text("wrong account")),
            ).let { envelope ->
                envelope.copy(
                    message = envelope.message.copy(
                        origin = envelope.message.origin.copy(accountId = "other-account"),
                        target = envelope.message.target?.copy(accountId = "other-account"),
                    ),
                )
            }
            assertTrue(inboundSink.accept(wrongAccount) is PlatformInboundResult.Rejected)
            assertNull(
                database.platformRouteDao().getInbound(
                    pluginId = "qq",
                    channelId = "qq",
                    accountId = "other-account",
                    conversationId = "private:owner",
                    messageId = "notification-wrong-account-$token",
                ),
            )

            val contextOnly = PlatformInboundEnvelope(
                message = AgentMessage(
                    messageId = "notification-context-$token",
                    origin = MessageRoute("qq", "group:group-1", "bot-account", "member"),
                    segments = listOf(AgentMessageSegment.Text("public history")),
                ),
                processing = PlatformInboundProcessing.CONTEXT_ONLY,
                historyVisibility = PlatformHistoryVisibility.GROUP_PUBLIC,
            )
            assertEquals(PlatformInboundResult.Accepted, inboundSink.accept(contextOnly))
            assertEquals(
                "STORED_CONTEXT",
                database.platformRouteDao().getInbound(
                    pluginId = "qq",
                    channelId = "qq",
                    accountId = "bot-account",
                    conversationId = "group:group-1",
                    messageId = "notification-context-$token",
                )?.status,
            )

            val slashCommand = liveEnvelope(
                "notification-command-$token",
                listOf(AgentMessageSegment.Text(" /help")),
            )
            assertEquals(PlatformInboundResult.Accepted, inboundSink.accept(slashCommand))
            assertEquals("Only the newly committed live trigger reached the sink", 1, events.value.size)
            assertEquals("Only its persisted event was visible at sink time", 1, committedSnapshotsAtEmission.size)

            service.send(session.id, "first request", null)
            val afterFirst = events.first { it.size == 2 }.last()
            awaitCompletedTurn(database, session.id, expectedTurnCount = 1)
            service.send(session.id, "second request", null)
            val allEvents = events.first { it.size == 3 }
            val deliveredEvents = allEvents.drop(1)
            awaitCompletedTurn(database, session.id, expectedTurnCount = 2)

            assertEquals(PlatformNotificationEventOrigin.REPLY_DELIVERY, afterFirst.origin)
            assertEquals(PlatformNotificationEventState.DELIVERED, afterFirst.state)
            assertEquals(PlatformNotificationEventOrigin.SCHEDULED_RESULT, deliveredEvents.last().origin)
            assertEquals(PlatformNotificationEventState.DELIVERED, deliveredEvents.last().state)
            assertTrue(deliveredEvents.all { it.sessionId == session.id })
            val projectedReplies = history.messages(session.id).filter { message ->
                message.role == "ASSISTANT" && message.text.startsWith("notification reply ")
            }
            assertEquals(2, projectedReplies.size)
            assertEquals(projectedReplies.map { it.id }.toSet(), deliveredEvents.map { it.eventId }.toSet())
            assertTrue(projectedReplies.all { it.historyVisible })

            val repeatedProjectionCallbacks = mutableListOf<String>()
            repository.projectDeliveredHistoryMessageWithNotification(
                session.id,
                deliveredEvents.first().eventId,
                { repeatedProjectionCallbacks += it.messageId },
            )
            assertTrue("Repeated projection must not emit a second notification", repeatedProjectionCallbacks.isEmpty())
            assertEquals("The sink keeps the live admission and two newly projected replies", 3, events.value.size)
            assertFalse(deliveredEvents.any { event -> event.toString().contains("notification reply") })
        } finally {
            serviceJob.cancelAndJoin()
            database.close()
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    private fun liveEnvelope(messageId: String, segments: List<AgentMessageSegment>) = PlatformInboundEnvelope(
        message = AgentMessage(
            messageId = messageId,
            origin = MessageRoute("qq", "private:owner", "bot-account", "owner"),
            target = MessageRoute("qq", "private:owner", "bot-account", "owner"),
            segments = segments,
        ),
        processing = PlatformInboundProcessing.TRIGGER_AGENT,
        historyVisibility = PlatformHistoryVisibility.PRIVATE,
    )

    private suspend fun awaitCompletedTurn(
        database: ElymBotDatabase,
        sessionId: String,
        expectedTurnCount: Int,
    ) {
        withTimeout(15_000L) {
            database.turnDao().observeForSession(sessionId).first { turns ->
                turns.size >= expectedTurnCount && turns.lastOrNull()?.status == "COMPLETED"
            }
        }
    }

    private fun testPersona() = PersonaEntity(
        id = "notification-persona-${UUID.randomUUID()}",
        name = "Notification fixture",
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
    )

    private object FixtureModelGateway : ModelGateway {
        override suspend fun listModels(serviceId: String): List<String> = emptyList()

        override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
            model = model,
            availability = CapabilityStatus.UNKNOWN,
            vision = CapabilityStatus.UNKNOWN,
            structuredToolCalls = CapabilityStatus.UNKNOWN,
        )

        override suspend fun complete(request: ModelRequest) = ModelResponse("", ModelFinishReason.STOP)
    }

    private class FakePlatformInboundRuntimeAccess(
        private val identity: ToolInstallationIdentity,
        private val handle: PlatformPluginHandle,
    ) : PlatformInboundRuntimeAccess {
        override fun isActive(identity: ToolInstallationIdentity): Boolean = identity == this.identity

        override suspend fun <Result> withActivePlatformHandle(
            identity: ToolInstallationIdentity,
            action: suspend (PlatformPluginHandle) -> Result,
        ): Result? = if (isActive(identity)) action(handle) else null
    }

    private class FakeQqPlatformHandle(
        settings: QqPlatformSettings,
    ) : PlatformPluginHandle, QqPlatformSettingsHandle {
        override val platformId: String = "qq"
        private val mutableState = MutableStateFlow(
            PlatformRuntimeState(phase = PlatformRuntimePhase.CONNECTED, accountId = "bot-account"),
        )
        override val state = mutableState.asStateFlow()
        private val mutableSettings = MutableStateFlow(QqPlatformSettingsSnapshot(revision = 1, settings = settings))
        override val settings = mutableSettings.asStateFlow()
        override val toolSources: List<ToolSource> = emptyList()

        override suspend fun start(runtimeHost: PlatformRuntimeHost, inboundSink: PlatformInboundSink) = Unit
        override suspend fun stop() = Unit
        override suspend fun refreshLogin() = Unit
        override suspend fun reconnect() = Unit
        override suspend fun logout() = Unit
        override suspend fun send(request: PlatformOutboundMessage) = PlatformDeliveryResult.Delivered()
        override suspend fun copyMedia(
            reference: com.elymbot.core.contract.MediaResourceReference,
            destination: OutputStream,
            maxBytes: Long,
        ) = PlatformMediaReadResult.NotFound

        override suspend fun updateSettings(
            expectedRevision: Long,
            settings: QqPlatformSettings,
        ): QqPlatformSettingsUpdateResult {
            val current = mutableSettings.value
            if (current.revision != expectedRevision) return QqPlatformSettingsUpdateResult.Conflict(current)
            val saved = QqPlatformSettingsSnapshot(current.revision + 1, settings)
            mutableSettings.value = saved
            return QqPlatformSettingsUpdateResult.Saved(saved)
        }

        override fun close() = Unit
    }
}
