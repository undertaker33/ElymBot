package com.elymbot.android.session

import com.elymbot.android.ui.PlatformBatchAction
import com.elymbot.android.ui.PlatformBatchActionOutcome
import com.elymbot.android.ui.PlatformBatchActionResult
import com.elymbot.android.ui.PlatformBatchSkipReason
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.PlatformUiFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal suspend fun runPlatformBatchActions(
    action: PlatformBatchAction,
    availablePluginIds: Set<String>,
    selectedPluginIds: Set<String>,
    perform: suspend (String) -> PlatformUiActionResult,
): PlatformBatchActionResult = coroutineScope {
    val outcomes = mutableListOf<PlatformBatchActionOutcome>()
    if (selectedPluginIds.isEmpty()) {
        outcomes += PlatformBatchActionOutcome.Skipped(null, PlatformBatchSkipReason.NoSelection)
    }
    val tasks = availablePluginIds.sorted().map { pluginId ->
        async(start = CoroutineStart.UNDISPATCHED) {
            if (pluginId !in selectedPluginIds) {
                return@async PlatformBatchActionOutcome.Skipped(pluginId, PlatformBatchSkipReason.NotSelected)
            }
            val result = try {
                perform(pluginId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                PlatformUiActionResult.Rejected(PlatformUiFailure.RuntimeFailure)
            }
            when (result) {
                PlatformUiActionResult.Completed -> PlatformBatchActionOutcome.Succeeded(pluginId)
                is PlatformUiActionResult.Rejected -> PlatformBatchActionOutcome.Failed(pluginId, result.reason)
            }
        }
    }
    outcomes += tasks.awaitAll()
    PlatformBatchActionResult(action, outcomes)
}
