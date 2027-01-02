package com.elymbot.android.plugins.web

import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URI

internal data class ReadPage(val url: String, val status: String, val title: String = "", val text: String = "")

internal class WebReader(private val policy: PublicNetworkPolicy, private val transport: WebTransport, private val timeoutMillis: Long = 30000) {
    suspend fun read(url: String): ReadPage =
        withTimeoutOrNull(timeoutMillis) { readPage(url) } ?: throw WebFailure("timeout")

    private suspend fun readPage(url: String): ReadPage {
        var target = policy.validateUrl(url)
        repeat(5) { hop ->
            val response = transport.request(
                Request.Builder().url(target.toString()).header("Accept", "text/html,text/plain;q=0.9").build(),
                1024 * 1024,
            )
            if (response.status in setOf(301, 302, 303, 307, 308)) {
                if (hop == 4) throw WebFailure("redirect_limit")
                val location = response.location ?: throw WebFailure("invalid_redirect")
                val next = try { target.resolve(URI(location)) } catch (_: Exception) { throw WebFailure("invalid_redirect") }
                val checked = policy.validateUrl(next.toString())
                if (target.scheme.equals("https", true) && !checked.scheme.equals("https", true)) {
                    throw WebFailure("restricted_redirect")
                }
                target = checked
            } else {
                return extract(target.toString(), response)
            }
        }
        throw WebFailure("redirect_limit")
    }

    /** Check the public destination before disclosing it to the cloud provider. */
    suspend fun cloudTarget(url: String): String {
        val initial = policy.validateUrl(url, cloud = true)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { policy.resolvePublic(initial.host) }
        val page = read(initial.toString())
        if (page.status !in setOf("full_text", "insufficient_body", "dynamic_shell", "no_body")) {
            throw WebFailure("private_or_unavailable_url")
        }
        val target = policy.validateUrl(page.url, cloud = true)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { policy.resolvePublic(target.host) }
        return target.toString()
    }

    internal fun extract(url: String, response: WebResponse): ReadPage {
        if (response.status in setOf(401, 403, 407, 429)) return ReadPage(url, "access_restricted")
        if (response.status !in 200..299) return ReadPage(url, "http_" + response.status)
        val type = response.contentType?.substringBefore(';')?.trim()?.lowercase()
        if (type == "text/plain") {
            val text = response.body.toString(Charsets.UTF_8).trim().take(100000)
            return ReadPage(url, if (text.isBlank()) "no_body" else "full_text", text = text)
        }
        if (type !in setOf("text/html", "application/xhtml+xml")) return ReadPage(url, "unsupported_type")
        val document = Jsoup.parse(response.body.inputStream(), null, url)
        val title = document.title().take(300)
        val login = document.select("input[type=password]").isNotEmpty() ||
            Regex("(?i)^(sign in|log in|login|登录|登陆)(\\b|\\s|$)").containsMatchIn(title)
        if (login) return ReadPage(url, "login_required", title)
        val scripts = document.select("script").isNotEmpty()
        document.select("script,style,noscript,nav,footer,header,aside,form,svg,iframe,[hidden],[aria-hidden=true]").remove()
        val root = document.selectFirst("article") ?: document.selectFirst("main") ?: document.body()
        val text = root.wholeText().lineSequence()
            .map { it.trim().replace(Regex("[\\t ]+"), " ") }
            .filter { it.isNotBlank() }.joinToString("\n").take(100000)
        val status = when {
            text.length >= 100 -> "full_text"
            scripts -> "dynamic_shell"
            text.isBlank() -> "no_body"
            else -> "insufficient_body"
        }
        return ReadPage(url, status, title, text)
    }
}
