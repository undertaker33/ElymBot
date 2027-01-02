package com.elymbot.android.plugins.web

import com.elymbot.core.contract.PluginUsageError
import com.elymbot.core.contract.PluginUsageResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class TavilyUsageTest {
    private val valid = """{"key":{"usage":116,"limit":800},"account":{"current_plan":"Free","plan_usage":238,"plan_limit":1000,"paygo_usage":0,"paygo_limit":null}}"""

    private class Transport(
        private val status: Int = 200,
        private val body: String,
        private val failure: Exception? = null,
    ) : WebTransport {
        val requests = mutableListOf<Request>()
        override suspend fun request(request: Request, maxBytes: Int): WebResponse {
            requests += request
            failure?.let { throw it }
            return WebResponse(status, null, "application/json", body.toByteArray())
        }
    }

    @Test fun readsOnlyUsageAndKeepsLimitsSeparate() = runBlocking {
        val transport = Transport(body = valid)
        val usage = TavilyService(transport).usage("synthetic-key") as PluginUsageResult.Success
        assertEquals("Free", usage.planName)
        assertEquals(762L, usage.planRemaining)
        assertEquals(684L, usage.keyRemaining)
        assertEquals(684L, usage.estimatedBasicSearches)
        assertNull(usage.paygoLimit)
        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals("https://api.tavily.com/usage", request.url.toString())
        assertEquals("Bearer synthetic-key", request.header("Authorization"))
        assertNull(request.body)
    }

    @Test fun missingFieldsAndUnknownLimitsAreNotZeroUsage() = runBlocking {
        val unlimited = valid.replace("\"limit\":800", "\"limit\":null")
        val usage = TavilyService(Transport(body = unlimited)).usage("synthetic-key") as PluginUsageResult.Success
        assertNull(usage.keyRemaining)
        assertEquals(762L, usage.estimatedBasicSearches)
        for (body in listOf(
            valid.replace("\"usage\":116,", ""),
            valid.replace("\"plan_usage\":238", "\"plan_usage\":null"),
            valid.replace("\"limit\":800", "\"limit\":\"800\""),
            valid.replace(",\"paygo_limit\":null", ""),
            "not json",
        )) {
            assertEquals(PluginUsageResult.Failure(PluginUsageError.INVALID_RESPONSE),
                TavilyService(Transport(body = body)).usage("synthetic-key"))
        }
    }

    @Test fun estimatesRequirePlanAndExcludePaygo() = runBlocking {
        val noPlan = valid.replace("\"plan_limit\":1000", "\"plan_limit\":null")
            .replace("\"plan_usage\":238", "\"plan_usage\":null")
            .replace("\"paygo_limit\":null", "\"paygo_limit\":500")
        val unknown = TavilyService(Transport(body = noPlan)).usage("synthetic-key") as PluginUsageResult.Success
        assertEquals(684L, unknown.keyRemaining)
        assertNull(unknown.estimatedBasicSearches)
        val noKeyLimit = valid.replace("\"limit\":800", "\"limit\":null")
            .replace("\"paygo_limit\":null", "\"paygo_limit\":500")
        val planOnly = TavilyService(Transport(body = noKeyLimit)).usage("synthetic-key") as PluginUsageResult.Success
        assertEquals(762L, planOnly.estimatedBasicSearches)
    }

    @Test fun mapsFailuresWithoutLeakingResponses() = runBlocking {
        for ((status, reason) in listOf(401 to PluginUsageError.INVALID_KEY, 402 to PluginUsageError.QUOTA_EXHAUSTED,
            429 to PluginUsageError.RATE_LIMITED, 500 to PluginUsageError.UNAVAILABLE)) {
            assertEquals(PluginUsageResult.Failure(reason),
                TavilyService(Transport(status, "synthetic-key")).usage("synthetic-key"))
        }
        val transport = Transport(body = valid)
        assertEquals(PluginUsageResult.Failure(PluginUsageError.MISSING_KEY), TavilyService(transport).usage(""))
        assertTrue(transport.requests.isEmpty())
        assertEquals(PluginUsageResult.Failure(PluginUsageError.NETWORK),
            TavilyService(Transport(body = "", failure = IOException("synthetic-key"))).usage("synthetic-key"))
        try {
            TavilyService(Transport(body = "", failure = CancellationException())).usage("synthetic-key")
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
    }
}
