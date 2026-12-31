package com.elymbot.android.plugins.heybox

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Authenticator
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

internal sealed interface HeyboxImageResult {
    data class Available(val image: ModelContentPart.Image) : HeyboxImageResult
    data object Unavailable : HeyboxImageResult
    data object RateLimited : HeyboxImageResult
}

internal interface HeyboxImageFetcher {
    suspend fun fetch(url: String): HeyboxImageResult
    fun resumeAfterLogin() = Unit
    fun close()
}

/** Reject URL canonicalization and every non-200 response before OkHttp can follow it. */
internal object HeyboxImageRequests {
    class Rejected(val status: Int) : IOException("Image response rejected")

    fun checked(raw: String): Request? {
        if (HeyboxImageUrlPolicy.inspect(raw).reason != null) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val request = runCatching { Request.Builder().url(raw).get().build() }.getOrNull() ?: return null
        if (request.url.encodedPath != uri.rawPath || request.url.encodedQuery != uri.rawQuery) return null
        return request
    }

    fun singleResponse(response: Response): Response {
        if (response.code == 200) return response
        val status = response.code
        response.close()
        throw Rejected(status)
    }

    fun validImage(width: Int, height: Int, mime: String, type: String): Boolean =
        width in 64..40_000 && height in 64..40_000 && width.toLong() * height <= 20_000_000 &&
            mime.startsWith("image/") && (mime == type || (mime == "image/jpeg" && type == "image/jpg"))
}

internal class HeyboxImageRateLimit {
    private val limited = AtomicBoolean(false)
    fun isLimited() = limited.get()
    fun observe(status: Int) { if (status == 429) limited.set(true) }
    fun resumeAfterLogin() { limited.set(false) }
}

/** An image address must come from the checked post DOM. This client never sends cookies. */
internal class HeyboxPublicImages : HeyboxImageFetcher {
    private val rateLimit = HeyboxImageRateLimit()
    private val client = OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        // Network interceptors run before OkHttp's follow-up handling, including 503 Retry-After.
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            rateLimit.observe(response.code)
            HeyboxImageRequests.singleResponse(response)
        }
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    override suspend fun fetch(url: String): HeyboxImageResult {
        if (rateLimit.isLimited()) return HeyboxImageResult.RateLimited
        val request = HeyboxImageRequests.checked(url) ?: return HeyboxImageResult.Unavailable
        val response = suspendCancellableCoroutine<Download> { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val result = if (rateLimit.isLimited() || (e is HeyboxImageRequests.Rejected && e.status == 429)) Download.Limited
                        else Download.Missing
                    if (continuation.isActive) continuation.resume(result)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use { read(it) }
                    } catch (_: Exception) {
                        Download.Missing
                    }
                    if (continuation.isActive) continuation.resume(result)
                }
            })
        }
        return when (response) {
            Download.Limited -> { rateLimit.observe(429); HeyboxImageResult.RateLimited }
            Download.Missing -> HeyboxImageResult.Unavailable
            is Download.Bytes -> withContext(Dispatchers.Default) { decode(response.value, response.type) }
        }
    }

    override fun resumeAfterLogin() { rateLimit.resumeAfterLogin() }

    private sealed interface Download {
        data class Bytes(val value: ByteArray, val type: String) : Download
        data object Missing : Download
        data object Limited : Download
    }

    private fun read(response: Response): Download {
        if (response.code == 429) return Download.Limited
        if (response.code != 200) return Download.Missing
        val body = response.body ?: return Download.Missing
        val type = body.contentType()?.toString()?.substringBefore(';')?.lowercase().orEmpty()
        if (!type.startsWith("image/") || body.contentLength() > MAX_BYTES) return Download.Missing
        val bytes = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (bytes.size() + count > MAX_BYTES) return Download.Missing
                bytes.write(buffer, 0, count)
            }
        }
        return Download.Bytes(bytes.toByteArray(), type)
    }

    private fun decode(bytes: ByteArray, type: String): HeyboxImageResult {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        val mime = bounds.outMimeType.orEmpty().lowercase()
        if (!HeyboxImageRequests.validImage(width, height, mime, type)) return HeyboxImageResult.Unavailable
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = 1
            while (width.toLong() * height / inSampleSize / inSampleSize > 4_000_000) inSampleSize *= 2
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return HeyboxImageResult.Unavailable
        try {
            val output = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            try {
                Canvas(output).apply { drawColor(Color.WHITE); drawBitmap(bitmap, 0f, 0f, null) }
                val encoded = ByteArrayOutputStream()
                if (!output.compress(Bitmap.CompressFormat.JPEG, 88, encoded) || encoded.size() > MAX_BYTES) {
                    return HeyboxImageResult.Unavailable
                }
                return HeyboxImageResult.Available(ModelContentPart.Image(encoded.toByteArray(), "image/jpeg"))
            } finally {
                output.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }

    override fun close() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private companion object { const val MAX_BYTES = 12 * 1024 * 1024 }
}

/** Images are never persisted or returned through tool text. */
internal class HeyboxImageStore(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val ttlMillis: Long = 90_000,
) {
    private data class Key(
        val installation: ToolInstallationIdentity?,
        val account: String,
        val session: String,
        val turn: Long,
        val attempt: String,
        val execution: String,
        val historyBound: Long,
        val scope: String,
        val publicScope: String?,
        val publicTools: Set<String>?,
        val messageId: String?,
        val step: Int,
        val ordinal: Int,
        val callId: String,
        val name: String,
        val argumentsHash: String,
    )
    private data class Entry(val expires: Long, val images: List<ModelContentPart.Image>)
    private val entries = linkedMapOf<Key, Entry>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var expiry: Job? = null
    private var closed = false

    private fun key(account: String, call: ModelToolCall, context: ToolExecutionContext): Key = Key(
        context.installationIdentity, account,
        context.sessionId, context.turnSequence, context.attemptId, context.executionId,
        context.historyUpperBoundExclusive, context.scope.name, context.publicScopeId,
        context.publicAllowedToolIds?.toSet(), context.inputMessage?.messageId,
        context.toolStepOrdinal, context.toolCallOrdinal, call.callId, call.name,
        MessageDigest.getInstance("SHA-256").digest(call.argumentsJson.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) },
    )

    @Synchronized fun put(account: String, call: ModelToolCall, context: ToolExecutionContext, images: List<ModelContentPart.Image>) {
        if (closed || images.isEmpty()) return
        require(images.size <= 4 && images.all { it.bytes.isNotEmpty() && it.bytes.size <= 12 * 1024 * 1024 } &&
            images.sumOf { it.bytes.size.toLong() } <= 20L * 1024 * 1024)
        prune()
        val k = key(account, call, context)
        entries.remove(k)?.wipe()
        entries[k] = Entry(now() + ttlMillis, images.map { it.copy(bytes = it.bytes.copyOf()) })
        while (entries.size > 8 || entries.values.sumOf { e -> e.images.sumOf { it.bytes.size.toLong() } } > 32L * 1024 * 1024) {
            entries.remove(entries.keys.first())?.wipe()
        }
        schedule()
    }

    @Synchronized fun get(account: String, call: ModelToolCall, context: ToolExecutionContext): List<ModelContentPart.Image> {
        if (closed) return emptyList()
        prune()
        return entries[key(account, call, context)]?.images?.map { it.copy(bytes = it.bytes.copyOf()) }.orEmpty()
    }

    @Synchronized fun contains(account: String, call: ModelToolCall, context: ToolExecutionContext): Boolean {
        if (closed) return false
        prune()
        return entries[key(account, call, context)]?.images?.isNotEmpty() == true
    }

    @Synchronized fun clear() {
        expiry?.cancel()
        expiry = null
        entries.values.forEach { it.wipe() }
        entries.clear()
    }

    @Synchronized fun close() {
        closed = true
        clear()
        scope.cancel()
    }

    private fun Entry.wipe() = images.forEach { it.bytes.fill(0) }
    private fun prune() {
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (entry.expires <= now()) { entry.wipe(); iterator.remove() }
        }
    }

    private fun schedule() {
        if (expiry?.isActive == true) return
        expiry = scope.launch {
            while (true) {
                val wait = synchronized(this@HeyboxImageStore) {
                    prune()
                    entries.values.minOfOrNull { (it.expires - now()).coerceAtLeast(1) }.also {
                        if (it == null) expiry = null
                    }
                } ?: break
                delay(wait)
            }
        }
    }
}
