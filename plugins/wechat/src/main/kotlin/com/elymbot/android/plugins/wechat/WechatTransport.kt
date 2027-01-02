package com.elymbot.android.plugins.wechat

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.File
import java.io.OutputStream
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response

internal const val ILINK_BASE = "https://ilinkai.weixin.qq.com"
internal const val CDN_BASE = "https://novac2c.cdn.weixin.qq.com/c2c"
private const val MAX_JSON_BYTES = 8 * 1024 * 1024

/** Never include response bodies, URLs, tokens, or request data in errors. */
internal class WechatHttpFailure(val status: Int? = null, val timedOut: Boolean = false) :
    IOException("WeChat transport failed")

internal interface WechatTransport {
    suspend fun api(
        base: String,
        path: String,
        token: String?,
        body: JsonObject? = null,
        query: Map<String, String> = emptyMap(),
        timeoutMs: Long = 15_000,
    ): JsonObject

    suspend fun download(url: String, output: OutputStream, maxBytes: Long)
    suspend fun upload(url: String, ciphertext: File): String
}

internal fun trustedWechatUrl(value: String): Boolean = try {
    val uri = URI(value)
    val host = uri.host?.lowercase()
    uri.scheme == "https" && uri.rawUserInfo == null && (uri.port == -1 || uri.port == 443) &&
        host != null && (host == "weixin.qq.com" || host.endsWith(".weixin.qq.com")) &&
        uri.rawFragment == null
} catch (_: Exception) {
    false
}

/** Media URLs may only use the official Weixin CDN domain. */
internal fun trustedWechatCdnUrl(value: String): Boolean = try {
    val host = URI(value).host?.lowercase()
    trustedWechatUrl(value) && host != null && host.endsWith(".cdn.weixin.qq.com")
} catch (_: Exception) {
    false
}

internal class OkHttpWechatTransport(private val calls: Call.Factory = defaultCalls()) : WechatTransport {
    private val random = SecureRandom()

    override suspend fun api(
        base: String,
        path: String,
        token: String?,
        body: JsonObject?,
        query: Map<String, String>,
        timeoutMs: Long,
    ): JsonObject {
        if (!trustedWechatUrl(base)) throw WechatHttpFailure()
        val url = (base.trimEnd('/') + "/" + path).toHttpUrl().newBuilder().apply {
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val uin = java.nio.ByteBuffer.wrap(ByteArray(4).also(random::nextBytes)).int.toLong() and 0xffffffffL
        val request = Request.Builder().url(url)
            .header("iLink-App-Id", "bot")
            .header("iLink-App-ClientVersion", "132106")
            .header("AuthorizationType", "ilink_bot_token")
            .header("X-WECHAT-UIN", Base64.getEncoder().encodeToString(uin.toString().toByteArray()))
        if (token != null) request.header("Authorization", "Bearer $token")
        if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
        val response = execute(request.build(), MAX_JSON_BYTES, timeoutMs)
        return try {
            Json.parseToJsonElement(response.toString(Charsets.UTF_8)) as? JsonObject
                ?: throw WechatHttpFailure()
        } catch (_: IllegalArgumentException) {
            throw WechatHttpFailure()
        }
    }

    override suspend fun download(url: String, output: OutputStream, maxBytes: Long) {
        if (!trustedWechatCdnUrl(url)) throw WechatHttpFailure()
        transfer(Request.Builder().url(url).build(), output, maxBytes, 180_000)
    }

    override suspend fun upload(url: String, ciphertext: File): String {
        if (!trustedWechatCdnUrl(url)) throw WechatHttpFailure()
        val request = Request.Builder().url(url)
            .post(ciphertext.asRequestBody("application/octet-stream".toMediaType())).build()
        val discard = object : OutputStream() { override fun write(value: Int) = Unit }
        return transfer(request, discard, 65536, 180_000)
            ?.takeIf { it.isNotBlank() && it.length <= 65536 } ?: throw WechatHttpFailure()
    }

    private suspend fun execute(request: Request, limit: Int, timeoutMs: Long): ByteArray {
        val output = ByteArrayOutputStream()
        transfer(request, output, limit.toLong(), timeoutMs)
        return output.toByteArray()
    }

    private suspend fun transfer(request: Request, output: OutputStream, limit: Long, timeoutMs: Long): String? {
        val call = try {
            calls.newCall(request).also { it.timeout().timeout(timeoutMs.coerceIn(1_000, 180_000), TimeUnit.MILLISECONDS) }
        } catch (_: Exception) {
            throw WechatHttpFailure()
        }
        val finished = CompletableDeferred<Unit>()
        return try {
            suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            val callback = object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    try {
                        if (continuation.isActive) continuation.resumeWithException(
                            WechatHttpFailure(timedOut = e is InterruptedIOException),
                        )
                    } finally {
                        finished.complete(Unit)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result =
                        response.use {
                            if (!it.isSuccessful) throw WechatHttpFailure(it.code)
                            val body = it.body
                            if (body.contentLength() > limit) throw MediaLimitExceeded()
                            val bounded = LimitedMediaOutput(output, limit)
                            body.byteStream().use { input ->
                                val buffer = ByteArray(8192)
                                try {
                                    while (true) {
                                        if (call.isCanceled()) throw WechatHttpFailure()
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        bounded.write(buffer, 0, count)
                                    }
                                } finally {
                                    buffer.fill(0)
                                }
                            }
                            it.header("x-encrypted-param")
                        }
                        if (continuation.isActive) continuation.resume(result)
                    } catch (failure: Throwable) {
                        if (continuation.isActive) continuation.resumeWithException(when (failure) {
                            is MediaLimitExceeded, is WechatHttpFailure -> failure
                            is Exception -> WechatHttpFailure(timedOut = failure is InterruptedIOException)
                            else -> failure
                        })
                    } finally {
                        finished.complete(Unit)
                    }
                }
            }
            try {
                call.enqueue(callback)
            } catch (failure: Throwable) {
                finished.complete(Unit)
                if (continuation.isActive) continuation.resumeWithException(
                    if (failure is Exception) WechatHttpFailure() else failure,
                )
            }
        }
        } finally {
            // Cancellation must finish the callback before the caller closes its output or file.
            withContext(NonCancellable) { finished.await() }
        }
    }

    private companion object {
        fun defaultCalls(): Call.Factory = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}

internal fun baseInfo(): JsonObject = buildJsonObject {
    put("channel_version", "2.4.10")
    put("bot_agent", "ElymBot/1.0")
}
