package com.elymbot.android.session

import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.MainActivity
import com.elymbot.android.R
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.MaterialSpacePage
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Exercises the formal material page with a disposable, paginated session and two original messages. */
@SdkSuppress(minSdkVersion = 29)
class MaterialSpaceSeededPageTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun twoAttachmentsReturnToTheirOwnOriginalMessages() {
        val fixture = MaterialSessionHarness(compose.activity.applicationContext)
        val opened = CopyOnWriteArrayList<Triple<String, String?, String?>>()
        try {
            val session = runBlocking { fixture.initialize(); fixture.selectTree(); MaterialConversationSeed.create(fixture) }
            compose.activityRule.scenario.onActivity { activity ->
                val model = ElymBotViewModel(fixture.service)
                activity.setContent {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        MaterialSpacePage(model, current = true, back = {}, onOpenSessionMessage = { id, message, record ->
                            val accepted = message != null && fixture.service.setViewedConversationAtMessage(id, message)
                            if (accepted) opened += Triple(id, message, record)
                            accepted
                        })
                    }
                }
            }
            val activity = compose.activity
            compose.onNodeWithTag("ms_page_root").assertExists()
            compose.onNodeWithText(activity.getString(R.string.ms_tab_type)).performClick()
            compose.onNodeWithTag("ms_type_document").assertExists()
            compose.onNodeWithText(activity.getString(R.string.ms_tab_session)).performClick()
            compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("ms_session_$session")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("ms_session_$session").performClick()

            val pairs = listOf(MaterialConversationSeed.FIRST_ATTACHMENT to MaterialConversationSeed.FIRST_MESSAGE,
                MaterialConversationSeed.SECOND_ATTACHMENT to MaterialConversationSeed.SECOND_MESSAGE)
            for ((attachment, message) in pairs) {
                val tag = "ms_attachment_$attachment"
                compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("ms_session_detail_list")).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("ms_session_detail_list").performScrollToNode(hasTestTag(tag))
                compose.onNodeWithTag(tag).performClick()
                compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("ms_view_original_message_row")).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("ms_view_original_message_row").performScrollTo().performClick()
                compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("ms_chat_anchor_focused")).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("ms_chat_anchor_focused").assertExists()
                compose.onNodeWithTag("ms_chat_attachment_focused_$attachment").assertExists()
                compose.onNodeWithText(activity.getString(R.string.ms_tab_jsonl)).performClick()
                compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("ms_jsonl_preview")).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("ms_jsonl_preview").assertExists()
                compose.onNodeWithText(activity.getString(R.string.ms_tab_conversation)).performClick()
                compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("ms_jump_to_chat_action")).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("ms_jump_to_chat_action").assertIsDisplayed().performClick()
                compose.waitUntil(15_000) { opened.any { it.second == message } }
                val window = runBlocking {
                    withTimeout(10_000) { fixture.service.conversation(session).first { c -> c.messages.any { it.id == message } } }
                }
                assertTrue(window.messages.any { it.id == message })
                repeat(2) { back() }
            }
            assertEquals(pairs.map { it.second }, opened.map { it.second })
            assertTrue(opened.all { it.first == session })
        } finally {
            compose.activityRule.scenario.onActivity { it.setContent {} }
            runBlocking { fixture.close() }
        }
    }

    private fun back() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }
}
