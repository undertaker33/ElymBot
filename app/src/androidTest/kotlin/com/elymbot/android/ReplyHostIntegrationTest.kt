package com.elymbot.android

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelProbeEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.ui.ChatDeliveryStatus
import com.elymbot.android.ui.ChatDeliveryTarget
import com.elymbot.android.ui.ChatMessage
import com.elymbot.android.ui.ChatPage
import com.elymbot.android.ui.ChatPendingDelivery
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.PersonaCard
import com.elymbot.core.contract.HistoryDirection
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.HistoryRole
import com.elymbot.core.tool.ReplyToolSource
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

@RunWith(AndroidJUnit4::class)
class ReplyHostIntegrationTest {
    private val appFixtureRule = AndroidTestAppFixtureRule()
    private val replyFixtureRule = ReplyHostFixtureRule(appFixture = { appFixtureRule.fixture })
    private val activityRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rule: TestRule = RuleChain.outerRule(appFixtureRule).around(replyFixtureRule).around(activityRule)

    @Test
    fun pendingReplyStaysHiddenAndStopCancelsItWithoutHistoryLeak() {
        val first = "reply-first-${UUID.randomUUID().toString().take(6)}"
        val pending = "reply-pending-${UUID.randomUUID().toString().take(6)}"
        val canceled = "reply-canceled-${UUID.randomUUID().toString().take(6)}"
        replyFixtureRule.server.prepare(
            listOf(
                ReplyItem(first, 0),
                ReplyItem(pending, ReplyToolSource.MAX_SUGGESTED_DELAY_MILLIS),
                ReplyItem(canceled, ReplyToolSource.MAX_SUGGESTED_DELAY_MILLIS),
            ),
        )
        val prompt = "reply-${UUID.randomUUID().toString().take(10)}"
        sendPromptThroughMainActivity(prompt)

        val session = replyFixtureRule.awaitSession(prompt)
        val firstRequest = replyFixtureRule.awaitInitialRequest(session.id)
        assertTrue("The host must send a complete-response request", firstRequest.contains("\"stream\":false"))
        assertFalse("The host must not request SSE for Reply turns", firstRequest.contains("\"stream\":true"))
        assertTrue("The Reply tool must be present in the request", firstRequest.contains("\"name\":\"reply\""))
        val followUp = replyFixtureRule.server.awaitFollowUpRequest()
        assertTrue("The tool result request must also be non-streaming", followUp.contains("\"stream\":false"))
        assertTrue("The follow-up must contain the durable Reply result", followUp.contains("Reply accepted for durable delivery"))
        val pendingTurn = replyFixtureRule.awaitTurnStarted(session.id)
        replyFixtureRule.awaitDeliveryStatusForText(session.id, pendingTurn.sequence, pending, "PENDING")
        replyFixtureRule.awaitDeliveryStatusForText(session.id, pendingTurn.sequence, canceled, "PENDING")
        waitForText(activityRule, first)
        val typing = activityRule.activity.getString(R.string.elym_chat_typing)
        waitForText(activityRule, typing)
        assertNoText(activityRule, pending)
        assertNoText(activityRule, canceled)
        assertEquals(listOf(prompt, first), replyFixtureRule.history(session.id, pendingTurn.sequence).map { it.text })

        replyFixtureRule.server.releaseFinalResponse()
        val turn = replyFixtureRule.awaitCompleted(session.id)

        val stopDelivery = activityRule.activity.getString(R.string.elym_stop_delivery)
        waitForDescription(activityRule, stopDelivery)
        waitForText(activityRule, typing)
        activityRule.onNodeWithContentDescription(stopDelivery).performClick()
        replyFixtureRule.awaitDeliveryStatusForText(session.id, turn.sequence, pending, "CANCELLED")
        replyFixtureRule.awaitDeliveryStatusForText(session.id, turn.sequence, canceled, "CANCELLED")
        assertNoText(activityRule, typing)

        val stored = replyFixtureRule.messages(session.id, turn.sequence)
        val assistantRows = stored.filter { it.message.role == "ASSISTANT" }
        assertEquals(listOf(first, pending, canceled), assistantRows.map { it.message.text })
        val deliveryStatuses = assistantRows.associate { row ->
            row.message.text to replyFixtureRule.deliveryStatus(row.message.id)
        }
        assertEquals("DELIVERED", deliveryStatuses[first])
        assertEquals("CANCELLED", deliveryStatuses[pending])
        assertEquals("CANCELLED", deliveryStatuses[canceled])
        assertNoText(activityRule, pending)
        assertNoText(activityRule, canceled)

        val history = replyFixtureRule.history(session.id, turn.sequence)
        assertEquals(listOf(prompt, first), history.map { it.text })
        assertTrue("Canceled pending text must not enter Core history", history.none { it.text == pending || it.text == canceled })
    }

    @Test
    fun newInputCancelsOlderPendingReplyAndKeepsDeliveredReplyOnce() {
        val delivered = "prior-delivered-${UUID.randomUUID().toString().take(7)}"
        val pending = "prior-pending-${UUID.randomUUID().toString().take(7)}"
        val newReply = "new-turn-reply-${UUID.randomUUID().toString().take(7)}"
        replyFixtureRule.server.prepare(
            listOf(
                ReplyItem(delivered, 0),
                ReplyItem(pending, 30_000),
            ),
        )
        replyFixtureRule.server.prepare(listOf(ReplyItem(newReply, 0)))

        val firstPrompt = "prior-turn-${UUID.randomUUID().toString().take(8)}"
        sendPromptThroughMainActivity(firstPrompt)
        val session = replyFixtureRule.awaitSession(firstPrompt)
        replyFixtureRule.awaitInitialRequest(session.id)
        replyFixtureRule.server.awaitFollowUpRequest(0)
        replyFixtureRule.server.releaseFinalResponse(0)
        val firstTurn = replyFixtureRule.awaitCompleted(session.id)
        replyFixtureRule.awaitDeliveryStatusForText(session.id, firstTurn.sequence, delivered, "DELIVERED")
        replyFixtureRule.awaitDeliveryStatusForText(session.id, firstTurn.sequence, pending, "PENDING")
        waitForText(activityRule, delivered)
        assertNoText(activityRule, pending)

        val nextPrompt = "next-turn-${UUID.randomUUID().toString().take(8)}"
        activityRule.onNodeWithContentDescription(activityRule.activity.getString(R.string.elym_type_message))
            .performTextInput(nextPrompt)
        activityRule.onNodeWithContentDescription(activityRule.activity.getString(R.string.elym_send)).performClick()

        val secondRequest = replyFixtureRule.server.awaitInitialRequest(1)
        assertTrue("The next turn must use the current conversation", secondRequest.contains(nextPrompt))
        assertTrue("Previously delivered Reply remains available to history", secondRequest.contains(delivered))
        assertEquals(1, Regex(Regex.escape(delivered)).findAll(secondRequest).count())
        assertFalse("Canceled pending Reply must not enter the next model request", secondRequest.contains(pending))
        replyFixtureRule.awaitDeliveryStatusForText(session.id, firstTurn.sequence, pending, "CANCELLED")
        assertEquals("DELIVERED", replyFixtureRule.deliveryStatusForText(session.id, firstTurn.sequence, delivered))

        replyFixtureRule.server.awaitFollowUpRequest(1)
        replyFixtureRule.server.releaseFinalResponse(1)
        val secondTurn = replyFixtureRule.awaitCompleted(session.id)
        assertEquals(firstTurn.sequence + 1, secondTurn.sequence)
        waitForText(activityRule, newReply)

        val firstAssistantRows = replyFixtureRule.messages(session.id, firstTurn.sequence)
            .filter { it.message.role == "ASSISTANT" }
        assertEquals(listOf(delivered, pending), firstAssistantRows.map { it.message.text })
        assertEquals(
            "DELIVERED",
            replyFixtureRule.deliveryStatus(firstAssistantRows.single { it.message.text == delivered }.message.id),
        )
        assertEquals(
            "CANCELLED",
            replyFixtureRule.deliveryStatus(firstAssistantRows.single { it.message.text == pending }.message.id),
        )
        val history = replyFixtureRule.history(session.id, secondTurn.sequence)
        assertEquals(1, history.count { it.text == delivered })
        assertFalse(history.any { it.text == pending })
        assertEquals(4, replyFixtureRule.server.receivedRequests)
        assertMessageOrder(delivered, newReply)
    }

    @Test
    fun oneDelayedReplyReleasesAtItsDeadlineWithoutAnotherModelOrUserWrite() {
        val first = "first-immediate-${UUID.randomUUID().toString().take(7)}"
        val text = "single-delayed-${UUID.randomUUID().toString().take(8)}"
        replyFixtureRule.server.prepare(listOf(ReplyItem(first, 0), ReplyItem(text, 5_000)))
        val prompt = "single-${UUID.randomUUID().toString().take(10)}"
        sendPromptThroughMainActivity(prompt)

        val session = replyFixtureRule.awaitSession(prompt)
        val request = replyFixtureRule.awaitInitialRequest(session.id)
        assertTrue(request.contains("\"stream\":false"))
        replyFixtureRule.server.awaitFollowUpRequest()
        replyFixtureRule.server.releaseFinalResponse()
        val turn = replyFixtureRule.awaitCompleted(session.id)
        val service = (activityRule.activity.application as ElymBotApplication).uiService
        runBlocking { withContext(Dispatchers.IO) { service.setViewedConversation(session.id) } }
        waitForText(activityRule, first)
        replyFixtureRule.awaitDeliveryStatusForText(session.id, turn.sequence, text, "PENDING")
        val activityBeforeRelease = replyFixtureRule.session(session.id).lastActivityAt
        assertFalse(replyFixtureRule.session(session.id).unread)
        assertEquals(listOf(prompt, first), replyFixtureRule.history(session.id, turn.sequence).map { it.text })
        assertNoText(activityRule, text)

        activityRule.runOnUiThread { activityRule.activity.onBackPressedDispatcher.onBackPressed() }
        waitForText(activityRule, activityRule.activity.getString(R.string.elym_sessions))
        runBlocking { withContext(Dispatchers.IO) { service.setViewedConversation(null) } }
        assertNoText(activityRule, activityRule.activity.getString(R.string.elym_unread))

        replyFixtureRule.awaitDeliveryStatusForText(session.id, turn.sequence, text, "DELIVERED")
        waitForText(activityRule, text)
        waitForText(activityRule, activityRule.activity.getString(R.string.elym_unread))
        val releasedSession = replyFixtureRule.session(session.id)
        assertTrue("A background App release must mark the session unread", releasedSession.unread)
        assertTrue("A background App release must update last activity", releasedSession.lastActivityAt > activityBeforeRelease)
        assertEquals("DELIVERED", replyFixtureRule.deliveryStatusForText(session.id, turn.sequence, text))
        val history = replyFixtureRule.history(session.id, turn.sequence)
        assertEquals(listOf(prompt, first, text), history.map { it.text })
        activityRule.onNodeWithText(requireNotNull(session.title)).performClick()
        waitForText(activityRule, text)
        assertNoText(activityRule, activityRule.activity.getString(R.string.elym_chat_typing))
        assertMessageOrder(first, text)
        assertEquals("Delivery must not start another model request", 2, replyFixtureRule.server.receivedRequests)
        assertEquals(turn.sequence, replyFixtureRule.latestTurn(session.id).sequence)
        assertEquals(1, history.count { it.role == HistoryRole.USER })
    }

    @Test
    fun detailedMultiMessageReplyAndEmbeddedAskUserSurviveReopeningTheChat() {
        val firstReply = """## 行程方案

我会先核对出发地、可用时间和同行者。

- 比较交通路线与行程长度
- 为休息和临时调整留出时间

参考：[路线信息](https://example.org/route)"""
        val secondReply = "后续会把路线和每日安排放在一起比较。\n\n```kotlin\nval route = compare(options)\n```"
        val askQuestion = """选哪种安排？
A. 出城短途（把路线和行程细节一起安排）
B. 城市内休闲
C. 暂不安排
告诉我你更看重什么。"""
        replyFixtureRule.server.prepareAskUserAfterReply(
            items = listOf(ReplyItem(firstReply, 0), ReplyItem(secondReply, 0)),
            question = askQuestion,
            options = listOf("A 出城短途", "B 城市内休闲", "C 暂不安排"),
        )

        val prompt = "安排一次周末出行-${UUID.randomUUID().toString().take(8)}"
        sendPromptThroughMainActivity(prompt)

        val session = replyFixtureRule.awaitSession(prompt)
        val initialRequest = replyFixtureRule.awaitInitialRequest(session.id)
        assertTrue(initialRequest.contains("\"name\":\"reply\""))
        val askRequest = replyFixtureRule.server.awaitFollowUpRequest()
        assertTrue(
            "The follow-up must contain the durable delivery result",
            askRequest.contains("Reply accepted for durable delivery"),
        )
        val turn = replyFixtureRule.awaitTurnStarted(session.id)
        replyFixtureRule.awaitDeliveryStatusForText(session.id, turn.sequence, askQuestion, "DELIVERED")

        val service = (activityRule.activity.application as ElymBotApplication).uiService
        runBlocking {
            withTimeout(20_000) {
                service.conversation(session.id).first { it.canAnswerAskUser }
            }
        }
        waitForText(activityRule, "行程方案")
        waitForText(activityRule, "交通路线与行程长度")
        waitForText(activityRule, "https://example.org/route")
        waitForText(activityRule, "val route = compare(options)")
        waitForText(activityRule, "选哪种安排？")
        waitForText(activityRule, "A. 出城短途")
        waitForText(activityRule, "B. 城市内休闲")
        waitForText(activityRule, "C. 暂不安排")
        assertMessageOrder("行程方案", "后续会把路线")
        assertMessageOrder("后续会把路线", "选哪种安排？")

        val initialRows = replyFixtureRule.messages(session.id, replyFixtureRule.latestTurn(session.id).sequence)
            .filter { it.message.role == "ASSISTANT" }
            .map { it.message }
        assertEquals(listOf(firstReply, secondReply, askQuestion), initialRows.map { it.text })
        val initialHistory = replyFixtureRule.history(session.id, replyFixtureRule.latestTurn(session.id).sequence)
        assertEquals(
            listOf(firstReply, secondReply, askQuestion),
            initialHistory.filter { it.role == HistoryRole.ASSISTANT }.map { it.text },
        )
        assertEquals(1, Regex(Regex.escape("A. 出城短途（把路线和行程细节一起安排）"))
            .findAll(initialHistory.single { it.role == HistoryRole.ASSISTANT && it.text == askQuestion }.text).count())
        assertFalse(initialHistory.any { it.text.contains("Suggested options") })
        assertFalse(initialHistory.any { it.text.contains("1. 出城短途") })
        assertEquals(1, activityRule.onAllNodesWithText("选哪种安排？", substring = true).fetchSemanticsNodes().size)
        assertNoText(activityRule, "Suggested options")

        activityRule.runOnUiThread { activityRule.activity.onBackPressedDispatcher.onBackPressed() }
        waitForText(activityRule, activityRule.activity.getString(R.string.elym_sessions))
        val sessionTitle = requireNotNull(session.title)
        waitForText(activityRule, sessionTitle)
        activityRule.onNodeWithText(sessionTitle).performClick()

        waitForText(activityRule, "行程方案")
        waitForText(activityRule, "val route = compare(options)")
        waitForText(activityRule, "选哪种安排？")
        val reopenedRows = replyFixtureRule.messages(session.id, replyFixtureRule.latestTurn(session.id).sequence)
            .filter { it.message.role == "ASSISTANT" }
            .map { it.message }
        assertEquals(initialRows.map { it.id }, reopenedRows.map { it.id })
        assertEquals(initialRows.map { it.text }, reopenedRows.map { it.text })
        assertEquals(1, activityRule.onAllNodesWithText("选哪种安排？", substring = true).fetchSemanticsNodes().size)
        assertMessageOrder("行程方案", "后续会把路线")
        assertMessageOrder("后续会把路线", "选哪种安排？")
        assertNoText(activityRule, "Suggested options")
        assertEquals(
            initialHistory.map { it.messageId },
            replyFixtureRule.history(session.id, replyFixtureRule.latestTurn(session.id).sequence).map { it.messageId },
        )
        assertEquals(
            1,
            replyFixtureRule.history(session.id, replyFixtureRule.latestTurn(session.id).sequence)
                .count { it.role == HistoryRole.USER && it.text == prompt },
        )
        runBlocking {
            withTimeout(20_000) {
                service.conversation(session.id).first { it.canAnswerAskUser }
            }
        }
        assertEquals(2, replyFixtureRule.server.receivedRequests)
    }

    @Test
    fun mainActivityRetryReusesTheUserMessageAndCompletesThroughReply() {
        val reply = "retry-reply-${UUID.randomUUID().toString().take(8)}"
        replyFixtureRule.server.prepareFailFirstRequest(listOf(ReplyItem(reply, 0)))
        val prompt = "retry-${UUID.randomUUID().toString().take(10)}"
        sendPromptThroughMainActivity(prompt)

        val session = replyFixtureRule.awaitSession(prompt)
        val firstRequest = replyFixtureRule.awaitInitialRequest(session.id)
        assertTrue(firstRequest.contains("\"stream\":false"))
        val failedTurn = replyFixtureRule.awaitFinished(session.id)
        assertEquals("FAILED", failedTurn.status)
        assertEquals("MODEL_REJECTED", failedTurn.failureKind)
        assertTrue("Retryable failure kind was ${failedTurn.failureKind}", failedTurn.retryable)
        val failedHistory = replyFixtureRule.history(session.id, failedTurn.sequence)
            .filter { it.turnSequence == failedTurn.sequence }
        val originalUser = failedHistory.single { it.role == HistoryRole.USER }
        assertEquals(prompt, originalUser.text)
        assertFalse(failedHistory.any { it.role == HistoryRole.ASSISTANT })
        assertEquals(1, replyFixtureRule.server.receivedRequests)

        waitForText(activityRule, activityRule.activity.getString(R.string.elym_retry))
        assertNoText(activityRule, activityRule.activity.getString(R.string.elym_chat_typing))
        activityRule.onNodeWithText(activityRule.activity.getString(R.string.elym_retry)).performClick()
        val retriedRequest = replyFixtureRule.server.awaitRetryInitialRequest()
        assertTrue(retriedRequest.contains("\"stream\":false"))
        assertTrue(retriedRequest.contains(prompt))
        assertTrue("The retry request must still include the Reply tool", retriedRequest.contains("\"name\":\"reply\""))
        val replyFollowUp = replyFixtureRule.server.awaitFollowUpRequest()
        assertTrue(
            "The real Reply submission must be acknowledged before completion",
            replyFollowUp.contains("Reply accepted for durable delivery"),
        )
        replyFixtureRule.server.releaseFinalResponse()
        val completedTurn = replyFixtureRule.awaitCompleted(session.id)
        assertEquals(failedTurn.sequence, completedTurn.sequence)
        assertTrue("Retry must create a new execution attempt", failedTurn.attemptId != completedTurn.attemptId)
        waitForText(activityRule, reply)

        val completedHistory = replyFixtureRule.history(session.id, completedTurn.sequence)
            .filter { it.turnSequence == completedTurn.sequence }
        val finalUsers = completedHistory.filter { it.role == HistoryRole.USER }
        val finalReplies = completedHistory.filter { it.role == HistoryRole.ASSISTANT }
        assertEquals(1, finalUsers.size)
        assertEquals(originalUser.messageId, finalUsers.single().messageId)
        assertEquals(prompt, finalUsers.single().text)
        assertEquals(1, finalReplies.size)
        assertEquals(reply, finalReplies.single().text)
        assertEquals("DELIVERED", replyFixtureRule.deliveryStatus(finalReplies.single().messageId))
        assertEquals(listOf(prompt, reply), completedHistory.map { it.text })
    }

    @Test
    fun missingTextModelPersistsThreeInputsAndOneRetryUsesEachOnce() {
        val prompts = listOf(
            "missing-model-first-${UUID.randomUUID().toString().take(8)}",
            "missing-model-second-${UUID.randomUUID().toString().take(8)}",
            "missing-model-third-${UUID.randomUUID().toString().take(8)}",
        )
        val unrelatedPrompt = "missing-model-other-${UUID.randomUUID().toString().take(8)}"
        val reply = "missing-model-reply-${UUID.randomUUID().toString().take(8)}"
        val database = appFixtureRule.fixture.database
        val application = activityRule.activity.application as ElymBotApplication
        val service = application.uiService
        val textAssignment = runBlocking {
            withContext(Dispatchers.IO) { database.modelConfigurationDao().getAssignment("Text") }
        }
        val savedTextAssignment = requireNotNull(textAssignment)

        try {
            runBlocking {
                withContext(Dispatchers.IO) { database.modelConfigurationDao().deleteAssignment("Text") }
            }
            sendPromptThroughMainActivity(prompts.first())
            val session = replyFixtureRule.awaitSession(prompts.first())
            var failedTurn = replyFixtureRule.awaitFinished(session.id)
            val failedTurnSequences = mutableListOf(failedTurn.sequence)
            assertEquals("FAILED", failedTurn.status)
            assertEquals("UI_ISSUE_MainModelMissing", failedTurn.failureKind)
            assertTrue(failedTurn.retryable)
            assertEquals(0, replyFixtureRule.server.receivedRequests)
            assertEquals(
                listOf(prompts.first()),
                replyFixtureRule.history(session.id, failedTurn.sequence)
                    .filter { it.role == HistoryRole.USER }
                    .map { it.text },
            )
            waitForComposerCleared()

            prompts.drop(1).forEachIndexed { index, prompt ->
                activityRule.onNodeWithContentDescription(
                    activityRule.activity.getString(R.string.elym_type_message),
                ).performTextInput(prompt)
                activityRule.onNodeWithContentDescription(
                    activityRule.activity.getString(R.string.elym_send),
                ).performClick()
                failedTurn = replyFixtureRule.awaitFinished(session.id, failedTurn.sequence)
                assertTrue("Each new input must start a distinct later turn", failedTurn.sequence > failedTurnSequences.last())
                failedTurnSequences += failedTurn.sequence
                assertEquals("FAILED", failedTurn.status)
                assertEquals("UI_ISSUE_MainModelMissing", failedTurn.failureKind)
                assertTrue(failedTurn.retryable)
                assertEquals(0, replyFixtureRule.server.receivedRequests)
                assertEquals(
                    prompts.take(index + 2),
                    replyFixtureRule.history(session.id, failedTurn.sequence)
                        .filter { it.role == HistoryRole.USER }
                        .map { it.text },
                )
                waitForComposerCleared()
            }

            val failureLabel = activityRule.activity.getString(R.string.elym_reply_failed)
            activityRule.waitUntil(timeoutMillis = 20_000) {
                activityRule.onAllNodesWithText(failureLabel, useUnmergedTree = true)
                    .fetchSemanticsNodes().size == 1
            }
            val failedUsers = replyFixtureRule.history(session.id, failedTurn.sequence)
                .filter { it.role == HistoryRole.USER }
            assertEquals(prompts, failedUsers.map { it.text })
            assertEquals(
                "Each backlog input must belong to its own failed turn",
                failedTurnSequences,
                failedUsers.map { it.turnSequence },
            )
            assertTrue(failedUsers.all { it.answeredByReplyTurnSequence == null })
            val failedUserIds = failedUsers.map { it.messageId }
            assertEquals(3, failedUserIds.toSet().size)

            val otherSessionId = runBlocking {
                withContext(Dispatchers.IO) { service.newSession(appFixtureRule.fixture.personaId) }
            }
            runBlocking {
                withContext(Dispatchers.IO) { service.send(otherSessionId, unrelatedPrompt, null) }
            }
            val otherTurn = replyFixtureRule.awaitFinished(otherSessionId)
            val otherUsers = replyFixtureRule.history(otherSessionId, otherTurn.sequence)
                .filter { it.role == HistoryRole.USER }
            assertEquals(listOf(unrelatedPrompt), otherUsers.map { it.text })
            assertFalse(replyFixtureRule.history(session.id, failedTurn.sequence).any { it.text == unrelatedPrompt })

            runBlocking {
                withContext(Dispatchers.IO) {
                    database.modelConfigurationDao().upsertAssignment(savedTextAssignment)
                }
            }
            replyFixtureRule.server.prepare(listOf(ReplyItem(reply, 0)))
            waitForText(activityRule, activityRule.activity.getString(R.string.elym_retry))
            activityRule.onNodeWithText(activityRule.activity.getString(R.string.elym_retry)).performClick()
            val retryRequest = replyFixtureRule.server.awaitInitialRequest()
            assertTrue("The single retry request must include the Reply tool", retryRequest.contains("\"name\":\"reply\""))
            prompts.forEach { prompt ->
                assertEquals(
                    "Each persisted input must appear once in the single retry request",
                    1,
                    Regex(Regex.escape(prompt)).findAll(retryRequest).count(),
                )
            }
            assertFalse("A different session's input must not enter this request", retryRequest.contains(unrelatedPrompt))
            replyFixtureRule.server.awaitFollowUpRequest()
            replyFixtureRule.server.releaseFinalResponse()

            val completedTurn = replyFixtureRule.awaitCompleted(session.id)
            assertEquals(failedTurn.sequence, completedTurn.sequence)
            assertTrue(failedTurn.attemptId != completedTurn.attemptId)
            assertEquals(savedTextAssignment.serviceId, completedTurn.primaryServiceId)
            assertEquals(savedTextAssignment.modelId, completedTurn.primaryModelId)
            waitForText(activityRule, reply)
            assertEquals(2, replyFixtureRule.server.receivedRequests)
            val completedUsers = replyFixtureRule.history(session.id, completedTurn.sequence)
                .filter { it.role == HistoryRole.USER }
            assertEquals(prompts, completedUsers.map { it.text })
            assertEquals(
                "Retry must retain the original turn boundaries",
                failedTurnSequences,
                completedUsers.map { it.turnSequence },
            )
            assertEquals(failedUserIds, completedUsers.map { it.messageId })
            failedTurnSequences.dropLast(1).forEach { coveredSequence ->
                val coveredUser = completedUsers.single { it.turnSequence == coveredSequence }
                assertEquals(completedTurn.sequence, coveredUser.answeredByReplyTurnSequence)
                assertFalse("Coverage must not rewrite successful-silence state", coveredUser.successfulSilence)
            }
            assertTrue(
                completedUsers.single { it.turnSequence == completedTurn.sequence }.answeredByReplyTurnSequence == null,
            )
        } finally {
            runBlocking {
                withContext(Dispatchers.IO) {
                    database.modelConfigurationDao().upsertAssignment(savedTextAssignment)
                }
            }
        }
    }

    @Test
    fun missingModelBacklogSurvivesSessionReopenAndNewInputCompletesThroughReply() {
        val previousPrompts = listOf(
            "missing-model-reopen-first-${UUID.randomUUID().toString().take(8)}",
            "missing-model-reopen-second-${UUID.randomUUID().toString().take(8)}",
            "missing-model-reopen-third-${UUID.randomUUID().toString().take(8)}",
        )
        val newPrompt = "missing-model-reopen-new-${UUID.randomUUID().toString().take(8)}"
        val reply = "missing-model-reopen-reply-${UUID.randomUUID().toString().take(8)}"
        val database = appFixtureRule.fixture.database
        val textAssignment = requireNotNull(runBlocking {
            withContext(Dispatchers.IO) { database.modelConfigurationDao().getAssignment("Text") }
        })

        try {
            runBlocking {
                withContext(Dispatchers.IO) { database.modelConfigurationDao().deleteAssignment("Text") }
            }
            sendPromptThroughMainActivity(previousPrompts.first())

            val session = replyFixtureRule.awaitSession(previousPrompts.first())
            var failedTurn = replyFixtureRule.awaitFinished(session.id)
            val failedTurnSequences = mutableListOf(failedTurn.sequence)
            assertEquals("FAILED", failedTurn.status)
            assertEquals("UI_ISSUE_MainModelMissing", failedTurn.failureKind)
            assertTrue(failedTurn.retryable)
            assertEquals(0, replyFixtureRule.server.receivedRequests)
            waitForComposerCleared()

            previousPrompts.drop(1).forEach { prompt ->
                activityRule.onNodeWithContentDescription(
                    activityRule.activity.getString(R.string.elym_type_message),
                ).performTextInput(prompt)
                activityRule.onNodeWithContentDescription(
                    activityRule.activity.getString(R.string.elym_send),
                ).performClick()
                failedTurn = replyFixtureRule.awaitFinished(session.id, failedTurn.sequence)
                assertTrue("Each new input must start a distinct later turn", failedTurn.sequence > failedTurnSequences.last())
                failedTurnSequences += failedTurn.sequence
                assertEquals("FAILED", failedTurn.status)
                assertEquals("UI_ISSUE_MainModelMissing", failedTurn.failureKind)
                assertTrue(failedTurn.retryable)
                assertEquals(0, replyFixtureRule.server.receivedRequests)
                waitForComposerCleared()
            }

            val beforeReopen = replyFixtureRule.history(session.id, failedTurn.sequence)
                .filter { it.role == HistoryRole.USER }
            assertEquals(previousPrompts, beforeReopen.map { it.text })
            assertEquals(
                "The reopened backlog must preserve its failed turn boundaries",
                failedTurnSequences,
                beforeReopen.map { it.turnSequence },
            )
            assertTrue(beforeReopen.all { it.answeredByReplyTurnSequence == null })
            val previousMessageIds = beforeReopen.map { it.messageId }
            assertEquals(previousPrompts.size, previousMessageIds.toSet().size)

            activityRule.runOnUiThread { activityRule.activity.onBackPressedDispatcher.onBackPressed() }
            waitForText(activityRule, activityRule.activity.getString(R.string.elym_sessions))
            activityRule.onNodeWithText(requireNotNull(session.title)).performClick()
            waitForText(activityRule, previousPrompts.last())

            val reopenedUsers = replyFixtureRule.history(session.id, failedTurn.sequence)
                .filter { it.role == HistoryRole.USER }
            assertEquals(previousPrompts, reopenedUsers.map { it.text })
            assertEquals(
                "Reopening must preserve each failed turn sequence",
                failedTurnSequences,
                reopenedUsers.map { it.turnSequence },
            )
            assertEquals(
                "Reopening the session must preserve the JSONL message IDs",
                previousMessageIds,
                reopenedUsers.map { it.messageId },
            )

            runBlocking {
                withContext(Dispatchers.IO) {
                    database.modelConfigurationDao().upsertAssignment(textAssignment)
                }
            }
            replyFixtureRule.server.prepare(listOf(ReplyItem(reply, 0)))
            activityRule.onNodeWithContentDescription(
                activityRule.activity.getString(R.string.elym_type_message),
            ).performTextInput(newPrompt)
            activityRule.onNodeWithContentDescription(
                activityRule.activity.getString(R.string.elym_send),
            ).performClick()

            val initialRequest = replyFixtureRule.awaitInitialRequest(session.id)
            val expectedInputs = previousPrompts + newPrompt
            var previousInputIndex = -1
            expectedInputs.forEach { prompt ->
                assertEquals(
                    "Each persisted and new input must appear once in the initial request",
                    1,
                    Regex(Regex.escape(prompt)).findAll(initialRequest).count(),
                )
                val inputIndex = initialRequest.indexOf(prompt)
                assertTrue("Inputs must remain in user order", inputIndex > previousInputIndex)
                previousInputIndex = inputIndex
            }
            assertTrue("The initial request must include the Reply tool", initialRequest.contains("\"name\":\"reply\""))

            replyFixtureRule.server.awaitFollowUpRequest()
            replyFixtureRule.server.releaseFinalResponse()
            val completedTurn = replyFixtureRule.awaitCompleted(session.id)
            assertTrue("The new input must complete in a later turn", completedTurn.sequence > failedTurn.sequence)
            assertEquals(
                "The recovery reply must land after every failed turn",
                failedTurnSequences.last() + 1,
                completedTurn.sequence,
            )
            assertEquals("COMPLETED", completedTurn.status)

            waitForText(activityRule, reply)
            val completedHistory = replyFixtureRule.history(session.id, completedTurn.sequence)
            val completedUsers = completedHistory.filter { it.role == HistoryRole.USER }
            assertEquals(expectedInputs, completedUsers.map { it.text })
            assertEquals(
                "Recovery must preserve historical turn boundaries",
                failedTurnSequences + completedTurn.sequence,
                completedUsers.map { it.turnSequence },
            )
            assertEquals(previousMessageIds, completedUsers.take(previousPrompts.size).map { it.messageId })
            assertEquals(completedUsers.size, completedUsers.map { it.messageId }.toSet().size)
            failedTurnSequences.forEach { coveredSequence ->
                val coveredUser = completedUsers.single { it.turnSequence == coveredSequence }
                assertEquals(completedTurn.sequence, coveredUser.answeredByReplyTurnSequence)
                assertFalse("Coverage must not rewrite successful-silence state", coveredUser.successfulSilence)
            }
            assertTrue(
                completedUsers.single { it.turnSequence == completedTurn.sequence }.answeredByReplyTurnSequence == null,
            )
            val completedReplies = completedHistory.filter { it.role == HistoryRole.ASSISTANT }
            assertEquals(1, completedReplies.size)
            assertEquals(reply, completedReplies.single().text)
            assertEquals("DELIVERED", replyFixtureRule.deliveryStatus(completedReplies.single().messageId))
            assertEquals(2, replyFixtureRule.server.receivedRequests)
        } finally {
            runBlocking {
                withContext(Dispatchers.IO) {
                    database.modelConfigurationDao().upsertAssignment(textAssignment)
                }
            }
        }
    }

    @Test
    fun typingIsBelowTheNicknameAndClearsWhenOnlyMirrorDeliveriesRemain() {
        val persona = PersonaCard(id = "typing-test", name = "Typing test persona")
        val visibleTarget = ChatPendingDelivery(
            id = "gate", messageId = "reply", targetKey = "gate", kind = "PLATFORM",
            channelId = "qq", conversationId = "source", accountId = "account",
            status = ChatDeliveryStatus.Pending, availableAtEpochMillis = 0, releasesChatMessage = true,
        )
        val conversations = MutableStateFlow(Conversation(generating = true))
        activityRule.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override fun conversation(sessionId: String) = conversations
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false) {
                    ChatPage(model, persona, "typing-test", persona.name, true, listOf(persona), {}, true,
                        onSessions = {}, onEdit = {}, onDelete = {}, onRename = {})
                }
            }
        }
        val typing = activityRule.activity.getString(R.string.elym_chat_typing)
        val stopDelivery = activityRule.activity.getString(R.string.elym_stop_delivery)
        waitForText(activityRule, typing)
        val nicknameBounds = activityRule.onNodeWithText(persona.name).fetchSemanticsNode().boundsInRoot
        val typingBounds = activityRule.onNodeWithText(typing).fetchSemanticsNode().boundsInRoot
        assertTrue("The typing status belongs below the nickname", typingBounds.top >= nicknameBounds.bottom)

        activityRule.runOnIdle {
            conversations.value = Conversation(pendingDeliveries = listOf(visibleTarget))
        }
        waitForDescription(activityRule, stopDelivery)
        waitForText(activityRule, typing)

        val publishedReply = ChatMessage(
            id = "reply", text = "Published reply", assistant = true, author = "Assistant",
            deliveryTargets = listOf(
                ChatDeliveryTarget("mirror", "PLATFORM", "qq", "mirror", "account", ChatDeliveryStatus.Sending),
            ),
        )
        activityRule.runOnIdle {
            conversations.value = Conversation(
                messages = listOf(publishedReply),
                pendingDeliveries = listOf(visibleTarget.copy(
                    id = "other-mirror", messageId = "other-reply", releasesChatMessage = false,
                )),
            )
        }
        waitForText(activityRule, publishedReply.text)
        assertNoText(activityRule, typing)
        waitForDescription(activityRule, stopDelivery)
    }

    private fun sendPromptThroughMainActivity(prompt: String) {
        val compose = activityRule
        val strings = compose.activity
        waitForText(compose, replyFixtureRule.personaName)
        waitForActiveMainSession(compose, appFixtureRule.fixture.personaId)
        compose.onNodeWithText(replyFixtureRule.personaName).performClick()
        val chatMenuLabel = strings.getString(R.string.elym_chat_menu)
        waitForEnabledContentDescription(compose, chatMenuLabel)
        compose.onNode(hasContentDescription(chatMenuLabel) and isEnabled()).performClick()
        waitForText(compose, strings.getString(R.string.elym_sessions))
        compose.waitForIdle()
        compose.onNodeWithText(strings.getString(R.string.elym_sessions)).performClick()
        waitForText(compose, strings.getString(R.string.elym_sessions))
        openNewSession(compose, strings.getString(R.string.elym_new_session))
        val inputLabel = strings.getString(R.string.elym_type_message)
        waitForEnabledContentDescription(compose, inputLabel)
        compose.onNode(hasContentDescription(inputLabel) and isEnabled()).performTextInput(prompt)
        val sendLabel = strings.getString(R.string.elym_send)
        waitForEnabledContentDescription(compose, sendLabel)
        compose.onNode(hasContentDescription(sendLabel) and isEnabled()).performClick()
    }

    private fun waitForComposerCleared() {
        val input = activityRule.onNodeWithContentDescription(
            activityRule.activity.getString(R.string.elym_type_message),
        )
        activityRule.waitUntil(timeoutMillis = 20_000) {
            runCatching {
                input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text.isEmpty()
            }.getOrDefault(false)
        }
    }

    private fun waitForActiveMainSession(compose: ComposeContentTestRule, personaId: String) {
        val service = (activityRule.activity.application as ElymBotApplication).uiService
        runBlocking {
            withContext(Dispatchers.IO) {
                val activePersonaId = service.activePersonaId.first { it == personaId }
                val mainSession = requireNotNull(service.mainSession.first { it?.personaId == activePersonaId })
                check(!service.conversation(mainSession.id).first().readOnly)
            }
        }
    }

    private fun waitForEnabledContentDescription(compose: ComposeContentTestRule, label: String) {
        val enabledNode = hasContentDescription(label) and isEnabled()
        compose.waitUntil(timeoutMillis = 20_000) {
            compose.onAllNodes(enabledNode).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(enabledNode).assertIsEnabled()
    }

    private fun openNewSession(compose: ComposeContentTestRule, label: String) {
        compose.waitUntil(timeoutMillis = 20_000) {
            compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithContentDescription(label).performClick()
        } else {
            compose.onNodeWithText(label).performClick()
        }
    }

    private fun waitForDescription(compose: ComposeContentTestRule, value: String) {
        compose.waitUntil(timeoutMillis = 20_000) {
            compose.onAllNodesWithContentDescription(value, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForText(compose: ComposeContentTestRule, value: String) {
        compose.waitUntil(timeoutMillis = 20_000) {
            compose.onAllNodesWithText(value, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun assertNoText(compose: ComposeContentTestRule, value: String) {
        compose.waitUntil(timeoutMillis = 1_000) {
            compose.onAllNodesWithText(value, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(compose.onAllNodesWithText(value, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    private fun assertMessageOrder(first: String, second: String) {
        val firstNode = activityRule.onAllNodesWithText(first, substring = true, useUnmergedTree = true)
            .fetchSemanticsNodes().single()
        val secondNode = activityRule.onAllNodesWithText(second, substring = true, useUnmergedTree = true)
            .fetchSemanticsNodes().single()
        assertTrue("Delivered messages must remain in Reply order", firstNode.boundsInRoot.top < secondNode.boundsInRoot.top)
    }

}

internal data class ReplyItem(val text: String, val delayMillis: Int)

internal class ReplyHostFixtureRule(
    private val appFixture: () -> AndroidTestAppFixture,
    private val structuredToolCallsStatus: String = "SUPPORTED",
) : TestRule {
    lateinit var server: LocalCompleteReplyServer
        private set
    lateinit var personaName: String
        private set

    private lateinit var database: ElymBotDatabase
    private lateinit var serviceId: String
    private var previousTextAssignment: ModelAssignmentEntity? = null

    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            try {
                setUp()
                base.evaluate()
            } finally {
                tearDown()
            }
        }
    }

    private fun setUp() {
        val app = appFixture()
        database = app.database
        personaName = app.personaName
        server = LocalCompleteReplyServer().also(LocalCompleteReplyServer::start)
        serviceId = "reply-host-${UUID.randomUUID()}"
        runBlocking {
            withContext(Dispatchers.IO) {
                val dao = database.modelConfigurationDao()
                previousTextAssignment = dao.getAssignment("Text")
                val baseUrl = "http://localhost:${server.port}/v1"
                dao.upsertService(
                    ModelServiceEntity(
                        id = serviceId,
                        provider = "integration-test",
                        name = "Reply host local model",
                        baseUrl = baseUrl,
                        modelId = "reply-host-model",
                        catalogValue = "[\"reply-host-model\"]",
                    ),
                )
                dao.upsertAssignment(ModelAssignmentEntity("Text", serviceId, "reply-host-model"))
                dao.upsertProbe(
                    ModelProbeEntity(
                        serviceId = serviceId,
                        modelId = "reply-host-model",
                        baseUrl = baseUrl,
                        target = "STRUCTURED_TOOL_CALLS",
                        status = structuredToolCallsStatus,
                        failureKind = null,
                        httpStatusCode = null,
                    ),
                )
            }
        }
    }

    fun awaitSession(prompt: String) = runBlocking {
        withContext(Dispatchers.IO) {
            val title = prompt.take(26)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            var found = database.conversationDao().getDedicated(appFixture().personaId).firstOrNull { it.title == title }
            while (found == null && System.nanoTime() < deadline) {
                Thread.sleep(25)
                found = database.conversationDao().getDedicated(appFixture().personaId).firstOrNull { it.title == title }
            }
            requireNotNull(found) { "No dedicated session was persisted for '$title'." }
        }
    }

    fun awaitInitialRequest(
        @Suppress("UNUSED_PARAMETER") sessionId: String,
        turnIndex: Int = 0,
    ): String = server.awaitInitialRequest(turnIndex)

    fun awaitCompleted(sessionId: String) = runBlocking {
        withContext(Dispatchers.IO) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            var turn = database.turnDao().latest(sessionId)
            while (turn?.status != "COMPLETED" && System.nanoTime() < deadline) {
                Thread.sleep(25)
                turn = database.turnDao().latest(sessionId)
            }
            requireNotNull(turn).also { assertEquals("COMPLETED", it.status) }
        }
    }

    fun awaitTurnStarted(sessionId: String) = runBlocking {
        withContext(Dispatchers.IO) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            var turn = database.turnDao().latest(sessionId)
            while (turn == null && System.nanoTime() < deadline) {
                Thread.sleep(25)
                turn = database.turnDao().latest(sessionId)
            }
            requireNotNull(turn) { "No turn was persisted for '$sessionId'." }
        }
    }

    fun latestTurn(sessionId: String) = runBlocking {
        withContext(Dispatchers.IO) { requireNotNull(database.turnDao().latest(sessionId)) }
    }

    fun awaitFinished(sessionId: String, afterSequence: Long? = null) = runBlocking {
        withContext(Dispatchers.IO) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            var turn = database.turnDao().latest(sessionId)
            while ((turn == null || turn.status == "RUNNING" ||
                    (afterSequence != null && turn.sequence <= afterSequence)
                ) && System.nanoTime() < deadline
            ) {
                Thread.sleep(25)
                turn = database.turnDao().latest(sessionId)
            }
            requireNotNull(turn) { "No terminal turn was persisted for '$sessionId'." }
        }
    }

    fun messages(sessionId: String, sequence: Long) = runBlocking {
        withContext(Dispatchers.IO) { database.messageDao().forTurn(sessionId, sequence) }
    }

    fun deliveryStatus(messageId: String) = runBlocking {
        withContext(Dispatchers.IO) { database.replyDeliveryDao().forMessage(messageId).single().status }
    }

    fun deliveryStatusForText(sessionId: String, sequence: Long, text: String) = runBlocking {
        withContext(Dispatchers.IO) {
            val message = database.messageDao().forTurn(sessionId, sequence)
                .single { it.message.role == "ASSISTANT" && it.message.text == text }
            database.replyDeliveryDao().forMessage(message.message.id).single().status
        }
    }

    fun awaitDeliveryStatusForText(sessionId: String, sequence: Long, text: String, expected: String) = runBlocking {
        withContext(Dispatchers.IO) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            var status: String? = null
            while (status != expected && System.nanoTime() < deadline) {
                val message = database.messageDao().forTurn(sessionId, sequence)
                    .firstOrNull { it.message.role == "ASSISTANT" && it.message.text == text }
                status = message?.let { database.replyDeliveryDao().forMessage(it.message.id).singleOrNull()?.status }
                if (status == expected) break
                Thread.sleep(25)
            }
            assertEquals(expected, status)
        }
    }

    fun session(sessionId: String) = runBlocking {
        withContext(Dispatchers.IO) { requireNotNull(database.conversationDao().get(sessionId)) }
    }

    fun history(sessionId: String, sequence: Long) = runBlocking {
        withContext(Dispatchers.IO) {
            val context = appFixture().context.applicationContext
            JsonlSessionHistoryStore(File(context.filesDir, "session-history")).read(
                HistoryReadRequest(
                    sessionId = sessionId,
                    upperBoundExclusive = sequence + 1,
                    direction = HistoryDirection.OLDEST_TO_NEWEST,
                    pageSize = 100,
                    tokenBudget = 2_000,
                ),
            ).records
        }
    }

    private fun tearDown() {
        try {
            if (::database.isInitialized && ::serviceId.isInitialized) {
                runBlocking {
                    withContext(Dispatchers.IO) {
                        val dao = database.modelConfigurationDao()
                        if (dao.getAssignment("Text")?.serviceId == serviceId) {
                            dao.deleteAssignment("Text")
                            previousTextAssignment?.let { dao.upsertAssignment(it) }
                        }
                        dao.deleteAssignmentsForService(serviceId)
                        dao.deleteProbes(serviceId)
                        dao.deleteService(serviceId)
                    }
                }
            }
        } finally {
            if (::server.isInitialized) server.close()
        }
    }

}

internal class LocalCompleteReplyServer : AutoCloseable {
    private val serverSocket = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
    }
    private val workers = Executors.newCachedThreadPool()
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val requestOrdinal = AtomicInteger()
    private val nextPlanId = AtomicInteger()
    private val plans = ConcurrentLinkedQueue<ReplyPlan>()
    private val plansByTurn = ConcurrentHashMap<Int, ReplyPlan>()
    private val retryInitialRequestReceived = ConcurrentHashMap<Int, CountDownLatch>()
    private val retryInitialRequestBodies = ConcurrentHashMap<Int, AtomicReference<String?>>()
    private val routeLock = Any()
    @Volatile private var activePlan: ReplyPlan? = null
    private val firstRequestReceived = ConcurrentHashMap<Int, CountDownLatch>()
    private val followUpRequestReceived = ConcurrentHashMap<Int, CountDownLatch>()
    private val firstRequestBodies = ConcurrentHashMap<Int, AtomicReference<String?>>()
    private val followUpRequestBodies = ConcurrentHashMap<Int, AtomicReference<String?>>()
    private val failure = AtomicReference<Throwable?>()
    @Volatile private var acceptThread: Thread? = null

    val port: Int get() = serverSocket.localPort
    val receivedRequests: Int get() = requestOrdinal.get()
    fun prepare(items: List<ReplyItem>): Int {
        return prepare(items, failFirstRequest = false)
    }

    fun prepareAskUserAfterReply(items: List<ReplyItem>, question: String, options: List<String>): Int {
        require(items.isNotEmpty())
        val id = nextPlanId.getAndIncrement()
        plans += ReplyPlan(
            id = id,
            items = items,
            failFirstRequest = false,
            followUpAskUser = FollowUpAskUser(question, options),
        )
        return id
    }

    fun prepareFailFirstRequest(items: List<ReplyItem>): Int = prepare(items, failFirstRequest = true)

    private fun prepare(items: List<ReplyItem>, failFirstRequest: Boolean): Int {
        require(items.isNotEmpty())
        val id = nextPlanId.getAndIncrement()
        plans += ReplyPlan(id, items, failFirstRequest)
        return id
    }

    fun start() {
        acceptThread = Thread {
            while (!serverSocket.isClosed) {
                try {
                    val socket = serverSocket.accept()
                    activeSockets += socket
                    workers.execute { serve(socket) }
                } catch (_: IOException) {
                    if (!serverSocket.isClosed) failure.compareAndSet(null, IOException("Local model endpoint accept failed."))
                }
            }
        }.apply {
            name = "elymbot-reply-local-endpoint"
            isDaemon = true
            start()
        }
    }

    fun awaitInitialRequest(turnIndex: Int = 0): String = awaitBody(
        firstRequestReceived.computeIfAbsent(turnIndex) { CountDownLatch(1) },
        firstRequestBodies.computeIfAbsent(turnIndex) { AtomicReference<String?>(null) },
        "initial model request",
    )

    fun awaitFollowUpRequest(turnIndex: Int = 0): String = awaitBody(
        followUpRequestReceived.computeIfAbsent(turnIndex) { CountDownLatch(1) },
        followUpRequestBodies.computeIfAbsent(turnIndex) { AtomicReference<String?>(null) },
        "Reply follow-up request",
    )

    fun awaitRetryInitialRequest(turnIndex: Int = 0): String = awaitBody(
        retryInitialRequestReceived.computeIfAbsent(turnIndex) { CountDownLatch(1) },
        retryInitialRequestBodies.computeIfAbsent(turnIndex) { AtomicReference<String?>(null) },
        "retry initial model request",
    )

    fun releaseFinalResponse(turnIndex: Int = 0) {
        plansByTurn[turnIndex]?.allowFinalResponse?.countDown()
    }

    private fun awaitBody(latch: CountDownLatch, value: AtomicReference<String?>, description: String): String {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!latch.await(100, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline) {
            failure.get()?.let { throw AssertionError("Local endpoint failed before receiving the $description.", it) }
        }
        failure.get()?.let { throw AssertionError("Local model endpoint failed.", it) }
        if (latch.count != 0L) {
            throw AssertionError("Local endpoint did not receive the $description; requests=${requestOrdinal.get()}.")
        }
        return value.get().orEmpty()
    }

    private fun serve(socket: Socket) {
        try {
            socket.soTimeout = 20_000
            val input = BufferedInputStream(socket.getInputStream())
            val requestLine = readLine(input) ?: return
            var contentLength = 0
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val split = line.indexOf(':')
                if (split > 0 && line.substring(0, split).equals("Content-Length", ignoreCase = true)) {
                    contentLength = line.substring(split + 1).trim().toInt()
                }
            }
            val requestBytes = ByteArray(contentLength)
            DataInputStream(input).readFully(requestBytes)
            val body = String(requestBytes, UTF_8)
            requestOrdinal.incrementAndGet()
            check(requestLine.startsWith("POST /v1/chat/completions ")) { "Unexpected request line: $requestLine" }
            check(body.contains("\"stream\":false")) { "The host requested streaming for a Reply turn." }
            val routed = routeRequest()
            val turnIndex = routed.plan.id
            when (routed.stage) {
                RequestStage.FAIL_FIRST -> {
                    recordInitialRequest(turnIndex, body)
                    writeResponse(socket, "", statusCode = 503)
                }
                RequestStage.INITIAL -> {
                    recordInitialRequest(turnIndex, body)
                    writeResponse(socket, replyToolCompletion(routed.plan.items))
                }
                RequestStage.RETRY_INITIAL -> {
                    retryInitialRequestBodies.computeIfAbsent(turnIndex) { AtomicReference<String?>(null) }.set(body)
                    retryInitialRequestReceived.computeIfAbsent(turnIndex) { CountDownLatch(1) }.countDown()
                    writeResponse(socket, replyToolCompletion(routed.plan.items))
                }
                RequestStage.FOLLOW_UP -> {
                    followUpRequestBodies.computeIfAbsent(turnIndex) { AtomicReference<String?>(null) }.set(body)
                    followUpRequestReceived.computeIfAbsent(turnIndex) { CountDownLatch(1) }.countDown()
                    val askUser = routed.plan.followUpAskUser
                    if (askUser == null) {
                        check(routed.plan.allowFinalResponse.await(30, TimeUnit.SECONDS)) {
                            "The final completion was not released."
                        }
                        writeResponse(socket, emptyStopCompletion())
                    } else {
                        writeResponse(socket, askUserCompletion(askUser))
                    }
                    synchronized(routeLock) {
                        if (activePlan === routed.plan) activePlan = null
                    }
                }
            }
        } catch (caught: Throwable) {
            failure.compareAndSet(null, caught)
            plansByTurn.values.forEach { it.allowFinalResponse.countDown() }
        } finally {
            activeSockets -= socket
            runCatching { socket.close() }
        }
    }

    private fun replyToolCompletion(items: List<ReplyItem>): String {
        val messages = JSONArray().apply {
            items.forEach { item ->
                put(JSONObject().put("text", item.text).put("delayMillis", item.delayMillis))
            }
        }
        val arguments = JSONObject().put("messages", messages).toString()
        val call = JSONObject()
            .put("id", "reply-call-1")
            .put("type", "function")
            .put("function", JSONObject().put("name", "reply").put("arguments", arguments))
        val message = JSONObject()
            .put("role", "assistant")
            .put("content", JSONObject.NULL)
            .put("tool_calls", JSONArray().put(call))
        val choice = JSONObject()
            .put("index", 0)
            .put("message", message)
            .put("finish_reason", "tool_calls")
        return JSONObject()
            .put("id", "reply-completion-1")
            .put("object", "chat.completion")
            .put("choices", JSONArray().put(choice))
            .toString()
    }

    private fun routeRequest(): RoutedRequest = synchronized(routeLock) {
        val plan = activePlan ?: plans.poll()?.also {
            activePlan = it
            plansByTurn[it.id] = it
        } ?: throw IOException("No Reply plan was prepared for this model request.")
        when {
            plan.failFirstRequest && !plan.firstFailureSent -> {
                plan.firstFailureSent = true
                RoutedRequest(plan, RequestStage.FAIL_FIRST)
            }
            !plan.initialResponseSent -> {
                plan.initialResponseSent = true
                RoutedRequest(plan, if (plan.failFirstRequest) RequestStage.RETRY_INITIAL else RequestStage.INITIAL)
            }
            else -> RoutedRequest(plan, RequestStage.FOLLOW_UP)
        }
    }

    private fun recordInitialRequest(turnIndex: Int, body: String) {
        firstRequestBodies.computeIfAbsent(turnIndex) { AtomicReference<String?>(null) }.set(body)
        firstRequestReceived.computeIfAbsent(turnIndex) { CountDownLatch(1) }.countDown()
    }

    private fun emptyStopCompletion(): String {
        val choice = JSONObject()
            .put("index", 0)
            .put("message", JSONObject().put("role", "assistant").put("content", ""))
            .put("finish_reason", "stop")
        return JSONObject()
            .put("id", "reply-completion-2")
            .put("object", "chat.completion")
            .put("choices", JSONArray().put(choice))
            .toString()
    }

    private fun askUserCompletion(prompt: FollowUpAskUser): String {
        val arguments = JSONObject()
            .put("question", prompt.question)
            .put("options", JSONArray().apply { prompt.options.forEach { put(it) } })
            .toString()
        val call = JSONObject()
            .put("id", "ask-user-call-1")
            .put("type", "function")
            .put("function", JSONObject().put("name", "AskUserQuestion").put("arguments", arguments))
        val choice = JSONObject()
            .put("index", 0)
            .put("message", JSONObject().put("role", "assistant").put("content", JSONObject.NULL)
                .put("tool_calls", JSONArray().put(call)))
            .put("finish_reason", "tool_calls")
        return JSONObject()
            .put("id", "ask-user-completion-1")
            .put("object", "chat.completion")
            .put("choices", JSONArray().put(choice))
            .toString()
    }

    private fun writeResponse(socket: Socket, body: String, statusCode: Int = 200) {
        val bytes = body.toByteArray(UTF_8)
        val reason = if (statusCode == 200) "OK" else "Service Unavailable"
        val headers =
            "HTTP/1.1 $statusCode $reason\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n"
        val output = socket.getOutputStream()
        output.write(headers.toByteArray(UTF_8))
        output.write(bytes)
        output.flush()
    }

    private fun readLine(input: BufferedInputStream): String? {
        val line = StringBuilder()
        while (true) {
            val next = input.read()
            if (next < 0) return if (line.isEmpty()) null else line.toString()
            if (next == '\n'.code) return line.toString().trimEnd('\r')
            line.append(next.toChar())
        }
    }

    override fun close() {
        plansByTurn.values.forEach { it.allowFinalResponse.countDown() }
        plans.forEach { it.allowFinalResponse.countDown() }
        runCatching { serverSocket.close() }
        activeSockets.forEach { runCatching { it.close() } }
        workers.shutdownNow()
        acceptThread?.join(1_000)
    }

    private enum class RequestStage { FAIL_FIRST, INITIAL, RETRY_INITIAL, FOLLOW_UP }

    private data class RoutedRequest(val plan: ReplyPlan, val stage: RequestStage)

    private data class FollowUpAskUser(val question: String, val options: List<String>)

    private data class ReplyPlan(
        val id: Int,
        val items: List<ReplyItem>,
        val failFirstRequest: Boolean,
        val followUpAskUser: FollowUpAskUser? = null,
        val allowFinalResponse: CountDownLatch = CountDownLatch(1),
    ) {
        var firstFailureSent = false
        var initialResponseSent = false
    }
}
