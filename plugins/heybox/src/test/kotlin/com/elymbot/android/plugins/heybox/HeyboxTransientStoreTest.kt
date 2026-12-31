package com.elymbot.android.plugins.heybox

import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeyboxTransientStoreTest {
    private val context = ToolExecutionContext(
        "session", 1, "attempt", 2, ToolScope.MAIN_SESSION, "execution",
        installationIdentity = ToolInstallationIdentity("heybox", "instance"),
    )
    private val call = ModelToolCall("call", HeyboxTools.READ, """{"urls":["example"]}""")

    @Test fun imagesAreBoundToExactInvocationAndExpire() {
        var time = 0L
        val store = HeyboxImageStore(now = { time }, ttlMillis = 100_000)
        try {
            val original = byteArrayOf(1, 2, 3)
            store.put("account", call, context, listOf(ModelContentPart.Image(original, "image/jpeg")))
            assertTrue(store.contains("account", call, context))
            assertTrue(!store.contains("other", call, context))
            original.fill(0)
            val returned = store.get("account", call, context).single()
            assertEquals(1, returned.bytes[0].toInt())
            returned.bytes.fill(0)
            assertEquals(1, store.get("account", call, context).single().bytes[0].toInt())
            assertTrue(store.get("other", call, context).isEmpty())
            assertTrue(store.get("account", call.copy(callId = "other"), context).isEmpty())
            assertTrue(store.get("account", call.copy(argumentsJson = "{}"), context).isEmpty())
            assertTrue(store.get("account", call, context.copy(attemptId = "other")).isEmpty())
            assertTrue(store.get("account", call, context.copy(toolCallOrdinal = 1)).isEmpty())
            time = 100_000
            assertTrue(!store.contains("account", call, context))
            assertTrue(store.get("account", call, context).isEmpty())
        } finally {
            store.close()
        }
    }

    @Test fun candidateRestrictionsSurviveLaterListingsAndScopeChanges() {
        var time = 0L
        val store = HeyboxCandidateStore { time }
        val source = HeyboxReadSource.Search("theme")
        val url = HeyboxSite.ORIGIN + "/app/bbs/link/Post1"
        val candidate = HeyboxCandidate(url, "Title", "", emptyList(), null, HeyboxVisibility.PUBLIC)
        val listing = HeyboxListing(source, listOf(candidate), false)
        val scope = HeyboxCandidateScope.of(context, "account")
        val target = HeyboxReadTarget(candidate, null)
        assertEquals(listOf(target), store.record(scope, listing, listing, listOf(target)))
        assertEquals(listOf(target), store.targets(scope, listOf(url)))
        assertNull(store.targets(scope.copy(session = "other"), listOf(url)))
        val restricted = listing.copy(restrictedUrls = setOf(url))
        assertTrue(store.record(scope, listing, restricted, emptyList()).isEmpty())
        assertNull(store.targets(scope, listOf(url)))
        assertTrue(store.record(scope, listing, listing, listOf(target)).isEmpty())
        time = 120_000
        assertNull(store.targets(scope, listOf(url)))
        store.clear()
    }

    @Test fun attemptsSurviveRelistingExpiryAndInvalidation() {
        var time = 0L
        val store = HeyboxCandidateStore { time }
        val source = HeyboxReadSource.Search("theme")
        fun target(id: String): HeyboxReadTarget {
            val candidate = HeyboxCandidate(
                HeyboxSite.ORIGIN + "/app/bbs/link/" + id, id, "", emptyList(), null, HeyboxVisibility.PUBLIC,
            )
            return HeyboxReadTarget(candidate, null)
        }
        val a = target("A")
        val b = target("B")
        val listing = HeyboxListing(source, listOf(a.candidate, b.candidate), false)
        val scope = HeyboxCandidateScope.of(context, "account")
        assertEquals(listOf(a, b), store.record(scope, listing, listing, listOf(a, b)))
        assertTrue(store.begin(scope, a.candidate.url))
        store.finish(scope, a.candidate.url, true)
        assertTrue(store.begin(scope, b.candidate.url))
        store.finish(scope, b.candidate.url, false)
        assertEquals(1, store.completedCount(scope))
        store.invalidate()
        time = 120_001
        assertTrue(store.record(scope, listing, listing, listOf(a, b)).isEmpty())
        assertTrue(!store.begin(scope, a.candidate.url))
        assertTrue(!store.begin(scope, b.candidate.url))
        assertEquals(1, store.completedCount(scope))
        store.clear()
    }
}
