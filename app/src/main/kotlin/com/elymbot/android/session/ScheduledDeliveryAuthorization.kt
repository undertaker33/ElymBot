package com.elymbot.android.session

import com.elymbot.android.data.ScheduledTaskRunCodec
import com.elymbot.android.data.ScheduledTaskRunInboxEntity
import com.elymbot.core.contract.ScheduledTaskRunRequest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serializes host-mediated task mutations with the short durable delivery commit. */
internal class ScheduledTaskMutationGate {
    private val mutex = Mutex()

    suspend fun <T> withMutation(block: suspend () -> T): T = mutex.withLock { block() }
}

/** The queued delivery must still belong to the exact running request checked before dispatch. */
internal fun matchesScheduledDelivery(
    row: ScheduledTaskRunInboxEntity, request: ScheduledTaskRunRequest, sessionId: String, turnSequence: Long,
): Boolean = row.status == SCHEDULED_RUN_STATUS_RUNNING && row.sessionId == sessionId &&
    row.turnSequence == turnSequence && row.runId == request.runId && row.scheduleRevision == request.scheduleRevision &&
    ScheduledTaskRunCodec.decodeRequest(row) == request
