package com.elymbot.android.session

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.AttachmentEntity
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.ScheduledTaskRunInboxEntity
import com.elymbot.android.data.SessionHistoryMessage
import com.elymbot.android.data.TurnEntity
import com.elymbot.android.ui.ModelRole
import com.elymbot.core.contract.CommandParseResult
import com.elymbot.core.contract.SlashCommandParser
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ReplySubmissionResult
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomJsonlPositionLedgerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun appSendFeedbackReplyAndRestartKeepOnePositionSequence() = runBlocking {
        val databaseName = "position-ledger-${UUID.randomUUID()}.db"
        val historyRoot = File(context.cacheDir, "position-history-${UUID.randomUUID()}")
        val assetsRoot = File(context.cacheDir, "position-assets-${UUID.randomUUID()}")
        context.deleteDatabase(databaseName)
        var database = ElymBotDatabase.open(context, databaseName)
        val history = JsonlSessionHistoryStore(historyRoot)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            database.personaDao().insert(testPersona())
            val repository = repository(database, history, assetsRoot)
            repository.initialize()
            val session = requireNotNull(database.conversationDao().getMain())
            database.modelConfigurationDao().upsertService(
                ModelServiceEntity(
                    id = "fixture-model-service",
                    provider = "fixture",
                    name = "Fixture model",
                    baseUrl = "http://127.0.0.1:1",
                    modelId = "fixture-model",
                    catalogValue = "",
                ),
            )
            database.modelConfigurationDao().upsertAssignment(
                ModelAssignmentEntity(ModelRole.Text.name, "fixture-model-service", "fixture-model"),
            )

            val runtime = AgentRuntime { request ->
                flow {
                    emit(AgentEvent.AssistantFeedback(request.executionId, request.attemptId, "fixture feedback"))
                    val accepted = request.replySubmitter.submit(
                        ReplySubmission(
                            context = ReplySubmissionContext(
                                sessionId = request.sessionId,
                                executionId = request.executionId,
                                attemptId = request.attemptId,
                                turnSequence = request.turnSequence,
                                toolStepOrdinal = 0,
                                toolCallOrdinal = 0,
                                toolCallId = "fixture-reply",
                            ),
                            messages = listOf(ReplyMessage("fixture reply", suggestedDelayMillis = 0)),
                        ),
                    )
                    check(accepted is ReplySubmissionResult.Accepted)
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
                scope = scope,
            )

            service.send(session.id, "fixture App input", null)
            awaitReplyProjection(database, history, session.id)

            val beforeRestart = history.messages(session.id)
            val user = beforeRestart.single { it.role == "USER" && it.text == "fixture App input" }
            val feedback = beforeRestart.single { it.category == "FEEDBACK" }
            val reply = beforeRestart.single { it.role == "ASSISTANT" && it.text == "fixture reply" }
            assertEquals(listOf(0, 1, 2), listOf(user.messageIndex, feedback.messageIndex, reply.messageIndex))
            assertTrue(reply.historyVisible)
            assertEquals("POSITION_ANCHOR", database.messageDao().get(user.id)?.category)
            assertEquals("", database.messageDao().get(user.id)?.text)
            assertEquals("ANCHOR", database.messageDao().get(user.id)?.role)
            assertEquals("POSITION_ANCHOR", database.messageDao().get(feedback.id)?.category)
            assertEquals("PROJECTED_REPLY", database.messageDao().get(reply.id)?.category)
            assertEquals("fixture reply", database.messageDao().get(reply.id)?.text)
            assertTrue(database.replyDeliveryDao().forMessage(reply.id).any { it.status == "DELIVERED" && it.historyVisibilityGate })

            scope.cancel()
            database.close()
            database = ElymBotDatabase.open(context, databaseName)
            val reopenedHistory = JsonlSessionHistoryStore(historyRoot)
            repository(database, reopenedHistory, assetsRoot).initialize()

            val afterRestart = reopenedHistory.messages(session.id)
            assertEquals(beforeRestart.map { it.id to it.messageIndex }, afterRestart.map { it.id to it.messageIndex })
            assertEquals(beforeRestart.map(SessionHistoryMessage::text), afterRestart.map(SessionHistoryMessage::text))
            assertEquals(3, afterRestart.size)
        } finally {
            scope.cancel()
            database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun cancellationAfterJsonlAppendFinishesRoomAnchorAndKeepsSourceTime() = runBlocking {
        val databaseName = "position-cancel-${UUID.randomUUID()}.db"
        val historyRoot = File(context.cacheDir, "position-cancel-history-${UUID.randomUUID()}")
        val assetsRoot = File(context.cacheDir, "position-cancel-assets-${UUID.randomUUID()}")
        val appended = CompletableDeferred<Unit>()
        val resumeProjection = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        context.deleteDatabase(databaseName)
        var database = ElymBotDatabase.open(context, databaseName)
        val history = JsonlSessionHistoryStore(historyRoot)

        try {
            database.personaDao().insert(testPersona())
            val assets = PrivateAssetStore(context, root = assetsRoot)
            val repository = ElymBotDataRepository(
                context = context,
                database = database,
                assets = assets,
                historyStore = history,
                afterHistoryProjectionPersisted = {
                    appended.complete(Unit)
                    resumeProjection.await()
                },
            )
            repository.initialize()
            val session = requireNotNull(database.conversationDao().getMain())
            val persona = requireNotNull(database.personaDao().get(session.personaId))
            val turn = testTurn(session.id, persona, sequence = 1, startedAt = 400L)
                .copy(status = "INTERRUPTED", finishedAt = 800L, retryable = true)
            val inboxId = "cancelled-projection-inbox"
            val messageId = stableId("platform-inbound:$inboxId")
            database.withTransaction {
                database.turnDao().insert(turn)
                database.platformRouteDao().insertInbound(
                    platformInbox(
                        id = inboxId,
                        sessionId = session.id,
                        turnSequence = turn.sequence,
                        receivedAt = 1_100L,
                        updatedAt = 1_101L,
                        status = "FAILED",
                    ),
                )
                database.messageDao().insert(
                    outboxInput(turn, "platform-inbound:$inboxId", "cancel boundary input"),
                )
            }

            val projection = scope.launch {
                repository.reconcileHistoryProjectionOutbox(session.id)
            }
            withTimeout(5_000L) { appended.await() }
            assertEquals("OUTBOX", database.messageDao().get(messageId)?.category)
            assertEquals(1_100L, history.message(session.id, messageId)?.createdAtEpochMillis)

            projection.cancel()
            assertFalse(projection.isCompleted)
            resumeProjection.complete(Unit)
            projection.join()

            assertTrue(projection.isCancelled)
            assertEquals("POSITION_ANCHOR", database.messageDao().get(messageId)?.category)
            assertEquals(1_100L, history.message(session.id, messageId)?.createdAtEpochMillis)

            database.close()
            database = ElymBotDatabase.open(context, databaseName)
            repository(database, history, assetsRoot).initialize()
            assertEquals("POSITION_ANCHOR", database.messageDao().get(messageId)?.category)
            assertEquals(1_100L, history.message(session.id, messageId)?.createdAtEpochMillis)
            assertEquals(1, history.messages(session.id).count { it.id == messageId })
        } finally {
            resumeProjection.complete(Unit)
            scope.cancel()
            database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun feedbackReservationAndRecoveryShareOneSessionProjectionBoundary() = runBlocking {
        val databaseName = "projection-lock-${UUID.randomUUID()}.db"
        val historyRoot = File(context.cacheDir, "projection-lock-history-${UUID.randomUUID()}")
        val assetsRoot = File(context.cacheDir, "projection-lock-assets-${UUID.randomUUID()}")
        val reserved = CompletableDeferred<Unit>()
        val resumeAppend = CompletableDeferred<Unit>()
        val prematureFallbackProjection = CompletableDeferred<Unit>()
        val resumePrematureFallback = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        context.deleteDatabase(databaseName)
        val database = ElymBotDatabase.open(context, databaseName)
        val history = JsonlSessionHistoryStore(historyRoot)
        var expectedSessionId: String? = null
        var expectedMessageId: String? = null
        var expectedStartedAt: Long? = null

        try {
            database.personaDao().insert(testPersona())
            val repository = ElymBotDataRepository(
                context = context,
                database = database,
                assets = PrivateAssetStore(context, root = assetsRoot),
                historyStore = history,
                afterHistoryProjectionReserved = {
                    reserved.complete(Unit)
                    resumeAppend.await()
                },
                afterHistoryProjectionPersisted = {
                    val sessionId = expectedSessionId
                    val messageId = expectedMessageId
                    val startedAt = expectedStartedAt
                    val projected = if (sessionId != null && messageId != null) {
                        history.message(sessionId, messageId)
                    } else {
                        null
                    }
                    if (projected != null && startedAt != null && projected.createdAtEpochMillis == startedAt) {
                        prematureFallbackProjection.complete(Unit)
                        resumePrematureFallback.await()
                    }
                },
            )
            repository.initialize()
            val session = requireNotNull(database.conversationDao().getMain())
            val persona = requireNotNull(database.personaDao().get(session.personaId))
            val turn = testTurn(session.id, persona, sequence = 1, startedAt = 400L)
                .copy(status = "COMPLETED", finishedAt = 800L)
            database.turnDao().insert(turn)

            val messageId = "feedback-${UUID.randomUUID()}"
            val sourceTime = 1_700L
            expectedSessionId = session.id
            expectedMessageId = messageId
            expectedStartedAt = turn.startedAt
            val message = SessionHistoryMessage(
                id = messageId,
                sessionId = session.id,
                turnSequence = turn.sequence,
                messageIndex = 0,
                role = "ASSISTANT",
                category = "FEEDBACK",
                text = "feedback with a later source time",
                createdAtEpochMillis = sourceTime,
                author = persona.name,
            )

            val append = scope.async(start = CoroutineStart.UNDISPATCHED) {
                repository.appendHistoryMessage(message)
            }
            withTimeout(5_000L) { reserved.await() }
            assertEquals("PROJECTION_OUTBOX", database.messageDao().get(messageId)?.category)
            assertEquals(null, history.message(session.id, messageId))

            val recovery = scope.async(start = CoroutineStart.UNDISPATCHED) {
                repository.reconcileHistoryProjectionOutbox(session.id)
            }
            val fallbackWonBeforeAppend = withTimeoutOrNull(1_000L) {
                prematureFallbackProjection.await()
                true
            } ?: false
            assertFalse(fallbackWonBeforeAppend)

            resumeAppend.complete(Unit)
            append.await()
            recovery.await()

            assertEquals(sourceTime, history.message(session.id, messageId)?.createdAtEpochMillis)
            assertEquals("POSITION_ANCHOR", database.messageDao().get(messageId)?.category)
            assertEquals(1, history.messages(session.id).count { it.id == messageId })
        } finally {
            resumeAppend.complete(Unit)
            resumePrematureFallback.complete(Unit)
            scope.cancel()
            database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun startupReusesWrittenJsonlTimestampWhenRoomAnchorCommitWasLost() = runBlocking {
        val databaseName = "position-crash-${UUID.randomUUID()}.db"
        val historyRoot = File(context.cacheDir, "position-crash-history-${UUID.randomUUID()}")
        val assetsRoot = File(context.cacheDir, "position-crash-assets-${UUID.randomUUID()}")
        context.deleteDatabase(databaseName)
        var database = ElymBotDatabase.open(context, databaseName)
        val history = JsonlSessionHistoryStore(historyRoot)

        try {
            database.personaDao().insert(testPersona())
            repository(database, history, assetsRoot).initialize()
            val session = requireNotNull(database.conversationDao().getMain())
            val persona = requireNotNull(database.personaDao().get(session.personaId))
            val turn = testTurn(session.id, persona, sequence = 1, startedAt = 400L)
                .copy(status = "INTERRUPTED", finishedAt = 800L, retryable = true)
            val inboxId = "crashed-projection-inbox"
            val messageId = stableId("platform-inbound:$inboxId")
            database.withTransaction {
                database.turnDao().insert(turn)
                database.platformRouteDao().insertInbound(
                    platformInbox(
                        id = inboxId,
                        sessionId = session.id,
                        turnSequence = turn.sequence,
                        receivedAt = 1_100L,
                        updatedAt = 1_101L,
                        status = "FAILED",
                    ),
                )
                database.messageDao().insert(
                    outboxInput(turn, "platform-inbound:$inboxId", "crash recovery input"),
                )
            }
            history.appendMessage(
                SessionHistoryMessage(
                    id = messageId,
                    sessionId = session.id,
                    turnSequence = turn.sequence,
                    messageIndex = 0,
                    role = "USER",
                    category = "HISTORY",
                    text = "crash recovery input",
                    createdAtEpochMillis = 1_100L,
                ),
            )
            assertEquals("OUTBOX", database.messageDao().get(messageId)?.category)

            database.close()
            database = ElymBotDatabase.open(context, databaseName)
            repository(database, history, assetsRoot).initialize()

            assertEquals("POSITION_ANCHOR", database.messageDao().get(messageId)?.category)
            assertEquals("", database.messageDao().get(messageId)?.text)
            assertEquals(1_100L, history.message(session.id, messageId)?.createdAtEpochMillis)
            assertEquals(1, history.messages(session.id).count { it.id == messageId })
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun projectionUsesTheExactPlatformOrScheduledMessageIdentityForTimestamps() = runBlocking {
        val databaseName = "source-time-${UUID.randomUUID()}.db"
        val historyRoot = File(context.cacheDir, "source-time-history-${UUID.randomUUID()}")
        val assetsRoot = File(context.cacheDir, "source-time-assets-${UUID.randomUUID()}")
        context.deleteDatabase(databaseName)
        val database = ElymBotDatabase.open(context, databaseName)
        val history = JsonlSessionHistoryStore(historyRoot)

        try {
            database.personaDao().insert(testPersona())
            val repository = repository(database, history, assetsRoot)
            repository.initialize()
            val session = requireNotNull(database.conversationDao().getMain())
            val persona = requireNotNull(database.personaDao().get(session.personaId))
            val platformTurn = testTurn(session.id, persona, sequence = 1, startedAt = 400L)
            val scheduledTurn = testTurn(session.id, persona, sequence = 2, startedAt = 500L)
            database.withTransaction {
                database.turnDao().insert(platformTurn)
                database.turnDao().insert(scheduledTurn)
                database.platformRouteDao().insertInbound(
                    platformInbox(
                        id = "platform-exact",
                        sessionId = session.id,
                        turnSequence = platformTurn.sequence,
                        receivedAt = 1_100L,
                        updatedAt = 1_101L,
                        status = "FAILED",
                    ),
                )
                database.platformRouteDao().insertInbound(
                    platformInbox(
                        id = "platform-newer-same-turn",
                        sessionId = session.id,
                        turnSequence = platformTurn.sequence,
                        receivedAt = 2_200L,
                        updatedAt = 9_999L,
                        status = "RUNNING",
                    ),
                )
                database.scheduledTaskRunInboxDao().insertIfAbsent(
                    ScheduledTaskRunInboxEntity(
                        runId = "scheduled-exact",
                        taskId = "task-fixture",
                        occurrenceId = null,
                        scheduleRevision = 1,
                        plannedAtEpochMillis = null,
                        triggeredAtEpochMillis = 3_300L,
                        title = "",
                        prompt = "",
                        timeZoneId = "UTC",
                        origin = "SCHEDULED",
                        installationPluginId = "scheduled",
                        installationInstanceId = "scheduled-instance",
                        status = "FAILED",
                        sessionId = session.id,
                        turnSequence = scheduledTurn.sequence,
                        updatedAtEpochMillis = 3_301L,
                    ),
                )
                database.messageDao().insert(
                    outboxInput(platformTurn, "platform-inbound:platform-exact", "platform input"),
                )
                database.messageDao().insert(
                    outboxInput(scheduledTurn, "scheduled:scheduled-exact", "scheduled input", scheduledTaskId = "task-fixture"),
                )
            }

            repository.reconcileHistoryProjectionOutbox(session.id)

            val platform = requireNotNull(history.message(session.id, stableId("platform-inbound:platform-exact")))
            val scheduled = requireNotNull(history.message(session.id, stableId("scheduled:scheduled-exact")))
            assertEquals(1_100L, platform.createdAtEpochMillis)
            assertEquals(3_300L, scheduled.createdAtEpochMillis)
            assertEquals("POSITION_ANCHOR", database.messageDao().get(platform.id)?.category)
            assertEquals("POSITION_ANCHOR", database.messageDao().get(scheduled.id)?.category)
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun cleanupSnapshotCannotDeleteImageDuringRoomToJsonlHandoff() = runBlocking {
        val databaseName = "asset-handoff-${UUID.randomUUID()}.db"
        val historyRoot = File(context.cacheDir, "asset-handoff-history-${UUID.randomUUID()}")
        val assetsRoot = File(context.cacheDir, "asset-handoff-media-${UUID.randomUUID()}")
        context.deleteDatabase(databaseName)
        val database = ElymBotDatabase.open(context, databaseName)
        val history = JsonlSessionHistoryStore(historyRoot)
        val assets = PrivateAssetStore(context, root = assetsRoot)

        try {
            database.personaDao().insert(testPersona())
            val repository = ElymBotDataRepository(
                context = context,
                database = database,
                assets = assets,
                historyStore = history,
            )
            repository.initialize()
            val session = requireNotNull(database.conversationDao().getMain())
            val persona = requireNotNull(database.personaDao().get(session.personaId))
            val turn = testTurn(session.id, persona, sequence = 1, startedAt = 700L)
                .copy(status = "INTERRUPTED", finishedAt = 800L, retryable = true)
            val messageId = stableId("asset-handoff-user")
            val imagePath = "media/handoff.png"
            assetsRoot.mkdirs()
            val imageFile = File(assetsRoot, "handoff.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            database.withTransaction {
                database.turnDao().insert(turn)
                database.messageDao().insert(outboxInput(turn, "asset-handoff-user", "image input"))
                database.attachmentDao().insert(
                    AttachmentEntity(
                        id = "attachment-handoff",
                        messageId = messageId,
                        privatePath = imagePath,
                        mediaType = "image/png",
                        byteSize = imageFile.length(),
                    ),
                )
            }

            val cleanupSnapshot = CompletableDeferred<Pair<Long, Set<String>>>()
            val continueCleanup = CompletableDeferred<Unit>()
            val concurrentCleanup = async(Dispatchers.IO) {
                val generation = assets.beginCleanupSnapshot()
                val staleHistoryPaths = history.allAttachmentPaths()
                cleanupSnapshot.complete(generation to staleHistoryPaths)
                continueCleanup.await()
                val latestRoomPaths = database.attachmentDao().referencedPaths().toSet()
                assets.removeUnreferenced(
                    referencedPaths = staleHistoryPaths + latestRoomPaths,
                    expectedGeneration = generation,
                )
            }
            val (capturedGeneration, stalePaths) = cleanupSnapshot.await()
            assertTrue(stalePaths.isEmpty())

            repository.reconcileHistoryProjectionOutbox(session.id)
            continueCleanup.complete(Unit)
            concurrentCleanup.await()

            assertTrue(imageFile.exists())
            assertTrue(capturedGeneration < assets.beginCleanupSnapshot())
            assertEquals(setOf(imagePath), history.allAttachmentPaths())
            repository.cleanupUnreferencedAssets()
            assertTrue(imageFile.exists())
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    private fun repository(
        database: ElymBotDatabase,
        history: JsonlSessionHistoryStore,
        assetsRoot: File,
        afterHistoryProjectionPersisted: suspend () -> Unit = {},
        afterHistoryProjectionReserved: suspend () -> Unit = {},
    ) = ElymBotDataRepository(
        context = context,
        database = database,
        assets = PrivateAssetStore(context, root = assetsRoot),
        historyStore = history,
        afterHistoryProjectionPersisted = afterHistoryProjectionPersisted,
        afterHistoryProjectionReserved = afterHistoryProjectionReserved,
    )

    private suspend fun awaitReplyProjection(
        database: ElymBotDatabase,
        history: JsonlSessionHistoryStore,
        sessionId: String,
    ) {
        try {
            withTimeout(15_000L) {
                while (true) {
                    val messages = history.messages(sessionId)
                    val reply = messages.firstOrNull { it.role == "ASSISTANT" && it.text == "fixture reply" }
                    if (reply?.historyVisible == true &&
                        database.replyDeliveryDao().forMessage(reply.id).any {
                            it.historyVisibilityGate && it.status == "DELIVERED"
                        } && database.messageDao().get(reply.id)?.category == "PROJECTED_REPLY"
                    ) {
                        return@withTimeout
                    }
                    delay(20L)
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            throw AssertionError(
                "Reply projection timed out after 15000 ms: ${projectionDiagnostic(database, history, sessionId)}",
                timeout,
            )
        }
    }

    private suspend fun projectionDiagnostic(
        database: ElymBotDatabase,
        history: JsonlSessionHistoryStore,
        sessionId: String,
    ): String {
        val turn = database.turnDao().latest(sessionId)
        val roomRows = turn?.let { database.messageDao().forTurn(sessionId, it.sequence).map { row -> row.message } }
            .orEmpty()
        val submissions = turn?.let {
            database.replySubmissionDao().forCall(
                sessionId = sessionId,
                executionId = it.executionId,
                attemptId = it.attemptId,
                turnSequence = it.sequence,
                toolStepOrdinal = 0,
                toolCallOrdinal = 0,
            )
        }.orEmpty()
        val deliveries = submissions.flatMap { database.replyDeliveryDao().forMessage(it.messageId) }
        val historyRows = history.messages(sessionId)
        val replyIds = submissions.map { it.messageId }.toSet()
        val projectedReply = historyRows.any { it.id in replyIds && it.role == "ASSISTANT" && it.historyVisible }
        val stage = when {
            turn == null -> "TURN_NOT_CREATED"
            roomRows.none { it.role == "USER" } -> "ROOM_INPUT_MISSING"
            historyRows.none { it.turnSequence == turn.sequence && it.role == "USER" } -> "USER_INPUT_NOT_PROJECTED"
            historyRows.none { it.turnSequence == turn.sequence && it.category == "FEEDBACK" } -> "FEEDBACK_NOT_PROJECTED"
            submissions.isEmpty() -> "REPLY_NOT_SUBMITTED"
            deliveries.none { it.historyVisibilityGate } -> "VISIBILITY_GATE_MISSING"
            deliveries.none { it.historyVisibilityGate && it.status == "DELIVERED" } -> "VISIBILITY_GATE_NOT_DELIVERED"
            !projectedReply -> "DELIVERED_REPLY_NOT_PROJECTED"
            roomRows.none { it.id in replyIds && it.category == "PROJECTED_REPLY" } -> "ROOM_REPLY_NOT_MARKED_PROJECTED"
            else -> "ALL_PROJECTION_STAGES_REACHED"
        }
        return buildString {
            append("stage=").append(stage)
            append("; turn=").append(turn?.status ?: "MISSING")
                .append('/').append(turn?.failureKind ?: "NONE")
            append("; room=").append(roomRows.joinToString(",") { "${it.role}:${it.category}:${it.messageIndex}" })
            append("; submissions=").append(submissions.size)
            append("; deliveries=").append(
                deliveries.joinToString(",") {
                    "${it.targetKind}:${it.status}:gate=${it.historyVisibilityGate}"
                },
            )
            append("; jsonl=").append(
                historyRows.joinToString(",") {
                    "${it.role}:${it.category}:${it.messageIndex}:visible=${it.historyVisible}:status=${it.status ?: "NONE"}"
                },
            )
        }
    }

    private fun testPersona() = PersonaEntity(
        id = "position-persona-${UUID.randomUUID()}",
        name = "Position fixture",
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

    private fun testTurn(sessionId: String, persona: PersonaEntity, sequence: Long, startedAt: Long) = TurnEntity(
        sessionId = sessionId,
        sequence = sequence,
        executionId = "execution-$sequence",
        attemptId = "attempt-$sequence",
        status = "RUNNING",
        startedAt = startedAt,
        finishedAt = null,
        personaId = persona.id,
        personaName = persona.name,
        personaPrompt = persona.prompt,
        primaryServiceId = null,
        primaryModelId = null,
        visionServiceId = null,
        visionModelId = null,
        failureKind = null,
        retryable = false,
    )

    private fun platformInbox(
        id: String,
        sessionId: String,
        turnSequence: Long,
        receivedAt: Long,
        updatedAt: Long,
        status: String,
    ) = PlatformInboundInboxEntity(
        id = id,
        pluginId = "qq",
        installationInstanceId = "qq-instance",
        channelId = "qq",
        accountId = "account-fixture",
        conversationId = "private:owner-fixture",
        actorId = "peer-fixture",
        messageId = id,
        sessionId = sessionId,
        processing = "TRIGGER_AGENT",
        historyVisibility = "PRIVATE",
        policyRevision = 1L,
        status = status,
        text = "",
        targetChannelId = null,
        targetConversationId = null,
        targetAccountId = null,
        targetActorId = null,
        referenceMessageId = null,
        turnSequence = turnSequence,
        receivedAtEpochMillis = receivedAt,
        updatedAtEpochMillis = updatedAt,
    )

    private fun outboxInput(
        turn: TurnEntity,
        stableValue: String,
        text: String,
        scheduledTaskId: String? = null,
    ) = com.elymbot.android.data.MessageEntity(
        id = stableId(stableValue),
        sessionId = turn.sessionId,
        turnSequence = turn.sequence,
        messageIndex = 0,
        role = "USER",
        text = text,
        category = "OUTBOX",
        status = null,
        author = null,
        scheduledTaskId = scheduledTaskId,
    )

    private fun stableId(value: String): String =
        UUID.nameUUIDFromBytes("elymbot-history:$value".toByteArray(Charsets.UTF_8)).toString()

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
}
