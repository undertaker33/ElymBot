package com.elymbot.android

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.elymbot.android.ui.*
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ManualReplySheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun clawBotNeverOffersManualReplyEvenIfTargetIsProvided() {
        val target = MessageReference(
            MessageRoute("wechat", "chat", "account", installationIdentity = ToolInstallationIdentity("wechat", "test"),
                scene = PlatformMessageScene.PRIVATE),
            "message",
        )
        compose.activityRule.scenario.onActivity { activity ->
            val original = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by original {
                override fun manualReplyTarget(sessionId: String, messageId: String) = flowOf(target)
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false) {
                    ManualReplyEntry(service, "main", "message") {}
                    ManualReplySheet(model, "main", ManualReplySelection("message", target)) {}
                }
            }
        }
        compose.onAllNodesWithText(compose.activity.getString(R.string.mr_reply)).assertCountEquals(0)
        compose.onAllNodesWithText(compose.activity.getString(R.string.mr_send)).assertCountEquals(0)
    }

    @Test
    fun switchedDestinationBlocksSendAndRejectedDraftStaysBoundToOriginalTarget() {
        val target = MessageReference(
            MessageRoute("test", "topic", "account", scene = PlatformMessageScene.COMMENT,
                contentId = "post", threadId = "thread"),
            "comment",
        )
        val live = MutableStateFlow<MessageReference?>(target)
        val calls = mutableListOf<Pair<MessageReference, String>>()
        compose.activityRule.scenario.onActivity { activity ->
            val original = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by original {
                override fun manualReplyTarget(sessionId: String, messageId: String) = live
                override suspend fun sendManualReply(
                    sessionId: String, messageId: String, expectedTarget: MessageReference, text: String,
                ): PlatformUiActionResult {
                    calls += expectedTarget to text
                    return PlatformUiActionResult.Rejected(PlatformUiFailure.InvalidBinding)
                }
            }
            val model = ElymBotViewModel(service)
            activity.setContent {
                ElymBotTheme(dark = false) {
                    var open by remember { mutableStateOf(true) }
                    if (open) ManualReplySheet(model, "session", ManualReplySelection("message", target)) { open = false }
                }
            }
        }
        val send = compose.onNodeWithText(compose.activity.getString(R.string.mr_send))
        send.assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("reply")
        compose.runOnIdle { live.value = target.copy(messageId = "another") }
        send.assertIsNotEnabled()
        compose.runOnIdle { live.value = target }
        send.assertIsEnabled().performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(target to "reply"), calls) }
        compose.onNodeWithText("reply").assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.elym_cancel)).performScrollTo().performClick()
        send.assertDoesNotExist()
    }
}
