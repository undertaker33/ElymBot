package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.CheckpointEntity
import com.elymbot.android.data.ConversationEntity
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.MessageEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.ReplyDeliveryStatus
import com.elymbot.android.data.ReplyDeliveryTargetKind
import com.elymbot.android.data.RetiredReplyReceiptEntity
import com.elymbot.android.data.RoomHistoryStore
import com.elymbot.android.data.SessionHistoryAttachment
import com.elymbot.android.data.SessionHistoryMessage
import com.elymbot.android.data.TurnEntity
import com.elymbot.android.ui.ChatDeliveryStatus
import com.elymbot.android.ui.UiIssue
import com.elymbot.android.ui.UiServiceException
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.CommandNames
import com.elymbot.core.contract.CommandParseResult
import com.elymbot.core.contract.HistoryDirection
import com.elymbot.core.contract.HistoryMessageStatus
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.HistoryRole
import com.elymbot.core.contract.HistorySummaryCandidate
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.MediaReplyMessage
import com.elymbot.core.contract.MediaReplySubmission
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.ReplyMediaKind
import com.elymbot.core.contract.ReplyMediaOption
import com.elymbot.core.contract.ReplyMediaSource
import com.elymbot.core.contract.ReplyMediaSegment
import com.elymbot.core.contract.ReplyRejectionCode
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.SlashCommandParser
import com.elymbot.core.contract.SummaryCommitResult
import com.elymbot.core.contract.ToolInstallationIdentity
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomReplySubmitterTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val historyRoots = mutableListOf<File>()

    @After
    fun cleanupHistoryFiles() {
        historyRoots.forEach { it.deleteRecursively() }
    }

    @Test
    fun mediaQueuePreservesOrderAndReplaysAfterOriginalDisappears() = runBlocking {
        val database = newDatabase()
        val original = File.createTempFile("reply-media-", ".png", context.cacheDir)
        try {
            original.writeBytes(byteArrayOf(1, 2, 3))
            val turn = seedRunningTurn(database, sequence = 1)
            val history = newHistoryStore()
            history.seedRoomHistory(database, turn.sessionId)
            val route = appReplyMediaRoute(turn.sessionId)
            val option = ReplyMediaOption("opaque", ReplyMediaKind.IMAGE, "image.png", ReplyMediaSource.CURRENT)
            var authorized = true
            val submitter = RoomReplySubmitter(
                database = database,
                targetSnapshotProvider = appTranscriptTarget(),
                availableMedia = { if (authorized) listOf(option) else emptyList() },
                resolveForSubmission = { _, token ->
                    if (authorized && token == option.token) ResolvedReplyMedia(
                        MediaResourceReference("resource", "image/png", "image.png", 3, route),
                        SessionHistoryAttachment("source:0", original.absolutePath, "image/png", 3),
                        ReplyMediaKind.IMAGE,
                    ) else null
                },
                retainMediaLease = { AutoCloseable {} },
            )
            val request = MediaReplySubmission(
                submission(turn, 0, listOf("unused")).context,
                listOf(
                    MediaReplyMessage(listOf(
                        ReplyMediaSegment.Text("before"),
                        ReplyMediaSegment.Existing("opaque"),
                        ReplyMediaSegment.Text("after"),
                    ), 0),
                    MediaReplyMessage(listOf(ReplyMediaSegment.Text("next")), 50),
                ),
            )
            val accepted = submitter.submitMedia(request) as ReplySubmissionResult.Accepted
            val firstId = accepted.messageIds.first()
            val row = database.messageDao().get(firstId)!!
            val decoded = com.elymbot.android.data.AgentMessageJson.decode(
                kotlinx.serialization.json.Json.parseToJsonElement(row.normalizedMessageJson!!)
                    .let { it as kotlinx.serialization.json.JsonObject },
            )
            assertEquals(3, decoded.segments.size)
            assertTrue(decoded.segments[0] is com.elymbot.core.contract.AgentMessageSegment.Text)
            assertTrue(decoded.segments[1] is com.elymbot.core.contract.AgentMessageSegment.Image)
            assertTrue(decoded.segments[2] is com.elymbot.core.contract.AgentMessageSegment.Text)
            val attachment = database.replyDeliveryDao().replyAttachments(firstId).single()
            assertEquals("$firstId:1", attachment.id)
            assertEquals(original.absolutePath, attachment.privatePath)
            val delivery = database.replyDeliveryDao().forMessage(firstId).single()
            assertEquals(ReplyDeliveryStatus.PENDING.name, delivery.status)
            assertEquals(1, database.replyDeliveryDao().releaseDueAppTranscript(delivery.id, Long.MAX_VALUE))
            assertTrue(repository(database, history).projectDeliveredHistoryMessage(turn.sessionId, firstId))
            val projected = history.message(turn.sessionId, firstId)!!
            assertEquals("$firstId:1", projected.attachments.single().id)
            assertNotNull(projected.normalizedMessageJson)

            val mediaOnly = request.copy(
                context = request.context.copy(toolCallOrdinal = 2, toolCallId = "media-only"),
                messages = listOf(MediaReplyMessage(listOf(ReplyMediaSegment.Existing("opaque")), 0)),
            )
            val mediaId = (submitter.submitMedia(mediaOnly) as ReplySubmissionResult.Accepted).messageIds.single()
            val mediaDelivery = database.replyDeliveryDao().forMessage(mediaId).single()
            assertEquals(1, database.replyDeliveryDao().releaseDueAppTranscript(mediaDelivery.id, Long.MAX_VALUE))
            assertTrue(repository(database, history).projectDeliveredHistoryMessage(turn.sessionId, mediaId))
            assertEquals("", history.message(turn.sessionId, mediaId)?.text)
            assertEquals("$mediaId:0", history.message(turn.sessionId, mediaId)?.attachments?.single()?.id)

            original.delete()
            authorized = false
            assertEquals(accepted, submitter.submitMedia(request))
            val changed = request.copy(messages = request.messages.mapIndexed { index, message ->
                if (index == 0) message.copy(segments = listOf(
                    ReplyMediaSegment.Text("before"), ReplyMediaSegment.Existing("different"),
                    ReplyMediaSegment.Text("after"),
                )) else message
            })
            assertEquals(ReplySubmissionResult.Rejected(ReplyRejectionCode.INVALID_REQUEST), submitter.submitMedia(changed))
            val newCall = request.copy(context = request.context.copy(toolCallOrdinal = 1, toolCallId = "new"))
            assertEquals(ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED), submitter.submitMedia(newCall))
            assertEquals(1, database.replyDeliveryDao().replyAttachments(firstId).size)
        } finally {
            original.delete()
            database.close()
        }
    }

    @Test
    fun mediaQueueRejectsWrongRouteAndPartialAuthorizationBeforeWriting() = runBlocking {
        val database = newDatabase()
        try {
            val turn = seedRunningTurn(database, sequence = 1)
            val route = MessageRoute("test", "conversation-origin", accountId = "account")
            val scopedRoute = route.copy(installationIdentity = ToolInstallationIdentity("plugin-origin", "instance-origin"))
            val mentionedTarget = ReplyTargetSnapshotProvider {
                ReplyTargetSnapshot(
                    listOf(ReplyDeliveryTarget(
                        "origin", ReplyDeliveryTargetKind.PLATFORM, route,
                        scopedRoute.installationIdentity, mentionAccountId = "recipient",
                    )),
                    "origin",
                )
            }
            val options = listOf("one", "two").map {
                ReplyMediaOption(it, ReplyMediaKind.FILE, null, ReplyMediaSource.HISTORY)
            }
            var wrongRoute = true
            var missing = false
            var retained = 0
            var released = 0
            val resolve: suspend (ReplySubmissionContext, String) -> ResolvedReplyMedia? = { _, token ->
                if (missing && token == "two") null else ResolvedReplyMedia(
                    MediaResourceReference("resource-$token", "application/pdf", scope =
                        if (wrongRoute) scopedRoute.copy(conversationId = "other") else scopedRoute),
                    SessionHistoryAttachment("source:$token", "/test/$token", "application/pdf", 3),
                    ReplyMediaKind.FILE,
                )
            }
            val request = MediaReplySubmission(
                submission(turn, 0, listOf("unused")).context,
                listOf(MediaReplyMessage(listOf(ReplyMediaSegment.Existing("one"), ReplyMediaSegment.Existing("two")), 0)),
            )
            val submitter = RoomReplySubmitter(
                database, mentionedTarget, availableMedia = { options }, resolveForSubmission = resolve,
                retainMediaLease = { retained++; AutoCloseable { released++ } },
            )
            assertEquals(ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED), submitter.submitMedia(request))
            wrongRoute = false
            missing = true
            assertEquals(ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED), submitter.submitMedia(request))
            assertEquals(retained, released)
            assertEquals(3, retained)
            missing = false
            val multipleTargets = RoomReplySubmitter(
                database, externalTargets("origin", "mirror"), availableMedia = { options }, resolveForSubmission = resolve,
            )
            assertEquals(ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED), multipleTargets.submitMedia(request))
            val duplicateOptions = RoomReplySubmitter(
                database, mentionedTarget, availableMedia = { options + options.first() }, resolveForSubmission = resolve,
                retainMediaLease = { AutoCloseable {} },
            )
            assertEquals(ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED), duplicateOptions.submitMedia(request))
            val invalidResource = RoomReplySubmitter(
                database, mentionedTarget, availableMedia = { options },
                resolveForSubmission = { _, _ -> ResolvedReplyMedia(
                    MediaResourceReference("", "application/pdf", scope = scopedRoute),
                    SessionHistoryAttachment("source", "", "application/pdf", 0), ReplyMediaKind.FILE,
                ) },
                retainMediaLease = { AutoCloseable {} },
            )
            assertEquals(ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED), invalidResource.submitMedia(request))
            val otherInstance = RoomReplySubmitter(
                database, mentionedTarget, availableMedia = { options },
                resolveForSubmission = { _, token -> ResolvedReplyMedia(
                    MediaResourceReference("resource-$token", "application/pdf",
                        scope = scopedRoute.copy(installationIdentity = ToolInstallationIdentity("plugin-origin", "other"))),
                    SessionHistoryAttachment("source:$token", "/test/$token", "application/pdf", 3), ReplyMediaKind.FILE,
                ) },
                retainMediaLease = { AutoCloseable {} },
            )
            assertEquals(ReplySubmissionResult.Rejected(ReplyRejectionCode.NOT_AUTHORIZED), otherInstance.submitMedia(request))
            assertTrue(database.replySubmissionDao().forCall(
                turn.sessionId, turn.executionId, turn.attemptId, turn.sequence, 0, 0,
            ).isEmpty())

            val accepted = submitter.submitMedia(request) as ReplySubmissionResult.Accepted
            assertEquals(retained, released)
            val delivery = database.replyDeliveryDao().forMessage(accepted.messageIds.single()).single()
            val target = com.elymbot.android.data.AgentMessageJson.decode(
                kotlinx.serialization.json.Json.parseToJsonElement(delivery.targetMessageJson!!)
                    .let { it as kotlinx.serialization.json.JsonObject },
            )
            assertEquals(scopedRoute, target.target)
            val historyMessage = requireNotNull(database.messageDao().get(accepted.messageIds.single()))
            val historyTarget = com.elymbot.android.data.MessageHistoryContent.decode(
                requireNotNull(historyMessage.normalizedMessageJson),
            ).first
            assertEquals(scopedRoute, historyTarget.target)
            assertEquals(scopedRoute, historyTarget.origin)
            assertTrue(target.segments.first() is com.elymbot.core.contract.AgentMessageSegment.Mention)
            assertEquals(listOf("resource-one", "resource-two"),
                target.segments.filterIsInstance<com.elymbot.core.contract.AgentMessageSegment.File>().map { it.resource.resourceId })
            assertEquals(2, database.replyDeliveryDao().replyAttachments(accepted.messageIds.single()).size)
        } finally {
            database.close()
        }
    }

    @Test
    fun appTranscriptStoresTheCompleteLongReply() = runBlocking {
        val database = newDatabase()
        try {
            val turn = seedRunningTurn(database, sequence = 1)
            val longText = "复杂图片解析🙂。".repeat(1_100)
            val historyStore = newHistoryStore()
            historyStore.seedRoomHistory(database, turn.sessionId)
            val submitter = RoomReplySubmitter(database, appTranscriptTarget())

            val result = submitter.submit(submission(turn, 0, listOf(longText)))

            assertTrue(result is ReplySubmissionResult.Accepted)
            val assistantText = database.messageDao().forTurn(turn.sessionId, turn.sequence)
                .single { it.message.role == "ASSISTANT" }.message.text
            assertEquals(longText, assistantText)
            assertTrue(assistantText.length > 4_000)
        } finally {
            database.close()
        }
    }

    @Test
    fun askUserDeliveryLookupRequiresExactRunningExecutionAndVisibleDeliveredGate() = runBlocking {
        val database = newDatabase()
        try {
            val turn = seedRunningTurn(database, sequence = 1)
            val submitter = RoomReplySubmitter(database, appTranscriptTarget())
            val accepted = submitter.submit(submission(turn, 0, listOf("question"))) as ReplySubmissionResult.Accepted
            val messageId = accepted.messageIds.single()
            val key = AgentExecutionKey(turn.sessionId, turn.executionId, turn.attemptId, turn.sequence)

            assertFalse(submitter.isReplyDelivered(key, messageId))
            assertFalse(submitter.isReplyDelivered(key.copy(attemptId = "other-attempt"), messageId))

            val delivery = database.replyDeliveryDao().forMessage(messageId).single()
            val now = System.currentTimeMillis()
            assertEquals(1, database.replyDeliveryDao().markSending(delivery.id, now))
            assertEquals(
                1,
                database.replyDeliveryDao().resolveAttempt(
                    id = delivery.id,
                    status = ReplyDeliveryStatus.DELIVERED.name,
                    remoteMessageId = "app:delivered",
                    failureCode = null,
                    now = now,
                ),
            )
            assertFalse(submitter.isReplyDelivered(key, messageId))

            val historyStore = newHistoryStore()
            val repository = repository(database, historyStore)
            assertTrue(repository.projectDeliveredHistoryMessage(turn.sessionId, messageId))
            assertEquals("RUNNING", database.turnDao().get(turn.sessionId, turn.sequence)?.status)
            assertTrue(database.messageDao().get(messageId)?.category == "PROJECTED_REPLY")
            assertTrue(submitter.isReplyDelivered(key, messageId))

            database.openHelper.writableDatabase.execSQL(
                "UPDATE reply_deliveries SET historyVisibilityGate = 0 WHERE id = ?",
                arrayOf(delivery.id),
            )
            assertFalse(submitter.isReplyDelivered(key, messageId))
        } finally {
            database.close()
        }
    }

    @Test
    fun submissionsAreAtomicIdempotentAndHistoryWaitsForTheGate() = runBlocking {
        val database = newDatabase()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val turn = seedRunningTurn(database, sequence = 1)
            val historyStore = newHistoryStore()
            historyStore.seedRoomHistory(database, turn.sessionId)
            val submitter = RoomReplySubmitter(
                database,
                externalTargets("origin", "mirror"),
            )
            val submission = submission(turn, callOrdinal = 0, messages = listOf("first", "second"))

            val accepted = submitter.submit(submission) as ReplySubmissionResult.Accepted
            assertEquals(2, accepted.messageIds.size)
            val secondAcceptance = submitter.submit(submission) as ReplySubmissionResult.Accepted
            assertEquals(accepted.messageIds, secondAcceptance.messageIds)
            assertEquals(
                accepted.messageIds,
                database.replySubmissionDao().forCall(
                    turn.sessionId,
                    turn.executionId,
                    turn.attemptId,
                    turn.sequence,
                    0,
                    0,
                ).map { it.messageId },
            )
            assertEquals(3, database.messageDao().forTurn(turn.sessionId, turn.sequence).size)
            val deliveries = accepted.messageIds.flatMap { messageId -> database.replyDeliveryDao().forMessage(messageId) }
            assertEquals(4, deliveries.size)
            assertTrue(deliveries.all { it.status == ReplyDeliveryStatus.PENDING.name })
            assertEquals(2, deliveries.count { it.historyVisibilityGate })

            val sameIdentityDifferentPayload = submitter.submit(
                submission.copy(messages = listOf(ReplyMessage("different", 0), ReplyMessage("second", 0))),
            )
            assertEquals(
                ReplySubmissionResult.Rejected(com.elymbot.core.contract.ReplyRejectionCode.INVALID_REQUEST),
                sameIdentityDifferentPayload,
            )

            val history = historyStore
            val beforeDelivery = history.read(historyRequest(turn.sessionId))
            assertEquals(listOf(HistoryRole.USER), beforeDelivery.records.map { it.role })
            assertTrue(database.replySubmissionDao().hasIneligibleHistoryMessages(turn.sessionId, 1, 1))

            val firstMessageDeliveries = database.replyDeliveryDao().forMessage(accepted.messageIds.first())
            val gate = firstMessageDeliveries.single { it.targetKey == "origin" }
            val mirror = firstMessageDeliveries.single { it.targetKey == "mirror" }
            resolve(database, gate.id, ReplyDeliveryStatus.FAILED)
            resolve(database, mirror.id, ReplyDeliveryStatus.DELIVERED)
            assertEquals(1, database.replyDeliveryDao().retryConfirmedFailure(
                accepted.messageIds.first(), gate.id, "TEST_FAILURE", gate.targetMessageJson, gate.targetMessageJson, 50L,
            ))
            assertEquals(0, database.replyDeliveryDao().retryConfirmedFailure(
                accepted.messageIds.first(), mirror.id, null, mirror.targetMessageJson, mirror.targetMessageJson, 50L,
            ))
            assertTrue(database.replySubmissionDao().hasIneligibleHistoryMessages(turn.sessionId, 1, 1))

            resolve(database, gate.id, ReplyDeliveryStatus.DELIVERED)
            val secondGate = database.replyDeliveryDao().forMessage(accepted.messageIds.last())
                .single { it.targetKey == "origin" }
            resolve(database, secondGate.id, ReplyDeliveryStatus.DELIVERED)
            database.turnDao().update(turn.copy(status = "FAILED", finishedAt = 100L, failureKind = "MODEL"))
            historyStore.appendTurnState(turn.sessionId, turn.sequence, "FAILED")

            val beforeReconcile = history.read(historyRequest(turn.sessionId))
            assertEquals(listOf(HistoryRole.USER), beforeReconcile.records.map { it.role })
            var deliveredGateCount = 0
            for (messageId in accepted.messageIds) {
                deliveredGateCount += database.replyDeliveryDao().forMessage(messageId).count {
                    it.historyVisibilityGate && it.status == ReplyDeliveryStatus.DELIVERED.name
                }
            }
            assertEquals(
                2,
                deliveredGateCount,
            )

            val repository = repository(database, historyStore)
            val projectionService = service(repository, scope)
            projectionService.conversation(turn.sessionId).first { conversation ->
                conversation.messages.count { it.assistant && it.text in setOf("first", "second") } == 2
            }
            val afterDelivery = history.read(historyRequest(turn.sessionId))
            val assistantRows = afterDelivery.records.filter { it.role == HistoryRole.ASSISTANT }
            assertEquals(2, assistantRows.size)
            assertEquals(accepted.messageIds, assistantRows.map { it.messageId })
            assertTrue(assistantRows.all { it.status == HistoryMessageStatus.COMPLETE })
            assertFalse(afterDelivery.records.first { it.role == HistoryRole.USER }.successfulSilence)
            assertEquals("FAILED", database.turnDao().get(turn.sessionId, turn.sequence)?.status)
            val reconciledMessages = historyStore.messages(turn.sessionId)
            assertEquals(3, reconciledMessages.size)
            assertTrue(accepted.messageIds.all { messageId ->
                reconciledMessages.single { it.id == messageId }.historyVisible &&
                    reconciledMessages.single { it.id == messageId }.status == "COMPLETED"
            })

            val repeatedReconcileService = service(repository, scope)
            repeatedReconcileService.selectedLaunchPlatformIds.first()
            assertEquals(reconciledMessages, historyStore.messages(turn.sessionId))
            scope.coroutineContext[Job]?.cancelAndJoin()

            database.turnDao().update(turn.copy(status = "RUNNING", finishedAt = null, failureKind = null))
            historyStore.appendTurnState(turn.sessionId, turn.sequence, "RUNNING")
            val pendingCall = submitter.submit(submission(turn, callOrdinal = 1, messages = listOf("canceled reply")))
                as ReplySubmissionResult.Accepted
            assertTrue(database.replySubmissionDao().hasIneligibleHistoryMessages(turn.sessionId, 1, 1))
            database.replyDeliveryDao().cancelPendingForAttempt(turn.sessionId, turn.executionId, turn.attemptId, 70L)
            assertFalse(database.replySubmissionDao().hasIneligibleHistoryMessages(turn.sessionId, 1, 1))
            database.turnDao().update(turn.copy(status = "COMPLETED", finishedAt = 100L, failureKind = null))
            historyStore.appendTurnState(turn.sessionId, turn.sequence, "COMPLETED")
            val summary = historyStore.commit(
                HistorySummaryCandidate(turn.sessionId, 1, 1, "delivered reply summary"),
            )
            assertTrue(summary is SummaryCommitResult.Committed)
            assertEquals(
                mapOf(
                    "origin" to ReplyDeliveryStatus.CANCELLED.name,
                    "mirror" to ReplyDeliveryStatus.CANCELLED.name,
                ),
                database.replyDeliveryDao().forMessage(pendingCall.messageIds.single())
                    .associate { it.targetKey to it.status },
            )

            val silentTurn = insertRunningTurn(database, turn.sessionId, sequence = 2)
            historyStore.seedRoomHistory(database, silentTurn.sessionId)
            database.turnDao().update(
                silentTurn.copy(status = "COMPLETED", finishedAt = 101L, successfulSilence = true),
            )
            historyStore.appendTurnState(turn.sessionId, silentTurn.sequence, "COMPLETED", successfulSilence = true)
            val silentHistory = history.read(historyRequest(turn.sessionId))
            val silentUser = silentHistory.records.single { it.turnSequence == 2L }
            assertEquals(HistoryRole.USER, silentUser.role)
            assertTrue(silentUser.successfulSilence)
            assertFalse(silentHistory.records.any { it.turnSequence == 2L && it.role == HistoryRole.ASSISTANT })
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            database.close()
        }
    }

    @Test
    fun laterMessagesUseLengthAndSuggestedPauseWithOneScheduleForEveryTarget() = runBlocking {
        val database = newDatabase()
        try {
            val turn = seedRunningTurn(database, sequence = 1)
            val clock = 1_000_000L
            val historyStore = newHistoryStore()
            historyStore.seedRoomHistory(database, turn.sessionId)
            val submitter = RoomReplySubmitter(
                database,
                externalTargets("origin", "mirror"),
                now = { clock },
            )
            val messages = listOf(
                ReplyMessage("opening", suggestedDelayMillis = 250L),
                ReplyMessage("ordinary continuation", suggestedDelayMillis = 1_000L),
                ReplyMessage("这是一段较长的中文回复内容。".repeat(12), suggestedDelayMillis = 0L),
                ReplyMessage("one more thought", suggestedDelayMillis = 30_000L),
            )

            val accepted = submitter.submit(
                submission(turn, callOrdinal = 0, messages = emptyList()).copy(messages = messages),
            ) as ReplySubmissionResult.Accepted
            val plannedAt = accepted.messageIds.map { messageId ->
                database.replyDeliveryDao().forMessage(messageId)
                    .single { it.historyVisibilityGate }
                    .availableAtEpochMillis
            }

            assertEquals(clock + 250L, plannedAt[0])
            assertTrue(plannedAt[1] - plannedAt[0] > 1_000L)
            assertTrue(plannedAt[2] - plannedAt[1] > plannedAt[1] - plannedAt[0])
            assertTrue(plannedAt[3] - plannedAt[2] in 1L..30_000L)
            for (messageId in accepted.messageIds) {
                val targets = database.replyDeliveryDao().forMessage(messageId)
                assertEquals(2, targets.size)
                assertEquals(1, targets.map { it.availableAtEpochMillis }.distinct().size)
            }
            assertEquals(
                accepted.messageIds,
                database.messageDao().forTurn(turn.sessionId, turn.sequence)
                    .filter { it.message.role == "ASSISTANT" }
                    .map { it.message.id },
            )
        } finally {
            database.close()
        }
    }

    @Test
    fun laterReplyCallsContinuePersistedOrderAndElapsedToolTimeOffsetsTheNextPlan() = runBlocking {
        val database = newDatabase()
        try {
            val turn = seedRunningTurn(database, sequence = 1)
            var clock = 1_000_000L
            val historyStore = newHistoryStore()
            historyStore.seedRoomHistory(database, turn.sessionId)
            val submitter = RoomReplySubmitter(
                database,
                externalTargets("origin"),
                now = { clock },
            )
            val firstCall = submission(turn, callOrdinal = 0, messages = listOf("first call"))
            val firstAccepted = submitter.submit(firstCall) as ReplySubmissionResult.Accepted

            clock += 60_000L
            val nextCall = submission(turn, callOrdinal = 1, messages = listOf("a longer next message", "last message"))
            val nextAccepted = submitter.submit(nextCall) as ReplySubmissionResult.Accepted
            val nextFirstPlannedAt = database.replyDeliveryDao().forMessage(nextAccepted.messageIds.first())
                .single()
                .availableAtEpochMillis
            val nextSecondPlannedAt = database.replyDeliveryDao().forMessage(nextAccepted.messageIds.last())
                .single()
                .availableAtEpochMillis

            assertEquals(clock, nextFirstPlannedAt)
            assertTrue(nextSecondPlannedAt > nextFirstPlannedAt)
            assertEquals(
                firstAccepted.messageIds + nextAccepted.messageIds,
                database.messageDao().forTurn(turn.sessionId, turn.sequence)
                    .filter { it.message.role == "ASSISTANT" }
                    .map { it.message.id },
            )

            clock += 60_000L
            val replay = submitter.submit(nextCall) as ReplySubmissionResult.Accepted
            assertEquals(nextAccepted.messageIds, replay.messageIds)
            assertEquals(
                listOf(nextFirstPlannedAt, nextSecondPlannedAt),
                replay.messageIds.map { messageId ->
                    database.replyDeliveryDao().forMessage(messageId).single().availableAtEpochMillis
                },
            )
        } finally {
            database.close()
        }
    }

    @Test
    fun reopenedRepositoryRestoresValidPendingAndLeavesFinishedDeliveriesOutOfTheQueue() = runBlocking {
        val databaseName = "reply-restart-${UUID.randomUUID()}.db"
        var database: ElymBotDatabase? = null
        try {
            val original = Room.databaseBuilder(context, ElymBotDatabase::class.java, databaseName)
                .allowMainThreadQueries()
                .build()
            database = original
            val turn = seedRunningTurn(original, sequence = 1)
            val historyStore = newHistoryStore()
            historyStore.seedRoomHistory(original, turn.sessionId)
            val accepted = RoomReplySubmitter(
                original,
                externalTargets("pending", "in-flight"),
            ).submit(
                submission(turn, 0, listOf("survive process death")),
            ) as ReplySubmissionResult.Accepted
            val deliveries = original.replyDeliveryDao().forMessage(accepted.messageIds.single())
            val inFlight = deliveries.single { it.targetKey == "in-flight" }
            assertEquals(1, original.replyDeliveryDao().markSending(inFlight.id, 80L))

            val parallelSession = requireNotNull(original.conversationDao().get(turn.sessionId)).copy(
                id = "parallel-${UUID.randomUUID()}",
                currentCheckpointId = "parallel-checkpoint",
            )
            original.conversationDao().insert(parallelSession)
            val finished = insertRunningTurn(original, parallelSession.id, sequence = 1)
            historyStore.seedRoomHistory(original, finished.sessionId)
            val finishedReply = RoomReplySubmitter(
                original,
                externalTargets("waiting", "already-sent"),
            ).submit(
                submission(finished, 0, listOf("finish before the process reopens")),
            ) as ReplySubmissionResult.Accepted
            val finishedDeliveries = original.replyDeliveryDao().forMessage(finishedReply.messageIds.single())
            val waiting = finishedDeliveries.single { it.targetKey == "waiting" }
            val alreadySent = finishedDeliveries.single { it.targetKey == "already-sent" }
            resolve(original, alreadySent.id, ReplyDeliveryStatus.DELIVERED)
            original.turnDao().update(finished.copy(status = "COMPLETED", finishedAt = System.currentTimeMillis()))

            original.close()
            database = null

            val reopened = Room.databaseBuilder(context, ElymBotDatabase::class.java, databaseName)
                .allowMainThreadQueries()
                .build()
            database = reopened
            repository(reopened).initialize()

            assertEquals("INTERRUPTED", reopened.turnDao().get(turn.sessionId, turn.sequence)?.status)
            val recovered = reopened.replyDeliveryDao().forMessage(accepted.messageIds.single())
            assertEquals(
                mapOf(
                    "pending" to ReplyDeliveryStatus.CANCELLED.name,
                    "in-flight" to ReplyDeliveryStatus.UNKNOWN.name,
                ),
                recovered.associate { it.targetKey to it.status },
            )
            assertEquals(listOf(waiting.id), reopened.replyDeliveryDao().pendingPlatformSnapshot().map { it.delivery.id })
            assertEquals(
                ReplyDeliveryStatus.DELIVERED.name,
                reopened.replyDeliveryDao().forMessage(finishedReply.messageIds.single())
                    .single { it.id == alreadySent.id }.status,
            )
        } finally {
            database?.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun failedPersistenceDoesNotLeavePartialReplyMessages() = runBlocking {
        val database = newDatabase()
        try {
            val turn = seedRunningTurn(database, sequence = 1)
            database.openHelper.writableDatabase.execSQL(
                """CREATE TRIGGER fail_second_reply_target BEFORE INSERT ON reply_deliveries
                    WHEN (SELECT COUNT(*) FROM reply_submissions WHERE toolCallId = 'call-0') > 0
                    BEGIN SELECT RAISE(ABORT, 'injected target failure'); END""".trimIndent(),
            )
            val historyStore = newHistoryStore()
            historyStore.seedRoomHistory(database, turn.sessionId)
            var acceptedAt = 1_000L
            val submitter = RoomReplySubmitter(
                database,
                externalTargets("origin"),
                now = { acceptedAt },
            )
            val request = submission(turn, callOrdinal = 0, messages = listOf("first", "second"))
            val result = submitter.submit(
                request,
            )

            assertEquals(ReplySubmissionResult.Failed(com.elymbot.core.contract.ReplyFailureCode.PERSISTENCE), result)
            assertEquals(1, database.messageDao().forTurn(turn.sessionId, turn.sequence).size)
            assertTrue(database.replySubmissionDao().forCall(
                turn.sessionId,
                turn.executionId,
                turn.attemptId,
                turn.sequence,
                0,
                0,
            ).isEmpty())
            assertTrue(database.replyDeliveryDao().observePending().first().isEmpty())
            assertEquals(listOf(HistoryRole.USER), historyStore.read(historyRequest(turn.sessionId)).records.map { it.role })

            acceptedAt += 1_000L
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_second_reply_target")
            val retried = submitter.submit(request) as ReplySubmissionResult.Accepted
            assertEquals(2, retried.messageIds.size)
            assertTrue(historyStore.read(historyRequest(turn.sessionId)).records.none { it.role == HistoryRole.ASSISTANT })
            assertTrue(database.replySubmissionDao().forCall(
                turn.sessionId,
                turn.executionId,
                turn.attemptId,
                turn.sequence,
                0,
                0,
            ).all { it.acceptedAtEpochMillis == acceptedAt })
        } finally {
            database.close()
        }
    }

    @Test
    fun appTranscriptReplyRemainsHiddenUntilDueReleaseAndThenBlocksRetry() = runBlocking {
        val database = newDatabase()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val turn = seedRunningTurn(database, sequence = 1)
            val historyStore = newHistoryStore()
            historyStore.seedRoomHistory(database, turn.sessionId)
            val repository = repository(database, historyStore)
            val submitter = RoomReplySubmitter(database, appTranscriptTarget())
            val submission = submission(turn, 0, listOf("delayed App reply")).copy(
                messages = listOf(ReplyMessage("delayed App reply", suggestedDelayMillis = 30_000L)),
            )
            val accepted = submitter.submit(submission) as ReplySubmissionResult.Accepted
            val delivery = database.replyDeliveryDao().forMessage(accepted.messageIds.single()).single()
            assertEquals(ReplyDeliveryStatus.PENDING.name, delivery.status)
            database.turnDao().update(
                turn.copy(status = "FAILED", finishedAt = 100L, failureKind = "MODEL", retryable = true),
            )

            val history = historyStore
            assertEquals(listOf(HistoryRole.USER), history.read(historyRequest(turn.sessionId)).records.map { it.role })
            assertEquals(1, database.messageDao().observeForSession(turn.sessionId).first().size)
            val service = service(repository, scope)
            val beforeRelease = service.conversation(turn.sessionId).first()
            assertFalse(beforeRelease.messages.any { it.text == "delayed App reply" })
            assertEquals(ReplyDeliveryStatus.PENDING.name, beforeRelease.pendingDeliveries.single().status.name.uppercase())
            assertTrue(beforeRelease.canRetry)

            val duplicate = submitter.submit(submission) as ReplySubmissionResult.Accepted
            assertEquals(accepted.messageIds, duplicate.messageIds)
            assertEquals(2, database.messageDao().forTurn(turn.sessionId, turn.sequence).size)

            database.withTransaction {
                database.openHelper.writableDatabase.execSQL(
                    "UPDATE reply_deliveries SET availableAtEpochMillis = ? WHERE id = ?",
                    arrayOf<Any>(System.currentTimeMillis() - 1L, delivery.id),
                )
            }
            withTimeout<Unit>(10_000L) {
                while (true) {
                    val current = database.replyDeliveryDao().get(delivery.id)
                    val records = historyStore.read(historyRequest(turn.sessionId)).records
                    if (current?.status == ReplyDeliveryStatus.DELIVERED.name &&
                        records.map { it.role } == listOf(HistoryRole.USER, HistoryRole.ASSISTANT)
                    ) {
                        return@withTimeout
                    }
                    delay(20L)
                }
            }
            val afterRelease = historyStore.read(historyRequest(turn.sessionId))
            assertEquals(listOf(HistoryRole.USER, HistoryRole.ASSISTANT), afterRelease.records.map { it.role })
            assertEquals(HistoryMessageStatus.COMPLETE, afterRelease.records.last().status)
            assertTrue(database.replyDeliveryDao().hasVisibleOrPossibleEffectInTurn(turn.sessionId, turn.sequence))
            val visible = service.conversation(turn.sessionId).first()
            assertTrue(visible.messages.any { it.text == "delayed App reply" })
            assertFalse(visible.canRetry)
            val retryFailure = runCatching { service.retry(turn.sessionId) }.exceptionOrNull()
            assertTrue(retryFailure is UiServiceException)
            assertEquals(UiIssue.InvalidInput, (retryFailure as UiServiceException).issue)
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            database.close()
        }
    }

    @Test
    fun appNextTurnWaitsForDeliveredTranscriptAtContextCut() = runBlocking {
        val database = newDatabase()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val deliveredBeforeProjection = CompletableDeferred<Unit>()
        val resumeProjection = CompletableDeferred<Unit>()
        val nextTurnHistory = CompletableDeferred<List<SessionHistoryMessage>>()
        try {
            val turn = seedRunningTurn(database, sequence = 1)
            val historyStore = newHistoryStore()
            historyStore.seedRoomHistory(database, turn.sessionId)
            val repository = repository(database, historyStore)
            val accepted = RoomReplySubmitter(database, appTranscriptTarget()).submit(
                submission(turn, 0, listOf("previous confirmed reply")).copy(
                    messages = listOf(ReplyMessage("previous confirmed reply", suggestedDelayMillis = 30_000L)),
                ),
            ) as ReplySubmissionResult.Accepted
            val replyId = accepted.messageIds.single()
            val delivery = database.replyDeliveryDao().forMessage(replyId).single()
            database.turnDao().update(
                turn.copy(status = "FAILED", finishedAt = 100L, failureKind = "MODEL", retryable = true),
            )

            database.modelConfigurationDao().upsertService(
                com.elymbot.android.data.ModelServiceEntity(
                    id = "history-cut-fixture-service",
                    provider = "fixture",
                    name = "History cut fixture",
                    baseUrl = "http://127.0.0.1:1",
                    modelId = "history-cut-fixture-model",
                    catalogValue = "",
                ),
            )
            database.modelConfigurationDao().upsertAssignment(
                com.elymbot.android.data.ModelAssignmentEntity(
                    role = com.elymbot.android.ui.ModelRole.Text.name,
                    serviceId = "history-cut-fixture-service",
                    modelId = "history-cut-fixture-model",
                ),
            )

            val runtime = AgentRuntime { request ->
                kotlinx.coroutines.flow.flow {
                    nextTurnHistory.complete(historyStore.messages(turn.sessionId))
                    emit(AgentEvent.Finished(request.executionId, request.attemptId, AgentTerminalStatus.COMPLETED))
                }
            }
            val service = service(
                repository = repository,
                scope = scope,
                agentRuntime = runtime,
                afterAppTranscriptStateCommitted = {
                    deliveredBeforeProjection.complete(Unit)
                    resumeProjection.await()
                },
            )

            val beforeRelease = service.conversation(turn.sessionId).first()
            assertFalse(beforeRelease.messages.any { it.text == "previous confirmed reply" })
            assertTrue(beforeRelease.canRetry)
            assertEquals(listOf(HistoryRole.USER), historyStore.read(historyRequest(turn.sessionId)).records.map { it.role })

            database.withTransaction {
                database.openHelper.writableDatabase.execSQL(
                    "UPDATE reply_deliveries SET availableAtEpochMillis = ? WHERE id = ?",
                    arrayOf<Any>(System.currentTimeMillis() - 1L, delivery.id),
                )
            }
            withTimeout(5_000L) { deliveredBeforeProjection.await() }
            assertEquals(ReplyDeliveryStatus.DELIVERED.name, database.replyDeliveryDao().get(delivery.id)?.status)
            assertEquals(null, historyStore.message(turn.sessionId, replyId))

            val nextTurn = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                service.send(turn.sessionId, "next turn input", null)
            }
            assertFalse(nextTurn.isCompleted)
            assertFalse(nextTurnHistory.isCompleted)

            resumeProjection.complete(Unit)
            val historyAtContext = withTimeout(10_000L) { nextTurnHistory.await() }
            val priorReply = historyAtContext.single { it.id == replyId }
            assertTrue(priorReply.historyVisible)
            assertEquals("COMPLETED", priorReply.status)
            nextTurn.join()
        } finally {
            resumeProjection.complete(Unit)
            scope.coroutineContext[Job]?.cancelAndJoin()
            database.close()
        }
    }

    @Test
    fun stopWithoutActiveExecutionCancelsPendingAppReleaseAndKeepsItOutOfHistory() = runBlocking {
        val database = newDatabase()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val turn = seedRunningTurn(database, sequence = 1)
            val submission = submission(turn, 0, listOf("must not be released")).copy(
                messages = listOf(ReplyMessage("must not be released", suggestedDelayMillis = 30_000L)),
            )
            val historyStore = newHistoryStore()
            historyStore.seedRoomHistory(database, turn.sessionId)
            val repository = repository(database, historyStore)
            val accepted = RoomReplySubmitter(
                database,
                appTranscriptTarget(),
            ).submit(submission)
                as ReplySubmissionResult.Accepted
            database.turnDao().update(
                turn.copy(status = "COMPLETED", finishedAt = 100L, retryable = true),
            )
            val service = service(repository, scope)

            service.stop(turn.sessionId)

            assertEquals(1, database.replyDeliveryDao().forMessage(accepted.messageIds.single())
                .count { it.status == ReplyDeliveryStatus.CANCELLED.name })
            assertEquals(listOf(HistoryRole.USER), historyStore.read(historyRequest(turn.sessionId)).records.map { it.role })
            val conversation = service.conversation(turn.sessionId).first()
            assertFalse(conversation.messages.any { it.text == "must not be released" })
            assertTrue(conversation.pendingDeliveries.isEmpty())
            assertTrue(conversation.canRetry)
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            database.close()
        }
    }

    @Test
    fun newTurnHidesCancelledAppReceiptFromInterruptedPreviousTurnAndKeepsOtherStates() = runBlocking {
        val database = newDatabase()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val interruptedTurn = seedRunningTurn(database, sequence = 1)
            val historyStore = newHistoryStore()
            historyStore.seedRoomHistory(database, interruptedTurn.sessionId)
            val repository = repository(database, historyStore)
            val cancelledAppReply = RoomReplySubmitter(
                database,
                appTranscriptTarget(),
            ).submit(
                submission(interruptedTurn, 0, listOf("old delayed App reply")).copy(
                    messages = listOf(ReplyMessage("old delayed App reply", suggestedDelayMillis = 30_000L)),
                ),
            ) as ReplySubmissionResult.Accepted
            val platformReply = RoomReplySubmitter(
                database,
                externalTargets("old-platform", "cancelled-platform"),
            ).submit(
                submission(interruptedTurn, 1, listOf("old platform reply")),
            ) as ReplySubmissionResult.Accepted
            val platformDeliveries = database.replyDeliveryDao().forMessage(platformReply.messageIds.single())
            val failedPlatformDelivery = platformDeliveries.single { it.targetKey == "old-platform" }
            resolve(database, failedPlatformDelivery.id, ReplyDeliveryStatus.FAILED)

            database.turnDao().update(
                interruptedTurn.copy(
                    status = "INTERRUPTED",
                    finishedAt = System.currentTimeMillis(),
                    failureKind = "STREAM_INTERRUPTED",
                    retryable = true,
                ),
            )
            assertEquals(
                2,
                database.replyDeliveryDao().cancelPendingForSession(interruptedTurn.sessionId, System.currentTimeMillis()),
            )

            // Initialize recovery before creating the replacement turn so it remains an active pending delivery.
            repository.initialize()
            val currentTurn = insertRunningTurn(database, interruptedTurn.sessionId, sequence = 2)
            historyStore.seedRoomHistory(database, interruptedTurn.sessionId)
            val session = database.conversationDao().get(interruptedTurn.sessionId)!!
            database.conversationDao().update(session.copy(nextTurnSequence = 3))
            val currentPendingReply = RoomReplySubmitter(
                database,
                appTranscriptTarget(),
            ).submit(
                submission(currentTurn, 0, listOf("current pending reply")).copy(
                    messages = listOf(ReplyMessage("current pending reply", suggestedDelayMillis = 30_000L)),
                ),
            ) as ReplySubmissionResult.Accepted

            val service = service(repository, scope)
            val conversation = service.conversation(interruptedTurn.sessionId).first()
            val oldAppMessageId = cancelledAppReply.messageIds.single()
            val pendingByTarget = conversation.pendingDeliveries.associateBy { it.targetKey }

            assertEquals(
                ReplyDeliveryStatus.CANCELLED.name,
                database.replyDeliveryDao().forMessage(oldAppMessageId).single().status,
            )
            assertFalse(conversation.pendingDeliveries.any { it.messageId == oldAppMessageId })
            assertEquals(
                setOf("old-platform", "cancelled-platform", APP_TRANSCRIPT_TARGET_KEY),
                pendingByTarget.keys,
            )
            assertEquals(
                setOf(ChatDeliveryStatus.Failed, ChatDeliveryStatus.Cancelled, ChatDeliveryStatus.Pending),
                pendingByTarget.values.map { it.status }.toSet(),
            )
            assertEquals(
                setOf(platformReply.messageIds.single(), currentPendingReply.messageIds.single()),
                pendingByTarget.values.map { it.messageId }.toSet(),
            )
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            database.close()
        }
    }

    @Test
    fun outputAndExecutionLimitFailuresUseDedicatedUiIssues() = runBlocking {
        val database = newDatabase()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val outputFailure = seedRunningTurn(database, sequence = 1)
            database.turnDao().update(
                outputFailure.copy(
                    status = "FAILED",
                    finishedAt = System.currentTimeMillis(),
                    failureKind = "OUTPUT_LIMIT",
                ),
            )
            val outputStatusFallback = seedRunningTurn(database, sequence = 1)
            database.turnDao().update(
                outputStatusFallback.copy(
                    status = "OUTPUT_LIMIT",
                    finishedAt = System.currentTimeMillis(),
                    failureKind = null,
                ),
            )
            val executionFailure = seedRunningTurn(database, sequence = 1)
            database.turnDao().update(
                executionFailure.copy(
                    status = "FAILED",
                    finishedAt = System.currentTimeMillis(),
                    failureKind = "EXECUTION_LIMIT",
                ),
            )

            val service = service(repository(database), scope)

            assertEquals(UiIssue.OutputLimit, service.conversation(outputFailure.sessionId).first().issue)
            assertEquals(UiIssue.OutputLimit, service.conversation(outputStatusFallback.sessionId).first().issue)
            assertEquals(UiIssue.ExecutionLimit, service.conversation(executionFailure.sessionId).first().issue)
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            database.close()
        }
    }

    @Test
    fun checkpointRollbackRetiresExecutionAndDetachesOnlyExternalEffects() = runBlocking {
        val database = newDatabase()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repository = repository(database)
            repository.database.personaDao().insert(testPersona())
            repository.initialize()
            val session = database.conversationDao().getMain()!!
            insertCompletedTurn(database, session, sequence = 1)
            repository.historyStore.seedRoomHistory(database, session.id)
            val service = service(repository, scope)
            database.retiredReplyDao().insertReceipts(
                listOf(
                    RetiredReplyReceiptEntity(
                        id = "old-delivered-${UUID.randomUUID()}",
                        sessionId = session.id,
                        turnSequence = 0,
                        messageId = "old-delivered-message",
                        targetKey = "old-delivered-target",
                        channelId = "qq",
                        conversationId = "private:old",
                        accountId = null,
                        actorId = null,
                        pluginId = "qq",
                        installationInstanceId = "qq-installation",
                        status = ReplyDeliveryStatus.DELIVERED.name,
                        remoteMessageId = "remote-old-delivered",
                        retiredAtEpochMillis = 1L,
                    ),
                ),
            )
            service.saveCheckpoint(session.id)
            val checkpoint = service.checkpoints(session.id).first().single { it.displayNumber == 2 }

            val removedTurn = insertRunningTurn(database, session.id, sequence = 2)
            repository.historyStore.seedRoomHistory(database, session.id)
            val submission = submission(removedTurn, callOrdinal = 0, messages = listOf("private reply"))
            val submitter = RoomReplySubmitter(
                database,
                externalTargets("delivered", "unknown", "pending", "failed"),
            )
            val accepted = submitter.submit(submission) as ReplySubmissionResult.Accepted
            val targets = database.replyDeliveryDao().forMessage(accepted.messageIds.single())
            resolve(database, targets.single { it.targetKey == "delivered" }.id, ReplyDeliveryStatus.DELIVERED)
            val unknownId = targets.single { it.targetKey == "unknown" }.id
            assertEquals(1, database.replyDeliveryDao().markSending(unknownId, 60L))
            database.replyDeliveryDao().recoverSendingAsUnknown(61L)
            resolve(database, targets.single { it.targetKey == "failed" }.id, ReplyDeliveryStatus.FAILED)
            database.turnDao().update(
                removedTurn.copy(status = "COMPLETED", finishedAt = 100L, failureKind = null),
            )

            service.restoreCheckpoint(session.id, checkpoint.displayNumber, checkpoint.id)

            assertTrue(database.messageDao().forTurn(session.id, 2).isEmpty())
            assertTrue(database.replyDeliveryDao().forMessage(accepted.messageIds.single()).isEmpty())
            assertTrue(database.retiredReplyDao().isRetired(session.id, removedTurn.executionId, removedTurn.attemptId))
            assertEquals(
                ReplySubmissionResult.Rejected(com.elymbot.core.contract.ReplyRejectionCode.STALE_ATTEMPT),
                submitter.submit(submission),
            )
            val receipts = database.retiredReplyDao().observeReceiptsForSession(session.id).first()
            assertEquals(setOf("unknown"), receipts.map { it.targetKey }.toSet())
            assertEquals(setOf(ReplyDeliveryStatus.UNKNOWN.name), receipts.map { it.status }.toSet())
            assertEquals(
                setOf("unknown"),
                service.conversation(session.id).first().detachedDeliveryReceipts.map { it.targetKey }.toSet(),
            )
            assertFalse(receipts.any { it.targetKey == "pending" || it.targetKey == "failed" })
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            database.close()
        }
    }

    @Test
    fun lateDeliveryCallbackAfterCheckpointRollbackAndReopenCannotReviveRetiredReply() = runBlocking {
        val databaseName = "reply-retired-late-${UUID.randomUUID()}.db"
        var database: ElymBotDatabase? = null
        val originalScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val reopenedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val historyStore = newHistoryStore()
        try {
            val original = Room.databaseBuilder(context, ElymBotDatabase::class.java, databaseName)
                .allowMainThreadQueries()
                .build()
            database = original
            original.personaDao().insert(testPersona())
            val originalRepository = repository(original, historyStore)
            originalRepository.initialize()
            val session = requireNotNull(original.conversationDao().getMain())
            insertCompletedTurn(original, session, sequence = 1)
            historyStore.seedRoomHistory(original, session.id)
            val originalService = service(originalRepository, originalScope)
            originalService.saveCheckpoint(session.id)
            val checkpoint = originalService.checkpoints(session.id).first().single { it.displayNumber == 2 }

            val retiredTurn = insertRunningTurn(original, session.id, sequence = 2)
            historyStore.seedRoomHistory(original, session.id)
            val accepted = RoomReplySubmitter(original, externalTargets("late"))
                .submit(submission(retiredTurn, callOrdinal = 0, messages = listOf("late external reply")))
                as ReplySubmissionResult.Accepted
            val delivery = original.replyDeliveryDao().forMessage(accepted.messageIds.single()).single()
            assertEquals(1, original.replyDeliveryDao().markSending(delivery.id, System.currentTimeMillis()))
            original.turnDao().update(
                retiredTurn.copy(status = "COMPLETED", finishedAt = System.currentTimeMillis()),
            )

            originalService.restoreCheckpoint(session.id, checkpoint.displayNumber, checkpoint.id)

            val retiredReceipt = original.retiredReplyDao().observeReceiptsForSession(session.id).first().single()
            assertEquals(ReplyDeliveryStatus.UNKNOWN.name, retiredReceipt.status)
            assertNull(retiredReceipt.remoteMessageId)
            assertNull(original.replyDeliveryDao().get(delivery.id))
            assertTrue(original.messageDao().forTurn(session.id, retiredTurn.sequence).isEmpty())

            originalScope.coroutineContext[Job]?.cancelAndJoin()
            original.close()
            database = null

            val reopened = Room.databaseBuilder(context, ElymBotDatabase::class.java, databaseName)
                .allowMainThreadQueries()
                .build()
            database = reopened
            val reopenedRepository = repository(reopened, historyStore)
            reopenedRepository.initialize()

            assertEquals(
                0,
                reopened.replyDeliveryDao().resolveAttempt(
                    id = delivery.id,
                    status = ReplyDeliveryStatus.DELIVERED.name,
                    remoteMessageId = "late-remote-id",
                    failureCode = null,
                    now = System.currentTimeMillis(),
                ),
            )
            assertNull(reopened.replyDeliveryDao().get(delivery.id))
            val receipts = reopened.retiredReplyDao().observeReceiptsForSession(session.id).first()
            assertEquals(1, receipts.size)
            assertEquals(ReplyDeliveryStatus.UNKNOWN.name, receipts.single().status)
            assertNull(receipts.single().remoteMessageId)
            assertTrue(reopened.replyDeliveryDao().observePending().first().isEmpty())
            assertTrue(reopened.replyDeliveryDao().pendingPlatformSnapshot().isEmpty())
            assertTrue(reopened.replyDeliveryDao().pendingAppTranscriptSnapshot().isEmpty())
            assertNull(reopened.replyDeliveryDao().deliveredHistoryVisibilityMessage(
                session.id,
                accepted.messageIds.single(),
            ))
            assertTrue(reopened.replyDeliveryDao().deliveredHistoryVisibilityMessages().isEmpty())
            assertFalse(historyStore.messages(session.id).any { it.text == "late external reply" })

            val reopenedService = service(reopenedRepository, reopenedScope)
            val conversation = reopenedService.conversation(session.id).first()
            assertFalse(conversation.messages.any { it.text == "late external reply" })
            assertTrue(conversation.pendingDeliveries.none { it.messageId == accepted.messageIds.single() })
            assertEquals(ChatDeliveryStatus.Unknown, conversation.detachedDeliveryReceipts.single().status)
        } finally {
            originalScope.coroutineContext[Job]?.cancelAndJoin()
            reopenedScope.coroutineContext[Job]?.cancelAndJoin()
            database?.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun reopenedServiceDrainsRecoveredPendingAppTranscriptExactlyOnce() = runBlocking {
        val databaseName = "reply-app-drain-${UUID.randomUUID()}.db"
        var database: ElymBotDatabase? = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val historyStore = newHistoryStore()
        val messageText = "recovered App transcript reply"
        try {
            val original = Room.databaseBuilder(context, ElymBotDatabase::class.java, databaseName)
                .allowMainThreadQueries()
                .build()
            database = original
            val turn = seedRunningTurn(original, sequence = 1)
            historyStore.seedRoomHistory(original, turn.sessionId)
            val accepted = RoomReplySubmitter(original, appTranscriptTarget())
                .submit(submission(turn, callOrdinal = 0, messages = listOf(messageText)))
                as ReplySubmissionResult.Accepted
            val messageId = accepted.messageIds.single()
            val delivery = original.replyDeliveryDao().forMessage(messageId).single()
            assertEquals(ReplyDeliveryStatus.PENDING.name, delivery.status)
            original.turnDao().update(
                turn.copy(status = "COMPLETED", finishedAt = System.currentTimeMillis()),
            )
            original.close()
            database = null

            val reopened = Room.databaseBuilder(context, ElymBotDatabase::class.java, databaseName)
                .allowMainThreadQueries()
                .build()
            database = reopened
            val repository = repository(reopened, historyStore)
            repository.initialize()
            val releaseObserved = CompletableDeferred<Unit>()
            val releaseCount = AtomicInteger()
            val service = service(
                repository,
                scope,
                afterAppTranscriptStateCommitted = {
                    if (releaseCount.incrementAndGet() == 1) releaseObserved.complete(Unit)
                },
            )

            withTimeout(10_000L) { releaseObserved.await() }
            withTimeout(10_000L) {
                while (historyStore.messages(turn.sessionId).none { it.id == messageId }) delay(20L)
            }
            assertEquals(ReplyDeliveryStatus.DELIVERED.name, reopened.replyDeliveryDao().get(delivery.id)?.status)
            assertTrue(reopened.replyDeliveryDao().pendingAppTranscriptSnapshot().isEmpty())
            assertEquals(1, historyStore.messages(turn.sessionId).count { it.id == messageId })
            val conversation = service.conversation(turn.sessionId).first()
            assertEquals(1, conversation.messages.count { it.id == messageId && it.text == messageText })
            assertFalse(conversation.pendingDeliveries.any { it.messageId == messageId })

            scope.coroutineContext[Job]?.cancelAndJoin()
            assertEquals(1, releaseCount.get())
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            database?.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun roomCommittedCheckpointProjectsAfterRestartAndRollbackDoesNotResurrectIt() = runBlocking {
        val database = newDatabase()
        try {
            database.personaDao().insert(testPersona())
            val historyStore = newHistoryStore()
            repository(database, historyStore).initialize()
            val session = database.conversationDao().getMain()!!
            val initial = historyStore.checkpoints(session.id).single()
            val marked = com.elymbot.android.data.SessionHistoryCheckpoint(
                id = "checkpoint-${UUID.randomUUID()}",
                sessionId = session.id,
                displayNumber = 2,
                boundaryTurnSequence = 0,
                creationOrder = 2,
                createdAtEpochMillis = System.currentTimeMillis(),
            )

            database.withTransaction {
                database.checkpointDao().insert(
                    CheckpointEntity(
                        id = marked.id,
                        sessionId = marked.sessionId,
                        displayNumber = marked.displayNumber,
                        boundaryTurnSequence = marked.boundaryTurnSequence,
                        creationOrder = marked.creationOrder,
                        createdAt = marked.createdAtEpochMillis,
                    ),
                )
                val current = database.conversationDao().get(session.id)!!
                database.conversationDao().update(current.copy(currentCheckpointId = marked.id))
            }

            repository(database, historyStore).initialize()
            assertEquals(listOf(initial.id, marked.id), historyStore.checkpoints(session.id).map { it.id })
            assertEquals(marked.id, database.conversationDao().get(session.id)?.currentCheckpointId)

            database.withTransaction {
                database.checkpointDao().deleteAfter(session.id, initial.creationOrder)
                val current = database.conversationDao().get(session.id)!!
                database.conversationDao().update(
                    current.copy(
                        currentCheckpointId = initial.id,
                        historyRestoreCheckpointId = initial.id,
                    ),
                )
            }
            repository(database, historyStore).initialize()

            assertEquals(listOf(initial.id), historyStore.checkpoints(session.id).map { it.id })
            assertEquals(initial.id, database.conversationDao().get(session.id)?.currentCheckpointId)
            assertEquals(null, database.conversationDao().get(session.id)?.historyRestoreCheckpointId)
        } finally {
            database.close()
        }
    }

    @Test
    fun cancelledCheckpointRestoreCompletesBeforeNextSendAndCannotEraseItAfterRestart() = runBlocking {
        val databaseName = "restore-cancel-${UUID.randomUUID()}.db"
        var database: ElymBotDatabase? = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val intentCommitted = CompletableDeferred<Unit>()
        val resumeRestore = CompletableDeferred<Unit>()
        try {
            val original = Room.databaseBuilder(context, ElymBotDatabase::class.java, databaseName)
                .allowMainThreadQueries()
                .build()
            database = original
            original.personaDao().insert(testPersona())
            val historyStore = newHistoryStore()
            val repository = repository(original, historyStore)
            repository.initialize()
            val session = requireNotNull(original.conversationDao().getMain())
            insertCompletedTurn(original, session, sequence = 1)
            historyStore.seedRoomHistory(original, session.id)

            val service = service(
                repository,
                scope,
                afterCheckpointRestoreIntentCommitted = {
                    intentCommitted.complete(Unit)
                    resumeRestore.await()
                },
            )
            service.saveCheckpoint(session.id)
            val checkpoint = service.checkpoints(session.id).first().single { it.displayNumber == 2 }

            val postBoundary = insertRunningTurn(original, session.id, sequence = 2)
            original.messageDao().insert(
                MessageEntity(
                    id = "assistant-after-boundary-${UUID.randomUUID()}",
                    sessionId = session.id,
                    turnSequence = postBoundary.sequence,
                    messageIndex = 1,
                    role = "ASSISTANT",
                    text = "post-boundary transcript",
                    category = "HISTORY",
                    status = null,
                    author = postBoundary.personaName,
                ),
            )
            original.turnDao().update(postBoundary.copy(status = "COMPLETED", finishedAt = 200L))
            val currentSession = requireNotNull(original.conversationDao().get(session.id))
            original.conversationDao().update(currentSession.copy(nextTurnSequence = 3))
            historyStore.seedRoomHistory(original, session.id)
            assertTrue(historyStore.messages(session.id).any { it.turnSequence == 2L })

            val restore = scope.launch {
                service.restoreCheckpoint(session.id, checkpoint.displayNumber, checkpoint.id)
            }
            withTimeout(5_000L) { intentCommitted.await() }
            assertEquals(checkpoint.id, original.conversationDao().get(session.id)?.historyRestoreCheckpointId)

            restore.cancel()
            assertFalse(restore.isCompleted)
            resumeRestore.complete(Unit)
            restore.join()

            assertTrue(restore.isCancelled)
            assertEquals(null, original.conversationDao().get(session.id)?.historyRestoreCheckpointId)
            assertFalse(historyStore.messages(session.id).any { it.turnSequence == 2L })

            original.modelConfigurationDao().upsertService(
                com.elymbot.android.data.ModelServiceEntity(
                    id = "restore-fixture-service",
                    provider = "fixture",
                    name = "Restore fixture",
                    baseUrl = "http://127.0.0.1:1",
                    modelId = "restore-fixture-model",
                    catalogValue = "",
                ),
            )
            original.modelConfigurationDao().upsertAssignment(
                com.elymbot.android.data.ModelAssignmentEntity(
                    role = com.elymbot.android.ui.ModelRole.Text.name,
                    serviceId = "restore-fixture-service",
                    modelId = "restore-fixture-model",
                ),
            )

            // Simulate a committed restore intent recovered on the next normal App entry.
            original.withTransaction {
                val current = original.conversationDao().get(session.id) ?: error("Session disappeared")
                original.conversationDao().update(current.copy(historyRestoreCheckpointId = checkpoint.id))
            }
            service.send(session.id, "post-restore input", null)
            withTimeout(10_000L) {
                while (true) {
                    val turn = original.turnDao().get(session.id, 3)
                    val message = historyStore.messages(session.id).firstOrNull {
                        it.turnSequence == 3L && it.role == "USER" && it.text == "post-restore input"
                    }
                    if (turn?.status == "COMPLETED" && message != null) return@withTimeout
                    delay(20L)
                }
            }
            assertFalse(historyStore.messages(session.id).any { it.turnSequence == 2L })
            assertEquals(null, original.conversationDao().get(session.id)?.historyRestoreCheckpointId)

            scope.coroutineContext[Job]?.cancelAndJoin()
            original.close()
            database = null
            val reopened = Room.databaseBuilder(context, ElymBotDatabase::class.java, databaseName)
                .allowMainThreadQueries()
                .build()
            database = reopened
            repository(reopened, historyStore).initialize()

            assertFalse(historyStore.messages(session.id).any { it.turnSequence == 2L })
            assertEquals(
                "post-restore input",
                historyStore.messages(session.id).single { it.turnSequence == 3L && it.role == "USER" }.text,
            )
            assertEquals(null, reopened.conversationDao().get(session.id)?.historyRestoreCheckpointId)
        } finally {
            resumeRestore.complete(Unit)
            scope.coroutineContext[Job]?.cancelAndJoin()
            database?.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun transcriptHidesHistoryMessageWithoutAVisibleProjectionEvenWhenNoDeliveryExists() = runBlocking {
        val database = newDatabase()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val turn = seedRunningTurn(database, sequence = 1)
            val historyStore = newHistoryStore()
            historyStore.seedRoomHistory(database, turn.sessionId)
            historyStore.appendMessage(
                SessionHistoryMessage(
                    id = "ungated-${UUID.randomUUID()}",
                    sessionId = turn.sessionId,
                    turnSequence = turn.sequence,
                    messageIndex = 1,
                    role = "ASSISTANT",
                    text = "must stay hidden",
                    category = "HISTORY",
                    createdAtEpochMillis = System.currentTimeMillis(),
                    author = turn.personaName,
                    historyVisible = false,
                ),
            )
            val repository = repository(database, historyStore)
            val conversation = service(repository, scope).conversation(turn.sessionId).first()

            assertFalse(conversation.messages.any { it.text == "must stay hidden" })
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            database.close()
        }
    }

    @Test
    fun helpIncludesQqManagementCommandsOnlyWhenQqIsAvailable() {
        val text = AndroidCommandTextProvider(context)
        val names = CommandNames()

        val withoutQq = text.help(mainSession = true, names = names, qqCommandsAvailable = false)
        val withQq = text.help(mainSession = true, names = names, qqCommandsAvailable = true)

        assertFalse(withoutQq.contains("/op"))
        assertTrue(withQq.contains("/op <QQ号>"))
        assertTrue(withQq.contains("/deop <QQ号>"))
        assertTrue(withQq.contains("/wl <目标>"))
        assertTrue(withQq.contains("/dwl <目标>"))
        assertTrue(withQq.contains("仅 QQ 侧管理员可用"))
    }

    @Test
    fun v2MigrationAddsSilenceAndOutboxTablesWithoutChangingTurns() {
        val databaseName = "reply-v2-${UUID.randomUUID()}.db"
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(2) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                """CREATE TABLE turns (
                                    sessionId TEXT NOT NULL, sequence INTEGER NOT NULL, executionId TEXT NOT NULL,
                                    attemptId TEXT NOT NULL, status TEXT NOT NULL, startedAt INTEGER NOT NULL,
                                    finishedAt INTEGER, personaId TEXT NOT NULL, personaName TEXT NOT NULL,
                                    personaPrompt TEXT NOT NULL, primaryServiceId TEXT, primaryModelId TEXT,
                                    visionServiceId TEXT, visionModelId TEXT, failureKind TEXT,
                                    retryable INTEGER NOT NULL, PRIMARY KEY(sessionId, sequence))""".trimIndent(),
                            )
                            db.execSQL(
                                """INSERT INTO turns VALUES (
                                    'legacy', 4, 'legacy-execution', 'legacy-attempt', 'COMPLETED', 10,
                                    20, 'persona', 'Persona', '', NULL, NULL, NULL, NULL, NULL, 0)""".trimIndent(),
                            )
                        }

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    },
                )
                .build(),
        )
        try {
            val db = helper.writableDatabase
            ElymBotDatabase.MIGRATION_2_3.migrate(db)
            db.query("SELECT successfulSilence FROM turns WHERE sessionId = 'legacy' AND sequence = 4").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            val tables = mutableSetOf<String>()
            db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
                while (cursor.moveToNext()) tables += cursor.getString(0)
            }
            assertTrue(tables.containsAll(setOf(
                "reply_submissions",
                "reply_deliveries",
                "retired_reply_executions",
                "retired_reply_receipts",
            )))
            assertNotNull(tables.firstOrNull { it == "turns" })
        } finally {
            helper.close()
            context.deleteDatabase(databaseName)
        }
    }

    private fun newDatabase() = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
        .allowMainThreadQueries()
        .build()

    private fun newHistoryStore(): JsonlSessionHistoryStore = File(
        context.cacheDir,
        "reply-history-${UUID.randomUUID()}",
    ).also(historyRoots::add).let(::JsonlSessionHistoryStore)

    private suspend fun JsonlSessionHistoryStore.seedRoomHistory(database: ElymBotDatabase, sessionId: String) {
        database.turnDao().before(sessionId, Long.MAX_VALUE).forEach { turn ->
            database.messageDao().forTurn(sessionId, turn.sequence)
                .filter { it.message.category == "HISTORY" }
                .forEach { row ->
                    val message = row.message
                    appendMessage(
                        SessionHistoryMessage(
                            id = message.id,
                            sessionId = message.sessionId,
                            turnSequence = message.turnSequence,
                            messageIndex = message.messageIndex,
                            role = message.role,
                            category = message.category,
                            text = message.text,
                            createdAtEpochMillis = turn.startedAt,
                            status = message.status,
                            author = message.author,
                            scheduledTaskId = message.scheduledTaskId,
                            attachments = row.attachments.map { attachment ->
                                SessionHistoryAttachment(
                                    id = attachment.id,
                                    privatePath = attachment.privatePath,
                                    mediaType = attachment.mediaType,
                                    byteSize = attachment.byteSize,
                                )
                            },
                        ),
                    )
                }
            appendTurnState(sessionId, turn.sequence, turn.status, turn.successfulSilence)
        }
    }

    private suspend fun seedRunningTurn(database: ElymBotDatabase, sequence: Long): TurnEntity {
        val persona = testPersona()
        val now = System.currentTimeMillis()
        database.personaDao().insert(persona)
        val checkpointId = "checkpoint-${UUID.randomUUID()}"
        val session = ConversationEntity(
            id = "session-${UUID.randomUUID()}",
            kind = "DEDICATED",
            personaId = persona.id,
            title = "Test",
            mainKey = null,
            currentCheckpointId = checkpointId,
            nextTurnSequence = sequence + 1,
            unread = false,
            createdAt = now,
            lastActivityAt = now,
        )
        database.conversationDao().insert(session)
        database.checkpointDao().insert(CheckpointEntity(checkpointId, session.id, 1, 0, 1, now))
        return insertRunningTurn(database, session.id, sequence)
    }

    private suspend fun insertRunningTurn(database: ElymBotDatabase, sessionId: String, sequence: Long): TurnEntity {
        val persona = database.personaDao().getAll().first()
        val turn = TurnEntity(
            sessionId = sessionId,
            sequence = sequence,
            executionId = "execution-$sequence-${UUID.randomUUID()}",
            attemptId = "attempt-$sequence-${UUID.randomUUID()}",
            status = "RUNNING",
            startedAt = System.currentTimeMillis(),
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
        database.turnDao().insert(turn)
        database.messageDao().insert(
            MessageEntity(
                id = "user-${UUID.randomUUID()}",
                sessionId = sessionId,
                turnSequence = sequence,
                messageIndex = 0,
                role = "USER",
                text = "input $sequence",
                category = "HISTORY",
                status = null,
                author = null,
            ),
        )
        return turn
    }

    private suspend fun insertCompletedTurn(database: ElymBotDatabase, session: ConversationEntity, sequence: Long) {
        val running = insertRunningTurn(database, session.id, sequence)
        val persona = database.personaDao().get(running.personaId)!!
        database.messageDao().insert(
            MessageEntity(
                id = "assistant-${UUID.randomUUID()}",
                sessionId = session.id,
                turnSequence = sequence,
                messageIndex = 1,
                role = "ASSISTANT",
                text = "retained response",
                category = "HISTORY",
                status = null,
                author = persona.name,
            ),
        )
        database.turnDao().update(running.copy(status = "COMPLETED", finishedAt = System.currentTimeMillis()))
        database.conversationDao().update(session.copy(nextTurnSequence = sequence + 1))
    }

    private fun submission(turn: TurnEntity, callOrdinal: Int, messages: List<String>) = ReplySubmission(
        context = ReplySubmissionContext(
            sessionId = turn.sessionId,
            executionId = turn.executionId,
            attemptId = turn.attemptId,
            turnSequence = turn.sequence,
            toolStepOrdinal = 0,
            toolCallOrdinal = callOrdinal,
            toolCallId = "call-$callOrdinal",
        ),
        messages = messages.map { ReplyMessage(it, suggestedDelayMillis = 0L) },
    )

    private fun externalTargets(vararg targetKeys: String) = ReplyTargetSnapshotProvider { _ ->
        val targets = targetKeys.map { key ->
            ReplyDeliveryTarget(
                targetKey = key,
                kind = ReplyDeliveryTargetKind.PLATFORM,
                route = MessageRoute("test", "conversation-$key", accountId = "account"),
                installationIdentity = ToolInstallationIdentity("plugin-$key", "instance-$key"),
            )
        }
        ReplyTargetSnapshot(targets, historyVisibilityTargetKey = targetKeys.first())
    }

    private fun appTranscriptTarget() = ReplyTargetSnapshotProvider { _ ->
        ReplyTargetSnapshot(
            targets = listOf(
                ReplyDeliveryTarget(APP_TRANSCRIPT_TARGET_KEY, ReplyDeliveryTargetKind.APP_TRANSCRIPT),
            ),
            historyVisibilityTargetKey = APP_TRANSCRIPT_TARGET_KEY,
        )
    }

    private suspend fun resolve(database: ElymBotDatabase, id: String, status: ReplyDeliveryStatus) {
        assertEquals(1, database.replyDeliveryDao().markSending(id, System.currentTimeMillis()))
        assertEquals(
            1,
            database.replyDeliveryDao().resolveAttempt(
                id = id,
                status = status.name,
                remoteMessageId = "remote-$id".takeIf { status == ReplyDeliveryStatus.DELIVERED },
                failureCode = "TEST_FAILURE".takeIf { status == ReplyDeliveryStatus.FAILED },
                now = System.currentTimeMillis(),
            ),
        )
    }

    private fun historyRequest(sessionId: String) = HistoryReadRequest(
        sessionId = sessionId,
        upperBoundExclusive = Long.MAX_VALUE,
        direction = HistoryDirection.OLDEST_TO_NEWEST,
        pageSize = 20,
        tokenBudget = 2_000,
    )

    private fun testPersona() = PersonaEntity(
        id = "persona-${UUID.randomUUID()}",
        name = "Reply test persona",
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

    private fun repository(
        database: ElymBotDatabase,
        historyStore: JsonlSessionHistoryStore = newHistoryStore(),
    ) = ElymBotDataRepository(
        context = context,
        database = database,
        assets = PrivateAssetStore(context, root = File(context.cacheDir, "reply-test-${UUID.randomUUID()}")),
        historyStore = historyStore,
    )

    private fun service(
        repository: ElymBotDataRepository,
        scope: CoroutineScope,
        toolResultFileStore: com.elymbot.android.data.ToolResultFileStore? = null,
        afterCheckpointRestoreIntentCommitted: suspend () -> Unit = {},
        agentRuntime: AgentRuntime = AgentRuntime { request ->
            kotlinx.coroutines.flow.flowOf(
                AgentEvent.Finished(request.executionId, request.attemptId, AgentTerminalStatus.COMPLETED),
            )
        },
        afterAppTranscriptStateCommitted: suspend () -> Unit = {},
    ) = ElymBotSessionService(
        context = context,
        repository = repository,
        connectionProvider = com.elymbot.android.data.RoomModelServiceConnectionProvider(repository),
        modelGateway = TestModelGateway,
        agentRuntime = agentRuntime,
        commandParser = SlashCommandParser { _, _ -> CommandParseResult.NotCommand },
        scope = scope,
        toolResultFileStore = toolResultFileStore ?: com.elymbot.android.data.ToolResultFileStore(
            rootDirectory = File(context.cacheDir, "reply-tool-results-${UUID.randomUUID()}"),
            sessionExists = { sessionId -> repository.database.conversationDao().get(sessionId) != null },
        ),
        afterCheckpointRestoreIntentCommitted = afterCheckpointRestoreIntentCommitted,
        afterAppTranscriptStateCommitted = afterAppTranscriptStateCommitted,
    )

    private object TestModelGateway : ModelGateway {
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
