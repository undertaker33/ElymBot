package com.elymbot.core.agent

import com.elymbot.core.contract.AgentControlAction
import com.elymbot.core.contract.AgentControlRejection
import com.elymbot.core.contract.AgentControlRequest
import com.elymbot.core.contract.AgentControlResult
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MessageRoute
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AgentControlCoordinatorTest {
    @Test
    fun controlsAreExecutionBoundIdempotentAndRejectReentry() = runTest {
        val coordinator = AgentControlCoordinator(executionKey)
        val pause = control("pause-1", AgentControlAction.Pause)

        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.STALE_EXECUTION),
            coordinator.submit(pause.copy(executionKey = executionKey.copy(turnSequence = 11))),
        )
        assertEquals(AgentControlResult.Accepted, coordinator.submit(pause))
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.DUPLICATE),
            coordinator.submit(pause),
        )
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.REENTRANT),
            coordinator.submit(control("steer-1", AgentControlAction.Steer(message("steer")))),
        )
        assertEquals(AgentExecutionPhase.RUNNING, coordinator.currentPhase())
        assertEquals(AgentControlDirective.Pause, coordinator.nextAtSafeBoundary())
        assertEquals(AgentExecutionPhase.PAUSED, coordinator.currentPhase())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun pauseAppliesAtSafeBoundaryAndResumeContinuesTheSameExecution() = runTest {
        val coordinator = AgentControlCoordinator(executionKey)
        assertEquals(AgentControlResult.Accepted, coordinator.submit(control("pause", AgentControlAction.Pause)))

        // The owner calls this only after the active model or tool operation reaches its safe boundary.
        assertEquals(AgentControlDirective.Pause, coordinator.nextAtSafeBoundary())
        val awaitingResume = async { coordinator.nextAtSafeBoundary() }
        runCurrent()
        assertFalse(awaitingResume.isCompleted)

        assertEquals(AgentControlResult.Accepted, coordinator.submit(control("resume", AgentControlAction.Resume)))
        assertEquals(AgentControlDirective.Resume, awaitingResume.await())
        assertEquals(AgentExecutionPhase.RUNNING, coordinator.currentPhase())
    }

    @Test
    fun stopOverridesAQueuedSteerAndWinsAtTheNextSafeBoundary() = runTest {
        val coordinator = AgentControlCoordinator(executionKey)
        assertEquals(
            AgentControlResult.Accepted,
            coordinator.submit(control("steer", AgentControlAction.Steer(message("change direction")))),
        )
        assertEquals(AgentControlResult.Accepted, coordinator.submit(control("stop", AgentControlAction.Stop)))

        assertEquals(AgentControlDirective.Stop, coordinator.nextAtSafeBoundary())
        assertEquals(AgentExecutionPhase.STOPPING, coordinator.currentPhase())
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.STOPPED),
            coordinator.submit(control("late-resume", AgentControlAction.Resume)),
        )
    }

    @Test
    fun steerMessageIsAppliedByTheRunOwnerWithoutChangingExecutionKey() = runTest {
        val coordinator = AgentControlCoordinator(executionKey)
        val steeringMessage = message("Use the newer constraint.")
        assertEquals(
            AgentControlResult.Accepted,
            coordinator.submit(control("steer", AgentControlAction.Steer(steeringMessage))),
        )
        assertEquals(AgentExecutionPhase.RUNNING, coordinator.currentPhase())

        assertEquals(AgentControlDirective.Steer(steeringMessage), coordinator.nextAtSafeBoundary())
        assertEquals(AgentExecutionPhase.RUNNING, coordinator.currentPhase())
    }

    @Test
    fun answerIsRejectedUntilTheRuntimeHasAWaitingAnswerState() = runTest {
        val coordinator = AgentControlCoordinator(executionKey)

        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.INVALID_STATE),
            coordinator.submit(control("answer", AgentControlAction.Answer(message("answer")))),
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun askUserWaitBeginsOnlyAfterExactDurableDeliveryAndAcceptsAnswerAfterward() = runTest {
        val coordinator = AgentControlCoordinator(executionKey)
        coordinator.expectAskUserReplyDelivery("submission-1")

        val waitingForDelivery = async { coordinator.nextAtSafeBoundary() }
        runCurrent()
        assertFalse(waitingForDelivery.isCompleted)
        assertEquals(AgentExecutionPhase.RUNNING, coordinator.currentPhase())

        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.STALE_EXECUTION),
            coordinator.notifyAskUserReplyDelivered(
                executionKey.copy(attemptId = "other-attempt"),
                "submission-1",
            ),
        )
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.STALE_EXECUTION),
            coordinator.notifyAskUserReplyDelivered(executionKey, "another-submission"),
        )
        assertFalse(waitingForDelivery.isCompleted)

        assertEquals(
            AgentControlResult.Accepted,
            coordinator.notifyAskUserReplyDelivered(executionKey, "submission-1"),
        )
        assertEquals(AgentExecutionPhase.RUNNING, coordinator.currentPhase())
        assertEquals(AgentControlDirective.AskUserDelivered, waitingForDelivery.await())
        assertEquals(AgentExecutionPhase.WAITING_FOR_ANSWER, coordinator.currentPhase())
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.DUPLICATE),
            coordinator.notifyAskUserReplyDelivered(executionKey, "submission-1"),
        )

        val answer = message("user answer")
        assertEquals(AgentControlResult.Accepted, coordinator.submit(control("answer", AgentControlAction.Answer(answer))))
        assertEquals(AgentControlDirective.Answer(answer), coordinator.nextAtSafeBoundary())
        assertEquals(AgentExecutionPhase.RUNNING, coordinator.currentPhase())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun stopWinsOverAskUserDeliveryAndLateDeliveryCannotReopenExecution() = runTest {
        val coordinator = AgentControlCoordinator(executionKey)
        coordinator.expectAskUserReplyDelivery("submission-1")
        val waitingForDelivery = async { coordinator.nextAtSafeBoundary() }
        runCurrent()
        assertFalse(waitingForDelivery.isCompleted)

        assertEquals(AgentControlResult.Accepted, coordinator.submit(control("stop", AgentControlAction.Stop)))
        assertEquals(AgentControlDirective.Stop, waitingForDelivery.await())
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.STOPPED),
            coordinator.notifyAskUserReplyDelivered(executionKey, "submission-1"),
        )
        assertEquals(AgentExecutionPhase.STOPPING, coordinator.currentPhase())
    }

    @Test
    fun steerIsRejectedWhileAskUserDeliveryIsPendingInRunningOrPausedState() = runTest {
        val coordinator = AgentControlCoordinator(executionKey)
        coordinator.expectAskUserReplyDelivery("submission-1")

        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.REENTRANT),
            coordinator.submit(control("steer-running", AgentControlAction.Steer(message("steer while pending")))),
        )
        assertEquals(AgentControlResult.Accepted, coordinator.submit(control("pause", AgentControlAction.Pause)))
        assertEquals(AgentControlDirective.Pause, coordinator.nextAtSafeBoundary())
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.REENTRANT),
            coordinator.submit(control("steer-paused", AgentControlAction.Steer(message("steer while paused")))),
        )

        assertEquals(
            AgentControlResult.Accepted,
            coordinator.notifyAskUserReplyDelivered(executionKey, "submission-1"),
        )
        assertEquals(AgentControlResult.Accepted, coordinator.submit(control("stop", AgentControlAction.Stop)))
        assertEquals(AgentControlDirective.Stop, coordinator.nextAtSafeBoundary())
        assertEquals(AgentExecutionPhase.STOPPING, coordinator.currentPhase())
    }

    @Test
    fun stopCanBeAcceptedAfterTheBoundedControlIdLedgerIsFull() = runTest {
        val coordinator = AgentControlCoordinator(executionKey)

        repeat(64) { index ->
            assertEquals(AgentControlResult.Accepted, coordinator.submit(control("pause-$index", AgentControlAction.Pause)))
            assertEquals(AgentControlDirective.Pause, coordinator.nextAtSafeBoundary())
            assertEquals(AgentControlResult.Accepted, coordinator.submit(control("resume-$index", AgentControlAction.Resume)))
            assertEquals(AgentControlDirective.Resume, coordinator.nextAtSafeBoundary())
        }

        assertEquals(AgentControlResult.Accepted, coordinator.submit(control("stop-after-cap", AgentControlAction.Stop)))
        assertEquals(AgentControlDirective.Stop, coordinator.nextAtSafeBoundary())
    }

    @Test
    fun stopAcceptedBeforeTerminalSettlementWinsTheRunFinalizationRace() = runTest {
        val coordinator = AgentControlCoordinator(executionKey)
        assertEquals(AgentControlResult.Accepted, coordinator.submit(control("stop-terminal", AgentControlAction.Stop)))

        assertEquals(AgentExecutionPhase.INTERRUPTED, coordinator.finish(AgentExecutionPhase.COMPLETED))
        assertEquals(AgentExecutionPhase.INTERRUPTED, coordinator.currentPhase())
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.INVALID_STATE),
            coordinator.submit(control("late-stop", AgentControlAction.Stop)),
        )
    }

    @Test
    fun restoredCheckpointKeepsAppliedControlIdsAndPausePhase() = runTest {
        val coordinator = AgentControlCoordinator(executionKey)
        assertEquals(AgentControlResult.Accepted, coordinator.submit(control("pause-checkpoint", AgentControlAction.Pause)))
        assertEquals(AgentControlDirective.Pause, coordinator.nextAtSafeBoundary())

        val checkpointState = checkNotNull(coordinator.checkpointState())
        assertEquals(AgentExecutionPhase.PAUSED, checkpointState.phase)
        assertEquals(listOf("pause-checkpoint"), checkpointState.acceptedControlIds)

        val restored = AgentControlCoordinator(
            executionKey = executionKey,
            initialPhase = checkpointState.phase,
            initialAcceptedControlIds = checkpointState.acceptedControlIds,
        )
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.DUPLICATE),
            restored.submit(control("pause-checkpoint", AgentControlAction.Resume)),
        )
        assertEquals(AgentControlResult.Accepted, restored.submit(control("resume-checkpoint", AgentControlAction.Resume)))
        assertEquals(AgentControlDirective.Resume, restored.nextAtSafeBoundary())
    }

    @Test
    fun restoredAskUserDeliveryWaitRetainsTheExactPendingSubmissionId() = runTest {
        val coordinator = AgentControlCoordinator(executionKey)
        coordinator.expectAskUserReplyDelivery("submission-checkpoint")
        val state = checkNotNull(coordinator.checkpointState())
        assertEquals("submission-checkpoint", state.pendingAskUserSubmissionId)
        assertFalse(state.askUserDeliveryConfirmed)

        val restored = AgentControlCoordinator(
            executionKey = executionKey,
            initialPhase = state.phase,
            initialAcceptedControlIds = state.acceptedControlIds,
            initialPendingAskUserSubmissionId = state.pendingAskUserSubmissionId,
            initialAskUserDeliveryConfirmed = state.askUserDeliveryConfirmed,
            initialLastDeliveredAskUserSubmissionId = state.lastDeliveredAskUserSubmissionId,
        )
        assertEquals(
            AgentControlResult.Rejected(AgentControlRejection.STALE_EXECUTION),
            restored.notifyAskUserReplyDelivered(executionKey, "wrong-submission"),
        )
        assertEquals(AgentControlResult.Accepted, restored.notifyAskUserReplyDelivered(executionKey, "submission-checkpoint"))
        assertEquals(AgentControlDirective.AskUserDelivered, restored.nextAtSafeBoundary())
        assertEquals(AgentExecutionPhase.WAITING_FOR_ANSWER, restored.currentPhase())
    }

    private fun control(id: String, action: AgentControlAction) = AgentControlRequest(
        executionKey = executionKey,
        controlId = id,
        principal = MessageRoute("app", "main"),
        action = action,
    )

    private fun message(text: String) = AgentMessage(
        origin = MessageRoute("app", "main"),
        segments = listOf(AgentMessageSegment.Text(text)),
    )

    private companion object {
        val executionKey = AgentExecutionKey("session-1", "execution-1", "attempt-1", 10)
    }
}
