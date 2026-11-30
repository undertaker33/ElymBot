package com.elymbot.android.session

import com.elymbot.android.ui.PlatformBatchAction
import com.elymbot.android.ui.PlatformBatchActionOutcome
import com.elymbot.android.ui.PlatformBatchActionResult
import com.elymbot.android.ui.PlatformBatchSkipReason
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.PlatformUiFailure
import kotlinx.coroutines.CancellationException

internal suspend fun runPlatformBatchActions(
    action: PlatformBatchAction,
    availablePluginIds: Set<String>,
    selectedPluginIds: Set<String>,
    perform: suspend (String) -> PlatformUiActionResult,
): PlatformBatchActionResult {
    val outcomes = mutableListOf<PlatformBatchActionOutcome>()
    if (selectedPluginIds.isEmpty()) {
        outcomes += PlatformBatchActionOutcome.Skipped(null, PlatformBatchSkipReason.NoSelection)
    }
    for (pluginId in availablePluginIds.sorted()) {
        if (pluginId !in selectedPluginIds) {
            outcomes += PlatformBatchActionOutcome.Skipped(pluginId, PlatformBatchSkipReason.NotSelected)
            continue
        }
        val result = try {
            perform(pluginId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PlatformUiActionResult.Rejected(PlatformUiFailure.RuntimeFailure)
        }
        outcomes += when (result) {
            PlatformUiActionResult.Completed -> PlatformBatchActionOutcome.Succeeded(pluginId)
            is PlatformUiActionResult.Rejected -> PlatformBatchActionOutcome.Failed(pluginId, result.reason)
        }
    }
    return PlatformBatchActionResult(action, outcomes)
}
