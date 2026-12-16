package com.elymbot.core.agent

import com.elymbot.core.contract.AgentControlAction
import com.elymbot.core.contract.AgentControlRejection
import com.elymbot.core.contract.AgentControlRequest
import com.elymbot.core.contract.AgentControlResult
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AgentExecutionPhase
import com.elymbot.core.contract.AgentMessage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Single-writer control mailbox polled by the active run only at safe boundaries. */
internal class AgentControlCoordinator(
    private val executionKey: AgentExecutionKey,
    initialPhase: AgentExecutionPhase = AgentExecutionPhase.RUNNING,
    initialAcceptedControlIds: List<String> = emptyList(),
    initialPendingAskUserSubmissionId: String? = null,
    initialAskUserDeliveryConfirmed: Boolean = false,
    initialLastDeliveredAskUserSubmissionId: String? = null,
) {
    private val lock = Mutex()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val acceptedControlIds = linkedSetOf<String>().apply { addAll(initialAcceptedControlIds) }
    private var phase = initialPhase
    private var pending: AgentControlRequest? = null
    private var stopRequested = false
    private var askUserReplyPending: Boolean = initialPendingAskUserSubmissionId != null
    private var expectedAskUserReplyMessageId: String? = initialPendingAskUserSubmissionId
    private var lastAskUserReplyMessageId: String? = initialLastDeliveredAskUserSubmissionId
    private var askUserReplyDelivered: Boolean = initialAskUserDeliveryConfirmed

    init {
        require(initialAcceptedControlIds.size <= MAX_CONTROL_IDS_PER_EXECUTION)
        require(initialAcceptedControlIds.all(String::isNotBlank))
        require(initialAcceptedControlIds.toSet().size == initialAcceptedControlIds.size)
        require(initialPendingAskUserSubmissionId == null || initialPendingAskUserSubmissionId.isNotBlank())
        require(initialLastDeliveredAskUserSubmissionId == null || initialLastDeliveredAskUserSubmissionId.isNotBlank())
        require(initialPhase == AgentExecutionPhase.RUNNING || initialPhase == AgentExecutionPhase.PAUSED ||
            initialPhase == AgentExecutionPhase.WAITING_FOR_ANSWER)
        if (initialPhase == AgentExecutionPhase.WAITING_FOR_ANSWER) {
            require(initialPendingAskUserSubmissionId == null)
            require(initialLastDeliveredAskUserSubmissionId != null)
        }
    }

    /** The caller must authenticate the principal before submitting this host-authorized DTO. */
    suspend fun submit(request: AgentControlRequest): AgentControlResult = lock.withLock {
        if (request.executionKey != executionKey) {
            return@withLock AgentControlResult.Rejected(AgentControlRejection.STALE_EXECUTION)
        }
        if (request.controlId in acceptedControlIds) {
            return@withLock AgentControlResult.Rejected(AgentControlRejection.DUPLICATE)
        }
        if (isTerminal(phase)) {
            return@withLock AgentControlResult.Rejected(AgentControlRejection.INVALID_STATE)
        }
        if (stopRequested || phase == AgentExecutionPhase.STOPPING) {
            return@withLock AgentControlResult.Rejected(AgentControlRejection.STOPPED)
        }
        if (request.action == AgentControlAction.Stop) {
            // Stop must remain available even if the bounded idempotency ledger is full.
            remember(request.controlId, allowBeyondLimit = true)
            stopRequested = true
            signal.trySend(Unit)
            return@withLock AgentControlResult.Accepted
        }
        if (askUserReplyPending && request.action is AgentControlAction.Steer) {
            return@withLock AgentControlResult.Rejected(AgentControlRejection.REENTRANT)
        }
        if (pending != null) {
            return@withLock AgentControlResult.Rejected(AgentControlRejection.REENTRANT)
        }
        if (!isValidInPhase(request.action, phase)) {
            return@withLock AgentControlResult.Rejected(AgentControlRejection.INVALID_STATE)
        }
        if (!remember(request.controlId)) {
            return@withLock AgentControlResult.Rejected(AgentControlRejection.REENTRANT)
        }
        pending = request
        signal.trySend(Unit)
        AgentControlResult.Accepted
    }

    /** Registers the one durable reply submission that opens this turn's AskUser wait. */
    suspend fun expectAskUserReplyDelivery(submissionMessageId: String) {
        require(submissionMessageId.isNotBlank())
        lock.withLock {
            check(phase == AgentExecutionPhase.RUNNING)
            check(expectedAskUserReplyMessageId == null)
            askUserReplyPending = true
            expectedAskUserReplyMessageId = submissionMessageId
            askUserReplyDelivered = false
        }
    }

    /** Accepts only the matching durable delivery fact for this active execution. */
    suspend fun notifyAskUserReplyDelivered(
        reportedExecutionKey: AgentExecutionKey,
        submissionMessageId: String,
    ): AgentControlResult = lock.withLock {
        if (reportedExecutionKey != executionKey) {
            return@withLock AgentControlResult.Rejected(AgentControlRejection.STALE_EXECUTION)
        }
        if (submissionMessageId.isBlank()) {
            return@withLock AgentControlResult.Rejected(AgentControlRejection.INVALID_STATE)
        }
        if (submissionMessageId == lastAskUserReplyMessageId ||
            (submissionMessageId == expectedAskUserReplyMessageId && askUserReplyDelivered)
        ) {
            return@withLock AgentControlResult.Rejected(AgentControlRejection.DUPLICATE)
        }
        if (isTerminal(phase) || phase == AgentExecutionPhase.STOPPING || stopRequested) {
            return@withLock AgentControlResult.Rejected(AgentControlRejection.STOPPED)
        }
        if (!askUserReplyPending || submissionMessageId != expectedAskUserReplyMessageId) {
            return@withLock AgentControlResult.Rejected(AgentControlRejection.STALE_EXECUTION)
        }
        askUserReplyDelivered = true
        signal.trySend(Unit)
        AgentControlResult.Accepted
    }

    /**
     * Applies queued controls at a caller-owned safe point. If paused or awaiting an answer,
     * this suspends until a permitted control arrives. Stop always wins over queued controls.
     */
    suspend fun nextAtSafeBoundary(): AgentControlDirective {
        while (true) {
            val directive = lock.withLock {
                if (isTerminal(phase)) return@withLock AgentControlDirective.Terminated
                if (stopRequested) {
                    signal.tryReceive()
                    pending = null
                    stopRequested = false
                    phase = AgentExecutionPhase.STOPPING
                    return@withLock AgentControlDirective.Stop
                }
                if (phase == AgentExecutionPhase.STOPPING) return@withLock AgentControlDirective.Terminated
                val queued = pending
                if (queued != null) {
                    pending = null
                    signal.tryReceive()
                    return@withLock apply(queued.action)
                }
                if (phase == AgentExecutionPhase.PAUSED) {
                    return@withLock null
                }
                if (askUserReplyPending) {
                    if (!askUserReplyDelivered) return@withLock null
                    signal.tryReceive()
                    lastAskUserReplyMessageId = expectedAskUserReplyMessageId
                    expectedAskUserReplyMessageId = null
                    askUserReplyDelivered = false
                    askUserReplyPending = false
                    phase = AgentExecutionPhase.WAITING_FOR_ANSWER
                    return@withLock AgentControlDirective.AskUserDelivered
                }
                if (phase == AgentExecutionPhase.WAITING_FOR_ANSWER) return@withLock null
                AgentControlDirective.Continue
            }
            if (directive != null) return directive
            signal.receive()
        }
    }

    suspend fun currentPhase(): AgentExecutionPhase = lock.withLock { phase }

    suspend fun checkpointState(): AgentControlCheckpointState? = lock.withLock {
        if (pending != null || stopRequested) return@withLock null
        AgentControlCheckpointState(
            phase = phase,
            acceptedControlIds = acceptedControlIds.toList(),
            pendingAskUserSubmissionId = expectedAskUserReplyMessageId.takeIf { askUserReplyPending },
            askUserDeliveryConfirmed = askUserReplyDelivered,
            lastDeliveredAskUserSubmissionId = lastAskUserReplyMessageId,
        )
    }

    /** Wakes the run owner so it can inspect a queued control at its next safe point. */
    suspend fun awaitSignal() {
        signal.receive()
    }

    suspend fun finish(terminalPhase: AgentExecutionPhase): AgentExecutionPhase {
        require(isTerminal(terminalPhase))
        val settledPhase = lock.withLock {
            val effectivePhase = if (stopRequested || phase == AgentExecutionPhase.STOPPING) {
                AgentExecutionPhase.INTERRUPTED
            } else {
                terminalPhase
            }
            phase = effectivePhase
            pending = null
            stopRequested = false
            askUserReplyPending = false
            expectedAskUserReplyMessageId = null
            askUserReplyDelivered = false
            effectivePhase
        }
        signal.trySend(Unit)
        return settledPhase
    }

    private fun apply(action: AgentControlAction): AgentControlDirective = when (action) {
        AgentControlAction.Pause -> {
            phase = AgentExecutionPhase.PAUSED
            AgentControlDirective.Pause
        }

        AgentControlAction.Resume -> {
            phase = AgentExecutionPhase.RUNNING
            AgentControlDirective.Resume
        }

        AgentControlAction.Stop -> {
            stopRequested = true
            phase = AgentExecutionPhase.STOPPING
            AgentControlDirective.Stop
        }

        is AgentControlAction.Answer -> {
            phase = AgentExecutionPhase.RUNNING
            AgentControlDirective.Answer(action.message)
        }

        is AgentControlAction.Steer -> {
            phase = AgentExecutionPhase.RUNNING
            AgentControlDirective.Steer(action.message)
        }
    }

    private fun remember(controlId: String, allowBeyondLimit: Boolean = false): Boolean {
        if (acceptedControlIds.size >= MAX_CONTROL_IDS_PER_EXECUTION) return allowBeyondLimit
        acceptedControlIds += controlId
        return true
    }

    private fun isValidInPhase(action: AgentControlAction, phase: AgentExecutionPhase): Boolean = when (action) {
        AgentControlAction.Pause -> phase == AgentExecutionPhase.RUNNING
        AgentControlAction.Resume -> phase == AgentExecutionPhase.PAUSED
        AgentControlAction.Stop -> !isTerminal(phase)
        is AgentControlAction.Answer -> phase == AgentExecutionPhase.WAITING_FOR_ANSWER
        is AgentControlAction.Steer -> phase == AgentExecutionPhase.RUNNING || phase == AgentExecutionPhase.PAUSED
    }

    private fun isTerminal(phase: AgentExecutionPhase): Boolean = phase in TERMINAL_PHASES

    private companion object {
        const val MAX_CONTROL_IDS_PER_EXECUTION = 128
        val TERMINAL_PHASES = setOf(
            AgentExecutionPhase.COMPLETED,
            AgentExecutionPhase.INTERRUPTED,
            AgentExecutionPhase.FAILED,
            AgentExecutionPhase.TIMED_OUT,
        )
    }
}

internal sealed interface AgentControlDirective {
    data object Continue : AgentControlDirective

    data object Pause : AgentControlDirective

    data object Resume : AgentControlDirective

    data object Stop : AgentControlDirective

    data object Terminated : AgentControlDirective

    data object AskUserDelivered : AgentControlDirective

    data class Answer(val message: AgentMessage) : AgentControlDirective

    data class Steer(val message: AgentMessage) : AgentControlDirective
}

internal data class AgentControlCheckpointState(
    val phase: AgentExecutionPhase,
    val acceptedControlIds: List<String>,
    val pendingAskUserSubmissionId: String?,
    val askUserDeliveryConfirmed: Boolean,
    val lastDeliveredAskUserSubmissionId: String?,
)
