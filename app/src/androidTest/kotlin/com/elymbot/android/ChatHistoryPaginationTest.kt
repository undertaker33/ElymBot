package com.elymbot.android

import android.content.Context
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.SessionHistoryMessage
import com.elymbot.android.session.ElymBotSessionService
import com.elymbot.android.ui.ChatCommand
import com.elymbot.android.ui.ChatMessage
import com.elymbot.android.ui.ChatPage
import com.elymbot.android.ui.ChatTimeLabel
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.ModelRole
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.chatWeekdayLabelRes
import com.elymbot.android.ui.computeChatTimeGroupHeaders
import com.elymbot.android.ui.resolveChatTimeLabel
import com.elymbot.core.contract.AgentEvent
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
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.SlashCommandParser
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatHistoryPaginationTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun realSessionServiceJsonlHistoryLoadsOlderPagesOnScrollToTopAndDeduplicatesCrossPageHeaders() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val token = UUID.randomUUID().toString()
        val databaseName = "a11-pagination-$token.db"
        val historyRoot = File(context.cacheDir, "a11-pagination-history-$token")
        val assetsRoot = File(context.cacheDir, "a11-pagination-assets-$token")
        context.deleteDatabase(databaseName)
        val database = ElymBotDatabase.open(context, databaseName)
        val historyStore = JsonlSessionHistoryStore(historyRoot)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val zone = ZoneId.systemDefault()
        val nowMillis = System.currentTimeMillis()
        val todayNoon = ZonedDateTime.now(zone).truncatedTo(ChronoUnit.MINUTES).withHour(12).withMinute(0)
        val crossYearStart = todayNoon.minusYears(1).withMonth(11).withDayOfMonth(18).withHour(9).withMinute(10)
            .toInstant().toEpochMilli()
        val earlierSameYearDate = if (todayNoon.dayOfYear > 15) todayNoon.minusDays(14) else todayNoon.plusDays(14)
        val earlierSameYearStart = earlierSameYearDate.withHour(15).withMinute(20).toInstant().toEpochMilli()
        val recentContinuousStart = todayNoon.minusDays(2).withHour(10).withMinute(0).toInstant().toEpochMilli()
        val latestRecentStart = todayNoon.minusDays(1).withHour(14).withMinute(30).toInstant().toEpochMilli()

        val personaId = "persona-a11-real-$token"
        val personaName = "A11 Real Persona"
        val repository = ElymBotDataRepository(
            context = context,
            database = database,
            assets = PrivateAssetStore(context, root = assetsRoot),
            historyStore = historyStore,
        )
        var realService: ElymBotSessionService? = null

        try {
            val seeded = mutableListOf<SessionHistoryMessage>()
            val sessionId = runBlocking(Dispatchers.IO) {
                database.personaDao().insert(
                    PersonaEntity(
                        id = personaId,
                        name = personaName,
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
                val mainSession = requireNotNull(database.conversationDao().getMain())

                // 65 turns x 2 messages = 130 real JSONL messages:
                // - indices 0..1: cross-year earlier (YearMonthDay, 2m apart -> 1 header)
                // - indices 2..3: same-year earlier (MonthDay, 3m apart -> 1 header)
                // - indices 4..127: recent Weekday contiguous 1m span (10:00..12:03) so any page
                //   size in 3..125 splits inside this group and must collapse its boundary header
                // - indices 128..129: latest recent Weekday group (yesterday 14:30 & 14:31)
                val timestamps = buildList<Long>(130) {
                    add(crossYearStart)
                    add(crossYearStart + 2 * 60_000L)
                    add(earlierSameYearStart)
                    add(earlierSameYearStart + 3 * 60_000L)
                    for (offset in 0 until 124) {
                        add(recentContinuousStart + offset * 60_000L)
                    }
                    add(latestRecentStart)
                    add(latestRecentStart + 60_000L)
                }
                timestamps.forEachIndexed { index, ts ->
                    val turnSequence = (index / 2) + 1L
                    val messageIndex = index % 2
                    val role = if (messageIndex == 0) "USER" else "ASSISTANT"
                    val formattedIndex = String.format(Locale.ROOT, "%03d", index)
                    val record = SessionHistoryMessage(
                        id = "jsonl-a11-$formattedIndex-$token",
                        sessionId = mainSession.id,
                        turnSequence = turnSequence,
                        messageIndex = messageIndex,
                        role = role,
                        category = "HISTORY",
                        text = "JSONL history #$formattedIndex\nPage detail #$formattedIndex",
                        createdAtEpochMillis = ts,
                        displayedAtEpochMillis = ts,
                        historyVisible = true,
                    )
                    assertTrue(historyStore.appendMessage(record))
                    seeded += record
                }
                database.conversationDao().update(mainSession.copy(nextTurnSequence = (timestamps.size / 2) + 1L))
                database.modelConfigurationDao().upsertService(
                    ModelServiceEntity(
                        id = "fixture-a11-model-service",
                        provider = "fixture",
                        name = "Fixture model",
                        baseUrl = "http://127.0.0.1:1",
                        modelId = "fixture-model",
                        catalogValue = "",
                    ),
                )
                database.modelConfigurationDao().upsertAssignment(
                    ModelAssignmentEntity(ModelRole.Text.name, "fixture-a11-model-service", "fixture-model"),
                )
                mainSession.id
            }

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
                                toolCallId = "a11-live-reply-${request.turnSequence}",
                            ),
                            messages = listOf(ReplyMessage("Live reply after history paging", suggestedDelayMillis = 0)),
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
            realService = service

            runBlocking(Dispatchers.IO) {
                withTimeout(10_000L) {
                    service.setViewedConversation(sessionId)
                }
            }

            val latestConversation = AtomicReference<Conversation?>(null)
            val loadOlderCalls = AtomicInteger(0)
            val observingService = object : ElymBotUiService by service {
                override fun conversation(sessionId: String) =
                    service.conversation(sessionId).onEach { latestConversation.set(it) }

                override suspend fun loadOlderMessages(sessionId: String) {
                    loadOlderCalls.incrementAndGet()
                    service.loadOlderMessages(sessionId)
                }
            }

            mountChatPageWithService(
                service = observingService,
                persona = PersonaCard(id = personaId, name = personaName),
                sessionId = sessionId,
            )

            // 1. First screen: shows latest page only, hasOlderMessages == true, no auto-load.
            compose.waitUntil(10_000) {
                val current = latestConversation.get()
                current != null && current.messages.isNotEmpty() &&
                    compose.onAllNodesWithText(seeded.last().text).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            SystemClock.sleep(250L)
            compose.waitForIdle()

            val initial = requireNotNull(latestConversation.get())
            assertEquals("First screen must not auto-trigger loadOlderMessages", 0, loadOlderCalls.get())
            assertTrue("130 seeded JSONL messages must span multiple pages", initial.hasOlderMessages)
            assertTrue(
                "Initial page must load a tail slice smaller than all 130 messages (got ${initial.messages.size})",
                initial.messages.size < seeded.size,
            )
            assertEquals(seeded.last().id, initial.messages.last().id)
            assertTrue(initial.messages.none { it.id == seeded.first().id })

            val latestGroupLabel = expectedLabelText(latestRecentStart, nowMillis, zone)
            val latestSecondMsgLabel = expectedLabelText(latestRecentStart + 60_000L, nowMillis, zone)
            compose.onNodeWithText(seeded.last().text).assertIsDisplayed()
            compose.onAllNodesWithText(latestGroupLabel).assertCountEquals(1)
            compose.onAllNodesWithText(latestSecondMsgLabel).assertCountEquals(0)

            // 2. Scroll to top of initial page: loads one older page, preserves anchor, collapses duplicate boundary header.
            val initialFirstMessage = initial.messages.first()
            val initialFirstIndexInSeeded = seeded.size - initial.messages.size
            assertEquals(seeded[initialFirstIndexInSeeded].id, initialFirstMessage.id)
            assertTrue(
                "Initial page boundary must fall inside the contiguous 1-minute span for cross-page merge check",
                initialFirstIndexInSeeded in 5..127,
            )
            val initialBoundaryLabel = expectedLabelText(
                requireNotNull(initialFirstMessage.timestampEpochMillis),
                nowMillis,
                zone,
            )

            val timeline = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
            timeline.performScrollToIndex(0)
            compose.waitUntil(10_000) {
                val current = latestConversation.get()
                loadOlderCalls.get() >= 1 && current != null && current.messages.size > initial.messages.size
            }
            compose.waitForIdle()
            SystemClock.sleep(250L)
            compose.waitForIdle()

            val afterFirstLoad = requireNotNull(latestConversation.get())
            assertEquals("Scrolling to top once must trigger exactly one older-page load", 1, loadOlderCalls.get())
            val afterFirstIds = afterFirstLoad.messages.map(ChatMessage::id)
            assertEquals("Cross-page merge must not produce duplicate message IDs", afterFirstIds.size, afterFirstIds.toSet().size)
            assertEquals(
                seeded.takeLast(afterFirstLoad.messages.size).map(SessionHistoryMessage::id),
                afterFirstIds,
            )
            if (afterFirstLoad.hasOlderMessages) {
                assertTrue(
                    "Single top scroll must not cascade-load full history",
                    afterFirstLoad.messages.size < seeded.size,
                )
            }
            compose.onNodeWithText(initialFirstMessage.text).assertIsDisplayed()
            compose.onAllNodesWithText(initialBoundaryLabel).assertCountEquals(0)
            if (initial.messages.size >= 12) {
                compose.onAllNodesWithText(seeded.last().text).assertCountEquals(0)
            }
            val prependedCount = afterFirstLoad.messages.size - initial.messages.size
            if (prependedCount >= 12) {
                compose.onAllNodesWithText(afterFirstLoad.messages.first().text).assertCountEquals(0)
            }

            // 3. Continue scrolling to top page-by-page until the oldest real JSONL record is loaded.
            var steps = 0
            while (requireNotNull(latestConversation.get()).hasOlderMessages && steps < 20) {
                val before = requireNotNull(latestConversation.get())
                val expectedCalls = loadOlderCalls.get() + 1
                timeline.performScrollToIndex(0)
                compose.waitUntil(10_000) {
                    val current = latestConversation.get()
                    loadOlderCalls.get() >= expectedCalls &&
                        current != null &&
                        current.messages.size > before.messages.size
                }
                compose.waitForIdle()
                assertEquals(expectedCalls, loadOlderCalls.get())
                val updatedIds = requireNotNull(latestConversation.get()).messages.map(ChatMessage::id)
                assertEquals(updatedIds.size, updatedIds.toSet().size)
                steps += 1
            }

            val full = requireNotNull(latestConversation.get())
            assertFalse("All older JSONL pages should now be exhausted", full.hasOlderMessages)
            assertEquals(seeded.map(SessionHistoryMessage::id), full.messages.map(ChatMessage::id))
            assertEquals(seeded.map(SessionHistoryMessage::text), full.messages.map(ChatMessage::text))
            assertEquals(
                setOf(seeded[0].id, seeded[2].id, seeded[4].id, seeded[128].id),
                computeChatTimeGroupHeaders(full.messages, nowMillis, zone).keys,
            )

            // Verify earlier (cross-year + same-year) and recent (weekday) headers at the oldest end without duplicates.
            val callsAfterFullLoad = loadOlderCalls.get()
            timeline.performScrollToIndex(0)
            compose.waitForIdle()
            SystemClock.sleep(200L)
            compose.waitForIdle()
            assertEquals("Reaching top when hasOlderMessages == false must not call loadOlderMessages", callsAfterFullLoad, loadOlderCalls.get())

            val crossYearLabel = expectedLabelText(crossYearStart, nowMillis, zone)
            val crossYearSecondLabel = expectedLabelText(crossYearStart + 2 * 60_000L, nowMillis, zone)
            val earlierSameYearLabel = expectedLabelText(earlierSameYearStart, nowMillis, zone)
            val earlierSameYearSecondLabel = expectedLabelText(earlierSameYearStart + 3 * 60_000L, nowMillis, zone)
            val recentSpanHeadLabel = expectedLabelText(recentContinuousStart, nowMillis, zone)
            val recentSpanSecondLabel = expectedLabelText(recentContinuousStart + 60_000L, nowMillis, zone)

            compose.onNodeWithText(seeded[0].text).assertIsDisplayed()
            compose.onAllNodesWithText(crossYearLabel).assertCountEquals(1)
            compose.onAllNodesWithText(crossYearSecondLabel).assertCountEquals(0)

            timeline.performScrollToIndex(2)
            compose.waitForIdle()
            compose.onNodeWithText(seeded[2].text).assertIsDisplayed()
            compose.onAllNodesWithText(earlierSameYearLabel).assertCountEquals(1)
            compose.onAllNodesWithText(earlierSameYearSecondLabel).assertCountEquals(0)

            timeline.performScrollToIndex(4)
            compose.waitForIdle()
            compose.onNodeWithText(seeded[4].text).assertIsDisplayed()
            compose.onAllNodesWithText(recentSpanHeadLabel).assertCountEquals(1)
            compose.onAllNodesWithText(recentSpanSecondLabel).assertCountEquals(0)

            // 4. Sending a new message after browsing loaded history scrolls back to bottom and renders the reply.
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.elym_type_message))
                .performTextInput("Follow-up after paging")
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.elym_send))
                .performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("Live reply after history paging").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            compose.onNode(hasText("Follow-up after paging") and !hasSetTextAction()).assertIsDisplayed()
            compose.onNodeWithText("Live reply after history paging").assertIsDisplayed()
        } finally {
            runCatching {
                compose.activityRule.scenario.onActivity { activity ->
                    activity.setContent {}
                }
                compose.waitForIdle()
            }
            realService?.let { activeService ->
                runCatching {
                    runBlocking(Dispatchers.IO) {
                        withTimeout(10_000L) {
                            activeService.setViewedConversation(null)
                        }
                    }
                }
            }
            scope.cancel()
            runCatching { database.close() }
            runCatching { context.deleteDatabase(databaseName) }
            runCatching { historyRoot.deleteRecursively() }
            runCatching { assetsRoot.deleteRecursively() }
        }
    }

    @Test
    fun scrollToTopLoadsOnePageAtATimeWithoutFirstScreenAutoLoadOrDuplicateInFlightCalls() {
        val zone = ZoneId.systemDefault()
        val nowMillis = System.currentTimeMillis()
        val base = ZonedDateTime.now(zone).truncatedTo(ChronoUnit.MINUTES).minusDays(1).withHour(14).withMinute(0)
        val tPage3Start = base.toInstant().toEpochMilli()
        val tPage2End = tPage3Start - 2 * 60_000L
        val tPage1End = tPage2End - 30 * 60_000L

        val page1 = (0 until 18).map { index ->
            val ts = if (index == 0) {
                base.minusYears(1).withMonth(10).withDayOfMonth(5).withHour(8).withMinute(45).toInstant().toEpochMilli()
            } else {
                tPage1End - (17 - index) * 60_000L
            }
            ChatMessage(
                id = "p1-$index",
                text = "Page one message $index\nDetail line $index",
                assistant = index % 2 == 1,
                timestampEpochMillis = ts,
            )
        }
        val page2 = (0 until 18).map { index ->
            ChatMessage(
                id = "p2-$index",
                text = "Page two message $index\nDetail line $index",
                assistant = index % 2 == 1,
                timestampEpochMillis = tPage2End - (17 - index) * 60_000L,
            )
        }
        val page3 = (0 until 18).map { index ->
            ChatMessage(
                id = "p3-$index",
                text = "Page three message $index\nDetail line $index",
                assistant = index % 2 == 1,
                timestampEpochMillis = tPage3Start + index * 60_000L,
            )
        }

        val conversationFlow = MutableStateFlow(Conversation(messages = page3, hasOlderMessages = true))
        val loadCalls = AtomicInteger(0)
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()

        mountSyntheticChatPage(
            conversationFlow = conversationFlow,
            onLoadOlder = {
                when (loadCalls.incrementAndGet()) {
                    1 -> {
                        firstGate.await()
                        conversationFlow.value = Conversation(
                            messages = page2 + page3,
                            hasOlderMessages = true,
                        )
                    }
                    2 -> {
                        secondGate.await()
                        conversationFlow.value = Conversation(
                            messages = page1 + page2 + page3,
                            hasOlderMessages = false,
                        )
                    }
                }
            },
        )

        // First screen must stay on Page 3 with zero automatic loadOlderMessages calls.
        compose.onNodeWithText("Page three message 17\nDetail line 17").assertIsDisplayed()
        SystemClock.sleep(250L)
        compose.waitForIdle()
        assertEquals(0, loadCalls.get())

        val page3HeadLabel = expectedLabelText(tPage3Start, nowMillis, zone)
        val timeline = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))

        // Real touch swipes to top of Page 3 trigger exactly one in-flight load.
        var swipes = 0
        while (loadCalls.get() == 0 && swipes < 14) {
            timeline.performTouchInput {
                swipeDown(
                    startY = top + height * 0.20f,
                    endY = top + height * 0.85f,
                    durationMillis = 250L,
                )
            }
            compose.waitForIdle()
            swipes += 1
        }
        assertEquals(1, loadCalls.get())

        // Additional top pulls while the first request is still suspended must not fire duplicate loads.
        repeat(2) {
            timeline.performTouchInput {
                swipeDown(
                    startY = top + height * 0.25f,
                    endY = top + height * 0.80f,
                    durationMillis = 200L,
                )
            }
            compose.waitForIdle()
        }
        assertEquals(1, loadCalls.get())

        // Complete Page 2 prepend: anchor stays at p3-0, duplicate boundary label collapses, Page 1 is NOT auto-loaded.
        firstGate.complete(Unit)
        compose.waitUntil(5_000) {
            conversationFlow.value.messages.size == page2.size + page3.size
        }
        compose.waitForIdle()
        SystemClock.sleep(250L)
        compose.waitForIdle()

        assertEquals(1, loadCalls.get())
        compose.onNodeWithText("Page three message 0\nDetail line 0").assertIsDisplayed()
        compose.onAllNodesWithText("Page three message 17\nDetail line 17").assertCountEquals(0)
        compose.onAllNodesWithText("Page two message 0\nDetail line 0").assertCountEquals(0)
        compose.onAllNodesWithText(page3HeadLabel).assertCountEquals(0)

        // Scroll further up to Page 2 top -> loads Page 1 and sets hasOlderMessages == false.
        swipes = 0
        while (loadCalls.get() < 2 && swipes < 14) {
            timeline.performTouchInput {
                swipeDown(
                    startY = top + height * 0.20f,
                    endY = top + height * 0.85f,
                    durationMillis = 250L,
                )
            }
            compose.waitForIdle()
            swipes += 1
        }
        assertEquals(2, loadCalls.get())
        secondGate.complete(Unit)
        compose.waitUntil(5_000) { !conversationFlow.value.hasOlderMessages }
        compose.waitForIdle()

        compose.onNodeWithText("Page two message 0\nDetail line 0").assertIsDisplayed()
        timeline.performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText("Page one message 0\nDetail line 0").assertIsDisplayed()
        compose.onNodeWithText(expectedLabelText(requireNotNull(page1.first().timestampEpochMillis), nowMillis, zone))
            .assertIsDisplayed()

        // Pulling again after hasOlderMessages == false must not call loadOlderMessages again.
        timeline.performTouchInput {
            swipeDown(
                startY = top + height * 0.25f,
                endY = top + height * 0.80f,
                durationMillis = 200L,
            )
        }
        compose.waitForIdle()
        assertEquals(2, loadCalls.get())
    }

    @Test
    fun shortFirstPageDoesNotAutoLoadAndManualTopPullLoadsOlderMessagesWhilePreservingBottomFollow() {
        val zone = ZoneId.systemDefault()
        val nowMillis = System.currentTimeMillis()
        val base = ZonedDateTime.now(zone).truncatedTo(ChronoUnit.MINUTES).withHour(12).withMinute(30)
        val tAnchor = base.toInstant().toEpochMilli()
        val tMergedNeighbor = tAnchor - 2 * 60_000L

        val initialShort = listOf(
            ChatMessage(id = "short-1", text = "Short visible first", timestampEpochMillis = tAnchor),
            ChatMessage(id = "short-2", text = "Short visible second", assistant = true, timestampEpochMillis = tAnchor + 60_000L),
        )
        val olderPage = (1..15).map { index ->
            ChatMessage(
                id = "older-$index",
                text = "Short older history $index\nExtra line $index",
                assistant = index % 2 == 0,
                timestampEpochMillis = tMergedNeighbor - (16 - index) * 10 * 60_000L,
            )
        } + ChatMessage(
            id = "older-16",
            text = "Immediate older neighbor",
            assistant = true,
            timestampEpochMillis = tMergedNeighbor,
        )

        val conversationFlow = MutableStateFlow(Conversation(messages = initialShort, hasOlderMessages = true))
        val loadCalls = AtomicInteger(0)
        val failFirstCall = AtomicBoolean(true)

        mountSyntheticChatPage(
            conversationFlow = conversationFlow,
            onLoadOlder = {
                loadCalls.incrementAndGet()
                if (failFirstCall.compareAndSet(true, false)) {
                    throw IllegalStateException("Simulated transient history read failure")
                }
                conversationFlow.value = Conversation(
                    messages = olderPage + initialShort,
                    hasOlderMessages = false,
                )
            },
        )

        // Short first page fits entirely in viewport: must NOT auto-load on first screen.
        val oldAnchorLabel = expectedLabelText(tAnchor, nowMillis, zone)
        compose.onNodeWithText("Short visible first").assertIsDisplayed()
        compose.onNodeWithText("Short visible second").assertIsDisplayed()
        compose.onAllNodesWithText(oldAnchorLabel).assertCountEquals(1)
        SystemClock.sleep(250L)
        compose.waitForIdle()
        assertEquals("Short first screen must not auto-trigger loadOlderMessages", 0, loadCalls.get())

        val timeline = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))

        // First manual top pull fails once and must remain idle without retry spin-loop.
        timeline.performTouchInput {
            swipeDown(
                startY = top + height * 0.25f,
                endY = top + height * 0.80f,
                durationMillis = 300L,
            )
        }
        compose.waitUntil(5_000) { loadCalls.get() == 1 }
        compose.waitForIdle()
        SystemClock.sleep(250L)
        compose.waitForIdle()
        assertEquals("Failed loadOlderMessages must not auto-retry in a loop", 1, loadCalls.get())

        // Second manual top pull succeeds, keeps anchor visible, and collapses duplicate boundary header.
        timeline.performTouchInput {
            swipeDown(
                startY = top + height * 0.25f,
                endY = top + height * 0.80f,
                durationMillis = 300L,
            )
        }
        compose.waitUntil(5_000) {
            loadCalls.get() == 2 && !conversationFlow.value.hasOlderMessages
        }
        compose.waitForIdle()

        assertEquals(2, loadCalls.get())
        compose.onNodeWithText("Short visible first").assertIsDisplayed()
        compose.onNodeWithText("Short visible second").assertIsDisplayed()
        compose.onNodeWithText("Immediate older neighbor").assertIsDisplayed()
        compose.onAllNodesWithText(oldAnchorLabel).assertCountEquals(0)
        compose.onAllNodesWithText(expectedLabelText(tMergedNeighbor, nowMillis, zone)).assertCountEquals(1)

        // Subsequent new streaming message still follows at bottom.
        val tailReply = ChatMessage(
            id = "short-reply",
            text = "Streaming tail after manual pull",
            assistant = true,
            timestampEpochMillis = tAnchor + 2 * 60_000L,
        )
        conversationFlow.value = Conversation(
            messages = olderPage + initialShort + tailReply,
            generating = true,
            hasOlderMessages = false,
        )
        compose.waitForIdle()
        compose.onNodeWithText("Streaming tail after manual pull").assertIsDisplayed()
    }

    private fun mountSyntheticChatPage(
        conversationFlow: MutableStateFlow<Conversation>,
        onLoadOlder: suspend (String) -> Unit,
    ) {
        val persona = PersonaCard(id = "persona-a11-paging", name = "A11 Paging Persona")
        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override fun conversation(sessionId: String) = conversationFlow
                override val commandNames = flowOf(emptyMap<ChatCommand, String>())
                override fun scheduledTasksAvailable(sessionId: String) = flowOf(false)
                override suspend fun loadOlderMessages(sessionId: String) = onLoadOlder(sessionId)
            }
            mountChatPageOnActivity(activity, service, persona, "session-a11-paging")
        }
        compose.waitForIdle()
    }

    private fun mountChatPageWithService(
        service: ElymBotUiService,
        persona: PersonaCard,
        sessionId: String,
    ) {
        compose.activityRule.scenario.onActivity { activity ->
            mountChatPageOnActivity(activity, service, persona, sessionId)
        }
        compose.waitForIdle()
    }

    private fun mountChatPageOnActivity(
        activity: MainActivity,
        service: ElymBotUiService,
        persona: PersonaCard,
        sessionId: String,
    ) {
        val model = ElymBotViewModel(service)
        activity.setContent {
            ElymBotTheme(dark = false, reducedMotion = true) {
                ChatPage(
                    model = model,
                    persona = persona,
                    id = sessionId,
                    title = persona.name,
                    main = true,
                    personas = listOf(persona),
                    back = {},
                    current = true,
                    onSessions = {},
                    onEdit = {},
                    onDelete = {},
                    onRename = {},
                )
            }
        }
    }

    private fun expectedLabelText(timestampEpochMillis: Long, nowEpochMillis: Long, zoneId: ZoneId): String =
        when (val label = resolveChatTimeLabel(timestampEpochMillis, nowEpochMillis, zoneId)) {
            is ChatTimeLabel.Weekday -> compose.activity.getString(
                R.string.elym_chat_time_weekday,
                compose.activity.getString(label.dayOfWeek.chatWeekdayLabelRes()),
                label.timeText,
            )
            is ChatTimeLabel.MonthDay -> compose.activity.getString(
                R.string.elym_chat_time_month_day,
                label.month,
                label.dayOfMonth,
                label.timeText,
            )
            is ChatTimeLabel.YearMonthDay -> compose.activity.getString(
                R.string.elym_chat_time_year_month_day,
                label.year,
                label.month,
                label.dayOfMonth,
                label.timeText,
            )
        }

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
