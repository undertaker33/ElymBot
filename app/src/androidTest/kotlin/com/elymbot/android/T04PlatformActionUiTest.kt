package com.elymbot.android

import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.elymbot.android.ui.*
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class T04PlatformActionUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val installation = ToolInstallationIdentity("fixture-channel", "internal-instance")
    private val request = PlatformActionConfirmation(
        id = "one", sessionId = "main", installation = installation, accountId = "account-6",
        toolId = "internal-tool", toolName = "Post comment",
        target = MessageRoute(
            "fixture-channel", "topic-2", "account-6", "actor-3", installation,
            PlatformMessageScene.COMMENT, "post-4", "thread-5",
        ),
        text = "Exact outgoing text", expiresAtEpochMillis = System.currentTimeMillis() + 120_000,
    )
    private val other = request.copy(id = "other", sessionId = "other-session", text = "Private to another session")
    private val queue = MutableStateFlow(listOf(other, request))
    private val decisions = mutableListOf<Pair<String, Boolean>>()

    private fun showChat() {
        compose.activityRule.scenario.onActivity { activity ->
            val origin = (activity.application as ElymBotApplication).uiService
            val service = object : ElymBotUiService by origin {
                override val platformActionConfirmations = queue
                override fun conversation(sessionId: String) = flowOf(Conversation())
                override suspend fun confirmPlatformAction(id: String, approved: Boolean): PlatformUiActionResult {
                    decisions += id to approved
                    queue.value = queue.value.filterNot { it.id == id }
                    return PlatformUiActionResult.Completed
                }
            }
            val persona = PersonaCard(id = "persona", name = "Fixture")
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ChatPage(remember { ElymBotViewModel(service) }, persona, "main", "Chat", true,
                        listOf(persona), {}, true, {}, {}, {}, {})
                }
            }
        }
    }

    private fun button(label: Int) =
        compose.onNode(hasText(compose.activity.getString(label)) and hasClickAction())

    @Test
    fun approvalIsBoundToVisibleSessionAndExactContent() {
        showChat()
        compose.onNodeWithText(other.text).assertDoesNotExist()
        for (part in listOf("fixture-channel", "account-6", "Post comment", "topic-2", "actor-3", "post-4", "thread-5")) {
            compose.onNodeWithText(part, substring = true).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText("internal-", substring = true).assertDoesNotExist()
        compose.onNodeWithText(request.text).performScrollTo().assertIsDisplayed()
        button(R.string.outbound_confirm).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("one" to true), decisions) }
        button(R.string.outbound_confirm).assertDoesNotExist()
        compose.onNodeWithText(other.text).assertDoesNotExist()
    }

    @Test
    fun cancellationAndExpiredRequestNeverApproveTheNextAction() {
        showChat()
        button(R.string.elym_cancel).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf("one" to false), decisions)
            val expired = request.copy(id = "expired", expiresAtEpochMillis = System.currentTimeMillis() - 1)
            queue.value = listOf(expired, request.copy(id = "fresh", text = "Another message"))
        }
        compose.onNodeWithText("Another message").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(request.text).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("one" to false, "expired" to false), decisions) }
        button(R.string.elym_cancel).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf("one" to false, "expired" to false, "fresh" to false), decisions)
        }
    }
}
