package com.elymbot.android.plugins.web

import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Fixed authenticated service endpoints. DNS and TLS use the system defaults, including
 * VPN resolution. User-supplied webpage URLs never pass through this transport.
 */
internal class TavilyHttpTransport : WebTransport {
    internal val client = OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(20, TimeUnit.SECONDS)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    override suspend fun request(request: Request, maxBytes: Int): WebResponse {
        if (!isTavilyRequestAllowed(request)) throw WebFailure("restricted_service")
        return client.executeBounded(request, maxBytes)
    }
}

/** Reject alternate hosts, ports, paths, methods and caller-supplied routing headers. */
internal fun isTavilyRequestAllowed(request: Request): Boolean {
    val url = request.url
    if (url.scheme != "https" || url.host != "api.tavily.com" || url.port != 443 ||
        url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null
    ) return false
    val methodAllowed = when (url.encodedPath) {
        "/usage" -> request.method == "GET" && request.body == null
        "/search", "/extract" -> request.method == "POST" && request.body != null
        else -> false
    }
    if (!methodAllowed || request.headers.names().any {
            !it.equals("Authorization", ignoreCase = true) && !it.equals("Content-Type", ignoreCase = true)
        }
    ) return false
    val authorization = request.headers.values("Authorization").singleOrNull() ?: return false
    val key = authorization.removePrefix("Bearer ")
    return authorization.startsWith("Bearer ") && key.isNotEmpty() && key.none(Char::isWhitespace)
}
