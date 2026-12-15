package com.elymbot.android.session

import com.elymbot.android.ui.ModelConfiguration
import com.elymbot.core.context.ModelContextBudgetProvider
import com.elymbot.core.contract.ModelReference
import kotlinx.coroutines.CancellationException

/** Projects the compiler's budget for the selected text model without contacting the model. */
internal fun ModelConfiguration.withContextBudget(provider: ModelContextBudgetProvider): ModelConfiguration {
    val selected = text ?: return copy(contextBudget = null)
    val budget = try {
        provider.budgetFor(ModelReference(selected.serviceId, selected.modelId))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    return copy(contextBudget = budget)
}
