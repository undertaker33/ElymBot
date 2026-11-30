package com.elymbot.android.session

import com.elymbot.android.ui.PlatformBatchAction
import com.elymbot.android.ui.PlatformBatchActionOutcome
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.PlatformUiFailure
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformBatchActionsTest {
    @Test
    fun ordinaryFailureDoesNotPreventLaterPlatformsFromRunning() = runBlocking {
        val invoked = mutableListOf<String>()

        val result = runPlatformBatchActions(
            action = PlatformBatchAction.Stop,
            availablePluginIds = setOf("first", "second"),
            selectedPluginIds = setOf("first", "second"),
        ) { pluginId ->
            invoked += pluginId
            if (pluginId == "first") error("stop failed")
            PlatformUiActionResult.Completed
        }

        assertEquals(listOf("first", "second"), invoked)
        assertEquals(
            listOf(
                PlatformBatchActionOutcome.Failed("first", PlatformUiFailure.RuntimeFailure),
                PlatformBatchActionOutcome.Succeeded("second"),
            ),
            result.outcomes,
        )
    }

    @Test
    fun cancellationStopsTheBatchAndPropagates() {
        val failure = runCatching {
            runBlocking {
                runPlatformBatchActions(
                    action = PlatformBatchAction.Stop,
                    availablePluginIds = setOf("first", "second"),
                    selectedPluginIds = setOf("first", "second"),
                ) { throw CancellationException("cancel batch") }
            }
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
    }
}
