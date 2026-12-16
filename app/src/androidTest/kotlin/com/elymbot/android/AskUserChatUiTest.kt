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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AskUserChatUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private data class CapturedSend(
        val sessionId: String,
        val text: String,
        val image: Uri?,
    )

    @Test
    fun normalRunningStaysStopOnlyWhileAskUserShowsLeftStopRightSendAndBlankGuard() {
        val sessionId = "session-ask-controls"
        val askQuestion = "Which format should I use?\n1. Markdown\n2. Plain text"
        val conversationFlow = MutableStateFlow(
            Conversation(
                messages = listOf(ChatMessage(id = "u-1", text = "Summarize this", assistant = false)),
                generating = true,
                canAnswerAskUser = false,
            ),
        )
        val sends = CopyOnWriteArrayList<CapturedSend>()
        val stops = CopyOnWriteArrayList<String>()

        mountChatPage(
            sessionId = sessionId,
            conversationFlow = conversationFlow,
            onSend = { id, text, image ->
                sends += CapturedSend(id, text, image)
                conversationFlow.value = conversationFlow.value.copy(
                    messages = conversationFlow.value.messages + ChatMessage(
                        id = "u-answer-${sends.size}",
                        text = text,
                        assistant = false,
                    ),
                    generating = true,
                    canAnswerAskUser = false,
                )
            },
            onStop = { id -> stops += id },
        )

        val input = description(R.string.elym_type_message)
        val stop = description(R.string.elym_stop)
        val send = description(R.string.elym_send)
        val add = description(R.string.elym_composer_add)

        // Normal running: stop-only pending future Pause, with normal typing status.
        stop.assertIsDisplayed().assertIsEnabled()
        send.assertDoesNotExist()
        compose.onNodeWithText(label(R.string.elym_chat_typing)).assertIsDisplayed()

        // Waiting for AskUser: ordinary assistant bubble, no typing spinner, fixed left stop + right send.
        conversationFlow.value = Conversation(
            messages = listOf(
                ChatMessage(id = "u-1", text = "Summarize this", assistant = false),
                ChatMessage(id = "a-ask", text = askQuestion, assistant = true),
            ),
            generating = true,
            canAnswerAskUser = true,
        )
        compose.waitForIdle()

        val askBubble = hasText("Which format should I use?", substring = true) and
            hasText("1. Markdown", substring = true) and
            hasText("2. Plain text", substring = true)
        compose.onNode(askBubble).assertIsDisplayed()
        compose.onAllNodes(askBubble).assertCountEquals(1)
        compose.onAllNodesWithText(label(R.string.elym_chat_typing)).assertCountEquals(0)
        stop.assertIsDisplayed().assertIsEnabled()
        send.assertIsDisplayed().assertIsNotEnabled()
        assertTrue(
            "Stop action must stay to the left of Send while waiting for AskUser",
            stop.getUnclippedBoundsInRoot().right <= send.getUnclippedBoundsInRoot().left,
        )

        // Attachment picker must not be exposed while answering AskUser.
        add.performClick()
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.elym_composer_commands)).assertIsDisplayed()
        compose.onAllNodesWithText(label(R.string.elym_add_image)).assertCountEquals(0)
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()

        // Blank / whitespace input must keep Send disabled and block IME send.
        input.performTextInput("   \n  ")
        send.assertIsNotEnabled()
        input.performImeAction()
        compose.waitForIdle()
        assertTrue(sends.isEmpty())

        // Nonblank answer submits through ElymBotUiService.send(id, trimmedText, null) and clears matching draft.
        input.performTextReplacement("  Option 1  ")
        send.assertIsEnabled()
        send.performClick()
        compose.waitUntil(5_000) {
            sends.size == 1 &&
                compose.onAllNodesWithContentDescription(label(R.string.elym_send)).fetchSemanticsNodes().isEmpty()
        }
        compose.waitForIdle()

        assertEquals(listOf(CapturedSend(sessionId, "Option 1", null)), sends.toList())
        assertEditableText(input, "")
        compose.onNode(hasText("Option 1") and !hasSetTextAction()).assertIsDisplayed()
        // Returned to normal running: stop-only again.
        stop.assertIsDisplayed().assertIsEnabled()
        send.assertDoesNotExist()
        compose.onNodeWithText(label(R.string.elym_chat_typing)).assertIsDisplayed()

        // Stop still routes to service.stop(sessionId) during AskUser waiting.
        conversationFlow.value = conversationFlow.value.copy(canAnswerAskUser = true)
        compose.waitForIdle()
        stop.assertIsDisplayed().assertIsEnabled()
        stop.performClick()
        compose.waitUntil(5_000) { stops.size == 1 }
        assertEquals(listOf(sessionId), stops.toList())
    }

    @Test
    fun waitingAskUserPreservesPendingDraftImageAndClearsOnlyMatchingAnswerText() {
        val sessionId = "session-ask-image"
        val expectedImageUri = Uri.parse("android.resource://${compose.activity.packageName}/${R.drawable.elym_photo}")
        val conversationFlow = MutableStateFlow(Conversation(generating = false, canAnswerAskUser = false))
        val sends = CopyOnWriteArrayList<CapturedSend>()
        val activeGate = AtomicReference<CompletableDeferred<Unit>?>(null)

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
                onSend = { id, text, image ->
                    sends += CapturedSend(id, text, image)
                    activeGate.get()?.await()
                },
            )

            val input = description(R.string.elym_type_message)
            val send = description(R.string.elym_send)
            val add = description(R.string.elym_composer_add)

            // Pick a pending draft image while idle.
            add.performClick()
            compose.onNodeWithText(label(R.string.elym_add_image)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithContentDescription(label(R.string.elym_remove_image))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            description(R.string.elym_remove_image).assertIsDisplayed()

            // Enter AskUser waiting: image preview hides, blank text cannot send even with pending image.
            conversationFlow.value = Conversation(
                messages = listOf(ChatMessage(id = "a-ask", text = "Confirm target?", assistant = true)),
                generating = true,
                canAnswerAskUser = true,
            )
            compose.waitForIdle()

            compose.onAllNodesWithContentDescription(label(R.string.elym_remove_image)).assertCountEquals(0)
            compose.onAllNodesWithText(label(R.string.elym_attachment)).assertCountEquals(0)
            send.assertIsDisplayed().assertIsNotEnabled()
            input.performImeAction()
            compose.waitForIdle()
            assertTrue(sends.isEmpty())

            // Matching answer text clears on success, attachment is sent as null, pending image stays preserved.
            input.performTextInput("First answer")
            send.assertIsEnabled().performClick()
            compose.waitUntil(5_000) {
                sends.size == 1 &&
                    compose.onAllNodes(hasContentDescription(label(R.string.elym_send)) and isEnabled())
                        .fetchSemanticsNodes().isEmpty()
            }
            compose.waitForIdle()

            assertEquals(CapturedSend(sessionId, "First answer", null), sends[0])
            assertNull(sends[0].image)
            assertEditableText(input, "")

            // If user edits draft while AskUser send is in flight, non-matching draft is NOT cleared.
            val inFlightGate = CompletableDeferred<Unit>()
            activeGate.set(inFlightGate)
            input.performTextInput("Second answer")
            send.assertIsEnabled().performClick()
            compose.waitUntil(5_000) { sends.size == 2 }
            assertEquals(CapturedSend(sessionId, "Second answer", null), sends[1])

            input.performTextReplacement("Next turn draft")
            activeGate.set(null)
            inFlightGate.complete(Unit)
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasContentDescription(label(R.string.elym_send)) and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            assertEditableText(input, "Next turn draft")

            // Return to idle: preserved pending draft image reappears and submits normally with text.
            conversationFlow.value = conversationFlow.value.copy(generating = false, canAnswerAskUser = false)
            compose.waitForIdle()

            description(R.string.elym_remove_image).assertIsDisplayed()
            assertEditableText(input, "Next turn draft")
            send.assertIsEnabled().performClick()
            compose.waitUntil(5_000) {
                sends.size == 3 &&
                    compose.onAllNodesWithContentDescription(label(R.string.elym_remove_image))
                        .fetchSemanticsNodes().isEmpty()
            }
            compose.waitForIdle()

            assertEquals(CapturedSend(sessionId, "Next turn draft", expectedImageUri), sends[2])
            assertEditableText(input, "")
            compose.onAllNodesWithContentDescription(label(R.string.elym_remove_image)).assertCountEquals(0)
        } finally {
            instrumentation.removeMonitor(picker)
        }
    }

    @Test
    fun readOnlyConversationIgnoresCanAnswerAskUserAndKeepsComposerHidden() {
        val conversationFlow = MutableStateFlow(
            Conversation(
                messages = listOf(ChatMessage(id = "ext-1", text = "External AskUser question", assistant = true)),
                generating = true,
                readOnly = true,
                platformChannelId = "qq",
                canAnswerAskUser = true,
            ),
        )
        val sends = CopyOnWriteArrayList<CapturedSend>()
        val stops = CopyOnWriteArrayList<String>()

        mountChatPage(
            sessionId = "session-readonly",
            main = false,
            conversationFlow = conversationFlow,
            onSend = { id, text, image -> sends += CapturedSend(id, text, image) },
            onStop = { id -> stops += id },
        )

        compose.onNodeWithText(label(R.string.elym_qq_read_only)).assertIsDisplayed()
        compose.onNodeWithText("External AskUser question").assertIsDisplayed()
        compose.onAllNodesWithContentDescription(label(R.string.elym_type_message)).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(label(R.string.elym_send)).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(label(R.string.elym_stop)).assertCountEquals(0)
        assertTrue(sends.isEmpty())
        assertTrue(stops.isEmpty())
    }

    @Test
    fun realConversationCanAnswerAskUserTrueRevealsEchoAfterBrowsingHistoryAndBlocksCheckpoints() {
        val sessionId = "session-ask-scroll"
        val askQuestion = "Choose 1 or 2"
        val seeded = (0 until 18).map { index ->
            ChatMessage(
                id = "seed-$index",
                text = "History entry $index\nDetail line $index\nExtra context $index",
                assistant = index % 2 == 1,
            )
        } + ChatMessage(id = "a-ask-tail", text = askQuestion, assistant = true)
        val conversationFlow = MutableStateFlow(
            Conversation(
                messages = seeded,
                canAnswerAskUser = true,
            ),
        )
        val sends = CopyOnWriteArrayList<CapturedSend>()

        mountChatPage(
            sessionId = sessionId,
            conversationFlow = conversationFlow,
            onSend = { id, text, image ->
                sends += CapturedSend(id, text, image)
                conversationFlow.value = conversationFlow.value.copy(
                    messages = conversationFlow.value.messages + ChatMessage(
                        id = "u-echo",
                        text = text,
                        assistant = false,
                    ),
                    generating = true,
                    canAnswerAskUser = false,
                )
            },
        )

        val input = description(R.string.elym_type_message)
        val stop = description(R.string.elym_stop)
        val send = description(R.string.elym_send)

        // Default generating=false with canAnswerAskUser=true still exposes Stop + Send and disables Checkpoints.
        stop.assertIsDisplayed().assertIsEnabled()
        send.assertIsDisplayed().assertIsNotEnabled()
        description(R.string.elym_chat_menu).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.elym_checkpoints)).assertIsNotEnabled()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()

        // Scroll up to browse earlier history until the AskUser question is off-screen.
        compose.onNodeWithText(askQuestion).assertIsDisplayed()
        val timeline = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        repeat(3) { timeline.performTouchInput { swipeDown() } }
        compose.waitForIdle()
        compose.onAllNodesWithText(askQuestion).assertCountEquals(0)

        // Submit via IME Send; scroll-to-echo must bring the new user answer bubble back into view above composer.
        input.performTextInput("Option B")
        input.performImeAction()
        val echoedBubble = hasText("Option B") and !hasSetTextAction()
        compose.waitUntil(5_000) {
            sends.size == 1 && compose.onAllNodes(echoedBubble).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()

        assertEquals(listOf(CapturedSend(sessionId, "Option B", null)), sends.toList())
        val bubble = compose.onNode(echoedBubble)
        bubble.assertIsDisplayed()
        assertTrue(bubble.getUnclippedBoundsInRoot().bottom < stop.getUnclippedBoundsInRoot().top)
    }

    private fun mountChatPage(
        sessionId: String,
        conversationFlow: MutableStateFlow<Conversation>,
        main: Boolean = true,
        onSend: suspend (String, String, Uri?) -> Unit = { _, _, _ -> },
        onStop: suspend (String) -> Unit = {},
    ) {
        val persona = PersonaCard(id = "persona-ask", name = "Ask Persona")
        compose.activityRule.scenario.onActivity { activity ->
            val realService = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by realService {
                override fun conversation(sessionId: String) = conversationFlow
                override fun sessions(personaId: String) = flowOf(emptyList<ConversationSummary>())
                override val commandNames = flowOf(mapOf(ChatCommand.Help to ChatCommand.Help.defaultName))
                override fun scheduledTasksAvailable(sessionId: String) = flowOf(false)
                override suspend fun send(sessionId: String, text: String, image: Uri?) = onSend(sessionId, text, image)
                override suspend fun stop(sessionId: String) = onStop(sessionId)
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
