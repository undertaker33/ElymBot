package com.elymbot.android.session

import com.elymbot.android.ui.PlatformBatchAction
import com.elymbot.android.ui.PlatformBatchActionOutcome
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.android.ui.PlatformUiFailure
import com.elymbot.android.ui.PlatformAvailability
import com.elymbot.android.ui.PlatformConnectionState
import com.elymbot.android.ui.PlatformConnectionsState
import com.elymbot.android.runtime.background.ForegroundRuntimeRequirement
import com.elymbot.android.runtime.background.foregroundRuntimeRequirement
import com.elymbot.core.contract.PlatformRuntimeFailure
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformBatchActionsTest {
    @Test
    fun loginAndResourceFailuresLeaveOtherInstancesRunningAfterSingleStop() = runBlocking {
        val states = mutableMapOf(
            "qq" to PlatformRuntimeState(PlatformRuntimePhase.STOPPED),
            "telegram" to PlatformRuntimeState(PlatformRuntimePhase.STOPPED),
            "wechat" to PlatformRuntimeState(PlatformRuntimePhase.STOPPED),
            "other" to PlatformRuntimeState(PlatformRuntimePhase.STOPPED),
        )
        val ids = states.keys.toSet()
        val start = runPlatformBatchActions(PlatformBatchAction.Start, ids, ids) { id ->
            when (id) {
                "qq" -> {
                    states[id] = PlatformRuntimeState(
                        PlatformRuntimePhase.FAILED,
                        failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.AUTHENTICATION, false),
                    )
                    PlatformUiActionResult.Rejected(PlatformUiFailure.LoginFailed)
                }
                "wechat" -> {
                    states[id] = PlatformRuntimeState(
                        PlatformRuntimePhase.FAILED,
                        failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.STARTUP, true),
                    )
                    throw IllegalStateException("simulated memory pressure")
                }
                else -> {
                    states[id] = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED)
                    PlatformUiActionResult.Completed
                }
            }
        }
        assertTrue(start.outcomes.contains(PlatformBatchActionOutcome.Failed("qq", PlatformUiFailure.LoginFailed)))
        assertTrue(start.outcomes.contains(PlatformBatchActionOutcome.Failed("wechat", PlatformUiFailure.RuntimeFailure)))
        assertEquals(PlatformRuntimePhase.CONNECTED, states.getValue("telegram").phase)
        assertEquals(PlatformRuntimePhase.CONNECTED, states.getValue("other").phase)

        val stop = runPlatformBatchActions(PlatformBatchAction.Stop, ids, setOf("telegram")) { id ->
            states[id] = PlatformRuntimeState(PlatformRuntimePhase.STOPPED)
            PlatformUiActionResult.Completed
        }
        assertTrue(stop.outcomes.contains(PlatformBatchActionOutcome.Succeeded("telegram")))
        assertEquals(PlatformRuntimePhase.CONNECTED, states.getValue("other").phase)
        val projection = PlatformConnectionsState(
            authorized = true,
            restorationComplete = true,
            connections = states.map { (id, state) -> PlatformConnectionState(id, true, PlatformAvailability.Active, state) },
        )
        assertEquals(ForegroundRuntimeRequirement.REQUIRED, projection.foregroundRuntimeRequirement())
    }

    @Test
    fun suspendedPlatformDoesNotBlockOtherStarts() = runBlocking {
        val firstRelease = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val batch = async(start = CoroutineStart.UNDISPATCHED) {
            runPlatformBatchActions(PlatformBatchAction.Start, setOf("first", "second"), setOf("first", "second")) { id ->
                if (id == "first") firstRelease.await()
                else secondStarted.complete(Unit)
                PlatformUiActionResult.Completed
            }
        }
        assertTrue(secondStarted.isCompleted)
        firstRelease.complete(Unit)
        assertEquals(
            listOf(PlatformBatchActionOutcome.Succeeded("first"), PlatformBatchActionOutcome.Succeeded("second")),
            batch.await().outcomes,
        )
    }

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
