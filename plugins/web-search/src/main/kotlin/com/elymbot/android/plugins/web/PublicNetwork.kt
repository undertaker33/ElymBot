package com.elymbot.android.plugins.web

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class WebFailure(val reason: String) : IOException(reason)

/** Resolve and check every address used by the connection, including each redirect. */
internal class PublicNetworkPolicy(private val resolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }) {
    fun validateUrl(value: String, cloud: Boolean = false): URI {
        if (value.length > 2048 || value.any { it.isISOControl() || it == '\\' }) throw WebFailure("invalid_url")
        val uri = try { URI(value) } catch (_: Exception) { throw WebFailure("invalid_url") }
        val host = uri.host?.lowercase()?.trimEnd('.') ?: throw WebFailure("invalid_url")
        if (uri.scheme?.lowercase() !in setOf("https", "http") || uri.rawUserInfo != null ||
            uri.port !in setOf(-1, 80, 443) || ':' in host ||
            host.split('.').size < 2 || !host.matches(Regex("[a-z0-9.-]+")) ||
            host.substringAfterLast('.').none { it in 'a'..'z' } ||
            host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") ||
            uri.rawFragment != null
        ) throw WebFailure("restricted_url")
        val sensitive = Regex("(?i)(token|secret|password|passwd|api.?key|credential|signature|authorization|session|access.?key|bearer|[?&](key|sig|auth|jwt|code)=)")
        val decoded = try { java.net.URLDecoder.decode(value, "UTF-8") } catch (_: Exception) { throw WebFailure("invalid_url") }
        if (sensitive.containsMatchIn(decoded)) throw WebFailure("restricted_url")
        if (cloud && (uri.rawQuery != null || '%' in uri.rawPath.orEmpty() ||
                uri.rawPath.orEmpty().split('/').any { it.length >= 32 || it.lowercase() in setOf("private", "share", "invite", "signed", "auth", "login", "account") })) {
            throw WebFailure("private_or_signed_url")
        }
        return uri
    }

    fun resolvePublic(host: String): List<InetAddress> {
        val addresses = resolver(host)
        if (addresses.isEmpty() || addresses.any { !isPublic(it) }) throw WebFailure("restricted_address")
        return addresses
    }

    private fun isPublic(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        val bytes = address.address.map { it.toInt() and 255 }
        return when (address) {
            is Inet4Address -> {
                val a = bytes[0]
                val b = bytes[1]
                val c = bytes[2]
                a !in listOf(0, 10, 127) && a < 224 &&
                    !(a == 100 && b in 64..127) && !(a == 169 && b == 254) &&
                    !(a == 172 && b in 16..31) && !(a == 192 && (b == 168 || b == 0 || b == 88 && c == 99)) &&
                    !(a == 198 && (b in 18..19 || b == 51 && c == 100)) &&
                    !(a == 203 && b == 0 && c == 113)
            }
            is Inet6Address -> (bytes[0] and 0xe0) == 0x20 &&
                !(bytes[0] == 0x20 && bytes[1] == 0x02) &&
                !(bytes[0] == 0x20 && bytes[1] == 0x01 &&
                    (bytes[2] == 0 && bytes[3] == 0 || bytes[2] == 0x0d && bytes[3] == 0xb8))
            else -> false
        }
    }
}

internal data class WebResponse(val status: Int, val location: String?, val contentType: String?, val body: ByteArray)

internal interface WebTransport {
    suspend fun request(request: Request, maxBytes: Int): WebResponse
}

internal class PublicHttpTransport(policy: PublicNetworkPolicy) : WebTransport {
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .cookieJar(CookieJar.NO_COOKIES)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = policy.resolvePublic(hostname)
        })
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(20, TimeUnit.SECONDS)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    override suspend fun request(request: Request, maxBytes: Int): WebResponse = client.executeBounded(request, maxBytes)
}

/** Reads a bounded response and propagates coroutine cancellation to the HTTP call. */
internal suspend fun OkHttpClient.executeBounded(request: Request, maxBytes: Int): WebResponse =
        suspendCancellableCoroutine { continuation ->
            val call = newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use {
                            val body = it.body
                            if (body.contentLength() > maxBytes) throw WebFailure("response_too_large")
                            val output = ByteArrayOutputStream()
                            body.byteStream().use { input ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    if (output.size() + count > maxBytes) throw WebFailure("response_too_large")
                                    output.write(buffer, 0, count)
                                }
                            }
                            WebResponse(it.code, it.header("Location"), it.header("Content-Type"), output.toByteArray())
                        }
                        if (continuation.isActive) continuation.resume(result)
                    } catch (error: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            })
        }
