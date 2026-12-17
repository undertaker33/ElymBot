package com.elymbot.android.session

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.AttachmentEntity
import com.elymbot.android.data.ConversationEntity
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.MessageEntity
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PlatformConversationBindingEntity
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.ReplyDeliveryEntity
import com.elymbot.android.data.ReplySubmissionEntity
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.ScheduledTaskRunInboxEntity
import com.elymbot.android.data.SessionControlIntentEntity
import com.elymbot.android.data.SESSION_CONTROL_ACTION_ANSWER
import com.elymbot.android.data.SESSION_CONTROL_STATUS_ACCEPTED
import com.elymbot.android.data.SESSION_CONTROL_STATUS_PERSISTED
import com.elymbot.android.data.SESSION_CONTROL_STATUS_PROJECTED
import com.elymbot.android.data.SESSION_CONTROL_STATUS_REJECTED
import com.elymbot.android.data.SESSION_CONTROL_STATUS_UNKNOWN
import com.elymbot.android.data.SessionHistoryMessage
import com.elymbot.android.data.TurnEntity
import com.elymbot.android.ui.ChatMessage
import com.elymbot.android.ui.ModelRole
import com.elymbot.android.ui.UiIssue
import com.elymbot.android.ui.UiServiceException
import com.elymbot.core.contract.CommandParseResult
import com.elymbot.core.contract.CommandAction
import com.elymbot.core.contract.SlashCommandParser
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentControlAction
import com.elymbot.core.contract.AgentControlRequest
import com.elymbot.core.contract.AgentControlRejection
import com.elymbot.core.contract.AgentControlResult
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentExecutionSnapshot
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentRuntimeControl
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.AskUserReplyDeliveryLookup
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.HistoryCursor
import com.elymbot.core.contract.HistoryDirection
import com.elymbot.core.contract.HistoryReadPage
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ReplySubmitter
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

            var capturedTurnInitiator: AgentTurnInitiator? = null
            val runtime = AgentRuntime { request ->
                capturedTurnInitiator = request.turnInitiator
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
            assertEquals(
                AgentTurnInitiator(
                    route = MessageRoute("app", session.id, actorId = "local-user"),
                    messageId = user.id,
                ),
                capturedTurnInitiator,
            )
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
    fun jsonlHistoryPagesAndAppTranscriptPreserveIdentityOrderTimePreviewAndUnread() = runBlocking {
        val token = UUID.randomUUID().toString()
        val databaseName = "jsonl-pages-$token.db"
        val historyRoot = File(context.cacheDir, "jsonl-pages-history-$token")
        val assetsRoot = File(context.cacheDir, "jsonl-pages-assets-$token")
        context.deleteDatabase(databaseName)
        val database = ElymBotDatabase.open(context, databaseName)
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
                    val accepted = request.replySubmitter.submit(
                        ReplySubmission(
                            context = ReplySubmissionContext(
                                sessionId = request.sessionId,
                                executionId = request.executionId,
                                attemptId = request.attemptId,
                                turnSequence = request.turnSequence,
                                toolStepOrdinal = 0,
                                toolCallOrdinal = 0,
                                toolCallId = "jsonl-page-reply-${request.turnSequence}",
                            ),
                            messages = listOf(
                                ReplyMessage("fixture reply ${request.turnSequence}", suggestedDelayMillis = 0),
                            ),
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

            suspend fun awaitCompletedTurn(sequence: Long) {
                withTimeout(15_000L) {
                    while (true) {
                        val latest = database.turnDao().latest(session.id)
                        if (latest != null && latest.sequence == sequence && latest.status != "RUNNING") {
                            assertEquals("COMPLETED", latest.status)
                            return@withTimeout
                        }
                        delay(20L)
                    }
                }
            }

            service.send(session.id, "fixture input 1", null)
            val firstSummary = withTimeout(15_000L) {
                service.mainSession.first { summary ->
                    summary != null && summary.preview == "fixture reply 1" && summary.unread
                }
            }
            assertEquals(session.id, firstSummary?.id)
            awaitCompletedTurn(1L)

            service.setViewedConversation(session.id)
            val viewedFirstSummary = withTimeout(15_000L) {
                service.mainSession.first { summary ->
                    summary != null && summary.id == session.id && summary.preview == "fixture reply 1" && !summary.unread
                }
            }
            assertFalse(viewedFirstSummary?.unread ?: true)
            service.setViewedConversation(null)

            service.send(session.id, "fixture input 2", null)
            val secondSummary = withTimeout(15_000L) {
                service.mainSession.first { summary ->
                    summary != null && summary.preview == "fixture reply 2" && summary.unread
                }
            }
            assertEquals(session.id, secondSummary?.id)
            awaitCompletedTurn(2L)

            val expectedMessages = history.messages(session.id)
                .filter { it.category == "HISTORY" && it.historyVisible && it.role in setOf("USER", "ASSISTANT") }
                .sortedWith(compareBy(SessionHistoryMessage::turnSequence, SessionHistoryMessage::messageIndex))
            assertEquals(listOf("fixture input 1", "fixture reply 1", "fixture input 2", "fixture reply 2"), expectedMessages.map { it.text })
            val expectedIds = expectedMessages.map(SessionHistoryMessage::id)
            assertEquals(expectedIds.size, expectedIds.toSet().size)

            assertFalse(history.appendMessage(expectedMessages.last()))
            assertEquals(expectedIds, history.messages(session.id)
                .filter { it.category == "HISTORY" && it.historyVisible && it.role in setOf("USER", "ASSISTANT") }
                .sortedWith(compareBy(SessionHistoryMessage::turnSequence, SessionHistoryMessage::messageIndex))
                .map(SessionHistoryMessage::id))

            suspend fun readAllPages(direction: HistoryDirection): List<HistoryReadPage> {
                val pages = mutableListOf<HistoryReadPage>()
                var cursor: HistoryCursor? = null
                while (true) {
                    val page = history.read(
                        HistoryReadRequest(
                            sessionId = session.id,
                            upperBoundExclusive = Long.MAX_VALUE,
                            direction = direction,
                            cursor = cursor,
                            pageSize = 2,
                            tokenBudget = 10_000,
                        ),
                    )
                    pages += page
                    if (!page.hasMore) return pages
                    cursor = requireNotNull(page.continuation)
                }
            }

            val oldestPages = readAllPages(HistoryDirection.OLDEST_TO_NEWEST)
            assertEquals(2, oldestPages.size)
            assertTrue(oldestPages.all { it.records.isNotEmpty() && it.records.size <= 2 })
            val oldestRecords = oldestPages.flatMap(HistoryReadPage::records)
            assertEquals(expectedIds, oldestRecords.map { it.messageId })
            assertEquals(expectedIds.size, oldestRecords.map { it.messageId }.toSet().size)
            assertEquals(
                expectedMessages.map { it.turnSequence to it.messageIndex },
                oldestRecords.map { it.turnSequence to it.messageIndex },
            )

            val newestPages = readAllPages(HistoryDirection.NEWEST_TO_OLDEST)
            assertEquals(2, newestPages.size)
            assertEquals(expectedIds, newestPages.asReversed().flatMap { it.records }.map { it.messageId })
            assertEquals(expectedIds.size, newestPages.flatMap { it.records }.map { it.messageId }.toSet().size)

            val transcript = withTimeout(15_000L) {
                service.conversation(session.id).first { conversation ->
                    expectedIds.all { id -> conversation.messages.any { it.id == id } }
                }
            }
            val displayed = transcript.messages.filter { it.id in expectedIds.toSet() }
            assertEquals(expectedIds, displayed.map { it.id })
            assertEquals(expectedMessages.map(SessionHistoryMessage::text), displayed.map { it.text })
            assertEquals(
                expectedMessages.map { it.displayedAtEpochMillis ?: it.createdAtEpochMillis },
                displayed.map { it.timestampEpochMillis },
            )

            service.setViewedConversation(session.id)
            val viewedSecondSummary = withTimeout(15_000L) {
                service.mainSession.first { summary ->
                    summary != null && summary.id == session.id && summary.preview == "fixture reply 2" && !summary.unread
                }
            }
            assertFalse(viewedSecondSummary?.unread ?: true)
        } finally {
            scope.cancel()
            database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun appConversationUsesJsonlTailPagesKeepsStableAnchorForNewMessagesAndRecoversAfterRollback() = runBlocking {
        val token = UUID.randomUUID().toString()
        val databaseName = "conversation-tail-page-$token.db"
        val historyRoot = File(context.cacheDir, "conversation-tail-page-history-$token")
        val assetsRoot = File(context.cacheDir, "conversation-tail-page-assets-$token")
        context.deleteDatabase(databaseName)
        val database = ElymBotDatabase.open(context, databaseName)
        val history = JsonlSessionHistoryStore(historyRoot)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            val persona = testPersona()
            database.personaDao().insert(persona)
            val repository = repository(database, history, assetsRoot)
            repository.initialize()
            val session = requireNotNull(database.conversationDao().getMain())
            val baseCount = 115
            for (index in 0 until baseCount) {
                val message = SessionHistoryMessage(
                    id = "tail-message-${index.toString().padStart(3, '0')}",
                    sessionId = session.id,
                    turnSequence = index + 1L,
                    messageIndex = 0,
                    role = if (index % 2 == 0) "USER" else "ASSISTANT",
                    category = if (index % 13 == 0) "FEEDBACK" else "HISTORY",
                    text = "history $index",
                    createdAtEpochMillis = index + 1L,
                )
                history.appendMessage(message)
            }
            listOf(30L, 80L).forEachIndexed { offset, turnSequence ->
                history.appendMessage(
                    SessionHistoryMessage(
                        id = "hidden-scheduled-user-$offset",
                        sessionId = session.id,
                        turnSequence = turnSequence,
                        messageIndex = 1,
                        role = "USER",
                        category = "SCHEDULED_TASK",
                        text = "scheduled trigger $offset",
                        createdAtEpochMillis = turnSequence,
                    ),
                )
            }
            listOf(65L, 115L).distinct().forEach { turnSequence ->
                database.turnDao().insert(
                    testTurn(session.id, persona, turnSequence, turnSequence)
                        .copy(status = "COMPLETED", finishedAt = turnSequence + 1L),
                )
            }
            suspend fun insertPendingReply(
                messageId: String,
                turnSequence: Long,
                messageIndex: Int,
                status: String,
            ) {
                val ordinal = messageIndex
                database.messageDao().insert(
                    MessageEntity(
                        id = messageId,
                        sessionId = session.id,
                        turnSequence = turnSequence,
                        messageIndex = messageIndex,
                        role = "ASSISTANT",
                        text = "pending $status",
                        category = "OUTBOX",
                        status = null,
                        author = persona.name,
                    ),
                )
                database.replySubmissionDao().insert(
                    ReplySubmissionEntity(
                        messageId = messageId,
                        sessionId = session.id,
                        turnSequence = turnSequence,
                        executionId = "execution-$turnSequence",
                        attemptId = "attempt-$turnSequence",
                        toolStepOrdinal = 0,
                        toolCallOrdinal = ordinal,
                        messageOrdinal = ordinal,
                        toolCallId = "pending-call-$messageId",
                        suggestedDelayMillis = 0L,
                        historyVisibilityTargetKey = APP_TRANSCRIPT_TARGET_KEY,
                        acceptedAtEpochMillis = turnSequence,
                    ),
                )
                database.replyDeliveryDao().insert(
                    ReplyDeliveryEntity(
                        id = "delivery-$messageId",
                        messageId = messageId,
                        targetKey = "platform-target-$messageId",
                        targetKind = "PLATFORM",
                        channelId = "qq",
                        conversationId = "private:page-test",
                        accountId = "account-page-test",
                        actorId = "owner-page-test",
                        pluginId = "qq",
                        installationInstanceId = "qq-instance-page-test",
                        status = status,
                        historyVisibilityGate = true,
                        availableAtEpochMillis = turnSequence,
                        remoteMessageId = null,
                        failureCode = null,
                        updatedAtEpochMillis = turnSequence,
                    ),
                )
            }
            insertPendingReply("old-failed-reply", 65L, 1, "FAILED")
            insertPendingReply("old-unknown-reply", 65L, 2, "UNKNOWN")
            insertPendingReply("old-cancelled-reply", 65L, 3, "CANCELLED")
            insertPendingReply("current-pending-reply", 115L, 1, "PENDING")
            val service = ElymBotSessionService(
                context = context,
                repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = FixtureModelGateway,
                agentRuntime = AgentRuntime { flow { } },
                commandParser = SlashCommandParser { input, _ ->
                    if (input == "/help") CommandParseResult.Action(CommandAction.Help)
                    else CommandParseResult.NotCommand
                },
                scope = scope,
            )
            suspend fun awaitTranscriptPhase(
                phase: String,
                expectedFirstId: String,
                expectedLastId: String,
                expectedCount: Int,
            ) = withTimeoutOrNull(15_000L) {
                service.conversation(session.id).first { conversation ->
                    val historyMessages = conversation.messages.filter { it.id.startsWith("tail-message-") }
                    historyMessages.firstOrNull()?.id == expectedFirstId &&
                        historyMessages.lastOrNull()?.id == expectedLastId &&
                        historyMessages.size == expectedCount
                }
            } ?: run {
                val actual = withTimeoutOrNull(2_000L) { service.conversation(session.id).first() }
                val actualState = actual?.let { conversation ->
                    val historyMessages = conversation.messages.filter { it.id.startsWith("tail-message-") }
                    "first=${historyMessages.firstOrNull()?.id}, " +
                        "last=${historyMessages.lastOrNull()?.id}, " +
                        "historyCount=${historyMessages.size}, totalCount=${conversation.messages.size}, " +
                        "hasOlder=${conversation.hasOlderMessages}, " +
                        "sample=${conversation.messages.take(3).map { it.id }}"
                } ?: "no Conversation projection emitted"
                throw AssertionError(
                    "$phase timed out; expected first=$expectedFirstId, last=$expectedLastId, " +
                        "count=$expectedCount; actual $actualState",
                )
            }

            service.setViewedConversation(session.id)
            service.send(session.id, "/help", null)
            val initial = awaitTranscriptPhase("initial tail page", "tail-message-065", "tail-message-114", 50)
            assertEquals(50, initial.messages.size)
            assertEquals("tail-message-065", initial.messages.first().id)
            assertEquals("tail-message-114", initial.messages.last().id)
            assertTrue(initial.hasOlderMessages)
            assertTrue(initial.messages.any { it.id == "tail-message-104" })
            assertFalse(initial.messages.any { it.id.startsWith("hidden-scheduled-user-") })
            assertFalse(initial.messages.any(ChatMessage::localReceipt))
            assertEquals(listOf("current-pending-reply"), initial.pendingDeliveries.map { it.messageId })

            val newMessage = SessionHistoryMessage(
                id = "tail-message-115",
                sessionId = session.id,
                turnSequence = baseCount + 1L,
                messageIndex = 0,
                role = "USER",
                category = "HISTORY",
                text = "new live message",
                createdAtEpochMillis = baseCount + 1L,
            )
            history.appendMessage(newMessage)
            val afterNewMessage = awaitTranscriptPhase(
                "new message while viewed",
                "tail-message-065",
                "tail-message-115",
                51,
            )
            assertEquals("tail-message-065", afterNewMessage.messages.first().id)
            assertEquals(51, afterNewMessage.messages.size)

            service.loadOlderMessages(session.id)
            val afterFirstPage = awaitTranscriptPhase(
                "first older page",
                "tail-message-015",
                "tail-message-115",
                101,
            )
            assertEquals("tail-message-115", afterFirstPage.messages.last().id)
            assertEquals(afterFirstPage.messages.size, afterFirstPage.messages.map { it.id }.toSet().size)
            assertTrue(afterFirstPage.hasOlderMessages)

            service.loadOlderMessages(session.id)
            val fullyLoaded = awaitTranscriptPhase(
                "second older page",
                "tail-message-000",
                "tail-message-115",
                116,
            )
            assertEquals("tail-message-115", fullyLoaded.messages.last().id)
            val fullyLoadedHistory = fullyLoaded.messages.filter { it.id.startsWith("tail-message-") }
            assertEquals(116, fullyLoadedHistory.size)
            assertEquals(118, fullyLoaded.messages.size)
            assertEquals(fullyLoaded.messages.size, fullyLoaded.messages.map { it.id }.toSet().size)
            assertFalse(fullyLoaded.hasOlderMessages)
            assertTrue(fullyLoaded.messages.any(ChatMessage::localReceipt))

            service.setViewedConversation(session.id)
            val sameViewRetainsLoadedPages = awaitTranscriptPhase(
                "same viewed session retains loaded pages",
                "tail-message-000",
                "tail-message-115",
                116,
            )
            assertFalse(sameViewRetainsLoadedPages.hasOlderMessages)

            service.setViewedConversation(null)
            service.setViewedConversation(session.id)
            val resetToTail = awaitTranscriptPhase(
                "view reset to tail",
                "tail-message-066",
                "tail-message-115",
                50,
            )
            assertEquals(50, resetToTail.messages.size)
            assertEquals("tail-message-066", resetToTail.messages.first().id)
            assertTrue(resetToTail.hasOlderMessages)

            history.truncateAfter(session.id, 60L)
            val recoveredAfterRollback = awaitTranscriptPhase(
                "checkpoint rollback invalidates anchor",
                "tail-message-010",
                "tail-message-059",
                50,
            )
            assertEquals("tail-message-059", recoveredAfterRollback.messages.last().id)
            assertEquals(50, recoveredAfterRollback.messages.size)
            assertTrue(recoveredAfterRollback.hasOlderMessages)
            assertEquals(
                recoveredAfterRollback.messages.size,
                recoveredAfterRollback.messages.map { it.id }.toSet().size,
            )

            val restoredSession = requireNotNull(database.conversationDao().get(session.id))
            database.conversationDao().update(restoredSession.copy(nextTurnSequence = 120L))
            service.send(session.id, "/help", null)
            val commandAfterTurnGap = withTimeout(15_000L) {
                service.conversation(session.id).first { conversation ->
                    conversation.messages.count(ChatMessage::localReceipt) == 1
                }
            }
            assertEquals(
                listOf("tail-message-010", "tail-message-059"),
                commandAfterTurnGap.messages.filter { it.id.startsWith("tail-message-") }
                    .let { listOf(it.first().id, it.last().id) },
            )
            assertEquals(1, commandAfterTurnGap.messages.count(ChatMessage::localReceipt))
        } finally {
            scope.cancel()
            database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun appAnswerIsDurableBeforeCoreAndAcceptedProjectionRecoversExactlyOnce() = runBlocking {
        val token = UUID.randomUUID().toString()
        val databaseName = "control-answer-$token.db"
        val historyRoot = File(context.cacheDir, "control-answer-history-$token")
        val assetsRoot = File(context.cacheDir, "control-answer-assets-$token")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val failNextProjectionReservation = AtomicBoolean(false)
        val runtime = AnswerControlRuntime()
        val fixture = newAnswerFixture(
            databaseName = databaseName,
            historyRoot = historyRoot,
            assetsRoot = assetsRoot,
            scope = scope,
            runtime = runtime,
            afterHistoryProjectionReserved = {
                if (failNextProjectionReservation.compareAndSet(true, false)) {
                    error("synthetic accepted-control projection failure")
                }
            },
        )

        try {
            runtime.beforeControl = { request ->
                val answer = request.action as AgentControlAction.Answer
                val intent = requireNotNull(fixture.database.sessionControlIntentDao().get(request.controlId))
                assertEquals(SESSION_CONTROL_STATUS_PERSISTED, intent.status)
                assertEquals(SESSION_CONTROL_ACTION_ANSWER, intent.action)
                assertEquals("fixture answer", intent.messageText)
                assertEquals("app", intent.principalChannelId)
                assertEquals(fixture.session.id, intent.principalConversationId)
                assertEquals("local-user", intent.principalActorId)
                assertEquals(request.controlId, answer.message.messageId)
                assertEquals("fixture answer", (answer.message.segments.single() as AgentMessageSegment.Text).value)
                assertNull(fixture.history.message(fixture.session.id, request.controlId))
            }

            fixture.service.send(fixture.session.id, "fixture AskUser prompt", null)
            val originalInitiator = requireNotNull(runtime.awaitAskUser())
            assertEquals(MessageRoute("app", fixture.session.id, actorId = "local-user"), originalInitiator.route)
            assertEquals(
                fixture.history.messages(fixture.session.id).single { it.text == "fixture AskUser prompt" }.id,
                originalInitiator.messageId,
            )
            val waitingConversation = withTimeout(15_000L) {
                fixture.service.conversation(fixture.session.id).first { it.canAnswerAskUser }
            }
            assertTrue(waitingConversation.generating)
            assertFalse(waitingConversation.readOnly)

            failNextProjectionReservation.set(true)
            fixture.service.send(fixture.session.id, "fixture answer", null)

            val controlId = runtime.controlRequests.single().controlId
            val accepted = requireNotNull(fixture.database.sessionControlIntentDao().get(controlId))
            assertEquals(SESSION_CONTROL_STATUS_ACCEPTED, accepted.status)
            assertEquals("fixture answer", accepted.messageText)
            assertNull(fixture.history.message(fixture.session.id, controlId))
            assertEquals("PROJECTION_OUTBOX", fixture.database.messageDao().get(controlId)?.category)
            assertEquals(1, runtime.runCount.get())
            assertEquals(1, runtime.deliveredNotifications.get())

            val answeredConversation = withTimeout(15_000L) {
                fixture.service.conversation(fixture.session.id).first { !it.canAnswerAskUser }
            }
            assertFalse(answeredConversation.readOnly)
            assertEquals(
                SESSION_CONTROL_STATUS_PROJECTED,
                fixture.database.sessionControlIntentDao().get(controlId)?.status,
            )
            assertNull(fixture.database.sessionControlIntentDao().get(controlId)?.messageText)
            val firstRecoveryRow = requireNotNull(fixture.database.messageDao().get(controlId))
            assertEquals("POSITION_ANCHOR", firstRecoveryRow.category)
            assertEquals("", firstRecoveryRow.text)

            fixture.service.conversation(fixture.session.id).first()

            val projected = fixture.history.messages(fixture.session.id).single { it.id == controlId }
            assertEquals("fixture answer", projected.text)
            assertEquals("USER", projected.role)
            assertTrue(projected.historyVisible)
            assertEquals(accepted.createdAtEpochMillis, projected.createdAtEpochMillis)
            assertEquals(2, projected.messageIndex)
            assertEquals(SESSION_CONTROL_STATUS_PROJECTED, fixture.database.sessionControlIntentDao().get(controlId)?.status)
            assertNull(fixture.database.sessionControlIntentDao().get(controlId)?.messageText)
            assertEquals("POSITION_ANCHOR", fixture.database.messageDao().get(controlId)?.category)
            assertEquals(1, fixture.history.messages(fixture.session.id).count { it.id == controlId })
            assertEquals(1L, fixture.database.turnDao().latest(fixture.session.id)?.sequence)
            assertEquals(1, runtime.controlRequests.size)
            assertEquals(1, runtime.runCount.get())
        } finally {
            runCatching { fixture.service.stop(fixture.session.id) }
            scope.cancel()
            fixture.database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun appAskUserCapabilityIsSessionLocalAndInvalidatedForReadOnlySession() = runBlocking {
        val token = UUID.randomUUID().toString()
        val databaseName = "ask-user-capability-$token.db"
        val historyRoot = File(context.cacheDir, "ask-user-capability-history-$token")
        val assetsRoot = File(context.cacheDir, "ask-user-capability-assets-$token")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val runtime = AnswerControlRuntime()
        val fixture = newAnswerFixture(
            databaseName = databaseName,
            historyRoot = historyRoot,
            assetsRoot = assetsRoot,
            scope = scope,
            runtime = runtime,
        )

        try {
            fixture.service.send(fixture.session.id, "fixture AskUser prompt", null)
            runtime.awaitAskUser()

            val waitingConversation = withTimeout(15_000L) {
                fixture.service.conversation(fixture.session.id).first { it.canAnswerAskUser }
            }
            assertFalse(waitingConversation.readOnly)

            val otherSessionId = fixture.service.newSession(fixture.session.personaId)
            assertFalse(fixture.service.conversation(otherSessionId).first().canAnswerAskUser)

            val now = System.currentTimeMillis()
            fixture.database.platformRouteDao().insertBinding(
                PlatformConversationBindingEntity(
                    pluginId = "fixture.qq",
                    installationInstanceId = "fixture-installation",
                    channelId = "qq",
                    accountId = "fixture-account",
                    conversationId = "fixture-conversation",
                    actorId = "fixture-owner",
                    sessionId = fixture.session.id,
                    historyVisibility = "PRIVATE_ONLY",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            val readOnlyConversation = withTimeout(15_000L) {
                fixture.service.conversation(fixture.session.id).first { it.readOnly }
            }
            assertFalse(readOnlyConversation.canAnswerAskUser)

            val sendFailure = runCatching {
                fixture.service.send(fixture.session.id, "fixture answer", null)
            }.exceptionOrNull()
            assertTrue(sendFailure is UiServiceException)
            assertEquals(UiIssue.ReadOnlyConversation, (sendFailure as UiServiceException).issue)
            assertTrue(runtime.controlRequests.isEmpty())

        } finally {
            runCatching { fixture.service.stop(fixture.session.id) }
            scope.cancel()
            fixture.database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun appAskUserCapabilityClearsWhenTurnIsStopped() = runBlocking {
        val token = UUID.randomUUID().toString()
        val databaseName = "ask-user-stop-$token.db"
        val historyRoot = File(context.cacheDir, "ask-user-stop-history-$token")
        val assetsRoot = File(context.cacheDir, "ask-user-stop-assets-$token")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val runtime = AnswerControlRuntime()
        val fixture = newAnswerFixture(
            databaseName = databaseName,
            historyRoot = historyRoot,
            assetsRoot = assetsRoot,
            scope = scope,
            runtime = runtime,
        )

        try {
            fixture.service.send(fixture.session.id, "fixture AskUser prompt", null)
            runtime.awaitAskUser()
            withTimeout(15_000L) {
                fixture.service.conversation(fixture.session.id).first { it.canAnswerAskUser }
            }

            fixture.service.stop(fixture.session.id)
            val stoppedConversation = withTimeout(15_000L) {
                fixture.service.conversation(fixture.session.id).first {
                    !it.generating && !it.canAnswerAskUser
                }
            }
            assertFalse(stoppedConversation.canAnswerAskUser)
            assertEquals("STOPPED", fixture.database.turnDao().latest(fixture.session.id)?.status)
        } finally {
            runCatching { fixture.service.stop(fixture.session.id) }
            scope.cancel()
            fixture.database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun acceptedAppAnswerKeepsItsReservedPositionBeforeAnImmediateCoreReply() = runBlocking {
        val token = UUID.randomUUID().toString()
        val databaseName = "control-order-$token.db"
        val historyRoot = File(context.cacheDir, "control-order-history-$token")
        val assetsRoot = File(context.cacheDir, "control-order-assets-$token")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val resultId = "core-result-$token"
        lateinit var fixture: AnswerFixture
        val runtime = AnswerControlRuntime(respondToControl = { request ->
            val intent = requireNotNull(fixture.database.sessionControlIntentDao().get(request.controlId))
            val answerAnchor = requireNotNull(fixture.database.messageDao().get(request.controlId))
            assertEquals(SESSION_CONTROL_STATUS_PERSISTED, intent.status)
            assertEquals("POSITION_ANCHOR", answerAnchor.category)
            assertEquals(2, answerAnchor.messageIndex)

            fixture.repository.appendHistoryMessage(
                SessionHistoryMessage(
                    id = resultId,
                    sessionId = request.executionKey.sessionId,
                    turnSequence = request.executionKey.turnSequence,
                    messageIndex = 0,
                    role = "ASSISTANT",
                    text = "Core result accepted before control returns",
                    category = "HISTORY",
                    createdAtEpochMillis = System.currentTimeMillis() + 1,
                ),
            )
            val resultRow = requireNotNull(fixture.database.messageDao().get(resultId))
            assertEquals(3, resultRow.messageIndex)
            AgentControlResult.Accepted
        })
        fixture = newAnswerFixture(databaseName, historyRoot, assetsRoot, scope, runtime)

        try {
            fixture.service.send(fixture.session.id, "fixture AskUser prompt", null)
            runtime.awaitAskUser()

            fixture.service.send(fixture.session.id, "fixture answer", null)

            val answerId = runtime.controlRequests.single().controlId
            val answer = requireNotNull(fixture.history.message(fixture.session.id, answerId))
            val result = requireNotNull(fixture.history.message(fixture.session.id, resultId))
            assertEquals("fixture answer", answer.text)
            assertTrue(answer.messageIndex < result.messageIndex)
            assertEquals(2, answer.messageIndex)
            assertEquals(3, result.messageIndex)
            assertEquals(
                listOf("fixture AskUser prompt", "fixture question", "fixture answer", "Core result accepted before control returns"),
                fixture.history.messages(fixture.session.id)
                    .filter { it.turnSequence == 1L }
                    .sortedBy(SessionHistoryMessage::messageIndex)
                    .map(SessionHistoryMessage::text),
            )
            assertEquals(1, runtime.runCount.get())
        } finally {
            runCatching { fixture.service.stop(fixture.session.id) }
            scope.cancel()
            fixture.database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun rejectedAppAnswerRemainsQueryableAndDoesNotCreateAnotherTurn() = runBlocking {
        val token = UUID.randomUUID().toString()
        val databaseName = "control-rejected-$token.db"
        val historyRoot = File(context.cacheDir, "control-rejected-history-$token")
        val assetsRoot = File(context.cacheDir, "control-rejected-assets-$token")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val runtime = AnswerControlRuntime(
            respondToControl = { AgentControlResult.Rejected(AgentControlRejection.REENTRANT) },
        )
        val fixture = newAnswerFixture(databaseName, historyRoot, assetsRoot, scope, runtime)

        try {
            fixture.service.send(fixture.session.id, "fixture AskUser prompt", null)
            runtime.awaitAskUser()

            val issue = try {
                fixture.service.send(fixture.session.id, "rejected answer", null)
                null
            } catch (failure: UiServiceException) {
                failure.issue
            }
            assertEquals(UiIssue.Busy, issue)
            val intent = fixture.database.sessionControlIntentDao().forSession(fixture.session.id).single()
            assertEquals(SESSION_CONTROL_STATUS_REJECTED, intent.status)
            assertEquals(AgentControlRejection.REENTRANT.name, intent.resultCode)
            assertEquals("rejected answer", intent.messageText)
            assertNull(fixture.history.message(fixture.session.id, intent.controlId))
            assertEquals("POSITION_ANCHOR", fixture.database.messageDao().get(intent.controlId)?.category)
            assertEquals("", fixture.database.messageDao().get(intent.controlId)?.text)
            assertEquals(1, runtime.controlRequests.size)
            assertEquals(1, runtime.runCount.get())

            fixture.service.conversation(fixture.session.id).first()
            assertEquals(SESSION_CONTROL_STATUS_REJECTED, fixture.database.sessionControlIntentDao().get(intent.controlId)?.status)
            assertEquals(1, runtime.controlRequests.size)
            assertEquals(1, runtime.runCount.get())
        } finally {
            runCatching { fixture.service.stop(fixture.session.id) }
            scope.cancel()
            fixture.database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun unknownAppAnswerIsRetainedAndNeverReplayed() = runBlocking {
        val token = UUID.randomUUID().toString()
        val databaseName = "control-unknown-$token.db"
        val historyRoot = File(context.cacheDir, "control-unknown-history-$token")
        val assetsRoot = File(context.cacheDir, "control-unknown-assets-$token")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val runtime = AnswerControlRuntime(
            respondToControl = { error("synthetic unknown control result") },
        )
        val fixture = newAnswerFixture(databaseName, historyRoot, assetsRoot, scope, runtime)

        try {
            fixture.service.send(fixture.session.id, "fixture AskUser prompt", null)
            runtime.awaitAskUser()

            val issue = try {
                fixture.service.send(fixture.session.id, "uncertain answer", null)
                null
            } catch (failure: UiServiceException) {
                failure.issue
            }
            assertEquals(UiIssue.Failed, issue)
            val intent = fixture.database.sessionControlIntentDao().forSession(fixture.session.id).single()
            assertEquals(SESSION_CONTROL_STATUS_UNKNOWN, intent.status)
            assertEquals("CONTROL_RESULT_UNKNOWN", intent.resultCode)
            assertEquals("uncertain answer", intent.messageText)
            assertNull(fixture.history.message(fixture.session.id, intent.controlId))
            assertEquals("POSITION_ANCHOR", fixture.database.messageDao().get(intent.controlId)?.category)
            assertEquals("", fixture.database.messageDao().get(intent.controlId)?.text)

            fixture.service.conversation(fixture.session.id).first()
            assertEquals(SESSION_CONTROL_STATUS_UNKNOWN, fixture.database.sessionControlIntentDao().get(intent.controlId)?.status)
            assertEquals(1, runtime.controlRequests.size)
            assertEquals(1, runtime.runCount.get())
        } finally {
            runCatching { fixture.service.stop(fixture.session.id) }
            scope.cancel()
            fixture.database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun appAnswerRequiresExactOriginalAppInitiator() {
        val appRoute = MessageRoute("app", "session", actorId = "local-user")
        val exact = AgentTurnInitiator(appRoute, "original-input")
        assertTrue(hasExactTurnInitiator(exact, appRoute, "original-input"))
        assertFalse(hasExactTurnInitiator(exact, appRoute, "different-input"))
        assertFalse(hasExactTurnInitiator(AgentTurnInitiator(MessageRoute("qq", "session", "acct", "owner"), "original-input"), appRoute, "original-input"))
        assertFalse(hasExactTurnInitiator(AgentTurnInitiator(MessageRoute("app", "session", actorId = "other-user"), "original-input"), appRoute, "original-input"))
        assertFalse(hasExactTurnInitiator(null, appRoute, "original-input"))
    }

    @Test
    fun askUserDeliveryCapabilityIsScopedToTheExactInitiator() = runBlocking {
        val appRoute = MessageRoute("app", "session", actorId = "local-user")
        val appInitiator = AgentTurnInitiator(appRoute, "original-input")
        val markedSubmitter = object : ReplySubmitter, AskUserReplyDeliveryLookup {
            override suspend fun submit(submission: ReplySubmission): ReplySubmissionResult =
                error("No reply should be submitted by this capability check.")

            override suspend fun isReplyDelivered(
                executionKey: AgentExecutionKey,
                submissionMessageId: String,
            ): Boolean = false
        }

        val appRequestSubmitter = askUserScopedReplySubmitter(
            delegate = markedSubmitter,
            turnInitiator = appInitiator,
            expectedAppRoute = appRoute,
            expectedMessageId = "original-input",
            isScheduledTurn = false,
            isPlatformTurn = false,
        )
        assertTrue(appRequestSubmitter is AskUserReplyDeliveryLookup)

        val qqRequestSubmitter = askUserScopedReplySubmitter(
            delegate = markedSubmitter,
            turnInitiator = AgentTurnInitiator(
                MessageRoute("qq", "session", accountId = "account", actorId = "owner"),
                "qq-input",
            ),
            expectedAppRoute = appRoute,
            expectedMessageId = "qq-input",
            isScheduledTurn = false,
            isPlatformTurn = true,
        )
        assertFalse(qqRequestSubmitter is AskUserReplyDeliveryLookup)

        val qqKey = AgentExecutionKey("qq-session", "execution", "attempt", 1)
        var authorized = true
        val qqLookup = object : ReplySubmitter, AskUserReplyDeliveryLookup {
            override suspend fun submit(submission: ReplySubmission): ReplySubmissionResult =
                error("No reply should be submitted by this capability check.")

            override suspend fun isReplyDelivered(
                executionKey: AgentExecutionKey, submissionMessageId: String,
            ): Boolean = true
        }
        val scopedQq = askUserScopedReplySubmitter(
            delegate = qqLookup,
            turnInitiator = AgentTurnInitiator(MessageRoute("qq", "group:100:member:1", "account", "1"), "qq-input"),
            expectedAppRoute = appRoute,
            expectedMessageId = "qq-input",
            isScheduledTurn = false,
            isPlatformTurn = true,
            platformExecutionKey = qqKey,
            authorizePlatform = { authorized },
        ) as AskUserReplyDeliveryLookup
        assertTrue(scopedQq.isReplyDelivered(qqKey, "submission"))
        assertFalse(scopedQq.isReplyDelivered(qqKey.copy(attemptId = "other"), "submission"))
        authorized = false
        assertFalse(scopedQq.isReplyDelivered(qqKey, "submission"))
        authorized = true
        val fixtureLookup = askUserScopedReplySubmitter(
            delegate = qqLookup,
            turnInitiator = AgentTurnInitiator(
                MessageRoute("fixture", "conversation", "account", "actor",
                    com.elymbot.core.contract.ToolInstallationIdentity("fixture", "installation"),
                    com.elymbot.core.contract.PlatformMessageScene.PRIVATE),
                "fixture-input",
            ),
            expectedAppRoute = appRoute,
            expectedMessageId = "fixture-input",
            isScheduledTurn = false,
            isPlatformTurn = true,
            platformExecutionKey = qqKey,
            authorizePlatform = { authorized },
        ) as AskUserReplyDeliveryLookup
        assertTrue(fixtureLookup.isReplyDelivered(qqKey, "submission"))
        authorized = false
        assertFalse(fixtureLookup.isReplyDelivered(qqKey, "submission"))

        val scheduledRequestSubmitter = askUserScopedReplySubmitter(
            delegate = markedSubmitter,
            turnInitiator = null,
            expectedAppRoute = appRoute,
            expectedMessageId = "scheduled-input",
            isScheduledTurn = true,
            isPlatformTurn = false,
        )
        assertFalse(scheduledRequestSubmitter is AskUserReplyDeliveryLookup)

        val retryRequestSubmitter = askUserScopedReplySubmitter(
            delegate = markedSubmitter,
            turnInitiator = null,
            expectedAppRoute = appRoute,
            expectedMessageId = "retry-input",
            isScheduledTurn = false,
            isPlatformTurn = false,
        )
        assertFalse(retryRequestSubmitter is AskUserReplyDeliveryLookup)
    }

    @Test
    fun retryServiceRestoresOriginalAppInitiatorAndAskUserDeliveryCapability() = runBlocking {
        val token = UUID.randomUUID().toString()
        val databaseName = "retry-ask-user-capability-$token.db"
        val historyRoot = File(context.cacheDir, "retry-ask-user-history-$token")
        val assetsRoot = File(context.cacheDir, "retry-ask-user-assets-$token")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val askUserCapability = CompletableDeferred<Boolean>()
        val turnInitiator = CompletableDeferred<AgentTurnInitiator?>()
        val runtime = AgentRuntime { request ->
            askUserCapability.complete(request.replySubmitter is AskUserReplyDeliveryLookup)
            turnInitiator.complete(request.turnInitiator)
            flow {
                emit(AgentEvent.Finished(request.executionId, request.attemptId, AgentTerminalStatus.COMPLETED))
            }
        }
        val fixture = newAnswerFixture(databaseName, historyRoot, assetsRoot, scope, runtime)

        try {
            val now = System.currentTimeMillis()
            val userMessageId = "retry-user-$token"
            val persona = requireNotNull(fixture.database.personaDao().get(fixture.session.personaId))
            val previousTurn = testTurn(fixture.session.id, persona, sequence = 1, startedAt = now).copy(
                status = "FAILED",
                finishedAt = now + 1,
                primaryServiceId = "fixture-model-service",
                primaryModelId = "fixture-model",
                failureKind = "CONNECTION",
                retryable = true,
            )
            fixture.database.turnDao().insert(previousTurn)
            fixture.database.messageDao().insert(
                com.elymbot.android.data.MessageEntity(
                    id = userMessageId,
                    sessionId = fixture.session.id,
                    turnSequence = previousTurn.sequence,
                    messageIndex = 0,
                    role = "USER",
                    text = "retry input",
                    category = "HISTORY",
                    status = null,
                    author = null,
                ),
            )
            fixture.history.appendMessage(
                SessionHistoryMessage(
                    id = userMessageId,
                    sessionId = fixture.session.id,
                    turnSequence = previousTurn.sequence,
                    messageIndex = 0,
                    role = "USER",
                    text = "retry input",
                    category = "HISTORY",
                    createdAtEpochMillis = now,
                ),
            )

            fixture.service.retry(fixture.session.id)

            assertTrue(withTimeout(15_000L) { askUserCapability.await() })
            val initiator = requireNotNull(withTimeout(15_000L) { turnInitiator.await() })
            assertEquals(MessageRoute("app", fixture.session.id, actorId = "local-user"), initiator.route)
            assertEquals(userMessageId, initiator.messageId)
            withTimeout(15_000L) {
                fixture.database.turnDao().observeForSession(fixture.session.id).first { turns ->
                    turns.singleOrNull {
                        it.sequence == previousTurn.sequence &&
                            it.attemptId != previousTurn.attemptId &&
                            it.status == "COMPLETED"
                    } != null
                }
            }
            assertEquals("COMPLETED", fixture.database.turnDao().latest(fixture.session.id)?.status)
        } finally {
            runCatching { fixture.service.stop(fixture.session.id) }
            scope.cancel()
            scope.coroutineContext[kotlinx.coroutines.Job]?.join()
            fixture.database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
        }
    }

    @Test
    fun answerControlIdCannotBeReusedForAnotherIntent() = runBlocking {
        val token = UUID.randomUUID().toString()
        val databaseName = "control-id-$token.db"
        val historyRoot = File(context.cacheDir, "control-id-history-$token")
        val assetsRoot = File(context.cacheDir, "control-id-assets-$token")
        val database = ElymBotDatabase.open(context, databaseName)
        try {
            database.personaDao().insert(testPersona())
            val repository = repository(
                database,
                JsonlSessionHistoryStore(historyRoot),
                assetsRoot,
            )
            repository.initialize()
            val sessionId = requireNotNull(database.conversationDao().getMain()).id
            val now = System.currentTimeMillis()
            val intent = SessionControlIntentEntity(
                controlId = "stable-control-id",
                sessionId = sessionId,
                executionId = "execution",
                attemptId = "attempt",
                turnSequence = 1,
                principalChannelId = "app",
                principalConversationId = sessionId,
                principalAccountId = null,
                principalActorId = "local-user",
                action = SESSION_CONTROL_ACTION_ANSWER,
                messageText = "first intent",
                createdAtEpochMillis = now,
                status = SESSION_CONTROL_STATUS_PERSISTED,
                resultCode = null,
                updatedAtEpochMillis = now,
            )
            database.sessionControlIntentDao().insert(intent)
            var collisionRejected = false
            try {
                database.sessionControlIntentDao().insert(intent.copy(messageText = "different intent"))
            } catch (_: Exception) {
                collisionRejected = true
            }
            assertTrue(collisionRejected)
            assertEquals(intent, database.sessionControlIntentDao().get(intent.controlId))
        } finally {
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

    private suspend fun newAnswerFixture(
        databaseName: String,
        historyRoot: File,
        assetsRoot: File,
        scope: CoroutineScope,
        runtime: AgentRuntime,
        afterHistoryProjectionReserved: suspend () -> Unit = {},
    ): AnswerFixture {
        context.deleteDatabase(databaseName)
        val database = ElymBotDatabase.open(context, databaseName)
        try {
            database.personaDao().insert(testPersona())
            val history = JsonlSessionHistoryStore(historyRoot)
            val repository = repository(
                database = database,
                history = history,
                assetsRoot = assetsRoot,
                afterHistoryProjectionReserved = afterHistoryProjectionReserved,
            )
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
            val service = ElymBotSessionService(
                context = context,
                repository = repository,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = FixtureModelGateway,
                agentRuntime = runtime,
                commandParser = SlashCommandParser { _, _ -> CommandParseResult.NotCommand },
                scope = scope,
            )
            return AnswerFixture(database, history, repository, service, session)
        } catch (failure: Throwable) {
            database.close()
            context.deleteDatabase(databaseName)
            historyRoot.deleteRecursively()
            assetsRoot.deleteRecursively()
            throw failure
        }
    }

    private data class AnswerFixture(
        val database: ElymBotDatabase,
        val history: JsonlSessionHistoryStore,
        val repository: ElymBotDataRepository,
        val service: ElymBotSessionService,
        val session: ConversationEntity,
    )

    private class AnswerControlRuntime(
        private val respondToControl: suspend (AgentControlRequest) -> AgentControlResult = {
            AgentControlResult.Accepted
        },
    ) : AgentRuntime, AgentRuntimeControl {
        val runCount = AtomicInteger()
        val deliveredNotifications = AtomicInteger()
        val controlRequests = CopyOnWriteArrayList<AgentControlRequest>()
        private val askUserReady = CompletableDeferred<AgentTurnInitiator?>()
        private val answerApplied = CompletableDeferred<Unit>()
        @Volatile var beforeControl: suspend (AgentControlRequest) -> Unit = {}

        override fun run(request: com.elymbot.core.contract.AgentRequest) = flow {
            runCount.incrementAndGet()
            val key = AgentExecutionKey(
                sessionId = request.sessionId,
                executionId = request.executionId,
                attemptId = request.attemptId,
                turnSequence = request.turnSequence,
            )
            val accepted = request.replySubmitter.submit(
                ReplySubmission(
                    context = ReplySubmissionContext(
                        sessionId = request.sessionId,
                        executionId = request.executionId,
                        attemptId = request.attemptId,
                        turnSequence = request.turnSequence,
                        toolStepOrdinal = 0,
                        toolCallOrdinal = 0,
                        toolCallId = "fixture-ask-user",
                    ),
                    messages = listOf(ReplyMessage("fixture question", suggestedDelayMillis = 0)),
                ),
            ) as? ReplySubmissionResult.Accepted ?: error("Fixture AskUser reply was not accepted.")
            val lookup = request.replySubmitter as? AskUserReplyDeliveryLookup
                ?: error("Host did not provide the durable AskUser delivery lookup.")
            withTimeout(15_000L) {
                while (!lookup.isReplyDelivered(key, accepted.messageIds.single())) delay(10L)
            }
            emit(AgentEvent.Snapshot(AgentExecutionSnapshot(key, AgentExecutionPhase.WAITING_FOR_ANSWER)))
            askUserReady.complete(request.turnInitiator)
            answerApplied.await()
            emit(AgentEvent.Snapshot(AgentExecutionSnapshot(key, AgentExecutionPhase.RUNNING)))
            emit(AgentEvent.Finished(request.executionId, request.attemptId, AgentTerminalStatus.COMPLETED))
        }

        override suspend fun control(request: AgentControlRequest): AgentControlResult {
            controlRequests += request
            beforeControl(request)
            val result = respondToControl(request)
            if (result == AgentControlResult.Accepted) answerApplied.complete(Unit)
            return result
        }

        override suspend fun notifyAskUserReplyDelivered(
            executionKey: AgentExecutionKey,
            submissionMessageId: String,
        ): AgentControlResult {
            deliveredNotifications.incrementAndGet()
            return AgentControlResult.Accepted
        }

        suspend fun awaitAskUser(): AgentTurnInitiator? = withTimeout(15_000L) { askUserReady.await() }
    }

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
