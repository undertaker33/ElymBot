package com.elymbot.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.ui.ChatCommand
import com.elymbot.android.ui.ChatMessage
import com.elymbot.android.ui.ChatPage
import com.elymbot.android.ui.Conversation
import com.elymbot.android.ui.ConversationSummary
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.UiIssue
import com.elymbot.android.ui.UiServiceException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatTurnControlUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private data class CapturedSend(
        val sessionId: String,
        val text: String,
        val image: Uri?,
    )

    private data class CapturedSteer(
        val sessionId: String,
        val text: String,
    )

    @Test
    fun fiveStateControlMatrixAndDynamicDraftSwitchingUseRealHostCapabilities() {
        val sessionId = "session-turn-matrix"
        val conversationFlow = MutableStateFlow(Conversation())
        val sends = CopyOnWriteArrayList<CapturedSend>()
        val stops = CopyOnWriteArrayList<String>()
        val pauses = CopyOnWriteArrayList<String>()
        val resumes = CopyOnWriteArrayList<String>()
        val steers = CopyOnWriteArrayList<CapturedSteer>()

        mountChatPage(
            sessionId = sessionId,
            conversationFlow = conversationFlow,
            onSend = { id, text, image -> sends += CapturedSend(id, text, image) },
            onStop = { id ->
                stops += id
                conversationFlow.value = conversationFlow.value.copy(
                    generating = false,
                    canAnswerAskUser = false,
                    canPauseTurn = false,
                    canResumeTurn = false,
                    canSteerTurn = false,
                    compacting = false,
                    canStopCompaction = false,
                )
            },
            onPause = { id ->
                pauses += id
                conversationFlow.value = conversationFlow.value.copy(
                    generating = true,
                    canPauseTurn = false,
                    canResumeTurn = true,
                    canSteerTurn = true,
                )
            },
            onResume = { id ->
                resumes += id
                conversationFlow.value = conversationFlow.value.copy(
                    generating = true,
                    canPauseTurn = true,
                    canResumeTurn = false,
                    canSteerTurn = true,
                )
            },
            onSteer = { id, text ->
                steers += CapturedSteer(id, text)
                conversationFlow.value = conversationFlow.value.copy(
                    messages = conversationFlow.value.messages + ChatMessage(
                        id = "u-steer-${steers.size}",
                        text = text,
                        assistant = false,
                    ),
                    generating = true,
                    canPauseTurn = true,
                    canResumeTurn = false,
                    canSteerTurn = true,
                )
            },
        )

        val input = description(R.string.elym_type_message)
        val send = description(R.string.elym_send)
        val stop = description(R.string.elym_stop)
        val pause = description(R.string.elym_pause_turn)
        val resume = description(R.string.elym_resume_turn)
        val steer = description(R.string.elym_steer_send)
        val resumeSteer = description(R.string.elym_steer_resume_send)
        val cancelCompaction = description(R.string.elym_cancel_compaction)

        // 1. Idle: right Send only.
        send.assertIsDisplayed().assertIsNotEnabled()
        stop.assertDoesNotExist()
        pause.assertDoesNotExist()
        resume.assertDoesNotExist()
        steer.assertDoesNotExist()
        resumeSteer.assertDoesNotExist()
        cancelCompaction.assertDoesNotExist()

        // 2. Running: left Stop + right Pause when blank; switches to right Steer when text is typed.
        conversationFlow.value = Conversation(
            messages = listOf(ChatMessage(id = "u-1", text = "Draft a summary", assistant = false)),
            generating = true,
            canPauseTurn = true,
            canSteerTurn = true,
        )
        compose.waitForIdle()

        compose.onNodeWithText(label(R.string.elym_chat_typing)).assertIsDisplayed()
        compose.onAllNodesWithText(label(R.string.elym_chat_paused)).assertCountEquals(0)
        stop.assertIsDisplayed().assertIsEnabled()
        pause.assertIsDisplayed().assertIsEnabled()
        send.assertDoesNotExist()
        steer.assertDoesNotExist()
        assertTrue(
            "Stop must stay to the left of Pause while running",
            stop.getUnclippedBoundsInRoot().right <= pause.getUnclippedBoundsInRoot().left,
        )

        input.performTextInput("   \n ")
        compose.waitForIdle()
        pause.assertIsDisplayed().assertIsEnabled()
        steer.assertDoesNotExist()

        input.performTextReplacement("  Focus on key metrics  ")
        compose.waitForIdle()
        stop.assertIsDisplayed().assertIsEnabled()
        steer.assertIsDisplayed().assertIsEnabled()
        pause.assertDoesNotExist()
        assertTrue(
            "Stop must stay to the left of Steer while running with draft",
            stop.getUnclippedBoundsInRoot().right <= steer.getUnclippedBoundsInRoot().left,
        )

        steer.performClick()
        compose.waitUntil(5_000) {
            steers.size == 1 &&
                compose.onAllNodesWithContentDescription(label(R.string.elym_pause_turn)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals(listOf(CapturedSteer(sessionId, "Focus on key metrics")), steers.toList())
        assertTrue(sends.isEmpty())
        assertEditableText(input, "")
        compose.onNode(hasText("Focus on key metrics") and !hasSetTextAction()).assertIsDisplayed()

        // Pause from Running -> transitions to Paused.
        pause.assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(5_000) {
            pauses.size == 1 &&
                compose.onAllNodesWithContentDescription(label(R.string.elym_resume_turn)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals(listOf(sessionId), pauses.toList())

        // 3. Paused: header badge, no typing dots, Checkpoints disabled, left Stop + right Resume / Resume & Steer.
        compose.onNodeWithText(label(R.string.elym_chat_paused)).assertIsDisplayed()
        compose.onAllNodesWithText(label(R.string.elym_chat_typing)).assertCountEquals(0)
        stop.assertIsDisplayed().assertIsEnabled()
        resume.assertIsDisplayed().assertIsEnabled()
        pause.assertDoesNotExist()
        assertTrue(
            "Stop must stay to the left of Resume while paused",
            stop.getUnclippedBoundsInRoot().right <= resume.getUnclippedBoundsInRoot().left,
        )

        description(R.string.elym_chat_menu).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.elym_checkpoints)).assertIsNotEnabled()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()

        // Blank text keeps Resume and blocks IME send.
        input.performTextInput("   ")
        resume.assertIsDisplayed().assertIsEnabled()
        resumeSteer.assertDoesNotExist()
        input.performImeAction()
        compose.waitForIdle()
        assertEquals(1, steers.size)
        assertTrue(resumes.isEmpty())

        // Tap Resume with blank text -> calls resumeTurn and preserves blank text.
        input.performTextReplacement("")
        resume.performClick()
        compose.waitUntil(5_000) {
            resumes.size == 1 &&
                compose.onAllNodesWithContentDescription(label(R.string.elym_pause_turn)).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf(sessionId), resumes.toList())

        // Pause again and steer from Paused -> calls steerTurn directly (resume + same-turn steer).
        pause.performClick()
        compose.waitUntil(5_000) {
            pauses.size == 2 &&
                compose.onAllNodesWithContentDescription(label(R.string.elym_resume_turn)).fetchSemanticsNodes().isNotEmpty()
        }
        input.performTextInput("  Use concise checklist  ")
        compose.waitForIdle()
        stop.assertIsDisplayed().assertIsEnabled()
        resumeSteer.assertIsDisplayed().assertIsEnabled()
        resume.assertDoesNotExist()
        assertTrue(
            "Stop must stay to the left of Resume and Steer while paused with draft",
            stop.getUnclippedBoundsInRoot().right <= resumeSteer.getUnclippedBoundsInRoot().left,
        )

        resumeSteer.performClick()
        compose.waitUntil(5_000) {
            steers.size == 2 &&
                compose.onAllNodesWithContentDescription(label(R.string.elym_pause_turn)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals(CapturedSteer(sessionId, "Use concise checklist"), steers[1])
        assertEquals(1, resumes.size)
        assertTrue(sends.isEmpty())
        assertEditableText(input, "")
        compose.onNode(hasText("Use concise checklist") and !hasSetTextAction()).assertIsDisplayed()

        // Stop from Running preserves any typed draft and returns directly to Idle.
        input.performTextInput("Keep after stop")
        stop.performClick()
        compose.waitUntil(5_000) {
            stops.size == 1 &&
                compose.onAllNodesWithContentDescription(label(R.string.elym_send)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEditableText(input, "Keep after stop")
        send.assertIsDisplayed().assertIsEnabled()
        stop.assertDoesNotExist()
        pause.assertDoesNotExist()
        resume.assertDoesNotExist()
        compose.onAllNodesWithText(label(R.string.elym_chat_typing)).assertCountEquals(0)
        compose.onAllNodesWithText(label(R.string.elym_chat_paused)).assertCountEquals(0)

        // 4. Waiting for AskUser: independent question + options bubbles, left Stop + right Send.
        conversationFlow.value = Conversation(
            messages = listOf(
                ChatMessage(id = "a-ask-q", text = "Select **output** format", assistant = true),
                ChatMessage(id = "a-ask-o", text = "1. Table\n2. Bullets", assistant = true),
            ),
            generating = true,
            canAnswerAskUser = true,
        )
        compose.waitForIdle()
        compose.onNodeWithText("Select **output** format").assertIsDisplayed()
        compose.onNodeWithText("1. Table\n2. Bullets").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.elym_chat_waiting_answer)).assertIsDisplayed()
        compose.onAllNodesWithText(label(R.string.elym_chat_typing)).assertCountEquals(0)
        stop.assertIsDisplayed().assertIsEnabled()
        send.assertIsDisplayed().assertIsEnabled()
        assertTrue(
            "Stop must stay to the left of Send while waiting for AskUser",
            stop.getUnclippedBoundsInRoot().right <= send.getUnclippedBoundsInRoot().left,
        )

        // 5. Compacting: ONLY right Cancel button, even with non-empty draft; IME send blocked; Cancel routes to stop().
        conversationFlow.value = conversationFlow.value.copy(
            generating = false,
            canAnswerAskUser = false,
            compacting = true,
            canStopCompaction = true,
        )
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.elym_chat_compacting)).assertIsDisplayed()
        compose.onAllNodesWithText(label(R.string.elym_chat_typing)).assertCountEquals(0)
        cancelCompaction.assertIsDisplayed().assertIsEnabled()
        stop.assertDoesNotExist()
        send.assertDoesNotExist()
        pause.assertDoesNotExist()
        resume.assertDoesNotExist()
        steer.assertDoesNotExist()
        resumeSteer.assertDoesNotExist()

        description(R.string.elym_chat_menu).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.elym_checkpoints)).assertIsNotEnabled()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()

        input.performClick()
        input.performImeAction()
        compose.waitForIdle()
        assertTrue(sends.isEmpty())
        assertEquals(2, steers.size)

        cancelCompaction.performClick()
        compose.waitUntil(5_000) {
            stops.size == 2 &&
                compose.onAllNodesWithContentDescription(label(R.string.elym_send)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals(listOf(sessionId, sessionId), stops.toList())
        cancelCompaction.assertDoesNotExist()
        send.assertIsDisplayed().assertIsEnabled()
        assertEditableText(input, "Keep after stop")
        compose.onAllNodesWithText(label(R.string.elym_chat_compacting)).assertCountEquals(0)

        description(R.string.elym_chat_menu).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.elym_checkpoints)).assertIsEnabled()
    }

    @Test
    fun steerFailurePreservesDraftAndPendingImageAndInFlightEditIsNotClobbered() {
        val sessionId = "session-steer-draft"
        val expectedImageUri = Uri.parse("android.resource://${compose.activity.packageName}/${R.drawable.elym_photo}")
        val conversationFlow = MutableStateFlow(Conversation())
        val sends = CopyOnWriteArrayList<CapturedSend>()
        val steers = CopyOnWriteArrayList<CapturedSteer>()
        val failNextSteer = AtomicBoolean(true)
        val steerGate = AtomicReference<CompletableDeferred<Unit>?>(null)

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val picker = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action !in setOf(
                        MediaStore.ACTION_PICK_IMAGES,
                        "androidx.activity.result.contract.action.PICK_IMAGES",
                        "com.google.android.gms.provider.action.PICK_IMAGES",
                        Intent.ACTION_OPEN_DOCUMENT,
                    )
                ) return null
                return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(expectedImageUri))
            }
        }
        instrumentation.addMonitor(picker)
        try {
            mountChatPage(
                sessionId = sessionId,
                conversationFlow = conversationFlow,
                onSend = { id, text, image -> sends += CapturedSend(id, text, image) },
                onSteer = { id, text ->
                    steers += CapturedSteer(id, text)
                    if (failNextSteer.compareAndSet(true, false)) {
                        throw UiServiceException(UiIssue.Busy)
                    }
                    steerGate.get()?.await()
                },
            )

            val input = description(R.string.elym_type_message)
            val add = description(R.string.elym_composer_add)
            val send = description(R.string.elym_send)
            val steer = description(R.string.elym_steer_send)

            // Select an image while Idle.
            add.performClick()
            compose.onNodeWithText(label(R.string.elym_add_image)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithContentDescription(label(R.string.elym_remove_image))
                    .fetchSemanticsNodes().isNotEmpty()
            }

            // Enter Running: image hides, '+' menu hides Add image, blank text cannot steer.
            conversationFlow.value = Conversation(
                generating = true,
                canPauseTurn = true,
                canSteerTurn = true,
            )
            compose.waitForIdle()
            compose.onAllNodesWithContentDescription(label(R.string.elym_remove_image)).assertCountEquals(0)
            add.performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_composer_commands)).assertIsDisplayed()
            compose.onAllNodesWithText(label(R.string.elym_add_image)).assertCountEquals(0)
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitForIdle()

            // Failed steer preserves draft and does not auto-retry.
            input.performTextInput("Steer rejected")
            steer.assertIsDisplayed().assertIsEnabled().performClick()
            compose.waitUntil(5_000) {
                steers.size == 1 &&
                    compose.onAllNodes(hasContentDescription(label(R.string.elym_steer_send)) and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            assertEquals(listOf(CapturedSteer(sessionId, "Steer rejected")), steers.toList())
            assertEditableText(input, "Steer rejected")

            // Enter Paused, submit via IME Send, edit draft while steer is in flight -> edited draft survives.
            conversationFlow.value = Conversation(
                generating = true,
                canResumeTurn = true,
                canSteerTurn = true,
            )
            compose.waitForIdle()
            val gate = CompletableDeferred<Unit>()
            steerGate.set(gate)
            input.performClick()
            input.performImeAction()
            compose.waitUntil(5_000) { steers.size == 2 }
            assertEquals(CapturedSteer(sessionId, "Steer rejected"), steers[1])

            input.performTextReplacement("Follow-up for idle")
            steerGate.set(null)
            gate.complete(Unit)
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasContentDescription(label(R.string.elym_steer_resume_send)) and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            assertEditableText(input, "Follow-up for idle")

            // Return to Idle: preserved image reappears and sends together with the surviving draft.
            conversationFlow.value = Conversation()
            compose.waitForIdle()
            description(R.string.elym_remove_image).assertIsDisplayed()
            send.assertIsDisplayed().assertIsEnabled().performClick()
            compose.waitUntil(5_000) { sends.size == 1 }
            assertEquals(listOf(CapturedSend(sessionId, "Follow-up for idle", expectedImageUri)), sends.toList())
        } finally {
            instrumentation.removeMonitor(picker)
        }
    }

    @Test
    fun permissionReadOnlyStatusRoutingAndStopPriorityBoundariesAreEnforced() {
        val sessionId = "session-boundaries"
        val conversationFlow = MutableStateFlow(
            Conversation(
                generating = true,
                canPauseTurn = false,
                canResumeTurn = false,
                canSteerTurn = false,
            ),
        )
        val sends = CopyOnWriteArrayList<CapturedSend>()
        val stops = CopyOnWriteArrayList<String>()
        val steers = CopyOnWriteArrayList<CapturedSteer>()
        val pauseGate = CompletableDeferred<Unit>()
        val pauseEntered = AtomicBoolean(false)

        mountChatPage(
            sessionId = sessionId,
            conversationFlow = conversationFlow,
            commands = mapOf(
                ChatCommand.Help to ChatCommand.Help.defaultName,
                ChatCommand.Status to ChatCommand.Status.defaultName,
            ),
            onSend = { id, text, image -> sends += CapturedSend(id, text, image) },
            onStop = { id ->
                stops += id
                conversationFlow.value = Conversation()
            },
            onPause = {
                pauseEntered.set(true)
                pauseGate.await()
            },
            onSteer = { id, text -> steers += CapturedSteer(id, text) },
        )

        val input = description(R.string.elym_type_message)
        val stop = description(R.string.elym_stop)
        val pause = description(R.string.elym_pause_turn)
        val steer = description(R.string.elym_steer_send)
        val send = description(R.string.elym_send)

        // 1. Non-App running turn (capabilities false): Stop only, no fake Pause/Steer even with text.
        stop.assertIsDisplayed().assertIsEnabled()
        pause.assertDoesNotExist()
        steer.assertDoesNotExist()
        send.assertDoesNotExist()

        input.performTextInput("Cannot steer foreign turn")
        compose.waitForIdle()
        steer.assertDoesNotExist()
        send.assertDoesNotExist()
        input.performImeAction()
        compose.waitForIdle()
        assertTrue(sends.isEmpty())
        assertTrue(steers.isEmpty())

        // 2. Exact /status while Paused routes to read-only service.send() instead of steerTurn().
        conversationFlow.value = Conversation(
            generating = true,
            canResumeTurn = true,
            canSteerTurn = true,
        )
        compose.waitForIdle()
        input.performTextReplacement("/status")
        compose.waitForIdle()
        send.assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(5_000) { sends.size == 1 }
        assertEquals(listOf(CapturedSend(sessionId, "/status", null)), sends.toList())
        assertTrue(steers.isEmpty())
        assertEditableText(input, "")

        // 3. Stop remains enabled and callable while pauseTurn() is suspended in flight.
        conversationFlow.value = Conversation(
            generating = true,
            canPauseTurn = true,
            canSteerTurn = true,
        )
        compose.waitForIdle()
        pause.assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(5_000) { pauseEntered.get() }
        stop.assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(5_000) { stops.size == 1 }
        assertEquals(listOf(sessionId), stops.toList())
        pauseGate.complete(Unit)

        // 4. Read-only conversation hides composer and ignores all turn/compaction control flags.
        conversationFlow.value = Conversation(
            messages = listOf(ChatMessage(id = "ext-1", text = "External message", assistant = true)),
            generating = true,
            readOnly = true,
            platformChannelId = "qq",
            canAnswerAskUser = true,
            canPauseTurn = true,
            canResumeTurn = true,
            canSteerTurn = true,
            compacting = true,
            canStopCompaction = true,
        )
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.elym_qq_read_only)).assertIsDisplayed()
        compose.onAllNodesWithContentDescription(label(R.string.elym_type_message)).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(label(R.string.elym_stop)).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(label(R.string.elym_pause_turn)).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(label(R.string.elym_resume_turn)).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(label(R.string.elym_steer_send)).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(label(R.string.elym_steer_resume_send)).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(label(R.string.elym_cancel_compaction)).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(label(R.string.elym_send)).assertCountEquals(0)
    }

    @Test
    fun pausedSteerViaImeRevealsEchoAfterBrowsingHistory() {
        val sessionId = "session-paused-scroll"
        val seeded = (0 until 18).map { index ->
            ChatMessage(
                id = "seed-$index",
                text = "History entry $index\nDetail line $index\nExtra context $index",
                assistant = index % 2 == 1,
            )
        } + ChatMessage(id = "a-tail", text = "Paused **assistant** draft", assistant = true)
        val conversationFlow = MutableStateFlow(
            Conversation(
                messages = seeded,
                generating = true,
                canResumeTurn = true,
                canSteerTurn = true,
            ),
        )
        val steers = CopyOnWriteArrayList<CapturedSteer>()

        mountChatPage(
            sessionId = sessionId,
            conversationFlow = conversationFlow,
            onSteer = { id, text ->
                steers += CapturedSteer(id, text)
                conversationFlow.value = conversationFlow.value.copy(
                    messages = conversationFlow.value.messages + ChatMessage(
                        id = "u-steer-echo",
                        text = text,
                        assistant = false,
                    ),
                    generating = true,
                    canPauseTurn = true,
                    canResumeTurn = false,
                    canSteerTurn = true,
                )
            },
        )

        val input = description(R.string.elym_type_message)
        val stop = description(R.string.elym_stop)

        compose.onNodeWithText("Paused **assistant** draft").assertIsDisplayed()
        val timeline = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        repeat(3) { timeline.performTouchInput { swipeDown() } }
        compose.waitForIdle()
        compose.onAllNodesWithText("Paused **assistant** draft").assertCountEquals(0)

        input.performTextInput("Switch to step two")
        input.performImeAction()
        val echoedBubble = hasText("Switch to step two") and !hasSetTextAction()
        compose.waitUntil(5_000) {
            steers.size == 1 && compose.onAllNodes(echoedBubble).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()

        assertEquals(listOf(CapturedSteer(sessionId, "Switch to step two")), steers.toList())
        val bubble = compose.onNode(echoedBubble)
        bubble.assertIsDisplayed()
        assertTrue(bubble.getUnclippedBoundsInRoot().bottom < stop.getUnclippedBoundsInRoot().top)
    }

    private fun mountChatPage(
        sessionId: String,
        conversationFlow: MutableStateFlow<Conversation>,
        main: Boolean = true,
        commands: Map<ChatCommand, String> = mapOf(ChatCommand.Help to ChatCommand.Help.defaultName),
        onSend: suspend (String, String, Uri?) -> Unit = { _, _, _ -> },
        onStop: suspend (String) -> Unit = {},
        onPause: suspend (String) -> Unit = {},
        onResume: suspend (String) -> Unit = {},
        onSteer: suspend (String, String) -> Unit = { _, _ -> },
    ) {
        val persona = PersonaCard(id = "persona-turn-ctrl", name = "Control Persona")
        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override fun conversation(sessionId: String) = conversationFlow
                override fun sessions(personaId: String) = flowOf(emptyList<ConversationSummary>())
                override val commandNames = flowOf(commands)
                override fun scheduledTasksAvailable(sessionId: String) = flowOf(false)
                override suspend fun send(sessionId: String, text: String, image: Uri?) = onSend(sessionId, text, image)
                override suspend fun stop(sessionId: String) = onStop(sessionId)
                override suspend fun pauseTurn(sessionId: String) = onPause(sessionId)
                override suspend fun resumeTurn(sessionId: String) = onResume(sessionId)
                override suspend fun steerTurn(sessionId: String, text: String) = onSteer(sessionId, text)
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ChatPage(
                        model = model,
                        persona = persona,
                        id = sessionId,
                        title = persona.name,
                        main = main,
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
        compose.waitForIdle()
    }

    private fun assertEditableText(node: androidx.compose.ui.test.SemanticsNodeInteraction, expected: String) {
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(expected)))
    }

    private fun label(resource: Int): String = compose.activity.getString(resource)

    private fun description(resource: Int) = compose.onNodeWithContentDescription(label(resource))
}
