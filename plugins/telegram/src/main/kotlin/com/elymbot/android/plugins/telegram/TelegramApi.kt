package com.elymbot.android.plugins.telegram

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/** Errors deliberately exclude URLs, response bodies and credentials. */
internal class TelegramFailure(val code: Int = 0, val retryAfter: Long? = null) : IOException("Telegram request failed")

internal interface TelegramApi {
    suspend fun call(token: String, method: String, body: JsonObject = JsonObject(emptyMap()), file: File? = null, field: String? = null): kotlinx.serialization.json.JsonElement
    suspend fun download(token: String, path: String, output: OutputStream, limit: Long): Long
}

internal class HttpTelegramApi(private val calls: Call.Factory = OkHttpClient.Builder()
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .connectTimeout(15, TimeUnit.SECONDS).readTimeout(65, TimeUnit.SECONDS).build()) : TelegramApi {
    override suspend fun call(token: String, method: String, body: JsonObject, file: File?, field: String?): kotlinx.serialization.json.JsonElement {
        require(validTelegramToken(token) && method.matches(Regex("[A-Za-z]+")))
        val url = "https://api.telegram.org".toHttpUrl().newBuilder().addPathSegment("bot" + token).addPathSegment(method).build()
        val payload = if (file == null) body.toString().toRequestBody("application/json".toMediaType()) else {
            val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
            body.forEach { (k, v) -> builder.addFormDataPart(k, (v as? kotlinx.serialization.json.JsonPrimitive)?.content ?: v.toString()) }
            builder.addFormDataPart(requireNotNull(field), file.name, file.asRequestBody("application/octet-stream".toMediaType())).build()
        }
        val response = execute(Request.Builder().url(url).post(payload).build(), 8L * 1024 * 1024)
        val json = try { Json.parseToJsonElement(response.toString(Charsets.UTF_8)) as? JsonObject } catch (_: Exception) { null }
            ?: throw TelegramFailure()
        if (json.string("ok") != "true") throw TelegramFailure(json.string("error_code")?.toIntOrNull() ?: 0,
            json.obj("parameters")?.string("retry_after")?.toLongOrNull())
        return json["result"] ?: throw TelegramFailure()
    }

    override suspend fun download(token: String, path: String, output: OutputStream, limit: Long): Long {
        require(validTelegramToken(token) && path.split('/').all { it.matches(Regex("[A-Za-z0-9_.-]+")) && it != "." && it != ".." })
        val url = "https://api.telegram.org".toHttpUrl().newBuilder().addPathSegment("file").addPathSegment("bot" + token)
        path.split('/').forEach { url.addPathSegment(it) }
        val bytes = execute(Request.Builder().url(url.build()).build(), limit.coerceAtMost(20L * 1024 * 1024))
        output.write(bytes)
        return bytes.size.toLong()
    }

    private suspend fun execute(request: Request, limit: Long): ByteArray = suspendCancellableCoroutine { cont ->
        val call = calls.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(TelegramFailure())
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val bytes = response.use {
                        if (!it.isSuccessful) {
                            val retry = if (it.code == 429) {
                                val raw = it.peekBody(65536).string()
                                try {
                                    val error = Json.parseToJsonElement(raw) as? JsonObject
                                    error?.obj("parameters")?.string("retry_after")?.toLongOrNull()
                                        ?.takeIf { n -> n > 0 }?.coerceAtMost(1_000_000_000_000L)
                                } catch (_: Exception) { null }
                            } else null
                            throw TelegramFailure(it.code, retry)
                        }
                        val out = ByteArrayOutputStream()
                        val input = it.body.byteStream()
                        val buffer = ByteArray(8192)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > limit) throw TelegramFailure(413)
                            out.write(buffer, 0, n)
                        }
                        out.toByteArray()
                    }
                    if (cont.isActive) cont.resume(bytes)
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(if (e is TelegramFailure) e else TelegramFailure())
                }
            }
        })
    }
}

internal fun validTelegramToken(value: String): Boolean = value.length <= 256 &&
    value.matches(Regex("[0-9]{5,16}:[A-Za-z0-9_-]{20,128}"))
internal fun JsonObject.string(key: String): String? =
    (get(key) as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
internal fun JsonObject.obj(key: String): JsonObject? = get(key) as? JsonObject
