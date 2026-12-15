package com.elymbot.android

import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.ui.ChatStatusCard
import com.elymbot.android.ui.ChatStatusReceipt
import com.elymbot.android.ui.ElymBotTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatStatusReceiptUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val receipt = ChatStatusReceipt(
        text = "Original receipt\nModel A",
        phase = "Paused",
        model = "Model A",
        persona = "Persona B",
        contextUsage = "120 / 300",
        compression = "Below threshold",
        summaries = "1–3",
        checkpoint = "Checkpoint 2",
        estimatedInputTokens = 120,
        effectiveInputWindowTokens = 300,
    )
    private val meter = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    @Test
    fun cardAndSelectableTextUseTheSameReceipt() {
        mount(receipt)
        compose.onNodeWithText(receipt.phase).assertIsDisplayed()
        compose.onNodeWithText(receipt.contextUsage).assertIsDisplayed()
        compose.onAllNodes(meter).assertCountEquals(1)
        compose.onNodeWithText(compose.activity.getString(R.string.elym_chat_status_plain)).performClick()
        compose.onNodeWithText(receipt.text).assertIsDisplayed()
        compose.onAllNodes(meter).assertCountEquals(0)
        compose.onNodeWithText(compose.activity.getString(R.string.elym_chat_status_card)).performClick()
        compose.onNodeWithText(receipt.model).assertIsDisplayed()
        compose.onAllNodes(meter).assertCountEquals(1)
    }

    @Test
    fun missingBudgetShowsReasonWithoutMeter() {
        val unavailable = receipt.copy(
            contextUsage = "Budget unavailable",
            estimatedInputTokens = null,
            effectiveInputWindowTokens = null,
        )
        mount(unavailable)
        compose.onNodeWithText(unavailable.contextUsage).assertIsDisplayed()
        compose.onAllNodes(meter).assertCountEquals(0)
    }

    private fun mount(snapshot: ChatStatusReceipt) {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ElymBotTheme(dark = false, reducedMotion = true) {
                    ChatStatusCard("status-1", snapshot)
                }
            }
        }
    }
}
