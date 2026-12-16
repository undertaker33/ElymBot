package com.elymbot.android

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.ui.ChatMessage
import com.elymbot.android.ui.ChatPage
import com.elymbot.android.ui.ChatTimeGroupGapMillis
import com.elymbot.android.ui.ChatTimeLabel
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.chatWeekdayLabelRes
import com.elymbot.android.ui.resolveChatTimeLabel
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatTimestampGroupingTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun chatPageRendersSingleHeaderPerTimeGroupAcrossFiveMinuteBoundaryNullAndReceipts() {
        val zone = ZoneId.systemDefault()
        val nowMillis = System.currentTimeMillis()
        val todayNoon = ZonedDateTime.now(zone).withHour(12).withMinute(0).withSecond(0).withNano(0)
        val crossYearTimestamp = todayNoon.minusYears(1).withMonth(1).withDayOfMonth(15).withHour(8).withMinute(25)
            .toInstant().toEpochMilli()
        val tGroup1 = todayNoon.minusMinutes(20).toInstant().toEpochMilli()
        val tExact5m = tGroup1 + ChatTimeGroupGapMillis
        val tGroup2 = tExact5m + ChatTimeGroupGapMillis + 1L

        val conversationFlow = MutableStateFlow(
            Conversation(
                messages = listOf(
                    ChatMessage(id = "r-lead", text = "Command help", localReceipt = true, timestampEpochMillis = crossYearTimestamp - 60_000L),
                    ChatMessage(id = "n-lead", text = "Legacy note", timestampEpochMillis = null),
                    ChatMessage(id = "m-old", text = "Cross-year message", timestampEpochMillis = crossYearTimestamp),
                    ChatMessage(id = "m-1", text = "Recent start", timestampEpochMillis = tGroup1),
                    ChatMessage(id = "m-2", text = "Exact five min", assistant = true, timestampEpochMillis = tExact5m),
                    ChatMessage(id = "r-mid", text = "Local status", localReceipt = true, timestampEpochMillis = tExact5m + 2 * 60_000L),
                    ChatMessage(id = "n-mid", text = "No timestamp", timestampEpochMillis = null),
                    ChatMessage(id = "m-3", text = "After 5m+1ms", timestampEpochMillis = tGroup2),
                ),
            ),
        )
        mountChatPage(conversationFlow)

        val expectedCrossYear = expectedLabelText(crossYearTimestamp, nowMillis, zone)
        val expectedGroup1 = expectedLabelText(tGroup1, nowMillis, zone)
        val expectedExact5m = expectedLabelText(tExact5m, nowMillis, zone)
        val expectedGroup2 = expectedLabelText(tGroup2, nowMillis, zone)

        compose.onNodeWithText("After 5m+1ms").assertIsDisplayed()
        compose.onNodeWithText(expectedGroup2).assertIsDisplayed()
        compose.onNodeWithText(expectedGroup1).assertIsDisplayed()
        compose.onNodeWithText(expectedCrossYear).assertIsDisplayed()
        compose.onAllNodesWithText(expectedExact5m).assertCountEquals(0)
    }

    @Test
    fun chatPageFormatsRecentEarlierSameYearAndCrossYearHeaders() {
        val zone = ZoneId.systemDefault()
        val nowMillis = System.currentTimeMillis()
        val todayNoon = ZonedDateTime.now(zone).withHour(12).withMinute(0).withSecond(0).withNano(0)
        val crossYearTs = todayNoon.minusYears(1).withMonth(12).withDayOfMonth(20).withHour(9).withMinute(15)
            .toInstant().toEpochMilli()
        val earlierSameYearDate = if (todayNoon.dayOfYear > 7) todayNoon.minusDays(7) else todayNoon.plusDays(7)
        val earlierSameYearTs = earlierSameYearDate.withHour(14).withMinute(30).toInstant().toEpochMilli()
        val recentTs = todayNoon.minusDays(3).withHour(18).withMinute(5).toInstant().toEpochMilli()

        val conversationFlow = MutableStateFlow(
            Conversation(
                messages = listOf(
                    ChatMessage(id = "m-year", text = "Last year", timestampEpochMillis = crossYearTs),
                    ChatMessage(id = "m-month", text = "Earlier this year", timestampEpochMillis = earlierSameYearTs),
                    ChatMessage(id = "m-recent", text = "Three days ago", timestampEpochMillis = recentTs),
                ),
            ),
        )
        mountChatPage(conversationFlow)

        compose.onNodeWithText(expectedLabelText(crossYearTs, nowMillis, zone)).assertIsDisplayed()
        compose.onNodeWithText(expectedLabelText(earlierSameYearTs, nowMillis, zone)).assertIsDisplayed()
        compose.onNodeWithText(expectedLabelText(recentTs, nowMillis, zone)).assertIsDisplayed()
    }

    @Test
    fun prependingOlderBatchRecomputesHeadersAndRemovesDuplicateBoundaryLabel() {
        val zone = ZoneId.systemDefault()
        val nowMillis = System.currentTimeMillis()
        val base = ZonedDateTime.now(zone).truncatedTo(ChronoUnit.MINUTES).withHour(12).withMinute(30)
        val tBoundary = base.toInstant().toEpochMilli()
        val tMergedHead = base.minusMinutes(3).toInstant().toEpochMilli()
        val tOlderGroup = base.minusMinutes(15).toInstant().toEpochMilli()

        val initialMessages = listOf(
            ChatMessage(id = "m-3", text = "Boundary message", timestampEpochMillis = tBoundary),
            ChatMessage(id = "m-4", text = "Latest message", assistant = true, timestampEpochMillis = tBoundary + 2 * 60_000L),
        )
        val conversationFlow = MutableStateFlow(Conversation(messages = initialMessages))
        mountChatPage(conversationFlow)

        val boundaryLabel = expectedLabelText(tBoundary, nowMillis, zone)
        val mergedHeadLabel = expectedLabelText(tMergedHead, nowMillis, zone)
        val olderGroupLabel = expectedLabelText(tOlderGroup, nowMillis, zone)

        compose.onAllNodesWithText(boundaryLabel).assertCountEquals(1)
        compose.onNodeWithText("Boundary message").assertIsDisplayed()

        // Prepend older batch: m-2 is 3m before m-3 (<= 5m), so m-3's boundary header collapses.
        val olderBatch = listOf(
            ChatMessage(id = "m-1", text = "Earlier group", timestampEpochMillis = tOlderGroup),
            ChatMessage(id = "m-2", text = "Merged group head", timestampEpochMillis = tMergedHead),
        )
        conversationFlow.value = Conversation(messages = olderBatch + initialMessages)
        compose.waitForIdle()

        compose.onAllNodesWithText(boundaryLabel).assertCountEquals(0)
        compose.onAllNodesWithText(mergedHeadLabel).assertCountEquals(1)
        compose.onAllNodesWithText(olderGroupLabel).assertCountEquals(1)
        compose.onNodeWithText("Earlier group").assertIsDisplayed()
        compose.onNodeWithText("Merged group head").assertIsDisplayed()
        compose.onNodeWithText("Boundary message").assertIsDisplayed()
        compose.onNodeWithText("Latest message").assertIsDisplayed()
    }

    @Test
    fun prependingLargeOlderBatchFromShortBottomSetRetainsAnchorAndPreservesAppendFollow() {
        val zone = ZoneId.systemDefault()
        val nowMillis = System.currentTimeMillis()
        val base = ZonedDateTime.now(zone).truncatedTo(ChronoUnit.MINUTES).withHour(12).withMinute(30)
        val tAnchor = base.toInstant().toEpochMilli()
        val tTail = tAnchor + 60_000L

        val initialShort = listOf(
            ChatMessage(id = "m-anchor", text = "Short visible anchor", timestampEpochMillis = tAnchor),
            ChatMessage(id = "m-tail", text = "Short visible tail", assistant = true, timestampEpochMillis = tTail),
        )
        val conversationFlow = MutableStateFlow(Conversation(messages = initialShort))
        mountChatPage(conversationFlow)

        val oldAnchorLabel = expectedLabelText(tAnchor, nowMillis, zone)
        compose.onAllNodesWithText(oldAnchorLabel).assertCountEquals(1)
        compose.onNodeWithText("Short visible anchor").assertIsDisplayed()
        compose.onNodeWithText("Short visible tail").assertIsDisplayed()

        // Prepend 20 older messages (overflows viewport); old-20 is 3m before m-anchor (<= 5m) so anchor label merges.
        val tMergedHead = tAnchor - 3 * 60_000L
        val olderBatch = (1..19).map { index ->
            val ts = tMergedHead - (20 - index) * 10 * 60_000L
            ChatMessage(
                id = "old-$index",
                text = "Older history line $index\nSecond detail line $index",
                assistant = index % 2 == 0,
                timestampEpochMillis = ts,
            )
        } + ChatMessage(
            id = "old-20",
            text = "Immediate older neighbor",
            assistant = true,
            timestampEpochMillis = tMergedHead,
        )
        conversationFlow.value = Conversation(messages = olderBatch + initialShort)
        compose.waitForIdle()

        val mergedHeadLabel = expectedLabelText(tMergedHead, nowMillis, zone)
        compose.onNodeWithText("Short visible anchor").assertIsDisplayed()
        compose.onNodeWithText("Short visible tail").assertIsDisplayed()
        compose.onNodeWithText("Immediate older neighbor").assertIsDisplayed()
        compose.onAllNodesWithText("Older history line 1\nSecond detail line 1").assertCountEquals(0)
        compose.onAllNodesWithText(oldAnchorLabel).assertCountEquals(0)
        compose.onAllNodesWithText(mergedHeadLabel).assertCountEquals(1)

        // Append a new reply and stream its text: follow remains active at bottom.
        val tReply = tTail + 60_000L
        val replyInitial = ChatMessage(id = "m-reply", text = "Streaming reply start", assistant = true, timestampEpochMillis = tReply)
        conversationFlow.value = Conversation(messages = olderBatch + initialShort + replyInitial, generating = true)
        compose.waitForIdle()
        compose.onNodeWithText("Streaming reply start").assertIsDisplayed()

        val replyUpdated = replyInitial.copy(text = "Streaming reply completed")
        conversationFlow.value = Conversation(messages = olderBatch + initialShort + replyUpdated, generating = false)
        compose.waitForIdle()
        compose.onNodeWithText("Streaming reply completed").assertIsDisplayed()
    }

    @Test
    fun prependingOlderBatchWhileAnchoredAtTopDoesNotJumpToBottomEvenWhenFollowWasTrue() {
        val zone = ZoneId.systemDefault()
        val nowMillis = System.currentTimeMillis()
        val base = ZonedDateTime.now(zone).truncatedTo(ChronoUnit.MINUTES).withHour(12).withMinute(0)
        val tStart = base.toInstant().toEpochMilli()

        // Build 24 multi-line messages so index 0 (m-01) and index 23 (m-24) cannot both fit on screen.
        val initialLong = (1..24).map { index ->
            ChatMessage(
                id = "m-$index",
                text = "Loaded message $index\nExtra body line $index",
                assistant = index % 2 == 0,
                timestampEpochMillis = tStart + (index - 1) * 60_000L,
            )
        }
        val conversationFlow = MutableStateFlow(Conversation(messages = initialLong))
        mountChatPage(conversationFlow)

        // Programmatically scroll to m-1 without gesture drag (follow remains true before prepend).
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Loaded message 1\nExtra body line 1"))
        compose.waitForIdle()
        compose.onNodeWithText("Loaded message 1\nExtra body line 1").assertIsDisplayed()
        compose.onAllNodesWithText("Loaded message 24\nExtra body line 24").assertCountEquals(0)

        val oldFirstLabel = expectedLabelText(tStart, nowMillis, zone)
        compose.onAllNodesWithText(oldFirstLabel).assertCountEquals(1)

        val tPrevNeighbor = tStart - 2 * 60_000L
        val prepended = (1..17).map { index ->
            ChatMessage(
                id = "p-$index",
                text = "Prepended history $index\nExtra history line $index",
                assistant = index % 2 == 0,
                timestampEpochMillis = tPrevNeighbor - (18 - index) * 10 * 60_000L,
            )
        } + ChatMessage(
            id = "p-18",
            text = "Prepended neighbor 18",
            assistant = true,
            timestampEpochMillis = tPrevNeighbor,
        )
        conversationFlow.value = Conversation(messages = prepended + initialLong)
        compose.waitForIdle()

        // Anchor m-1 stays visible; neither bottom (m-24) nor far top (p-1) jumps into view; duplicate head label collapses.
        compose.onNodeWithText("Loaded message 1\nExtra body line 1").assertIsDisplayed()
        compose.onAllNodesWithText("Loaded message 24\nExtra body line 24").assertCountEquals(0)
        compose.onAllNodesWithText("Prepended history 1\nExtra history line 1").assertCountEquals(0)
        compose.onAllNodesWithText(oldFirstLabel).assertCountEquals(0)
    }

    @Test
    fun consecutivePrependsWithConcurrentTailAppendAndStreamingRetainOriginalAnchor() {
        val zone = ZoneId.systemDefault()
        val nowMillis = System.currentTimeMillis()
        val base = ZonedDateTime.now(zone).truncatedTo(ChronoUnit.MINUTES).withHour(12).withMinute(0)
        val tStart = base.toInstant().toEpochMilli()

        val initialLong = (1..24).map { index ->
            ChatMessage(
                id = "m-$index",
                text = "Loaded message $index\nExtra body line $index",
                assistant = index % 2 == 0,
                timestampEpochMillis = tStart + (index - 1) * 60_000L,
            )
        }
        val conversationFlow = MutableStateFlow(Conversation(messages = initialLong))
        mountChatPage(conversationFlow)

        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Loaded message 1\nExtra body line 1"))
        compose.waitForIdle()
        compose.onNodeWithText("Loaded message 1\nExtra body line 1").assertIsDisplayed()
        compose.onAllNodesWithText("Loaded message 24\nExtra body line 24").assertCountEquals(0)

        val oldFirstLabel = expectedLabelText(tStart, nowMillis, zone)
        compose.onAllNodesWithText(oldFirstLabel).assertCountEquals(1)

        // Batch 2 prepended immediately before m-1 (b-12 is 2m earlier so m-1's head label merges).
        val tBatch2End = tStart - 2 * 60_000L
        val batch2 = (1..11).map { index ->
            ChatMessage(
                id = "b-$index",
                text = "Batch two history $index\nBatch two line $index",
                assistant = index % 2 == 0,
                timestampEpochMillis = tBatch2End - (12 - index) * 10 * 60_000L,
            )
        } + ChatMessage(
            id = "b-12",
            text = "Batch two neighbor 12",
            assistant = true,
            timestampEpochMillis = tBatch2End,
        )
        conversationFlow.value = Conversation(messages = batch2 + initialLong)
        compose.waitForIdle()

        compose.onNodeWithText("Loaded message 1\nExtra body line 1").assertIsDisplayed()
        compose.onAllNodesWithText("Batch two history 1\nBatch two line 1").assertCountEquals(0)
        compose.onAllNodesWithText("Loaded message 24\nExtra body line 24").assertCountEquals(0)
        compose.onAllNodesWithText(oldFirstLabel).assertCountEquals(0)

        // Batch 1 prepended above batch 2 concurrently with a new streaming tail reply m-25.
        val tBatch1End = tBatch2End - 120 * 60_000L
        val batch1 = (1..12).map { index ->
            ChatMessage(
                id = "a-$index",
                text = "Batch one history $index\nBatch one line $index",
                assistant = index % 2 == 0,
                timestampEpochMillis = tBatch1End - (12 - index) * 10 * 60_000L,
            )
        }
        val tailReply = ChatMessage(
            id = "m-25",
            text = "Concurrent streaming reply start",
            assistant = true,
            timestampEpochMillis = tStart + 25 * 60_000L,
        )
        conversationFlow.value = Conversation(messages = batch1 + batch2 + initialLong + tailReply, generating = true)
        compose.waitForIdle()

        compose.onNodeWithText("Loaded message 1\nExtra body line 1").assertIsDisplayed()
        compose.onAllNodesWithText("Batch one history 1\nBatch one line 1").assertCountEquals(0)
        compose.onAllNodesWithText("Batch two history 1\nBatch two line 1").assertCountEquals(0)
        compose.onAllNodesWithText("Concurrent streaming reply start").assertCountEquals(0)

        // Subsequent streaming update on m-25 still keeps original anchor m-1 visible.
        val tailUpdated = tailReply.copy(text = "Concurrent streaming reply finished")
        conversationFlow.value = Conversation(messages = batch1 + batch2 + initialLong + tailUpdated, generating = false)
        compose.waitForIdle()

        compose.onNodeWithText("Loaded message 1\nExtra body line 1").assertIsDisplayed()
        compose.onAllNodesWithText("Concurrent streaming reply finished").assertCountEquals(0)
    }

    @Test
    fun userDragIntoPrependedHistoryOwnsViewportAcrossSubsequentStreamingUpdates() {
        val zone = ZoneId.systemDefault()
        val base = ZonedDateTime.now(zone).truncatedTo(ChronoUnit.MINUTES).withHour(12).withMinute(0)
        val tStart = base.toInstant().toEpochMilli()

        val initialLong = (1..24).map { index ->
            ChatMessage(
                id = "m-$index",
                text = "Loaded message $index\nExtra body line $index",
                assistant = index % 2 == 0,
                timestampEpochMillis = tStart + (index - 1) * 60_000L,
            )
        }
        val conversationFlow = MutableStateFlow(Conversation(messages = initialLong))
        mountChatPage(conversationFlow)

        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Loaded message 1\nExtra body line 1"))
        compose.waitForIdle()

        val tPrevNeighbor = tStart - 2 * 60_000L
        val prepended = (1..17).map { index ->
            ChatMessage(
                id = "p-$index",
                text = "Prepended history $index\nExtra history line $index",
                assistant = index % 2 == 0,
                timestampEpochMillis = tPrevNeighbor - (18 - index) * 10 * 60_000L,
            )
        } + ChatMessage(
            id = "p-18",
            text = "Prepended neighbor 18",
            assistant = true,
            timestampEpochMillis = tPrevNeighbor,
        )
        conversationFlow.value = Conversation(messages = prepended + initialLong)
        compose.waitForIdle()
        compose.onNodeWithText("Loaded message 1\nExtra body line 1").assertIsDisplayed()

        // User drags downward to view the newly prepended neighbor directly above m-1.
        compose.onNode(hasScrollAction()).performTouchInput {
            swipeDown(
                startY = top + height * 0.25f,
                endY = top + height * 0.60f,
                durationMillis = 500L,
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText("Prepended neighbor 18").assertIsDisplayed()

        // Subsequent streaming and tail append must not snap away from user's dragged position.
        val tailReply = ChatMessage(
            id = "m-25",
            text = "Tail reply after user drag",
            assistant = true,
            timestampEpochMillis = tStart + 25 * 60_000L,
        )
        conversationFlow.value = Conversation(messages = prepended + initialLong + tailReply, generating = true)
        compose.waitForIdle()
        conversationFlow.value = Conversation(
            messages = prepended + initialLong + tailReply.copy(text = "Tail reply completed after user drag"),
            generating = false,
        )
        compose.waitForIdle()

        compose.onNodeWithText("Prepended neighbor 18").assertIsDisplayed()
        compose.onAllNodesWithText("Tail reply completed after user drag").assertCountEquals(0)
        compose.onAllNodesWithText("Loaded message 24\nExtra body line 24").assertCountEquals(0)
    }

    private fun mountChatPage(conversationFlow: MutableStateFlow<Conversation>) {
        val persona = PersonaCard(id = "persona-a11", name = "A11 Persona")
        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override fun conversation(sessionId: String) = conversationFlow
                override val commandNames = flowOf(emptyMap<com.elymbot.android.ui.ChatCommand, String>())
                override fun scheduledTasksAvailable(sessionId: String) = flowOf(false)
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ChatPage(
                        model = model,
                        persona = persona,
                        id = "session-a11",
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
}
