package com.elymbot.android.session

import com.elymbot.android.data.ScheduledTaskRunCodec
import com.elymbot.android.data.ScheduledTaskRunInboxEntity
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ScheduledTaskGrantOrigin
import com.elymbot.core.contract.ScheduledTaskRunOrigin
import com.elymbot.core.contract.ScheduledTaskRunRequest
import com.elymbot.core.contract.ScheduledTaskTarget
import com.elymbot.core.contract.ScheduledTaskToolGrant
import com.elymbot.core.contract.ToolInstallationIdentity
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledDeliveryAuthorizationTest {
    @Test fun pauseAndDeliveryCommitHaveOneOrderAndNetworkDoesNotHoldTheGate() = runBlocking {
        withTimeout(5_000) {
            val gate = ScheduledTaskMutationGate()
            val checked = CompletableDeferred<Unit>()
            val allowCommit = CompletableDeferred<Unit>()
            val networkStarted = CompletableDeferred<Unit>()
            val finishNetwork = CompletableDeferred<Unit>()
            var running = true
            var sending = false
            val delivery = async(start = CoroutineStart.UNDISPATCHED) {
                val committed = gate.withMutation {
                    if (!running) return@withMutation false
                    checked.complete(Unit)
                    allowCommit.await()
                    sending = true
                    true
                }
                if (committed) {
                    networkStarted.complete(Unit)
                    finishNetwork.await()
                }
                committed
            }
            checked.await()
            val pause = async(start = CoroutineStart.UNDISPATCHED) {
                gate.withMutation { running = false; sending }
            }
            assertFalse(pause.isCompleted)
            allowCommit.complete(Unit)
            networkStarted.await()
            assertTrue(pause.await())
            assertFalse(delivery.isCompleted)
            val lateCommit = gate.withMutation { if (!running) false else { sending = true; true } }
            assertFalse(lateCommit)
            finishNetwork.complete(Unit)
            assertTrue(delivery.await())
        }
    }

    @Test fun pauseCommittedFirstRejectsDelayedDelivery() = runBlocking {
        val gate = ScheduledTaskMutationGate()
        var running = true
        var sent = false
        gate.withMutation { running = false }
        val committed = gate.withMutation { if (!running) false else { sent = true; true } }
        assertFalse(committed)
        assertFalse(sent)
    }

    @Test fun delayedDeliveryRequiresTheSameRunningRequestAndRevision() {
        val identity = ToolInstallationIdentity("platform", "install")
        val target = ScheduledTaskTarget(identity, MessageRoute("platform", "peer", "account", "peer", identity, PlatformMessageScene.PRIVATE))
        val grant = ScheduledTaskToolGrant(identity, "send", "account", ScheduledTaskGrantOrigin.APP_MAIN)
        val request = ScheduledTaskRunRequest("task", "run", "occurrence", 7, null, Instant.EPOCH, "title", "prompt", "UTC",
            ScheduledTaskRunOrigin.SCHEDULED, ToolInstallationIdentity("scheduled-tasks", "tasks"), target, grants = listOf(grant))
        val row = ScheduledTaskRunInboxEntity("run", "task", "occurrence", 7, null, 0, "title", "prompt", "UTC",
            "SCHEDULED", "scheduled-tasks", "tasks", "RUNNING", "main", 12, updatedAtEpochMillis = 0,
            taskPayloadJson = ScheduledTaskRunCodec.encodePayload(request))
        assertTrue(matchesScheduledDelivery(row, request, "main", 12))
        for (changed in listOf(row.copy(status = "CANCELLED"), row.copy(status = "SUCCEEDED"),
            row.copy(scheduleRevision = 8), row.copy(runId = "other"), row.copy(turnSequence = 13),
            row.copy(taskPayloadJson = ScheduledTaskRunCodec.encodePayload(request.copy(target = target.copy(route = target.route.copy(conversationId = "other"))))),
            row.copy(taskPayloadJson = ScheduledTaskRunCodec.encodePayload(request.copy(grants = emptyList()))))) {
            assertFalse(matchesScheduledDelivery(changed, request, "main", 12))
        }
        assertFalse(matchesScheduledDelivery(row, request, "other", 12))
    }
}
