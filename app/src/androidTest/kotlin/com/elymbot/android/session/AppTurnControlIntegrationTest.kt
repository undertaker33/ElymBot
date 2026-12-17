package com.elymbot.android.session

import android.content.Context
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentMessage
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.MessageEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.SESSION_CONTROL_ACTION_ANSWER
import com.elymbot.android.data.SESSION_CONTROL_ACTION_PAUSE
import com.elymbot.android.data.SESSION_CONTROL_ACTION_RESUME
import com.elymbot.android.data.SESSION_CONTROL_ACTION_STEER
import com.elymbot.android.data.SESSION_CONTROL_STATUS_OBSERVED
import com.elymbot.android.data.SESSION_CONTROL_STATUS_PROJECTED
import com.elymbot.android.ui.UiIssue
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ModelRole as UiModelRole
import com.elymbot.android.ui.UiServiceException
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.AgentContinuationSuspension
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelRole
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.ReplyRejectionCode
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ReplySubmissionResult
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
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppTurnControlIntegrationTest {
    @Test
    fun restartProjectsControlsForTheOwnerAtTheirRecordedPosition() = runBlocking {
        val identity = ToolInstallationIdentity("qq", "installed-owner")
        val handle = PlatformMessageNotificationProducerTest.FakeQqPlatformHandle(
            QqPlatformSettings(whitelistEnabled = false),
        )
        val access = PlatformMessageNotificationProducerTest.FakePlatformInboundRuntimeAccess(identity, handle)
        val gateway = PausingTurnControlModelGateway()
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fixture = newSessionFixture(gateway, firstScope, access)
        val session = fixture.mainSessionId
        val routes = fixture.database.platformRouteDao()
        try {
            routes.upsertOwnerBinding(com.elymbot.android.data.PlatformOwnerBindingEntity(
                "qq", identity.instanceId, "qq", "bot-account", "private:first", "first",
                updatedAtEpochMillis = System.currentTimeMillis(),
            ))
            fixture.service.send(session, "Original", null)
            withTimeout(10_000) { gateway.firstRequest.await() }
            withTimeout(10_000) { fixture.service.conversation(session).first { it.canPauseTurn } }
            fixture.service.pauseTurn(session)
            withTimeout(10_000) { fixture.service.conversation(session).first { it.canResumeTurn } }
            val key = requireNotNull(fixture.repository.continuationStore.summary(session)).executionKey
            val route = MessageRoute("qq", "private:first", "bot-account", "first")
            val envelope = PlatformInboundEnvelope(
                message = AgentMessage(
                    messageId = "first-resume", origin = route, target = route,
                    segments = listOf(AgentMessageSegment.Text("继续")),
                ),
                processing = PlatformInboundProcessing.TRIGGER_AGENT,
                historyVisibility = PlatformHistoryVisibility.PRIVATE,
            )
            val sink = fixture.service.HostPlatformInboundSink(identity, "qq", handle.state)
            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope))
            withTimeout(10_000) { gateway.secondRequest.await() }
            withTimeout(10_000) { fixture.service.conversation(session).first { it.canPauseTurn } }
            fixture.service.pauseTurn(session)
            withTimeout(10_000) { fixture.service.conversation(session).first { it.canResumeTurn } }
            val first = requireNotNull(routes.ownerTakeover(session, key.turnSequence, key.executionId, key.attemptId))
            val controls = fixture.database.sessionControlIntentDao()
            val firstIntent = requireNotNull(controls.get(first.id))
            firstScope.cancel()
            firstScope.coroutineContext[Job]?.join()

            // Persist the crash boundary after an App resume and a second owner's accepted controls.
            val now = System.currentTimeMillis()
            controls.insert(firstIntent.copy(
                controlId = "app-resume", principalChannelId = "app", principalConversationId = session,
                principalAccountId = null, principalActorId = "local-user", action = "RESUME",
                status = "OBSERVED", messageText = null, createdAtEpochMillis = now,
            ))
            val second = first.copy(
                id = "second-owner", messageId = "second-resume", conversationId = "private:second",
                actorId = "second", targetConversationId = "private:second", targetActorId = "second",
            )
            routes.upsertOwnerBinding(com.elymbot.android.data.PlatformOwnerBindingEntity(
                "qq", identity.instanceId, "qq", "bot-account", "private:second", "second",
                updatedAtEpochMillis = now,
            ))
            routes.insertInbound(second)
            val secondIntent = firstIntent.copy(
                controlId = second.id, principalConversationId = second.conversationId,
                principalActorId = second.actorId, status = "ACCEPTED", messageText = "继续",
                createdAtEpochMillis = now + 1,
            )
            suspend fun reserve(id: String) {
                fixture.database.messageDao().insert(MessageEntity(
                    id, session, key.turnSequence, fixture.database.messageDao().nextIndex(session, key.turnSequence),
                    "ANCHOR", "", "POSITION_ANCHOR", null, null,
                ))
            }
            reserve(second.id)
            controls.insert(secondIntent)
            reserve("second-steer")
            controls.insert(secondIntent.copy(
                controlId = "second-steer", action = "STEER", messageText = "New owner direction",
                createdAtEpochMillis = now + 2,
            ))
            reserve("old-owner-steer")
            controls.insert(firstIntent.copy(
                controlId = "old-owner-steer", action = "STEER", status = "ACCEPTED",
                messageText = "Old owner direction", createdAtEpochMillis = now + 3,
            ))
            val repository = ElymBotDataRepository(
                ApplicationProvider.getApplicationContext<Context>(), fixture.database, historyStore = fixture.history,
            )
            val restoredGateway = PausingTurnControlModelGateway()
            val runtime = ReActAgentRuntime(
                restoredGateway, ContextCompiler(fixture.history, fixture.history, restoredGateway), fixture.history,
                continuationStore = repository.continuationStore,
            )
            val service = ElymBotSessionService(
                ApplicationProvider.getApplicationContext(), repository, RoomModelServiceConnectionProvider(repository),
                restoredGateway, runtime, DefaultSlashCommandParser(), scope = secondScope,
            )
            withTimeout(10_000) { service.conversation(session).first { it.canResumeTurn } }
            // The public resume entry reconciles accepted controls before changing the phase.
            service.resumeTurn(session)
            assertEquals("PROJECTED", controls.get(second.id)?.status)
            assertEquals("PROJECTED", controls.get("second-steer")?.status)
            assertEquals("UNKNOWN", controls.get("old-owner-steer")?.status)
            assertEquals(1, fixture.history.messages(session).count { it.id == second.id })
            assertEquals(1, fixture.history.messages(session).count { it.id == "second-steer" })
            assertEquals(0, fixture.history.messages(session).count { it.id == "old-owner-steer" })
            service.stop(session)
        } finally {
            firstScope.cancel()
            firstScope.coroutineContext[Job]?.join()
            secondScope.cancel()
            secondScope.coroutineContext[Job]?.join()
            fixture.database.close()
            fixture.historyDirectory.deleteRecursively()
        }
    }

    @Test
    fun ownerPrivateContinueResumesTheSameAppAttemptAndSurvivesAnotherPause() = runBlocking {
        val identity = ToolInstallationIdentity("qq", "installed-owner")
        val handle = PlatformMessageNotificationProducerTest.FakeQqPlatformHandle(
            QqPlatformSettings(whitelistEnabled = true, allowedPrivateUserIds = setOf("owner")),
        )
        val access = PlatformMessageNotificationProducerTest.FakePlatformInboundRuntimeAccess(identity, handle)
        val gateway = PausingTurnControlModelGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fixture = newSessionFixture(gateway, scope, access)
        val session = fixture.mainSessionId
        val routes = fixture.database.platformRouteDao()
        val owner = com.elymbot.android.data.PlatformOwnerBindingEntity(
            "qq", identity.instanceId, "qq", "bot-account", "private:owner", "owner",
            updatedAtEpochMillis = System.currentTimeMillis(),
        )
        val sink = fixture.service.HostPlatformInboundSink(identity, handle.platformId, handle.state)
        val route = MessageRoute("qq", "private:owner", "bot-account", "owner")
        val envelope = PlatformInboundEnvelope(
            message = AgentMessage(
                messageId = "resume-1", origin = route, target = route,
                segments = listOf(AgentMessageSegment.Text("继续")),
            ),
            processing = PlatformInboundProcessing.TRIGGER_AGENT,
            historyVisibility = PlatformHistoryVisibility.PRIVATE,
        )
        try {
            routes.upsertOwnerBinding(owner)
            fixture.service.send(session, "Pause this turn", null)
            withTimeout(10_000) { gateway.firstRequest.await() }
            withTimeout(10_000) { fixture.service.conversation(session).first { it.canPauseTurn } }
            fixture.service.pauseTurn(session)
            withTimeout(10_000) { fixture.service.conversation(session).first { it.canResumeTurn } }
            val key = requireNotNull(fixture.repository.continuationStore.summary(session)).executionKey
            assertEquals(PlatformInboundResult.Accepted, sink.accept(envelope))
            withTimeout(10_000) { gateway.secondRequest.await() }
            assertEquals(PlatformInboundResult.Duplicate, sink.accept(envelope))
            val source = requireNotNull(routes.ownerTakeover(session, key.turnSequence, key.executionId, key.attemptId))
            assertEquals(route, source.authorizedOwnerRoute(identity, owner, handle))
            assertEquals(null, source.authorizedOwnerRoute(identity, owner.copy(ownerBound = false), handle))
            assertEquals(null, source.authorizedOwnerRoute(identity, owner.copy(accountId = "other"), handle))
            assertEquals(null, source.authorizedOwnerRoute(identity, owner.copy(actorId = "other"), handle))
            assertEquals(null, source.authorizedOwnerRoute(ToolInstallationIdentity("qq", "new"), owner, handle))
            assertEquals(null, routes.ownerTakeover(session, key.turnSequence, key.executionId, "other"))
            assertEquals(null, routes.getTurnRoute(session, key.turnSequence))
            assertEquals(1, fixture.history.messages(session).count { it.text == "继续" })
            val replyContext = ReplySubmissionContext(
                session, key.executionId, key.attemptId, key.turnSequence, 100, 0, "owner-reply",
            )
            val ownerReply = fixture.service.replySubmitter.submit(
                ReplySubmission(replyContext, listOf(ReplyMessage("Owner reply", 0))),
            ) as ReplySubmissionResult.Accepted
            val ownerDelivery = fixture.database.replyDeliveryDao().forMessage(ownerReply.messageIds.single()).single()
            assertEquals("PLATFORM", ownerDelivery.targetKind)
            assertEquals("owner", ownerDelivery.actorId)
            assertTrue(ownerDelivery.historyVisibilityGate)
            val pendingOwnerDelivery = fixture.database.replyDeliveryDao().pendingPlatformSnapshot()
                .single { it.delivery.id == ownerDelivery.id }
            assertTrue(fixture.service.isPlatformDeliveryStillAuthorized(pendingOwnerDelivery, identity, route, handle))
            routes.deleteOwnerBinding("qq", identity.instanceId, "bot-account")
            assertFalse(fixture.service.isPlatformDeliveryStillAuthorized(pendingOwnerDelivery, identity, route, handle))
            assertEquals(
                ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED),
                fixture.service.replySubmitter.submit(
                    ReplySubmission(replyContext.copy(toolCallId = "revoked", toolCallOrdinal = 1), listOf(ReplyMessage("Denied", 0))),
                ),
            )
            withTimeout(10_000) { fixture.service.conversation(session).first { it.canPauseTurn } }
            fixture.service.pauseTurn(session)
            withTimeout(10_000) { fixture.service.conversation(session).first { it.canResumeTurn } }
            assertEquals(key, fixture.repository.continuationStore.summary(session)?.executionKey)
            assertEquals(session, fixture.repository.continuationStore.read(key)?.turnInitiator?.route?.conversationId)
            fixture.service.resumeTurn(session)
            withTimeout(10_000) {
                while (fixture.history.messages(session).none { it.text == "Turn control completed." }) delay(20)
            }
            val appReply = fixture.database.messageDao().forTurn(session, key.turnSequence)
                .first { it.message.text == "Turn control completed." }.message
            assertEquals("APP_TRANSCRIPT", fixture.database.replyDeliveryDao().forMessage(appReply.id).single().targetKind)
            assertFalse(fixture.service.isPlatformDeliveryStillAuthorized(pendingOwnerDelivery, identity, route, handle))

            // Recreate the crash boundary with an accepted control and no JSONL projection.
            scope.cancel()
            scope.coroutineContext[Job]?.join()
            val recoveryDirectory = File(fixture.historyDirectory.parentFile, "owner-recovery-${UUID.randomUUID()}")
            try {
                val recoveryHistory = JsonlSessionHistoryStore(recoveryDirectory)
                fixture.history.messages(session).filter { it.id != source.id }.forEach { recoveryHistory.appendMessage(it) }
                val row = requireNotNull(fixture.database.messageDao().get(source.id))
                fixture.database.messageDao().update(row.copy(role = "USER", text = "继续", category = "PROJECTION_OUTBOX"))
                fixture.database.openHelper.writableDatabase.execSQL(
                    "UPDATE session_control_intents SET status = 'ACCEPTED', messageText = ? WHERE controlId = ?",
                    arrayOf("继续", source.id),
                )
                val recovered = ElymBotDataRepository(
                    ApplicationProvider.getApplicationContext<Context>(), fixture.database, historyStore = recoveryHistory,
                )
                recovered.reconcileHistoryProjectionOutbox(session)
                assertEquals(1, recoveryHistory.messages(session).count { it.id == source.id && it.text == "继续" })
                assertEquals("ACCEPTED", fixture.database.sessionControlIntentDao().get(source.id)?.status)
                assertEquals("POSITION_ANCHOR", fixture.database.messageDao().get(source.id)?.category)
            } finally {
                recoveryDirectory.deleteRecursively()
            }
        } finally {
            scope.cancel()
            scope.coroutineContext[Job]?.join()
            fixture.database.close()
            fixture.historyDirectory.deleteRecursively()
        }
    }

    @Test
    fun missingPinnedVisionServiceInterruptsRestorationBeforeModelRequest() = runBlocking {
        val gateway = PausingTurnControlModelGateway()
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fixture = newSessionFixture(gateway, firstScope)
        val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val sessionId = fixture.mainSessionId
        try {
            val config = fixture.database.modelConfigurationDao()
            val visionId = "vision-${UUID.randomUUID()}"
            config.upsertService(ModelServiceEntity(visionId, "test", "Vision", "https://vision.invalid/v1", "vision", "[]"))
            config.upsertAssignment(ModelAssignmentEntity(UiModelRole.Vision.name, visionId, "vision"))
            fixture.service.send(sessionId, "Pinned vision", null)
            withTimeout(10_000) { gateway.firstRequest.await() }
            withTimeout(10_000) { fixture.service.conversation(sessionId).first { it.canPauseTurn } }
            fixture.service.pauseTurn(sessionId)
            withTimeout(10_000) { fixture.service.conversation(sessionId).first { it.canResumeTurn } }
            firstScope.cancel()
            firstScope.coroutineContext[Job]?.join()
            config.deleteService(visionId)

            val repository = ElymBotDataRepository(
                ApplicationProvider.getApplicationContext<Context>(), fixture.database, historyStore = fixture.history,
            )
            val restoredGateway = PausingTurnControlModelGateway()
            val runtime = ReActAgentRuntime(
                restoredGateway, ContextCompiler(fixture.history, fixture.history, restoredGateway), fixture.history,
                continuationStore = repository.continuationStore,
            )
            val service = ElymBotSessionService(
                ApplicationProvider.getApplicationContext(), repository, RoomModelServiceConnectionProvider(repository),
                restoredGateway, runtime, DefaultSlashCommandParser(), scope = secondScope,
            )
            withTimeout(10_000) {
                while (fixture.database.turnDao().latest(sessionId)?.status == "RUNNING") delay(20)
            }
            assertEquals("INTERRUPTED", fixture.database.turnDao().latest(sessionId)?.status)
            assertEquals(null, repository.continuationStore.summary(sessionId))
            assertFalse(restoredGateway.firstRequest.isCompleted)
        } finally {
            firstScope.cancel()
            firstScope.coroutineContext[Job]?.join()
            secondScope.cancel()
            secondScope.coroutineContext[Job]?.join()
            fixture.database.close()
            fixture.historyDirectory.deleteRecursively()
        }
    }

    @Test
    fun pendingAskDeliveryIsReconciledWithoutResubmittingAfterRestart() = runBlocking {
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fixture = newSessionFixture(ConcurrentAskUserModelGateway(), firstScope)
        val sessionId = fixture.mainSessionId
        val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var restoredService: ElymBotSessionService? = null
        try {
            fixture.service.send(sessionId, ASK_USER_SESSION_MARKER, null)
            withTimeout(10_000) { fixture.service.conversation(sessionId).first { it.canAnswerAskUser } }
            val store = fixture.repository.continuationStore
            val slot = requireNotNull(store.summary(sessionId))
            val checkpoint = requireNotNull(store.read(slot.executionKey))
            val questionId = requireNotNull(checkpoint.lastDeliveredAskUserSubmissionId)
            assertTrue(store.commit(checkpoint.copy(
                checkpointId = UUID.randomUUID().toString(),
                suspension = AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING,
                pendingAskUserSubmissionId = questionId,
                pendingAskUserDeliveryConfirmed = false,
                lastDeliveredAskUserSubmissionId = null,
            )))
            firstScope.cancel()
            firstScope.coroutineContext[Job]?.join()
            assertEquals(AgentContinuationSuspension.ASK_USER_DELIVERY_PENDING, store.summary(sessionId)?.suspension)

            val repository = ElymBotDataRepository(
                ApplicationProvider.getApplicationContext<Context>(), fixture.database, historyStore = fixture.history,
            )
            val gateway = PausingTurnControlModelGateway()
            val runtime = ReActAgentRuntime(
                gateway, ContextCompiler(fixture.history, fixture.history, gateway), fixture.history,
                continuationStore = repository.continuationStore,
            )
            val service = ElymBotSessionService(
                ApplicationProvider.getApplicationContext(), repository, RoomModelServiceConnectionProvider(repository),
                gateway, runtime, DefaultSlashCommandParser(), scope = secondScope,
            )
            restoredService = service
            withTimeout(10_000) { service.conversation(sessionId).first { it.canAnswerAskUser } }
            val restored = requireNotNull(repository.continuationStore.summary(sessionId))
            assertEquals(slot.executionKey, restored.executionKey)
            assertEquals(AgentContinuationSuspension.WAITING_FOR_ANSWER, restored.suspension)
            assertFalse(gateway.firstRequest.isCompleted)
            assertEquals(1, fixture.history.messages(sessionId).count { it.id == questionId })
            service.stop(sessionId)
            assertEquals(null, repository.continuationStore.summary(sessionId))
        } finally {
            restoredService?.let { runCatching { it.stop(sessionId) } }
            firstScope.cancel()
            firstScope.coroutineContext[Job]?.join()
            secondScope.cancel()
            secondScope.coroutineContext[Job]?.join()
            fixture.database.close()
            fixture.historyDirectory.deleteRecursively()
        }
    }

    @Test
    fun dedicatedLocalRetryRestoresItsOriginalInitiatorAfterPause() = runBlocking {
        val gateway = PausingTurnControlModelGateway()
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fixture = newSessionFixture(gateway, firstScope)
        val sessionId = fixture.service.newSession(fixture.personaId)
        val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var restoredService: ElymBotSessionService? = null
        try {
            fixture.service.send(sessionId, "Dedicated retry", null)
            withTimeout(10_000) { gateway.firstRequest.await() }
            fixture.service.stop(sessionId)
            val stopped = requireNotNull(fixture.database.turnDao().latest(sessionId))
            fixture.database.turnDao().update(stopped.copy(status = "INTERRUPTED", retryable = true))
            fixture.service.retry(sessionId)
            withTimeout(10_000) { gateway.secondRequest.await() }
            withTimeout(10_000) { fixture.service.conversation(sessionId).first { it.canPauseTurn } }
            fixture.service.pauseTurn(sessionId)
            withTimeout(10_000) { fixture.service.conversation(sessionId).first { it.canResumeTurn } }
            val slot = requireNotNull(fixture.repository.continuationStore.summary(sessionId))
            val checkpoint = requireNotNull(fixture.repository.continuationStore.read(slot.executionKey))
            assertEquals(sessionId, checkpoint.turnInitiator?.route?.conversationId)
            firstScope.cancel()
            firstScope.coroutineContext[Job]?.join()

            val repository = ElymBotDataRepository(
                ApplicationProvider.getApplicationContext<Context>(), fixture.database, historyStore = fixture.history,
            )
            val restoredGateway = PausingTurnControlModelGateway()
            val runtime = ReActAgentRuntime(
                restoredGateway, ContextCompiler(fixture.history, fixture.history, restoredGateway), fixture.history,
                continuationStore = repository.continuationStore,
            )
            val service = ElymBotSessionService(
                ApplicationProvider.getApplicationContext(), repository, RoomModelServiceConnectionProvider(repository),
                restoredGateway, runtime, DefaultSlashCommandParser(), scope = secondScope,
            )
            restoredService = service
            withTimeout(10_000) { service.conversation(sessionId).first { it.canResumeTurn } }
            assertEquals(slot.executionKey.executionId, fixture.database.turnDao().latest(sessionId)?.executionId)
            service.resumeTurn(sessionId)
            withTimeout(10_000) { restoredGateway.firstRequest.await() }
            service.stop(sessionId)
        } finally {
            restoredService?.let { runCatching { it.stop(sessionId) } }
            firstScope.cancel()
            firstScope.coroutineContext[Job]?.join()
            secondScope.cancel()
            secondScope.coroutineContext[Job]?.join()
            fixture.database.close()
            fixture.historyDirectory.deleteRecursively()
        }
    }

    @Test
    fun restoredPauseCanResumeAndCommitAnotherPauseOnTheSameTurn() = runBlocking {
        val gateway = PausingTurnControlModelGateway()
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fixture = newSessionFixture(gateway, firstScope)
        val sessionId = fixture.mainSessionId
        val context = ApplicationProvider.getApplicationContext<Context>()
        val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var restoredService: ElymBotSessionService? = null
        try {
            fixture.service.send(sessionId, "Recover this turn", null)
            withTimeout(10_000) { gateway.firstRequest.await() }
            withTimeout(10_000) { fixture.service.conversation(sessionId).first { it.canPauseTurn } }
            fixture.service.pauseTurn(sessionId)
            withTimeout(10_000) { fixture.service.conversation(sessionId).first { it.canResumeTurn } }
            val turn = requireNotNull(fixture.database.turnDao().latest(sessionId))
            val store = fixture.repository.continuationStore
            val slot = requireNotNull(store.summary(sessionId))
            // Cancel the host scope without issuing a user stop.
            firstScope.cancel()
            firstScope.coroutineContext[Job]?.join()
            assertEquals(slot, store.summary(sessionId))
            assertEquals("RUNNING", fixture.database.turnDao().latest(sessionId)?.status)

            // Run recovery from a live caller after the execution scope has closed.
            // Calling the locked entry directly keeps the failed lazy start deterministic.
            val restore = ElymBotSessionService::class.java.getDeclaredMethod(
                "restoreContinuationLocked", slot.javaClass, kotlin.coroutines.Continuation::class.java,
            ).apply { isAccessible = true }
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Unit> { continuation ->
                restore.invoke(fixture.service, slot, continuation)
            }
            assertEquals(slot, store.summary(sessionId))
            assertEquals("RUNNING", fixture.database.turnDao().latest(sessionId)?.status)

            val repository = ElymBotDataRepository(context, fixture.database, historyStore = fixture.history)
            val restoredGateway = PausingTurnControlModelGateway()
            val runtime = ReActAgentRuntime(
                restoredGateway, ContextCompiler(fixture.history, fixture.history, restoredGateway), fixture.history,
                continuationStore = repository.continuationStore,
            )
            val service = ElymBotSessionService(
                context, repository, RoomModelServiceConnectionProvider(repository), restoredGateway, runtime,
                DefaultSlashCommandParser(), scope = secondScope,
            )
            restoredService = service
            withTimeout(10_000) { service.conversation(sessionId).first { it.canResumeTurn } }
            assertEquals(turn.executionId, fixture.database.turnDao().latest(sessionId)?.executionId)
            service.resumeTurn(sessionId)
            withTimeout(10_000) { restoredGateway.firstRequest.await() }
            withTimeout(10_000) { service.conversation(sessionId).first { it.canPauseTurn } }
            service.pauseTurn(sessionId)
            withTimeout(10_000) { service.conversation(sessionId).first { it.canResumeTurn } }
            val second = requireNotNull(repository.continuationStore.summary(sessionId))
            assertEquals(slot.executionKey, second.executionKey)
            assertTrue(slot.checkpointId != second.checkpointId)
            service.stop(sessionId)
            assertEquals(null, repository.continuationStore.summary(sessionId))
            assertEquals("STOPPED", fixture.database.turnDao().latest(sessionId)?.status)
        } finally {
            restoredService?.let { runCatching { it.stop(sessionId) } }
            firstScope.cancel()
            firstScope.coroutineContext[Job]?.join()
            secondScope.cancel()
            secondScope.coroutineContext[Job]?.join()
            fixture.database.close()
            fixture.historyDirectory.deleteRecursively()
        }
    }

    @Test
    fun restoredModelLeaseRejectsConcurrentOwnersAndClearsOnClose() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fixture = newSessionFixture(PausingTurnControlModelGateway(), scope)
        val serviceId = requireNotNull(
            fixture.database.modelConfigurationDao().getAssignment(UiModelRole.Text.name),
        ).serviceId
        try {
            val provider = RoomModelServiceConnectionProvider(fixture.repository)
            val baseUrl = requireNotNull(fixture.database.modelConfigurationDao().getService(serviceId)).baseUrl
            fixture.repository.credentials.store(serviceId, "synthetic-test-credential")
            val credential = requireNotNull(fixture.database.credentialDao().get(serviceId))
            val original = requireNotNull(provider.snapshot(serviceId, baseUrl, credential))
            val id = original.serviceId
            original.close()
            assertEquals(null, provider.resolve(id))
            assertEquals(null, provider.restoreSnapshot(serviceId, baseUrl, null, serviceId))
            assertEquals(null, provider.restoreSnapshot(serviceId, baseUrl, null, id))
            val leases = (1..8).map {
                async(Dispatchers.IO) { provider.restoreSnapshot(serviceId, baseUrl, credential, id) }
            }.awaitAll().filterNotNull()
            assertEquals(1, leases.size)
            assertTrue(provider.resolve(id) != null)
            leases.single().close()
            assertEquals(null, provider.resolve(id))
            val after = requireNotNull(fixture.database.credentialDao().get(serviceId))
            assertTrue(credential.iv.contentEquals(after.iv))
            assertTrue(credential.encryptedKey.contentEquals(after.encryptedKey))
        } finally {
            fixture.repository.credentials.delete(serviceId)
            scope.cancel()
            scope.coroutineContext[Job]?.join()
            fixture.database.close()
            fixture.historyDirectory.deleteRecursively()
        }
    }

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
            serviceScope.coroutineContext[Job]?.join()
            database.close()
            historyDirectory.deleteRecursively()
        }
    }

    @Test
    fun independentSessionsReachTheModelWithoutAGlobalConcurrencyLimit() = runBlocking {
        val sessionCount = 6
        val modelGateway = ConcurrentSessionModelGateway(sessionCount)
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fixture = newSessionFixture(modelGateway, serviceScope)
        val sessions = mutableListOf(fixture.mainSessionId)

        try {
            repeat(sessionCount - 1) { sessions += fixture.service.newSession(fixture.personaId) }
            for ((index, session) in sessions.withIndex()) {
                fixture.service.send(session, "Independent request $index", null)
            }
            withTimeout(30_000L) { modelGateway.allEntered.await() }
            assertEquals(sessionCount, modelGateway.calls.get())
            for (session in sessions) {
                assertEquals("RUNNING", fixture.database.turnDao().latest(session)?.status)
            }
            modelGateway.release.complete(Unit)
            for (session in sessions) awaitTurnStatus(fixture, session, "COMPLETED")
        } finally {
            modelGateway.release.complete(Unit)
            for (session in sessions) runCatching { fixture.service.stop(session) }
            serviceScope.cancel()
            serviceScope.coroutineContext[Job]?.join()
            fixture.database.close()
            fixture.historyDirectory.deleteRecursively()
        }
    }

    @Test
    fun appAskUserAnswersAndConcurrentSessionsStayIsolatedOnTheRealHost() = runBlocking {
        val modelGateway = ConcurrentAskUserModelGateway()
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fixture = newSessionFixture(modelGateway, serviceScope)
        val firstSessionId = fixture.mainSessionId
        val secondSessionId = fixture.service.newSession(fixture.personaId)

        try {
            fixture.service.send(firstSessionId, ASK_USER_SESSION_MARKER, null)

            val firstAsk = awaitAskUser(fixture, firstSessionId, OPTIONS_QUESTION)
            assertTrue(firstAsk.generating)
            val originalTurn = requireNotNull(fixture.database.turnDao().latest(firstSessionId))
            assertEquals(1L, originalTurn.sequence)
            assertEquals("RUNNING", originalTurn.status)
            assertEquals(
                "Choose a format.\n\n1. Short\n2. Detailed\n3. Checklist",
                fixture.history.messages(firstSessionId).single { it.role == "ASSISTANT" }.text,
            )

            val crossSessionSteer = runCatching {
                fixture.service.steerTurn(secondSessionId, "Choose A's option")
            }.exceptionOrNull()
            assertTrue(crossSessionSteer is UiServiceException)
            assertEquals(UiIssue.Busy, (crossSessionSteer as UiServiceException).issue)
            assertTrue(fixture.service.conversation(firstSessionId).first { it.canAnswerAskUser }.canAnswerAskUser)
            assertTrue(fixture.database.turnDao().observeForSession(secondSessionId).first().isEmpty())

            fixture.service.send(secondSessionId, "$SECOND_SESSION_MARKER 2", null)
            val secondRequest = awaitPhase("B-model-entered", fixture, secondSessionId) {
                modelGateway.secondSessionEntered.await()
            }
            assertTrue(userTextParts(secondRequest).any {
                it.contains(SECOND_SESSION_MARKER) && it.endsWith("2")
            })
            val secondSessionConversation = awaitPhase("B-conversation-generating", fixture, secondSessionId) {
                fixture.service.conversation(secondSessionId).first { it.generating }
            }
            assertTrue(secondSessionConversation.generating)
            assertTrue(
                fixture.service.conversation(firstSessionId).first { it.canAnswerAskUser }.canAnswerAskUser,
            )
            assertEquals("RUNNING", fixture.database.turnDao().latest(firstSessionId)?.status)
            assertEquals("RUNNING", fixture.database.turnDao().latest(secondSessionId)?.status)

            val duplicateTurn = runCatching {
                fixture.service.send(secondSessionId, "duplicate while busy", null)
            }.exceptionOrNull()
            assertTrue(duplicateTurn is UiServiceException)
            assertEquals(UiIssue.Busy, (duplicateTurn as UiServiceException).issue)
            assertEquals(1, fixture.database.turnDao().observeForSession(secondSessionId).first().size)

            modelGateway.releaseSecondSession.complete(Unit)
            awaitTurnStatus(fixture, secondSessionId, "COMPLETED")
            awaitAssistantReply(fixture, secondSessionId, "B completed independently.")
            assertTrue(
                fixture.service.conversation(firstSessionId).first { it.canAnswerAskUser }.canAnswerAskUser,
            )
            assertEquals("RUNNING", fixture.database.turnDao().latest(firstSessionId)?.status)

            fixture.service.send(firstSessionId, "2", null)
            val choiceAnswerRequest = awaitPhase("A-choice-answer-reached-model", fixture, firstSessionId) {
                modelGateway.choiceAnswerRequest.await()
            }
            assertTrue(userTextParts(choiceAnswerRequest).contains("2"))
            assertFalse(userTextParts(choiceAnswerRequest).any { it.contains(SECOND_SESSION_MARKER) })
            awaitAskUser(fixture, firstSessionId, FREE_TEXT_QUESTION)
            val sameTurnAfterChoice = requireNotNull(fixture.database.turnDao().latest(firstSessionId))
            assertEquals(originalTurn.sequence, sameTurnAfterChoice.sequence)
            assertEquals(originalTurn.executionId, sameTurnAfterChoice.executionId)
            assertEquals(originalTurn.attemptId, sameTurnAfterChoice.attemptId)

            fixture.service.send(firstSessionId, "Use compact section headings.", null)
            val freeTextAnswerRequest = awaitPhase("A-free-text-answer-reached-model", fixture, firstSessionId) {
                modelGateway.freeTextAnswerRequest.await()
            }
            assertTrue(userTextParts(freeTextAnswerRequest).contains("Use compact section headings."))
            awaitTurnStatus(fixture, firstSessionId, "COMPLETED")
            awaitAssistantReply(fixture, firstSessionId, "A completed after both answers.")

            val firstTurnRows = fixture.database.turnDao().observeForSession(firstSessionId).first()
            val secondTurnRows = fixture.database.turnDao().observeForSession(secondSessionId).first()
            assertEquals(1, firstTurnRows.size)
            assertEquals(1, secondTurnRows.size)
            val answerIntents = fixture.database.sessionControlIntentDao().forSession(firstSessionId)
                .filter { it.action == SESSION_CONTROL_ACTION_ANSWER }
            assertEquals(2, answerIntents.size)
            val answerControlIds = answerIntents.map { it.controlId }.toSet()
            val projectedAnswers = fixture.history.messages(firstSessionId).filter { it.id in answerControlIds }
            assertEquals(2, projectedAnswers.size)
            assertEquals(
                setOf("2", "Use compact section headings."),
                projectedAnswers.map { it.text }.toSet(),
            )
            assertTrue(projectedAnswers.all {
                it.role == "USER" && it.category == "HISTORY" &&
                    it.turnSequence == originalTurn.sequence && it.historyVisible
            })
            assertTrue(answerIntents.all {
                it.executionId == originalTurn.executionId &&
                    it.attemptId == originalTurn.attemptId &&
                    it.turnSequence == originalTurn.sequence &&
                    it.principalChannelId == "app" &&
                    it.principalConversationId == firstSessionId &&
                    it.principalActorId == "local-user" &&
                    it.messageText == null &&
                    it.status == SESSION_CONTROL_STATUS_PROJECTED
            })
            for (controlId in answerControlIds) {
                val anchor = fixture.database.messageDao().get(controlId)
                assertTrue(
                    anchor != null && anchor.role == "ANCHOR" &&
                        anchor.text.isEmpty() && anchor.category == "POSITION_ANCHOR",
                )
            }
            assertTrue(fixture.database.sessionControlIntentDao().forSession(secondSessionId).isEmpty())
            assertTrue(
                fixture.history.messages(firstSessionId).any {
                    it.role == "ASSISTANT" && it.text == "A completed after both answers."
                },
            )
            assertTrue(
                fixture.history.messages(secondSessionId).any {
                    it.role == "ASSISTANT" && it.text == "B completed independently."
                },
            )
        } finally {
            runCatching { fixture.service.stop(secondSessionId) }
            runCatching { fixture.service.stop(firstSessionId) }
            serviceScope.cancel()
            serviceScope.coroutineContext[Job]?.join()
            fixture.database.close()
            fixture.historyDirectory.deleteRecursively()
        }
    }

    @Test
    fun appLateAnswerAfterStopDoesNotResumeTheStoppedTurn() = runBlocking {
        val modelGateway = StopThenLateAnswerModelGateway()
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fixture = newSessionFixture(modelGateway, serviceScope)

        try {
            fixture.service.send(fixture.mainSessionId, "Stop-and-late-answer input", null)
            awaitAskUser(fixture, fixture.mainSessionId, STOP_QUESTION)
            val stoppedTurn = requireNotNull(fixture.database.turnDao().latest(fixture.mainSessionId))

            fixture.service.stop(fixture.mainSessionId)
            awaitPhase("stop-cleared-active-turn", fixture, fixture.mainSessionId) {
                fixture.service.conversation(fixture.mainSessionId).first {
                    !it.generating && !it.canAnswerAskUser
                }
            }
            assertEquals("STOPPED", fixture.database.turnDao().latest(fixture.mainSessionId)?.status)

            fixture.service.send(fixture.mainSessionId, "Late answer after stop", null)
            val lateRequest = awaitPhase("late-text-entered-new-model-turn", fixture, fixture.mainSessionId) {
                modelGateway.lateAnswerRequest.await()
            }
            assertTrue(userTextParts(lateRequest).contains("Late answer after stop"))
            awaitTurnStatus(fixture, fixture.mainSessionId, "COMPLETED")

            val turns = fixture.database.turnDao().observeForSession(fixture.mainSessionId).first()
            assertEquals(2, turns.size)
            assertEquals("STOPPED", turns.single { it.sequence == stoppedTurn.sequence }.status)
            assertEquals("COMPLETED", turns.single { it.sequence == 2L }.status)
            assertTrue(
                fixture.database.sessionControlIntentDao().forSession(fixture.mainSessionId)
                    .none { it.action == SESSION_CONTROL_ACTION_ANSWER },
            )
        } finally {
            runCatching { fixture.service.stop(fixture.mainSessionId) }
            serviceScope.cancel()
            serviceScope.coroutineContext[Job]?.join()
            fixture.database.close()
            fixture.historyDirectory.deleteRecursively()
        }
    }

    private suspend fun newSessionFixture(
        modelGateway: ModelGateway,
        serviceScope: CoroutineScope,
        access: PlatformInboundRuntimeAccess? = null,
    ): SessionFixture {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val historyDirectory = File(context.cacheDir, "ask-user-host-${UUID.randomUUID()}")
        val historyStore = JsonlSessionHistoryStore(historyDirectory)
        val repository = ElymBotDataRepository(context, database, historyStore = historyStore)
        val personaId = "ask-user-host-persona-${UUID.randomUUID()}"
        database.personaDao().insert(
            PersonaEntity(
                id = personaId,
                name = "AskUser host test persona",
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
        val serviceId = "ask-user-host-service-${UUID.randomUUID()}"
        database.modelConfigurationDao().upsertService(
            ModelServiceEntity(
                id = serviceId,
                provider = "test",
                name = "AskUser host test model",
                baseUrl = "https://ask-user-host.invalid/v1",
                modelId = "ask-user-host-model",
                catalogValue = "[]",
            ),
        )
        database.modelConfigurationDao().upsertAssignment(
            ModelAssignmentEntity(UiModelRole.Text.name, serviceId, "ask-user-host-model"),
        )
        val runtime = ReActAgentRuntime(
            modelGateway = modelGateway,
            contextCompiler = ContextCompiler(historyStore, historyStore, modelGateway),
            historyReader = historyStore,
            continuationStore = repository.continuationStore,
        )
        val service = ElymBotSessionService(
            context = context,
            repository = repository,
            connectionProvider = RoomModelServiceConnectionProvider(repository),
            modelGateway = modelGateway,
            agentRuntime = runtime,
            commandParser = DefaultSlashCommandParser(),
            scope = serviceScope,
            platformInboundRuntimeAccess = access,
            replyTargetSnapshotProvider = AppReplyTargetSnapshotProvider(database, platformAccess = access),
        )
        return SessionFixture(
            database = database,
            repository = repository,
            history = historyStore,
            service = service,
            modelGateway = modelGateway,
            personaId = personaId,
            mainSessionId = requireNotNull(database.conversationDao().getMain()).id,
            historyDirectory = historyDirectory,
        )
    }

    private suspend fun awaitAskUser(
        fixture: SessionFixture,
        sessionId: String,
        expectedQuestion: String,
    ): Conversation {
        val waiting = awaitPhase("ask-user-capability", fixture, sessionId) {
            fixture.service.conversation(sessionId).first { it.canAnswerAskUser }
        }
        awaitPhase("ask-user-question-jsonl", fixture, sessionId) {
            while (fixture.history.messages(sessionId).none {
                    it.role == "ASSISTANT" && it.text == expectedQuestion
                }
            ) {
                delay(10L)
            }
        }
        return waiting
    }

    private suspend fun awaitTurnStatus(
        fixture: SessionFixture,
        sessionId: String,
        expectedStatus: String,
    ) = awaitPhase("turn-status-$expectedStatus", fixture, sessionId) {
        var turn = fixture.database.turnDao().latest(sessionId)
        while (turn?.status != expectedStatus) {
            if (turn != null && turn.status in TERMINAL_TURN_STATUSES) {
                throw AssertionError(
                    "Expected turn status=$expectedStatus, got=${turn.status}; ${hostDiagnostic(fixture, sessionId)}",
                )
            }
            delay(10L)
            turn = fixture.database.turnDao().latest(sessionId)
        }
        requireNotNull(turn)
    }

    private suspend fun awaitAssistantReply(
        fixture: SessionFixture,
        sessionId: String,
        expectedText: String,
    ) = awaitPhase("assistant-reply-projection", fixture, sessionId) {
        while (fixture.history.messages(sessionId).none {
                it.role == "ASSISTANT" && it.text == expectedText && it.historyVisible
            }
        ) {
            delay(10L)
        }
    }

    private suspend fun <T> awaitPhase(
        phase: String,
        fixture: SessionFixture,
        sessionId: String,
        block: suspend () -> T,
    ): T = try {
        withTimeout(15_000L) { block() }
    } catch (timeout: TimeoutCancellationException) {
        throw AssertionError("Timed out at phase=$phase; ${hostDiagnostic(fixture, sessionId)}", timeout)
    }

    private suspend fun hostDiagnostic(fixture: SessionFixture, sessionId: String): String {
        val turn = fixture.database.turnDao().latest(sessionId)
        val conversation = fixture.service.conversation(sessionId).first()
        val history = fixture.history.messages(sessionId)
        val answerIntents = fixture.database.sessionControlIntentDao().forSession(sessionId)
            .count { it.action == SESSION_CONTROL_ACTION_ANSWER }
        val modelCalls = when (val gateway = fixture.modelGateway) {
            is ConcurrentAskUserModelGateway -> gateway.calls.get()
            is StopThenLateAnswerModelGateway -> gateway.calls.get()
            else -> -1
        }
        return "turn=${turn?.sequence}:${turn?.status}:${turn?.failureKind ?: "none"}; " +
            "generating=${conversation.generating}; canAnswer=${conversation.canAnswerAskUser}; " +
            "issue=${conversation.issue?.name ?: "none"}; historyCount=${history.size}; " +
            "answerControls=$answerIntents; modelCalls=$modelCalls"
    }

    private data class SessionFixture(
        val database: ElymBotDatabase,
        val repository: ElymBotDataRepository,
        val history: JsonlSessionHistoryStore,
        val service: ElymBotSessionService,
        val modelGateway: ModelGateway,
        val personaId: String,
        val mainSessionId: String,
        val historyDirectory: File,
    )

    private class ConcurrentSessionModelGateway(private val expected: Int) : ModelGateway {
        val calls = AtomicInteger()
        val allEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        override suspend fun listModels(serviceId: String): List<String> = emptyList()

        override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
            model = model,
            availability = CapabilityStatus.SUPPORTED,
            vision = CapabilityStatus.UNSUPPORTED,
            structuredToolCalls = CapabilityStatus.SUPPORTED,
        )

        override suspend fun complete(request: ModelRequest): ModelResponse {
            if (calls.incrementAndGet() == expected) allEntered.complete(Unit)
            release.await()
            return ModelResponse(text = "Completed.", finishReason = ModelFinishReason.STOP)
        }
    }

    private class ConcurrentAskUserModelGateway : ModelGateway {
        val secondSessionEntered = CompletableDeferred<ModelRequest>()
        val releaseSecondSession = CompletableDeferred<Unit>()
        val choiceAnswerRequest = CompletableDeferred<ModelRequest>()
        val freeTextAnswerRequest = CompletableDeferred<ModelRequest>()
        val calls = AtomicInteger()

        override suspend fun listModels(serviceId: String): List<String> = emptyList()

        override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
            model = model,
            availability = CapabilityStatus.SUPPORTED,
            vision = CapabilityStatus.UNSUPPORTED,
            structuredToolCalls = CapabilityStatus.SUPPORTED,
        )

        override suspend fun complete(request: ModelRequest): ModelResponse {
            val userTexts = userTextParts(request)
            return when (calls.incrementAndGet()) {
                1 -> {
                    check(userTexts.any { it.contains(ASK_USER_SESSION_MARKER) })
                    ModelResponse(
                        text = "",
                        finishReason = ModelFinishReason.TOOL_CALLS,
                        toolCalls = listOf(
                            ModelToolCall(
                                "first-session-options",
                                "AskUserQuestion",
                                """{"question":"Choose a format.","options":["Short","Detailed","Checklist"]}""",
                            ),
                        ),
                    )
                }
                2 -> {
                    check(userTexts.any { it.contains(SECOND_SESSION_MARKER) })
                    check(userTexts.none { it.contains(ASK_USER_SESSION_MARKER) })
                    secondSessionEntered.complete(request)
                    releaseSecondSession.await()
                    ModelResponse(
                        text = "",
                        finishReason = ModelFinishReason.TOOL_CALLS,
                        toolCalls = listOf(
                            ModelToolCall(
                                "second-session-reply",
                                "reply",
                                """{"messages":[{"text":"B completed independently."}]}""",
                            ),
                        ),
                    )
                }
                3 -> {
                    check(userTexts.any { it.contains(SECOND_SESSION_MARKER) })
                    check(userTexts.none { it.contains(ASK_USER_SESSION_MARKER) })
                    ModelResponse("", ModelFinishReason.STOP)
                }
                4 -> {
                    check(userTexts.any { it.contains(ASK_USER_SESSION_MARKER) })
                    check(userTexts.none { it.contains(SECOND_SESSION_MARKER) })
                    choiceAnswerRequest.complete(request)
                    ModelResponse(
                        text = "",
                        finishReason = ModelFinishReason.TOOL_CALLS,
                        toolCalls = listOf(
                            ModelToolCall(
                                "first-session-free-text",
                                "AskUserQuestion",
                                """{"question":"What should the section headings say?"}""",
                            ),
                        ),
                    )
                }
                5 -> {
                    check(userTexts.any { it.contains(ASK_USER_SESSION_MARKER) })
                    check(userTexts.none { it.contains(SECOND_SESSION_MARKER) })
                    freeTextAnswerRequest.complete(request)
                    ModelResponse(
                        text = "",
                        finishReason = ModelFinishReason.TOOL_CALLS,
                        toolCalls = listOf(
                            ModelToolCall(
                                "first-session-final-reply",
                                "reply",
                                """{"messages":[{"text":"A completed after both answers."}]}""",
                            ),
                        ),
                    )
                }
                6 -> {
                    check(userTexts.any { it.contains(ASK_USER_SESSION_MARKER) })
                    check(userTexts.none { it.contains(SECOND_SESSION_MARKER) })
                    ModelResponse("", ModelFinishReason.STOP)
                }
                else -> error("Unexpected concurrent AskUser model step ${calls.get()}.")
            }
        }
    }

    private class StopThenLateAnswerModelGateway : ModelGateway {
        val lateAnswerRequest = CompletableDeferred<ModelRequest>()
        val calls = AtomicInteger()

        override suspend fun listModels(serviceId: String): List<String> = emptyList()

        override suspend fun probe(model: ModelReference) = ModelCapabilityReport(
            model = model,
            availability = CapabilityStatus.SUPPORTED,
            vision = CapabilityStatus.UNSUPPORTED,
            structuredToolCalls = CapabilityStatus.SUPPORTED,
        )

        override suspend fun complete(request: ModelRequest): ModelResponse = when (calls.incrementAndGet()) {
            1 -> ModelResponse(
                text = "",
                finishReason = ModelFinishReason.TOOL_CALLS,
                toolCalls = listOf(
                    ModelToolCall(
                        "stop-test-question",
                        "AskUserQuestion",
                        """{"question":"Should this stopped turn continue?"}""",
                    ),
                ),
            )
            2 -> {
                lateAnswerRequest.complete(request)
                ModelResponse(
                    text = "",
                    finishReason = ModelFinishReason.TOOL_CALLS,
                    toolCalls = listOf(
                        ModelToolCall(
                            "late-answer-new-turn-reply",
                            "reply",
                            """{"messages":[{"text":"A separate new turn completed."}]}""",
                        ),
                    ),
                )
            }
            3 -> ModelResponse("", ModelFinishReason.STOP)
            else -> error("Unexpected stop/late-answer model step ${calls.get()}.")
        }
    }

    private companion object {
        val TERMINAL_TURN_STATUSES = setOf(
            "COMPLETED",
            "STOPPED",
            "INTERRUPTED",
            "FAILED",
            "TIMED_OUT",
            "CONTEXT_LIMIT",
            "OUTPUT_LIMIT",
        )
        const val ASK_USER_SESSION_MARKER = "A_SESSION_MARKER"
        const val SECOND_SESSION_MARKER = "B_SESSION_MARKER"
        const val OPTIONS_QUESTION = "Choose a format.\n\n1. Short\n2. Detailed\n3. Checklist"
        const val FREE_TEXT_QUESTION = "What should the section headings say?"
        const val STOP_QUESTION = "Should this stopped turn continue?"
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

private fun userTextParts(request: ModelRequest): List<String> = request.messages
    .filter { it.role == ModelRole.USER }
    .flatMap { message -> message.content.filterIsInstance<ModelContentPart.Text>().map { it.value } }
