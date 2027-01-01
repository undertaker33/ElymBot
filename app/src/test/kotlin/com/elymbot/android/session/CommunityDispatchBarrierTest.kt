package com.elymbot.android.session

import com.elymbot.core.contract.CommunityDispatchResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityDispatchBarrierTest {
    @Test
    fun unrelatedWriterCanDrainPageAndTheReplyRevalidatesAndSubmits() = runBlocking {
        assertEquals(CommunityDispatchResult.Submitted, dispatchAfterWriter(revoke = false))
    }

    @Test
    fun revocationWhileWaitingPreventsSubmission() = runBlocking {
        assertEquals(CommunityDispatchResult.Rejected, dispatchAfterWriter(revoke = true))
    }

    private suspend fun dispatchAfterWriter(revoke: Boolean): CommunityDispatchResult = withTimeout(2_000) {
        val authority = Mutex()
        val page = Mutex(locked = true)
        val authorityHeld = CompletableDeferred<Unit>()
        var allowed = true
        var submissions = 0
        val authorization = singleCommunityDispatch { dispatch ->
            authority.tryCommunityDispatch({ allowed }, dispatch)
        }
        suspend fun attempt() = authorization.dispatch { submissions++; true }
        val writer = async {
            authority.withLock {
                authorityHeld.complete(Unit)
                page.withLock { allowed = !revoke }
            }
        }
        val first = try {
            authorityHeld.await()
            attempt()
        } finally {
            page.unlock()
        }
        assertTrue(first is CommunityDispatchResult.Busy)
        assertEquals(0, submissions)
        (first as CommunityDispatchResult.Busy).awaitAvailability()
        writer.await()
        val final = page.withLock { attempt() }
        assertEquals(CommunityDispatchResult.Rejected, page.withLock { attempt() })
        assertEquals(if (revoke) 0 else 1, submissions)
        final
    }
}
