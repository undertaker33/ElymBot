package com.elymbot.android.plugins.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Request
import okio.Buffer
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.Paths

/**
 * Explicitly opt-in. The key is read only inside the test JVM. No raw responses or
 * exception messages are emitted. This test makes one search and one extract.
 */
class TavilyLiveTest {
    @Test fun publicSearchAndExtract() = runBlocking {
        assumeTrue(System.getenv("ELYMBOT_TAVILY_LIVE") == "1")
        val key = try {
            val path = Paths.get(System.getenv("ELYMBOT_TAVILY_KEY_FILE") ?: error("missing"))
            require(Files.isRegularFile(path) && Files.size(path) in 1..1024)
            val lines = Files.readAllLines(path, Charsets.UTF_8)
            require(lines.size == 1)
            lines.single().trim().also { value ->
                require(value.length in 1..512 && value.all { it in '!'..'~' })
            }
        } catch (_: Exception) {
            throw AssertionError("live_key_file_unavailable")
        }
        val service = TavilyService(OfficialSingleRequestTransport())
        val search = summarize(key) { service.search("IANA Example Domains", key) }
        val extract = summarize(key) { service.extract("https://www.iana.org/help/example-domains", key) }
        println("TAVILY_LIVE_SEARCH " + search.description())
        println("TAVILY_LIVE_EXTRACT " + extract.description())
        if (!search.success || !extract.success) throw AssertionError("live_service_failure; see sanitized categories")
    }

    private data class Summary(val category: String, val count: Int = 0, val domains: List<String> = emptyList()) {
        val success get() = category == "success" && count > 0
        fun description() = "category=" + category + " count=" + count + " domains=" + domains.joinToString(",")
    }

    private suspend fun summarize(key: String, action: suspend () -> JsonObject): Summary {
        return try {
            val response = action()
            val results = response["results"] as? JsonArray ?: return Summary("invalid_service_response")
            val domains = results.mapNotNull { item ->
                val url = (((item as? JsonObject)?.get("url")) as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return@mapNotNull null
                host.takeIf { it.matches(Regex("[a-z0-9.-]{1,253}")) && !it.contains(key, ignoreCase = true) }
            }.distinct().take(5)
            val status = (response["status"] as? JsonPrimitive)?.contentOrNull
            val category = when {
                status == "partial_success" -> "partial_success"
                status == "success" && results.isNotEmpty() -> "success"
                status == "empty_results" -> "empty_results"
                status == "partial_failure" -> "partial_failure"
                else -> "invalid_service_response"
            }
            Summary(category, results.size, domains)
        } catch (failure: WebFailure) {
            val allowed = setOf("invalid_key", "quota_exhausted", "rate_limited", "service_unavailable",
                "service_error", "invalid_service_response", "response_too_large", "restricted_input", "restricted_address")
            Summary(failure.reason.takeIf { it in allowed } ?: "transport_error")
        } catch (_: InterruptedIOException) {
            Summary("timeout")
        } catch (_: UnknownHostException) {
            Summary("dns_failed")
        } catch (_: Exception) {
            Summary("transport_error")
        }
    }

    /**
     * Test-only transport pins the destination to the official HTTPS endpoint.
     * Streaming POST and disabled redirects avoid HTTP replay and credential forwarding.
     */
    private class OfficialSingleRequestTransport : WebTransport {
        override suspend fun request(request: Request, maxBytes: Int): WebResponse = withContext(Dispatchers.IO) {
            val url = request.url
            if (url.scheme != "https" || url.host != "api.tavily.com" || url.port != 443 ||
                url.encodedPath !in setOf("/search", "/extract") || url.query != null ||
                url.username.isNotEmpty() || url.password.isNotEmpty() || request.method != "POST"
            ) throw WebFailure("restricted_input")
            val authorization = request.header("Authorization") ?: throw WebFailure("restricted_input")
            val body = request.body ?: throw WebFailure("restricted_input")
            val buffer = Buffer()
            body.writeTo(buffer)
            val bytes = buffer.readByteArray()
            val connection = url.toUrl().openConnection(Proxy.NO_PROXY) as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 8000
                connection.readTimeout = 20000
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Authorization", authorization)
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
                val status = connection.responseCode
                val output = ByteArrayOutputStream()
                if (status in 200..299) {
                    connection.inputStream.use { input ->
                        val chunk = ByteArray(8192)
                        while (true) {
                            val count = input.read(chunk)
                            if (count < 0) break
                            if (output.size() + count > maxBytes) throw WebFailure("response_too_large")
                            output.write(chunk, 0, count)
                        }
                    }
                }
                WebResponse(status, null, null, output.toByteArray())
            } finally {
                connection.disconnect()
            }
        }
    }
}
