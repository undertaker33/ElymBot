package com.elymbot.android.plugins.wechat

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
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
import okhttp3.Response

internal const val ILINK_BASE = "https://ilinkai.weixin.qq.com"
internal const val CDN_BASE = "https://novac2c.cdn.weixin.qq.com/c2c"
internal const val MAX_IMAGE_BYTES = 20 * 1024 * 1024
private const val MAX_JSON_BYTES = 8 * 1024 * 1024

/** Never include response bodies, URLs, tokens, or request data in errors. */
internal class WechatHttpFailure(val status: Int? = null, val timedOut: Boolean = false) :
    IOException("WeChat transport failed")

internal class WechatResponse(val bytes: ByteArray, val encryptedParam: String?)

internal interface WechatTransport {
    suspend fun api(
        base: String,
        path: String,
        token: String?,
        body: JsonObject? = null,
        query: Map<String, String> = emptyMap(),
        timeoutMs: Long = 15_000,
    ): JsonObject

    suspend fun cdn(url: String, body: ByteArray? = null): WechatResponse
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

internal class OkHttpWechatTransport : WechatTransport {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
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
            Json.parseToJsonElement(response.bytes.toString(Charsets.UTF_8)) as? JsonObject
                ?: throw WechatHttpFailure()
        } catch (_: IllegalArgumentException) {
            throw WechatHttpFailure()
        }
    }

    override suspend fun cdn(url: String, body: ByteArray?): WechatResponse {
        if (!trustedWechatUrl(url)) throw WechatHttpFailure()
        val request = Request.Builder().url(url)
        if (body != null) request.post(body.toRequestBody("application/octet-stream".toMediaType()))
        return execute(request.build(), MAX_IMAGE_BYTES + 16, 45_000)
    }

    private suspend fun execute(request: Request, limit: Int, timeoutMs: Long): WechatResponse =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            call.timeout().timeout(timeoutMs.coerceIn(1_000, 60_000), TimeUnit.MILLISECONDS)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(
                        WechatHttpFailure(timedOut = e is InterruptedIOException),
                    )
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            if (!it.isSuccessful) throw WechatHttpFailure(it.code)
                            val body = it.body
                            if (body.contentLength() > limit) throw WechatHttpFailure()
                            val output = ByteArrayOutputStream()
                            body.byteStream().use { input ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    if (output.size().toLong() + count > limit) throw WechatHttpFailure()
                                    output.write(buffer, 0, count)
                                }
                            }
                            WechatResponse(output.toByteArray(), it.header("x-encrypted-param"))
                        }
                    } catch (failure: WechatHttpFailure) {
                        if (continuation.isActive) continuation.resumeWithException(failure)
                        return
                    } catch (failure: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(
                            WechatHttpFailure(timedOut = failure is InterruptedIOException),
                        )
                        return
                    }
                    if (continuation.isActive) continuation.resume(result)
                }
            })
        }
}

internal fun baseInfo(): JsonObject = buildJsonObject {
    put("channel_version", "2.4.10")
    put("bot_agent", "ElymBot/1.0")
}
