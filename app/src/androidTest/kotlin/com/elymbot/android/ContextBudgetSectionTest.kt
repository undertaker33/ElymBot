package com.elymbot.android

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.elymbot.android.ui.ContextBudgetSection
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.core.context.ContextBudget
import org.junit.Rule
import org.junit.Test

class ContextBudgetSectionTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun reflectsDefaultSmallAndMissingTextModel() {
        val activity = compose.activity
        val budget = mutableStateOf<ContextBudget?>(ContextBudget())
        compose.runOnIdle {
            activity.setContent {
                ElymBotTheme(dark = false) { ContextBudgetSection(budget.value) }
            }
        }

        fun checkRows(value: ContextBudget) {
            fun row(label: Int, tokens: Int) {
                val formatted = activity.getString(R.string.budget_tokens, tokens)
                compose.onNode(hasText(formatted) and hasText(activity.getString(label)))
                    .assertExists()
            }
            row(R.string.budget_input, value.inputLimitTokens)
            row(R.string.budget_window, value.contextWindowTokens)
            row(R.string.budget_reserve, value.outputReserveTokens)
            row(R.string.budget_trigger, value.compressionTriggerTokens)
            row(R.string.budget_target, value.effectiveCompactionTargetTokens)
        }

        checkRows(ContextBudget())
        val small = ContextBudget(contextWindowTokens = 32_000, outputReserveTokens = 4_000, compressionTriggerRatio = 0.8)
        compose.runOnIdle { budget.value = small }
        checkRows(small)
        compose.runOnIdle { budget.value = null }
        compose.onNodeWithText(activity.getString(R.string.budget_unavailable)).assertExists()
        compose.onNodeWithText(activity.getString(R.string.budget_trigger)).assertDoesNotExist()
    }
}
