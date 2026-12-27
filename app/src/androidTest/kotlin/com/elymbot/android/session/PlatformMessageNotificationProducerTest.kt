package com.elymbot.android.session

import android.content.Context
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.R
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.CheckpointEntity
import com.elymbot.android.data.ConversationEntity
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PlatformConversationBindingEntity
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.android.data.PlatformOwnerBindingEntity
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.QqObservedCandidateEntity
import com.elymbot.android.data.ReplyDeliveryStatus
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.ScheduledTaskRunInboxEntity
import com.elymbot.android.data.TurnEntity
import com.elymbot.android.data.platformConversationScopeId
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
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformMessageAuthorship
import com.elymbot.core.contract.PlatformCapabilities
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundSink
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PlatformRuntimeHost
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformSceneCapability
import com.elymbot.core.contract.PlatformSegmentType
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
        val scheduledRunId = "notification-scheduled-$token"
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
                                runId = scheduledRunId,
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
                                status = ScheduledTaskRunStatus.RUNNING.name,
                                sessionId = request.sessionId,
                                turnSequence = request.turnSequence,
                                updatedAtEpochMillis = now,
                            ),
                        )
                        check(
                            database.scheduledTaskRunInboxDao().finish(
                                runId = scheduledRunId,
                                status = ScheduledTaskRunStatus.SUCCEEDED.name,
                                failureKind = null,
                                receiptPending = false,
                                now = now,
                            ) == 1,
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
            assertEquals("hello", committedEvent.content?.body)
            assertEquals("Notification fixture", committedEvent.content?.personaName)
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
            assertEquals(listOf("notification reply 1", "notification reply 2"), deliveredEvents.map { it.content?.body })
            assertEquals(
                context.getString(R.string.platform_message_notification_scheduled_result),
                deliveredEvents.last().content?.scheduledTaskName,
            )
            assertEquals("", database.scheduledTaskRunInboxDao().get(scheduledRunId)?.title)
            assertTrue(deliveredEvents.all { it.content?.personaName == "Notification fixture" })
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

            val currentMain = requireNotNull(database.conversationDao().get(session.id))
            val unknownTurnSequence = currentMain.nextTurnSequence
            val unknownExecutionId = "notification-unknown-execution-$token"
            val unknownAttemptId = "notification-unknown-attempt-$token"
            val now = System.currentTimeMillis()
            database.turnDao().insert(
                TurnEntity(
                    sessionId = session.id,
                    sequence = unknownTurnSequence,
                    executionId = unknownExecutionId,
                    attemptId = unknownAttemptId,
                    status = "RUNNING",
                    startedAt = now,
                    finishedAt = null,
                    personaId = currentMain.personaId,
                    personaName = "Notification fixture",
                    personaPrompt = "",
                    primaryServiceId = null,
                    primaryModelId = null,
                    visionServiceId = null,
                    visionModelId = null,
                    failureKind = null,
                    retryable = false,
                ),
            )
            val unknownSubmitter = RoomReplySubmitter(
                database = database,
                targetSnapshotProvider = ReplyTargetSnapshotProvider {
                    ReplyTargetSnapshot(
                        targets = listOf(
                            ReplyDeliveryTarget(
                                targetKey = "qq:owner",
                                kind = com.elymbot.android.data.ReplyDeliveryTargetKind.PLATFORM,
                                route = MessageRoute("qq", "private:owner", "bot-account", "owner"),
                                installationIdentity = platformIdentity,
                            ),
                        ),
                        historyVisibilityTargetKey = "qq:owner",
                    )
                },
            )
            val unknownSubmission = unknownSubmitter.submit(
                ReplySubmission(
                    context = ReplySubmissionContext(
                        sessionId = session.id,
                        executionId = unknownExecutionId,
                        attemptId = unknownAttemptId,
                        turnSequence = unknownTurnSequence,
                        toolStepOrdinal = 0,
                        toolCallOrdinal = 0,
                        toolCallId = "notification-unknown-$token",
                    ),
                    messages = listOf(ReplyMessage("unknown external body", suggestedDelayMillis = 0)),
                ),
            )
            val unknownMessageId = (unknownSubmission as ReplySubmissionResult.Accepted).messageIds.single()
            val unknownDelivery = database.replyDeliveryDao().forMessage(unknownMessageId).single()
            assertEquals(1, database.replyDeliveryDao().markSending(unknownDelivery.id, now))
            assertEquals(
                1,
                database.replyDeliveryDao().resolveAttempt(
                    id = unknownDelivery.id,
                    status = ReplyDeliveryStatus.UNKNOWN.name,
                    remoteMessageId = null,
                    failureCode = "timeout-after-send",
                    now = now + 1,
                ),
            )
            var unknownProjectionCallback = false
            val projectedUnknown = repository.projectDeliveredHistoryMessageWithNotification(
                session.id,
                unknownMessageId,
            ) { unknownProjectionCallback = true }
            assertFalse("An unknown external effect is not a delivered transcript projection", projectedUnknown)
            assertFalse("Unknown external delivery must not emit a notification callback", unknownProjectionCallback)
            assertEquals("OUTBOX", database.messageDao().get(unknownMessageId)?.category)
            assertEquals("Unknown delivery must not add a notification event", 3, events.value.size)
        } finally {
            serviceJob.cancelAndJoin()
            database.close()
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun ownerAndGroupInboundNotificationsUseScopedDisplayNamesAndKeepAttachmentLabels() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val token = UUID.randomUUID().toString()
        val historyRoot = File(context.cacheDir, "notification-identity-history-$token")
        val assetsRoot = File(context.cacheDir, "notification-identity-assets-$token")
        val serviceJob = SupervisorJob()
        val serviceScope = CoroutineScope(serviceJob + Dispatchers.IO)
        val events = MutableStateFlow<List<PlatformMessageNotificationEvent>>(emptyList())
        val identity = ToolInstallationIdentity("qq", "notification-identity-instance-$token")
        val accountId = "100001"
        val ownerId = "200002"
        val groupId = "300003"
        val memberId = "400004"
        val notificationCapabilities = PlatformCapabilities(
            accountTypes = setOf(PlatformAccountType.BOT),
            scenes = mapOf(
                PlatformMessageScene.PRIVATE to PlatformSceneCapability(
                    receive = true,
                    send = true,
                    reply = true,
                    segmentTypes = setOf(PlatformSegmentType.TEXT, PlatformSegmentType.IMAGE, PlatformSegmentType.FILE, PlatformSegmentType.MENTION),
                ),
                PlatformMessageScene.GROUP to PlatformSceneCapability(
                    receive = true,
                    send = true,
                    reply = true,
                    segmentTypes = setOf(PlatformSegmentType.TEXT, PlatformSegmentType.IMAGE, PlatformSegmentType.FILE, PlatformSegmentType.MENTION),
                ),
            ),
        )
        val imageBytes = ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            try {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                bitmap.recycle()
            }
            output.toByteArray()
        }
        val inboundHandle = FakeQqPlatformHandle(
            settings = QqPlatformSettings(whitelistEnabled = false),
            mediaContents = mapOf("private-resource-id" to imageBytes),
            accountId = accountId,
            capabilities = notificationCapabilities,
        )
        val repository = ElymBotDataRepository(
            context = context,
            database = database,
            assets = PrivateAssetStore(context, root = assetsRoot),
            historyStore = JsonlSessionHistoryStore(historyRoot),
        )

        try {
            database.personaDao().insert(testPersona())
            repository.initialize()
            val mainSession = requireNotNull(database.conversationDao().getMain())
            val hostPolicies = PlatformAccountPolicyStore(database)
            requireNotNull(hostPolicies.save(
                identity,
                accountId,
                null,
                platformAccountDefaults(PlatformAccountType.BOT).copy(
                    rules = PlatformAdmissionRules(whitelistEnabled = false),
                ),
            ))
            database.modelConfigurationDao().upsertService(
                ModelServiceEntity(
                    id = "notification-identity-model-service",
                    provider = "fixture",
                    name = "Notification identity fixture",
                    baseUrl = "http://127.0.0.1:1",
                    modelId = "notification-identity-fixture",
                    catalogValue = "",
                ),
            )
            database.modelConfigurationDao().upsertAssignment(
                ModelAssignmentEntity(ModelRole.Text.name, "notification-identity-model-service", "notification-identity-fixture"),
            )
            database.platformRouteDao().upsertOwnerBinding(
                PlatformOwnerBindingEntity(
                    pluginId = "qq",
                    installationInstanceId = identity.instanceId,
                    channelId = "qq",
                    accountId = accountId,
                    conversationId = "private:$ownerId",
                    actorId = ownerId,
                    updatedAtEpochMillis = System.currentTimeMillis(),
                ),
            )
            database.qqObservedCandidateDao().insertIfMissing(
                observedQqCandidate(identity, "PRIVATE", "", ownerId, "Owner display name", accountId),
            )
            database.qqObservedCandidateDao().insertIfMissing(
                observedQqCandidate(identity, "GROUP", "", groupId, "Group display name", accountId),
            )
            database.qqObservedCandidateDao().insertIfMissing(
                observedQqCandidate(identity, "GROUP_MEMBER", groupId, memberId, "Group member name", accountId),
            )

            val service = ElymBotSessionService(
                context = context,
                repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = FixtureModelGateway,
                agentRuntime = AgentRuntime { request ->
                    flow {
                        emit(AgentEvent.Finished(request.executionId, request.attemptId, AgentTerminalStatus.COMPLETED))
                    }
                },
                commandParser = SlashCommandParser { _, _ -> CommandParseResult.NotCommand },
                scope = serviceScope,
                platformInboundRuntimeAccess = FakePlatformInboundRuntimeAccess(identity, inboundHandle),
                notificationEventSink = { event -> events.update { it + event } },
            )
            service.observePlatformAccount(identity, inboundHandle.state)
            service.awaitPlatformAccountVerification(identity, inboundHandle.state, accountId)
            val sink = service.HostPlatformInboundSink(identity, inboundHandle.platformId, inboundHandle.state)
            val ownerMessageId = "notification-owner-$token"
            val ownerRoute = MessageRoute(
                "qq", "private:$ownerId", accountId, ownerId, identity, PlatformMessageScene.PRIVATE,
            )
            val ownerEnvelope = PlatformInboundEnvelope(
                message = AgentMessage(
                    messageId = ownerMessageId,
                    origin = ownerRoute,
                    target = ownerRoute,
                    segments = listOf(AgentMessageSegment.Text("owner private body")),
                ),
                processing = PlatformInboundProcessing.TRIGGER_AGENT,
                historyVisibility = PlatformHistoryVisibility.PRIVATE,
                authorship = PlatformMessageAuthorship.OTHER,
            )
            assertEquals(PlatformInboundResult.Accepted, sink.accept(ownerEnvelope))
            val ownerEventBatch = withTimeout(5_000L) {
                events.first { list -> list.any { it.origin == PlatformNotificationEventOrigin.LIVE_INBOUND && it.content?.body == "owner private body" } }
            }
            val ownerEvent = ownerEventBatch.single { it.origin == PlatformNotificationEventOrigin.LIVE_INBOUND && it.content?.body == "owner private body" }
            assertEquals(mainSession.id, ownerEvent.sessionId)
            assertEquals("Notification fixture", ownerEvent.content?.personaName)
            assertEquals("Owner display name", ownerEvent.content?.conversationName)
            assertEquals("Owner display name", ownerEvent.content?.senderName)
            assertEquals("owner private body", ownerEvent.content?.body)

            val groupMessageId = "notification-group-$token"
            val groupOrigin = MessageRoute(
                "qq", "group:$groupId", accountId, memberId, identity, PlatformMessageScene.GROUP,
            )
            val groupEnvelope = PlatformInboundEnvelope(
                message = AgentMessage(
                    messageId = groupMessageId,
                    origin = groupOrigin,
                    target = groupOrigin.copy(actorId = null),
                    segments = listOf(
                        AgentMessageSegment.Text("group message body ".repeat(40)),
                        AgentMessageSegment.Mention(accountId),
                        AgentMessageSegment.Image(
                            MediaResourceReference("private-resource-id", "image/png", "private-original-name.png", 12L)
                                .copy(scope = groupOrigin),
                        ),
                        AgentMessageSegment.File(
                            MediaResourceReference("private-file-resource", "application/pdf", "private-report.pdf", 24L)
                                .copy(scope = groupOrigin),
                        ),
                    ),
                ),
                processing = PlatformInboundProcessing.TRIGGER_AGENT,
                historyVisibility = PlatformHistoryVisibility.GROUP_MEMBER,
                authorship = PlatformMessageAuthorship.OTHER,
            )
            assertEquals(PlatformInboundResult.Accepted, sink.accept(groupEnvelope))
            val groupEventBatch = withTimeout(5_000L) {
                events.first { list -> list.any { it.origin == PlatformNotificationEventOrigin.LIVE_INBOUND && it.content?.senderName == "Group member name" } }
            }
            val groupEvent = groupEventBatch.single { it.origin == PlatformNotificationEventOrigin.LIVE_INBOUND && it.content?.senderName == "Group member name" }
            val persistedGroupInbound = requireNotNull(
                database.platformRouteDao().getInbound(
                    pluginId = "qq",
                    channelId = "qq",
                    accountId = accountId,
                    conversationId = groupOrigin.conversationId,
                    messageId = groupMessageId,
                ),
            )
            assertEquals(persistedGroupInbound.id, groupEvent.eventId)
            assertEquals(persistedGroupInbound.sessionId, groupEvent.sessionId)
            assertEquals("Group display name", groupEvent.content?.conversationName)
            assertEquals("Group member name", groupEvent.content?.senderName)
            assertTrue(groupEvent.content?.isGroupConversation == true)
            val groupBinding = requireNotNull(database.platformRouteDao().getForSession(groupEvent.sessionId))
            assertEquals(platformConversationScopeId(identity, groupOrigin, false), groupBinding.conversationId)
            assertEquals(memberId, groupBinding.actorId)
            val persistedSegments = database.platformRouteDao().inboundSegments(persistedGroupInbound.id)
            assertEquals(listOf("TEXT", "STRUCTURED", "IMAGE", "FILE"), persistedSegments.map { it.kind })
            assertTrue(persistedSegments.single { it.kind == "IMAGE" }.privatePath != null)
            assertEquals("IMAGE_READY", persistedSegments.single { it.kind == "IMAGE" }.projectionStatus)
            val expectedAttachmentLabels = listOf(
                context.getString(R.string.platform_message_notification_attachment_image),
                context.getString(R.string.platform_message_notification_attachment_file),
            ).joinToString(separator = " · ")
            assertTrue(groupEvent.content?.body?.endsWith(" · $expectedAttachmentLabels") == true)
            assertFalse(groupEvent.content?.body.orEmpty().contains("private-original-name.png"))
            assertFalse(groupEvent.content?.body.orEmpty().contains("private-report.pdf"))
        } finally {
            serviceJob.cancelAndJoin()
            database.close()
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    private fun observedQqCandidate(
        identity: ToolInstallationIdentity,
        kind: String,
        scopeId: String,
        candidateId: String,
        displayName: String,
        accountId: String = "bot-account",
    ) = QqObservedCandidateEntity(
        pluginId = "qq",
        channelId = "qq",
        accountId = accountId,
        installationInstanceId = identity.instanceId,
        candidateKind = kind,
        scopeId = scopeId,
        candidateId = candidateId,
        displayName = displayName,
    )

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

    internal object FixtureModelGateway : ModelGateway {
        override suspend fun listModels(serviceId: String): List<String> = emptyList()

        override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
            model = model,
            availability = CapabilityStatus.UNKNOWN,
            vision = CapabilityStatus.UNKNOWN,
            structuredToolCalls = CapabilityStatus.UNKNOWN,
        )

        override suspend fun complete(request: ModelRequest) = ModelResponse("", ModelFinishReason.STOP)
    }

    internal class FakePlatformInboundRuntimeAccess(
        private val identity: ToolInstallationIdentity,
        private val handle: PlatformPluginHandle,
    ) : PlatformInboundRuntimeAccess {
        override fun isActive(identity: ToolInstallationIdentity): Boolean = identity == this.identity

        override suspend fun <Result> withActivePlatformHandle(
            identity: ToolInstallationIdentity,
            action: suspend (PlatformPluginHandle) -> Result,
        ): Result? = if (isActive(identity)) action(handle) else null
    }

    internal class FakeQqPlatformHandle(
        settings: QqPlatformSettings,
        private val mediaContents: Map<String, ByteArray> = emptyMap(),
        private val accountId: String = "bot-account",
        override val capabilities: PlatformCapabilities = PlatformCapabilities(),
    ) : PlatformPluginHandle, QqPlatformSettingsHandle {
        override val platformId: String = "qq"
        private val mutableState = MutableStateFlow(
            PlatformRuntimeState(phase = PlatformRuntimePhase.CONNECTED, accountId = accountId),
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
        ): PlatformMediaReadResult {
            val bytes = mediaContents[reference.resourceId] ?: return PlatformMediaReadResult.NotFound
            if (bytes.size.toLong() > maxBytes) return PlatformMediaReadResult.TooLarge
            destination.write(bytes)
            return PlatformMediaReadResult.Copied(
                contentType = reference.mediaType,
                sizeBytes = bytes.size.toLong(),
                displayName = reference.displayName,
            )
        }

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

/** Real Room and SessionService notification producer shared by device-level notification tests. */
internal class PlatformNotificationProducerDeviceFixture private constructor(
    private val context: Context,
    private val database: ElymBotDatabase,
    private val repository: ElymBotDataRepository,
    private val service: ElymBotSessionService,
    private val serviceJob: kotlinx.coroutines.Job,
    private val historyRoot: File,
    private val assetsRoot: File,
    private val inboundSink: PlatformInboundSink,
    val sessionId: String,
    val events: MutableStateFlow<List<PlatformMessageNotificationEvent>>,
) {
    suspend fun acceptLiveInbound(messageId: String, body: String): PlatformMessageNotificationEvent {
        val before = events.value.size
        val accepted = inboundSink.accept(liveEnvelope(messageId, body))
        assertEquals(PlatformInboundResult.Accepted, accepted)
        return withTimeout(5_000L) {
            events.first { list ->
                list.drop(before).any { event ->
                    event.origin == PlatformNotificationEventOrigin.LIVE_INBOUND &&
                        event.sessionId == sessionId && event.content?.body == body
                }
            }.drop(before).first { event ->
                event.origin == PlatformNotificationEventOrigin.LIVE_INBOUND &&
                    event.sessionId == sessionId && event.content?.body == body
            }
        }
    }

    suspend fun sendAndAwaitConfirmedReply(requestText: String): PlatformMessageNotificationEvent {
        val previousCount = events.value.count { event ->
            event.origin == PlatformNotificationEventOrigin.REPLY_DELIVERY && event.sessionId == sessionId
        }
        service.send(sessionId, requestText, null)
        return withTimeout(15_000L) {
            events.first { list ->
                list.count { event ->
                    event.origin == PlatformNotificationEventOrigin.REPLY_DELIVERY &&
                        event.sessionId == sessionId && event.state == PlatformNotificationEventState.DELIVERED
                } > previousCount
            }.last { event ->
                event.origin == PlatformNotificationEventOrigin.REPLY_DELIVERY &&
                    event.sessionId == sessionId && event.state == PlatformNotificationEventState.DELIVERED
            }
        }
    }

    suspend fun close() {
        serviceJob.cancelAndJoin()
        database.close()
        historyRoot.deleteRecursively()
        assetsRoot.deleteRecursively()
    }

    companion object {
        suspend fun create(
            context: Context,
            personaId: String,
            sessionId: String,
            notificationEventSink: (PlatformMessageNotificationEvent) -> Unit,
        ): PlatformNotificationProducerDeviceFixture {
            val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            val token = UUID.randomUUID().toString()
            val historyRoot = File(context.cacheDir, "notification-device-history-$token")
            val assetsRoot = File(context.cacheDir, "notification-device-assets-$token")
            val serviceJob = SupervisorJob()
            val serviceScope = CoroutineScope(serviceJob + Dispatchers.IO)
            val events = MutableStateFlow<List<PlatformMessageNotificationEvent>>(emptyList())
            val identity = ToolInstallationIdentity("qq", "notification-device-$token")
            val handle = PlatformMessageNotificationProducerTest.FakeQqPlatformHandle(
                QqPlatformSettings(whitelistEnabled = false),
            )
            val runtimeAccess = PlatformMessageNotificationProducerTest.FakePlatformInboundRuntimeAccess(identity, handle)
            lateinit var repository: ElymBotDataRepository
            lateinit var service: ElymBotSessionService
            try {
                database.personaDao().insert(
                    PersonaEntity(
                        id = personaId,
                        name = "Notification device fixture",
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
                repository = ElymBotDataRepository(
                    context = context,
                    database = database,
                    assets = PrivateAssetStore(context, root = assetsRoot),
                    historyStore = JsonlSessionHistoryStore(historyRoot),
                )
                repository.initialize()
                val now = System.currentTimeMillis()
                if (sessionId == MAIN_SESSION_ID) {
                    database.platformRouteDao().upsertOwnerBinding(
                        PlatformOwnerBindingEntity(
                            pluginId = "qq",
                            installationInstanceId = identity.instanceId,
                            channelId = "qq",
                            accountId = "bot-account",
                            conversationId = "private:owner",
                            actorId = "owner",
                            ownerBound = true,
                            autoGrantedPrivatePermission = false,
                            updatedAtEpochMillis = now,
                        ),
                    )
                } else {
                    val checkpointId = "empty:$sessionId"
                    database.conversationDao().insert(
                        ConversationEntity(
                            id = sessionId,
                            kind = "DEDICATED",
                            personaId = personaId,
                            title = null,
                            mainKey = null,
                            currentCheckpointId = checkpointId,
                            nextTurnSequence = 1,
                            unread = false,
                            createdAt = now,
                            lastActivityAt = now,
                        ),
                    )
                    database.checkpointDao().insert(
                        CheckpointEntity(checkpointId, sessionId, 1, 0, 1, now),
                    )
                    database.platformRouteDao().insertBinding(
                        PlatformConversationBindingEntity(
                            pluginId = "qq",
                            installationInstanceId = identity.instanceId,
                            channelId = "qq",
                            accountId = "bot-account",
                            conversationId = "private:owner",
                            actorId = "owner",
                            sessionId = sessionId,
                            historyVisibility = PlatformHistoryVisibility.PRIVATE.name,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                    )
                }
                database.modelConfigurationDao().upsertService(
                    ModelServiceEntity(
                        id = "notification-device-model-service",
                        provider = "fixture",
                        name = "Notification device fixture",
                        baseUrl = "http://127.0.0.1:1",
                        modelId = "notification-device-fixture",
                        catalogValue = "",
                    ),
                )
                database.modelConfigurationDao().upsertAssignment(
                    ModelAssignmentEntity(
                        ModelRole.Text.name,
                        "notification-device-model-service",
                        "notification-device-fixture",
                    ),
                )
                val replyOrdinal = AtomicInteger()
                val runtime = AgentRuntime { request ->
                    flow {
                        val ordinal = replyOrdinal.incrementAndGet()
                        val result = request.replySubmitter.submit(
                            ReplySubmission(
                                context = ReplySubmissionContext(
                                    sessionId = request.sessionId,
                                    executionId = request.executionId,
                                    attemptId = request.attemptId,
                                    turnSequence = request.turnSequence,
                                    toolStepOrdinal = 0,
                                    toolCallOrdinal = 0,
                                    toolCallId = "notification-device-reply-$ordinal",
                                ),
                                messages = listOf(
                                    ReplyMessage("Confirmed reply $ordinal", suggestedDelayMillis = 0),
                                ),
                            ),
                        )
                        check(result is ReplySubmissionResult.Accepted)
                        emit(AgentEvent.Finished(request.executionId, request.attemptId, AgentTerminalStatus.COMPLETED))
                    }
                }
                service = ElymBotSessionService(
                    context = context,
                    repository = repository,
                    connectionProvider = RoomModelServiceConnectionProvider(repository),
                    modelGateway = PlatformMessageNotificationProducerTest.FixtureModelGateway,
                    agentRuntime = runtime,
                    commandParser = SlashCommandParser { _, _ -> CommandParseResult.NotCommand },
                    scope = serviceScope,
                    platformInboundRuntimeAccess = runtimeAccess,
                    notificationEventSink = { event ->
                        events.update { it + event }
                        notificationEventSink(event)
                    },
                )
                val inboundSink = service.HostPlatformInboundSink(identity, handle.platformId, handle.state)
                return PlatformNotificationProducerDeviceFixture(
                    context = context,
                    database = database,
                    repository = repository,
                    service = service,
                    serviceJob = serviceJob,
                    historyRoot = historyRoot,
                    assetsRoot = assetsRoot,
                    inboundSink = inboundSink,
                    sessionId = sessionId,
                    events = events,
                )
            } catch (failure: Throwable) {
                serviceJob.cancel()
                database.close()
                historyRoot.deleteRecursively()
                assetsRoot.deleteRecursively()
                throw failure
            }
        }

        private fun liveEnvelope(messageId: String, body: String) = PlatformInboundEnvelope(
            message = AgentMessage(
                messageId = messageId,
                origin = MessageRoute("qq", "private:owner", "bot-account", "owner"),
                target = MessageRoute("qq", "private:owner", "bot-account", "owner"),
                segments = listOf(AgentMessageSegment.Text(body)),
            ),
            processing = PlatformInboundProcessing.TRIGGER_AGENT,
            historyVisibility = PlatformHistoryVisibility.PRIVATE,
        )

        private const val MAIN_SESSION_ID = "main"
    }
}
