package com.elymbot.android

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.ui.ChatToolTrace
import com.elymbot.android.ui.ChatToolTraceCard
import com.elymbot.android.ui.ChatToolTraceState
import com.elymbot.android.ui.ChatToolTraceStep
import com.elymbot.android.ui.ElymBotTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatToolTraceUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun liveUpdatesKeepExpansionAndPreviewRequiresClick() {
        val state = mutableStateOf(ChatToolTraceState.Running)
        val reads = mutableListOf<Pair<String, String>>()
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    val step = ChatToolTraceStep("s", "Lookup", state.value, "query", "result", "private-ref")
                    ChatToolTraceCard("session", "message", ChatToolTrace("", state.value, listOf(step))) { id, ref ->
                        reads.add(id to ref)
                        "preview"
                    }
                }
            }
        }
        fun label(res: Int) = compose.onNodeWithText(compose.activity.getString(res))
        label(R.string.trace_running).assertIsDisplayed()
        compose.onNodeWithText("Lookup").assertDoesNotExist()
        label(R.string.trace_title).performClick()
        compose.runOnIdle { state.value = ChatToolTraceState.Paused }
        compose.onNodeWithText("query").assertIsDisplayed()
        label(R.string.trace_title).performClick()
        label(R.string.trace_paused).assertIsDisplayed()
        compose.runOnIdle { state.value = ChatToolTraceState.Failed }
        label(R.string.trace_failed).assertIsDisplayed()
        compose.runOnIdle { state.value = ChatToolTraceState.Succeeded }
        label(R.string.trace_success).assertIsDisplayed()
        label(R.string.trace_title).performClick()
        compose.onNodeWithText("result").assertIsDisplayed()
        compose.onNodeWithText("private-ref", substring = true).assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, reads.size) }
        label(R.string.trace_read).performClick()
        compose.onNodeWithText("preview").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("session" to "private-ref"), reads) }
        label(R.string.trace_title).performClick()
        compose.onNodeWithText("preview").assertDoesNotExist()
    }
}
