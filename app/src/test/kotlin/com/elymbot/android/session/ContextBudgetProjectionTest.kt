package com.elymbot.android.session

import com.elymbot.android.ui.ModelChoice
import com.elymbot.android.ui.ModelConfiguration
import com.elymbot.core.context.ContextBudget
import com.elymbot.core.context.DefaultModelContextBudgetProvider
import com.elymbot.core.context.ModelContextBudgetProvider
import com.elymbot.core.contract.ModelReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContextBudgetProjectionTest {
    @Test
    fun selectedTextModelUsesTheProvidedBudget() {
        val small = ContextBudget(contextWindowTokens = 32_000, outputReserveTokens = 6_000)
        val provider = ModelContextBudgetProvider { model ->
            assertEquals(ModelReference("service", "text-model"), model)
            small
        }
        val configuration = ModelConfiguration(text = ModelChoice("service", "text-model"))
        val budget = configuration.withContextBudget(provider).contextBudget

        assertEquals(small, budget)
        assertEquals(26_000, budget?.inputLimitTokens)
        assertEquals(26_000, budget?.compressionTriggerTokens)
        assertEquals(12_000, budget?.effectiveCompactionTargetTokens)
    }

    @Test
    fun unknownModelWindowUsesTheCompilerDefault() {
        val configuration = ModelConfiguration(text = ModelChoice("service", "unknown"))
        val budget = configuration.withContextBudget(DefaultModelContextBudgetProvider()).contextBudget

        assertEquals(ContextBudget(), budget)
        assertEquals(208_000, budget?.compressionTriggerTokens)
        assertEquals(96_000, budget?.effectiveCompactionTargetTokens)
    }

    @Test
    fun noSelectedTextModelHasNoBudget() {
        val provider = ModelContextBudgetProvider { error("No model should be resolved") }
        assertNull(ModelConfiguration().withContextBudget(provider).contextBudget)
    }

    @Test
    fun unavailableBudgetDoesNotBreakConfiguration() {
        val configuration = ModelConfiguration(text = ModelChoice("service", "model"))
        val provider = ModelContextBudgetProvider { throw IllegalStateException("Unavailable") }
        assertNull(configuration.withContextBudget(provider).contextBudget)
    }
}
