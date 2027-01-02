package com.elymbot.android.plugins.web

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.SocketTimeoutException

/** No network, Android keystore or real credentials are used by these tests. */
class WebToolFailureTest {
    private val publicAddress = InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))
    private val privateAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val policy = PublicNetworkPolicy { host ->
        listOf(if (host == "private.example.com") privateAddress else publicAddress)
    }
    private val context = ToolExecutionContext("test", 1, "attempt", 1, ToolScope.MAIN_SESSION)
    private val page = WebResponse(200, null, "text/html", "<article>Public example text</article>".toByteArray())

    private class Transport(
        private val handler: suspend (Request, Int) -> WebResponse,
    ) : WebTransport {
        val requests = mutableListOf<Request>()
        override suspend fun request(request: Request, maxBytes: Int): WebResponse {
            requests += request
            return handler(request, requests.size)
        }
    }

    private fun handle(transport: WebTransport, timeoutMillis: Long = 30000): WebPluginHandle =
        WebPluginHandle(
            WebConfiguration(File("unused-web-test-data")),
            policy,
            WebReader(policy, transport, timeoutMillis),
            TavilyService(transport),
            readKey = { "synthetic-test-key" },
        )

    private suspend fun call(handle: WebPluginHandle, toolId: String, argument: String): Pair<ToolResultStatus, String> {
        val field = if (toolId == "web_search") "query" else "url"
        val result = handle.toolSources.single { it.definition.id == toolId }.execute(
            ModelToolCall("call", toolId, """{"$field":"$argument"}"""), context,
        ) { }
        val status = Json.parseToJsonElement(result.content).jsonObject["status"]!!.jsonPrimitive.content
        assertFalse(result.content.contains("synthetic-test-key"))
        return result.status to status
    }

    @Test fun fetchDeadlineReturnsTimeout() = runBlocking {
        val transport = Transport { _, _ ->
            delay(1000)
            page
        }
        assertEquals(ToolResultStatus.FAILED to "timeout", call(handle(transport, 20), "web_fetch", "https://example.com/"))
        assertEquals(1, transport.requests.size)
    }

    @Test fun searchAndExtractSocketTimeoutsReturnTimeout() = runBlocking {
        val search = Transport { _, _ ->
            delay(10)
            throw SocketTimeoutException()
        }
        assertEquals(ToolResultStatus.FAILED to "timeout", call(handle(search), "web_search", "public examples"))
        assertEquals("api.tavily.com", search.requests.single().url.host)

        val extract = Transport { _, index ->
            if (index == 1) page else {
                delay(10)
                throw SocketTimeoutException()
            }
        }
        assertEquals(ToolResultStatus.FAILED to "timeout", call(handle(extract), "web_extract", "https://example.com/article"))
        assertEquals(listOf("example.com", "api.tavily.com"), extract.requests.map { it.url.host })
    }

    @Test fun privateRedirectsNeverReachCloudOrPrivateAddress() = runBlocking {
        for (tool in listOf("web_fetch", "web_extract")) {
            for (destination in listOf("http://127.0.0.1/", "https://private.example.com/")) {
                val connected = mutableListOf<String>()
                val transport = Transport { request, _ ->
                    policy.resolvePublic(request.url.host)
                    connected += request.url.host
                    WebResponse(302, destination, null, byteArrayOf())
                }
                val (status, reason) = call(handle(transport), tool, "https://example.com/article")
                assertEquals(ToolResultStatus.FAILED, status)
                assertTrue(reason in setOf("restricted_url", "restricted_address"))
                assertEquals(listOf("example.com"), connected)
                assertTrue(transport.requests.none { it.url.host == "api.tavily.com" })
            }
        }
    }

    @Test fun serviceRedirectsAreNotFollowed() = runBlocking {
        for (tool in listOf("web_search", "web_extract")) {
            val transport = Transport { request, _ ->
                if (request.url.host == "example.com") page
                else WebResponse(302, "http://127.0.0.1/", null, byteArrayOf())
            }
            val input = if (tool == "web_search") "public examples" else "https://example.com/article"
            assertEquals(ToolResultStatus.FAILED to "service_error", call(handle(transport), tool, input))
            assertEquals(1, transport.requests.count { it.url.host == "api.tavily.com" })
            assertTrue(transport.requests.none { it.url.host == "127.0.0.1" })
        }
    }
}
