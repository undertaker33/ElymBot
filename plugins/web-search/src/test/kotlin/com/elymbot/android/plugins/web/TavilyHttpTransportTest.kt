package com.elymbot.android.plugins.web

import kotlinx.coroutines.runBlocking
import com.elymbot.core.contract.PluginUsageError
import com.elymbot.core.contract.PluginUsageResult
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class TavilyHttpTransportTest {
    private fun request(url: String, post: Boolean = false, extraHeader: Pair<String, String>? = null): Request =
        Request.Builder().url(url).header("Authorization", "Bearer synthetic-key").apply {
            if (post) this.post("{}".toRequestBody())
            if (extraHeader != null) header(extraHeader.first, extraHeader.second)
        }.build()

    @Test fun fixedServiceUsesSystemDnsAndDefaultTlsWithoutRedirectsOrCookies() {
        val transport = TavilyHttpTransport()
        assertSame(Dns.SYSTEM, transport.client.dns)
        assertSame(OkHttpClient().hostnameVerifier, transport.client.hostnameVerifier)
        assertSame(CookieJar.NO_COOKIES, transport.client.cookieJar)
        assertFalse(transport.client.followRedirects)
        assertFalse(transport.client.followSslRedirects)
        assertFalse(transport.client.retryOnConnectionFailure)
        assertTrue(isTavilyRequestAllowed(request("https://api.tavily.com/usage")))
        assertTrue(isTavilyRequestAllowed(request("https://api.tavily.com:443/search", post = true)))
        assertTrue(isTavilyRequestAllowed(request("https://api.tavily.com/extract", post = true)))
    }

    @Test fun rejectsOtherDestinationsAndRoutingHeadersBeforeNetwork() = runBlocking {
        val rejected = listOf(
            request("http://api.tavily.com/usage"),
            request("https://api.tavily.com:444/usage"),
            request("https://api.tavily.com.example/usage"),
            request("https://user@api.tavily.com/usage"),
            request("https://api.tavily.com/usage?target=other"),
            request("https://api.tavily.com/usage#fragment"),
            request("https://api.tavily.com/other"),
            request("https://api.tavily.com/search"),
            request("https://api.tavily.com/usage", post = true),
            request("https://api.tavily.com/usage", extraHeader = "Host" to "other.example"),
            request("https://api.tavily.com/usage", extraHeader = "Cookie" to "session=test"),
            request("https://api.tavily.com/usage", extraHeader = "Authorization" to "Basic test"),
        )
        val transport = TavilyHttpTransport()
        rejected.forEach { candidate ->
            assertFalse(isTavilyRequestAllowed(candidate))
            try {
                transport.request(candidate, 1024)
                fail("Unexpected request")
            } catch (failure: WebFailure) {
                assertEquals("restricted_service", failure.reason)
            }
        }
    }

    @Test fun arbitraryWebAndCloudTargetsStillRejectPrivateDns() = runBlocking {
        val privateAddress = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))
        val policy = PublicNetworkPolicy { listOf(privateAddress) }
        val reader = WebReader(policy, object : WebTransport {
            override suspend fun request(request: Request, maxBytes: Int): WebResponse =
                error("Private DNS must be rejected before cloud preflight")
        })
        try {
            reader.cloudTarget("https://example.com/article")
            fail("Private cloud target accepted")
        } catch (failure: WebFailure) {
            assertEquals("restricted_address", failure.reason)
        }
        try {
            policy.resolvePublic("api.tavily.com")
            fail("Webpage DNS policy must also apply to Tavily as an arbitrary webpage")
        } catch (failure: WebFailure) {
            assertEquals("restricted_address", failure.reason)
        }
    }

    @Test fun serviceDoesNotFollowOrExposeRedirectResponses() = runBlocking {
        var calls = 0
        val service = TavilyService(object : WebTransport {
            override suspend fun request(request: Request, maxBytes: Int): WebResponse {
                calls++
                return WebResponse(302, "https://other.example/usage", null, byteArrayOf())
            }
        })
        assertEquals(PluginUsageResult.Failure(PluginUsageError.UNAVAILABLE), service.usage("synthetic-key"))
        assertEquals(1, calls)
    }
}
