package com.elymbot.android.plugins.web

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetAddress

private fun address(vararg octets: Int): InetAddress = InetAddress.getByAddress(octets.map(Int::toByte).toByteArray())

private class FakeTransport(vararg replies: WebResponse) : WebTransport {
    private val responses = ArrayDeque(replies.toList())
    val requests = mutableListOf<Request>()
    override suspend fun request(request: Request, maxBytes: Int): WebResponse {
        requests += request
        return responses.removeFirst()
    }
}

private fun html(body: String) = WebResponse(200, null, "text/html", body.toByteArray())
private fun json(status: Int, body: String) = WebResponse(status, null, "application/json", body.toByteArray())
private val publicPolicy = PublicNetworkPolicy { listOf(address(8, 8, 8, 8)) }

class NetworkSecurityPolicyTest {
    @Test fun rejectsPrivateAndCredentialUrls() {
        val bad = listOf(
            "file:///etc/passwd", "http://127.0.0.1/", "https://localhost/",
            "https://a.local/", "https://user:pass@example.com/",
            "https://example.com/?api_key=abc", "https://example.com/#token",
            "https://example.com:8080/", "https://example.com/?token=abc",
        )
        bad.forEach { value ->
            try {
                publicPolicy.validateUrl(value)
                fail("Accepted restricted URL")
            } catch (_: WebFailure) { }
        }
        assertEquals("https", publicPolicy.validateUrl("https://example.com/article").scheme)
    }

    @Test fun rejectsAnyNonPublicDnsAnswer() {
        val bad = listOf(address(127, 0, 0, 1), address(10, 0, 0, 1), address(169, 254, 169, 254),
            address(100, 64, 0, 1), address(192, 168, 1, 1), address(198, 18, 0, 1))
        bad.forEach { blocked ->
            try {
                PublicNetworkPolicy { listOf(address(8, 8, 8, 8), blocked) }.resolvePublic("example.com")
                fail("Accepted restricted address")
            } catch (_: WebFailure) { }
        }
    }

    @Test fun cloudRejectsQueriesAndSignedPaths() {
        listOf("https://example.com/a?q=hello", "https://example.com/" + "a".repeat(32),
            "https://example.com/%61").forEach {
            try {
                publicPolicy.validateUrl(it, cloud = true)
                fail("Accepted private cloud URL")
            } catch (_: WebFailure) { }
        }
    }
}

class WebReaderTest {
    @Test fun extractsArticleAndClassifiesPages() {
        val reader = WebReader(publicPolicy, FakeTransport())
        val article = reader.extract("https://example.com/", html("<html><title>Article</title><nav>Menu</nav><article><p>" +
            "Readable article content. ".repeat(10) + "</p></article><script>secret()</script></html>"))
        assertEquals("full_text", article.status)
        assertEquals("Article", article.title)
        assertFalse(article.text.contains("Menu"))
        assertFalse(article.text.contains("secret()"))
        assertEquals("login_required", reader.extract(article.url, html("<form><input type=password></form>")).status)
        assertEquals("dynamic_shell", reader.extract(article.url, html("<div id=app></div><script>load()</script>")).status)
        assertEquals("no_body", reader.extract(article.url, html("<html><body></body></html>")).status)
        assertEquals("access_restricted", reader.extract(article.url, WebResponse(403, null, null, byteArrayOf())).status)
        assertEquals("unsupported_type", reader.extract(article.url, WebResponse(200, null, "application/pdf", byteArrayOf())).status)
    }

    @Test fun redirectsRevalidateAndLimit() = runBlocking {
        val transport = FakeTransport(WebResponse(302, "http://127.0.0.1/", null, byteArrayOf()))
        try {
            WebReader(publicPolicy, transport).read("https://example.com/")
            fail("Accepted private redirect")
        } catch (_: WebFailure) { }
        assertEquals(1, transport.requests.size)
        val loop = FakeTransport(*Array(5) { WebResponse(302, "/again", null, byteArrayOf()) })
        try {
            WebReader(publicPolicy, loop).read("https://example.com/")
            fail("Accepted redirect loop")
        } catch (error: WebFailure) {
            assertEquals("redirect_limit", error.reason)
        }
        assertEquals(5, loop.requests.size)
    }

    @Test fun cloudPreflightRejectsLoginAndValidatesRedirects() = runBlocking {
        val login = FakeTransport(html("<form><input type=password></form>"))
        try {
            WebReader(publicPolicy, login).cloudTarget("https://example.com/article")
            fail("Accepted login page")
        } catch (error: WebFailure) {
            assertEquals("private_or_unavailable_url", error.reason)
        }
        val redirect = FakeTransport(WebResponse(302, "/article", null, byteArrayOf()), html("<article>Public page</article>"))
        assertEquals("https://example.com/article", WebReader(publicPolicy, redirect).cloudTarget("https://example.com/start"))
    }

    @Test fun fetchWorksWithoutKeyAndDeclaresSeparateTools() = runBlocking {
        val transport = FakeTransport(html("<article>" + "Public text. ".repeat(12) + "</article>"))
        val dir = File("nonexistent-web-test-directory")
        val handle = WebPluginHandle(WebConfiguration(dir), publicPolicy, WebReader(publicPolicy, transport), TavilyService(transport))
        assertFalse(dir.exists())
        assertEquals(setOf("web_fetch", "web_search", "web_extract"), handle.toolSources.map { it.definition.id }.toSet())
        assertTrue(handle.toolDeclarations.first { it.toolId == "web_fetch" }.configurationKeys.isEmpty())
        assertEquals(setOf(TAVILY_KEY), handle.toolDeclarations.first { it.toolId == "web_search" }.configurationKeys)
        val tool = handle.toolSources.first { it.definition.id == "web_fetch" }
        val context = ToolExecutionContext("s", 1, "a", 1, ToolScope.MAIN_SESSION)
        val result = tool.execute(ModelToolCall("c", "web_fetch", """{"url":"https://example.com/"}"""), context) { }
        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertTrue(result.content.contains("full_text"))
        assertNull(transport.requests.single().header("Authorization"))
        assertFalse(dir.exists())
        handle.close()
    }

    @Test fun publicWebsiteWhenExplicitlyEnabled() = runBlocking {
        org.junit.Assume.assumeTrue(System.getenv("ELYMBOT_WEB_LIVE_TEST") == "1")
        val page = WebReader(PublicNetworkPolicy(), PublicHttpTransport(PublicNetworkPolicy()))
            .read("https://example.com/")
        assertTrue(page.text.isNotBlank())
        assertEquals("https://example.com/", page.url)
    }
}

class TavilyServiceTest {
    @Test fun credentialsAreRejectedBeforeAnyTransportRequest() = runBlocking {
        val transport = FakeTransport()
        val service = TavilyService(transport)
        val queries = listOf(
            "password=secret123", """{"api_key":"abc123"}""", "Authorization: Bearer abcdef123456",
            "Bearer abcdef123456", "access_token=abc", "client_secret: example",
            "sk-abcdefghijklmnop", "ghp_abcdefghijklmnop", "test-key",
            "https://example.com/private", "example.com/private", "-----BEGIN PRIVATE KEY-----",
            "eyJabcdefgh.abcdefghijk.abcdefghijk",
        )
        for (query in queries) {
            try {
                service.search(query, "test-key")
                fail("Expected restricted input")
            } catch (error: WebFailure) {
                assertEquals("restricted_input", error.reason)
            }
        }
        assertTrue(transport.requests.isEmpty())
        val allowed = FakeTransport(json(200, """{"results":[]}"""))
        TavilyService(allowed).search("Kotlin password manager design site:example.com", "test-key")
        assertEquals(1, allowed.requests.size)
    }
    @Test fun searchAndExtractKeepTypesAndCredentialsSeparate() = runBlocking {
        val transport = FakeTransport(
            json(200, """{"results":[{"url":"https://example.com","title":"Title","content":"summary test-key"}]}"""),
            json(200, """{"results":[{"url":"https://example.com","raw_content":"full text"}],"failed_results":[{"url":"https://example.org","error":"test-key"}]}"""),
        )
        val service = TavilyService(transport)
        val search = service.search("query", "test-key").toString()
        assertTrue(search.contains("search_summary"))
        assertFalse(search.contains("test-key"))
        assertEquals("Bearer test-key", transport.requests[0].header("Authorization"))
        assertEquals("https://api.tavily.com/search", transport.requests[0].url.toString())
        val extract = service.extract("https://example.com", "test-key").toString()
        assertTrue(extract.contains("partial_success"))
        assertTrue(extract.contains("full text"))
        assertFalse(extract.contains("test-key"))
        assertEquals("https://api.tavily.com/extract", transport.requests[1].url.toString())
    }

    @Test fun mapsServiceErrorsAndEmptyResults() = runBlocking {
        for ((status, reason) in listOf(401 to "invalid_key", 402 to "quota_exhausted", 432 to "quota_exhausted", 433 to "quota_exhausted", 429 to "rate_limited", 500 to "service_error")) {
            try {
                TavilyService(FakeTransport(json(status, "sensitive server message"))).search("query", "test-key")
                fail("Expected service error")
            } catch (error: WebFailure) {
                assertEquals(reason, error.reason)
            }
        }
        val result = TavilyService(FakeTransport(json(200, """{"results":[]}"""))).search("query", "test-key")
        assertTrue(result.toString().contains("empty_results"))
    }
}
