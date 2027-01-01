package com.elymbot.android.plugins.heybox

import com.elymbot.core.contract.PlatformGuestProcess
import com.elymbot.core.contract.PlatformWebResult
import com.elymbot.core.contract.PlatformWebSession
import com.elymbot.core.contract.PlatformWebSessionProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HeyboxWebReaderTest {
    private val origin = HeyboxSite.ORIGIN
    private val author = "$origin/app/user/profile/user"

    private fun target(id: String) = HeyboxReadTarget(
        HeyboxCandidate("$origin/app/bbs/link/$id", "Title $id", "", emptyList(), author, HeyboxVisibility.PUBLIC),
        author,
    )

    private fun detail(id: String, state: String, body: String = "Original") = PlatformWebResult.Data(
        """{"kind":"detail","url":"$origin/app/bbs/link/$id","authorUrl":"$author",
            "title":"Title $id","body":"$body","comments":[],"images":[],
            "imageState":"$state"}""",
    )

    private fun error(code: String) = PlatformWebResult.Data("""{"error":"$code"}""")

    private class Session(private val handler: suspend (Int, String) -> PlatformWebResult) : PlatformWebSession {
        val navigated = mutableListOf<String>()
        val arguments = mutableListOf<String>()
        var closed = false
        override suspend fun navigate(url: String): PlatformWebResult {
            navigated += url
            return PlatformWebResult.Ready
        }
        override suspend fun evaluate(operationId: String, argumentsJson: String): PlatformWebResult {
            arguments += argumentsJson
            return handler(arguments.size, argumentsJson)
        }
        override suspend fun showLogin(url: String): PlatformWebResult = error("Unexpected login")
        override suspend fun close() { closed = true }
    }

    private fun provider(session: Session) = object : PlatformWebSessionProvider {
        override suspend fun openWebSession(origin: String, operations: Map<String, String>, anonymous: Boolean) = session
        override suspend fun clearWebSessionData(): PlatformWebResult = PlatformWebResult.Ready
        override suspend fun launchGuest(rootfsRelativePath: String, guestEntry: String): PlatformGuestProcess =
            throw IllegalStateException("Unexpected guest")
    }

    private suspend fun expectFailure(code: HeyboxReadError, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected $code")
        } catch (failure: HeyboxReadFailure) {
            assertEquals(code, failure.code)
        }
    }

    @Test fun loadingThenChallengeStopsTheBatchBeforeTheNextPost() = runBlocking {
        val session = Session { n, _ -> when (n) {
            1 -> detail("A", "not_ready")
            2 -> error("LOADING")
            else -> error("CHALLENGE")
        } }
        val failed = mutableListOf<String>()
        expectFailure(HeyboxReadError.CHALLENGE) {
            HeyboxWebReader(provider(session)).session {
                readHeyboxBatch(listOf(target("A"), target("B")), { true },
                    { detail(it, comments = true, images = true) }, { failed += it })
            }
        }
        assertEquals(listOf(target("A").candidate.url), session.navigated)
        assertEquals(session.navigated, failed)
        assertEquals(3, session.arguments.size)
        assertTrue(session.arguments[1].contains(author))
        assertFalse(session.arguments[1].contains("scrollImage"))
        assertTrue(session.closed)
    }

    @Test fun navigationMismatchAndInvalidatedImageStopBeforeNextPost() = runBlocking {
        for ((response, expected) in listOf(
            error("NAVIGATION") to HeyboxReadError.NAVIGATION,
            detail("B", "ready") to HeyboxReadError.TARGET_MISMATCH,
        )) {
            val session = Session { _, _ -> response }
            expectFailure(expected) {
                HeyboxWebReader(provider(session)).session {
                    readHeyboxBatch(listOf(target("A"), target("B")), { true },
                        { detail(it, comments = false, images = true) }, {})
                }
            }
            assertEquals(1, session.navigated.size)
            assertTrue(session.closed)
        }
        val session = Session { n, _ -> detail("A", if (n == 1) "not_ready" else "none") }
        expectFailure(HeyboxReadError.STRUCTURE) {
            HeyboxWebReader(provider(session)).session {
                readHeyboxBatch(listOf(target("A"), target("B")), { true },
                    { detail(it, comments = false, images = true) }, {})
            }
        }
        assertEquals(1, session.navigated.size)
    }

    @Test fun aVerifiedPrefixSurvivesOnlyTargetMismatchAndNeverReadsTheThirdPost() = runBlocking {
        val targets = listOf(target("A"), target("B"), target("C"))
        val mismatch = Session { n, _ -> if (n == 1) detail("A", "none") else error("AUTHOR_MISMATCH") }
        val failed = mutableListOf<String>()
        val batch = HeyboxWebReader(provider(mismatch)).session {
            readHeyboxBatch(targets, { true }, { detail(it, false, false) }, { failed += it })
        }
        assertEquals(HeyboxReadError.AUTHOR_MISMATCH, batch.failure)
        assertEquals(listOf(targets[0].candidate.url), batch.round.posts.map { it.url })
        assertEquals(0, batch.skipped)
        assertEquals(targets.take(2).map { it.candidate.url }, mismatch.navigated)
        assertEquals(listOf(targets[1].candidate.url), failed)

        val challenge = Session { n, _ -> if (n == 1) detail("A", "none") else error("CHALLENGE") }
        expectFailure(HeyboxReadError.CHALLENGE) {
            HeyboxWebReader(provider(challenge)).session {
                readHeyboxBatch(targets, { true }, { detail(it, false, false) }, {})
            }
        }
        assertEquals(targets.take(2).map { it.candidate.url }, challenge.navigated)
        assertTrue(challenge.closed)
    }

    @Test fun persistentLoadingAndHungEvaluationFailExplicitly() = runBlocking {
        val loading = Session { n, _ -> if (n == 1) detail("A", "not_ready") else error("LOADING") }
        expectFailure(HeyboxReadError.LOADING) {
            HeyboxWebReader(provider(loading)).session { detail(target("A"), false, true) }
        }
        assertEquals(4, loading.arguments.size)
        val stopped = CompletableDeferred<Unit>()
        val hung = Session { n, _ ->
            if (n == 1) detail("A", "not_ready") else try {
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        expectFailure(HeyboxReadError.UNAVAILABLE) {
            HeyboxWebReader(provider(hung)).session { detail(target("A"), false, true) }
        }
        assertTrue(stopped.isCompleted)
        assertTrue(hung.closed)
    }

    @Test fun verifiedImageReadKeepsTheFirstSafeText() = runBlocking {
        val session = Session { n, _ ->
            if (n == 1) detail("A", "not_ready") else PlatformWebResult.Data(
                """{"kind":"detail","url":"$origin/app/bbs/link/A","authorUrl":"$author",
                    "title":"Title A","body":"Changed","comments":[],"imageState":"ready",
                    "images":["https://imgheybox1.max-c.com/bbs/a.png"]}""",
            )
        }
        val post = HeyboxWebReader(provider(session)).session { detail(target("A"), false, true) }
        assertEquals("Original", post.body)
        assertEquals(HeyboxImageState.READY, post.imageState)
        assertEquals(1, post.imageUrls.size)
        assertTrue(session.closed)
    }

    @Test fun callerCancellationPropagatesAndClosesTheSession() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val session = Session { n, _ ->
            if (n == 1) detail("A", "not_ready") else try {
                entered.complete(Unit)
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        val job = launch {
            HeyboxWebReader(provider(session)).session { detail(target("A"), false, true) }
        }
        entered.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertTrue(stopped.isCompleted)
        assertTrue(session.closed)
    }
}
