package com.elymbot.android.session

import com.elymbot.core.contract.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledReadingDispatchTest {
    private val stable = ToolInstallationIdentity("community", "installed-id")
    private val runtime = ToolInstallationIdentity("community", "runtime-id")
    private val account = ScheduledReadingAccount(runtime, stable, "account")
    private val challenge = PlatformRuntimeState(
        PlatformRuntimePhase.WAITING_FOR_LOGIN,
        failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.AUTHENTICATION, retryable = false),
    )
    private val rateLimit = PlatformRuntimeState(
        PlatformRuntimePhase.FAILED,
        failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, retryable = false),
    )
    private val plan = ScheduledTaskReadingPlan(
        ScheduledReadingKind.DELEGATION,
        ScheduledTaskToolGrant(stable, "read", "account", ScheduledTaskGrantOrigin.APP_MAIN),
        ScheduledReadingSource.Search("theme", "tag"),
        2,
        ScheduledReadingDelivery.AppLink,
    )

    private class RecordingHandle(private val expected: ToolInstallationIdentity) : ScheduledPlatformReadingHandle {
        override val toolSources: List<ToolSource> = emptyList()
        override val scheduledReadingToolId = "read"
        override val scheduledMentionToolId = "mention"
        var read: ScheduledPlatformReadRequest? = null
        var mention: ScheduledPlatformMentionRequest? = null
        override fun requiredScheduledReadTools(source: ScheduledReadingSource) = setOf("read")
        override suspend fun readScheduledPosts(request: ScheduledPlatformReadRequest): ScheduledPlatformReadResult {
            require(request.installationIdentity == expected)
            read = request
            return ScheduledPlatformReadResult(emptyList(), false)
        }
        override suspend fun mentionScheduledPost(request: ScheduledPlatformMentionRequest): PlatformDeliveryResult {
            require(request.installationIdentity == expected)
            mention = request
            return PlatformDeliveryResult.Delivered()
        }
        override fun close() = Unit
    }

    @Test
    fun activeHandleReceivesRuntimeIdentityWhilePlanKeepsStableIdentity() = runBlocking {
        val handle = RecordingHandle(runtime)
        assertFalse(stable == runtime)
        ScheduledReadingDispatch.read(handle, runtime, plan, "account")
        val post = ScheduledPlatformPost("post", "https://example.org/post", "title", "body")
        ScheduledReadingDispatch.mention(handle, runtime, "account", post, "recipient", "run:post")
        assertEquals(stable, plan.readGrant.installationIdentity)
        assertEquals(runtime, handle.read?.installationIdentity)
        assertEquals(plan.source, handle.read?.source)
        assertEquals(runtime, handle.mention?.installationIdentity)
        assertEquals("recipient", handle.mention?.mentionAccountId)
        assertEquals("run:post", handle.mention?.operationId)
    }

    @Test
    fun failedCountMayRetainPriorAccountButNeverAnotherAccountOrInstallation() {
        assertTrue(scheduledReadingFailureAccountMatches(challenge, null, account, account))
        assertTrue(scheduledReadingFailureAccountMatches(rateLimit, null, account, account))
        assertFalse(scheduledReadingFailureAccountMatches(challenge, null, null, account))
        assertFalse(scheduledReadingFailureAccountMatches(rateLimit.copy(accountId = "other"), null, account, account))
        assertFalse(scheduledReadingFailureAccountMatches(rateLimit, "other-install" to "account", account, account))
        assertFalse(scheduledReadingFailureAccountMatches(rateLimit, null, account.copy(runtime = stable), account))
        assertFalse(scheduledReadingFailureAccountMatches(PlatformRuntimeState(PlatformRuntimePhase.STOPPED), null, account, account))
        assertFalse(scheduledReadingFailureAccountMatches(PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN), null, account, account))
        val connected = PlatformRuntimeState(PlatformRuntimePhase.CONNECTED, accountId = "account")
        assertFalse(scheduledReadingFailureAccountMatches(connected, null, account, account))
    }

    @Test
    fun disconnectedDetailShowsOnlyAuthorizedPartialFailureAtCurrentRevision() = runBlocking {
        val failed = ScheduledReadingRunCounts(1, 1, ScheduledReadingRunStatus.READ_FAILED, "old content")
        val complete = ScheduledReadingRunCounts(2, null, summary = "private summary")
        for (phase in listOf(challenge, rateLimit)) {
            val authorized = { scheduledReadingFailureAccountMatches(phase, null, account, account) }
            assertEquals(
                ScheduledReadingRunCounts(1, null, ScheduledReadingRunStatus.READ_FAILED),
                scheduledReadingDetailCount(failed, sameRevision = true, authorized = false) { authorized() },
            )
            assertNull(scheduledReadingDetailCount(complete, sameRevision = true, authorized = false) { authorized() })
            assertNull(scheduledReadingDetailCount(failed, sameRevision = false, authorized = false) { authorized() })
            assertNull(scheduledReadingDetailCount(failed, sameRevision = true, authorized = false) { false })
        }
        assertEquals(complete, scheduledReadingDetailCount(complete, sameRevision = true, authorized = true) { false })
    }

    @Test
    fun observerAndReaderSettleCountBeforePausingOnlyOnce() = runBlocking {
        val gate = ScheduledReadingLoginGate().apply { verifiedAccount = account }
        assertNull(gate.loginLoss(runtime, PlatformRuntimeState(PlatformRuntimePhase.WAITING_FOR_LOGIN)))
        assertNull(gate.loginLoss(runtime, PlatformRuntimeState(PlatformRuntimePhase.CONNECTING)))
        assertNull(gate.loginLoss(runtime, rateLimit))
        assertNull(gate.loginLoss(stable, challenge))
        assertEquals(account, gate.loginLoss(runtime, challenge))
        val steps = mutableListOf<String>()
        val releaseRead = CompletableDeferred<Unit>()
        val read = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.completion.withLock {
                releaseRead.await()
                steps += "count"
                steps += "receipt"
                gate.pauseOnce(account, challenge) { steps += "pause" }
            }
        }
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.completion.withLock { gate.pauseOnce(account, challenge) { steps += "pause again" } }
        }
        assertTrue(steps.isEmpty())
        releaseRead.complete(Unit)
        read.join()
        observer.join()
        assertEquals(listOf("count", "receipt", "pause"), steps)
    }
}
