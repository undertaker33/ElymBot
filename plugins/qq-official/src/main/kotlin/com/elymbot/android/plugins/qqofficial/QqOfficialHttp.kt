package com.elymbot.android.plugins.qqofficial

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.InternalCoroutinesApi
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal data class QqOfficialHttpResponse(
    val statusCode: Int,
    val headers: Headers,
    val body: ByteArray,
)

internal sealed class QqOfficialHttpFailure : IOException() {
    data object Timeout : QqOfficialHttpFailure()
    data object Network : QqOfficialHttpFailure()
    data object ResponseTooLarge : QqOfficialHttpFailure()
    data object InvalidResponse : QqOfficialHttpFailure()
}

/** Direct HTTPS client with redirect following disabled and a hard response-size bound. */
internal class QqOfficialHttp(
    private val client: OkHttpClient = defaultClient(),
) {
    fun close() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    suspend fun execute(
        request: Request,
        maxResponseBytes: Int,
        timeoutSeconds: Long = DEFAULT_CALL_TIMEOUT_SECONDS,
    ): QqOfficialHttpResponse {
        require(maxResponseBytes in 1..MAX_RESPONSE_BYTES)
        require(timeoutSeconds in 1..MAX_CALL_TIMEOUT_SECONDS)
        return awaitResponse(client.newCall(request), maxResponseBytes, timeoutSeconds)
    }

    suspend fun download(
        request: Request,
        destination: OutputStream,
        maxBytes: Long,
        timeoutSeconds: Long = DEFAULT_CALL_TIMEOUT_SECONDS,
    ): DownloadResult {
        require(maxBytes > 0)
        require(timeoutSeconds in 1..MAX_CALL_TIMEOUT_SECONDS)
        return awaitDownload(client.newCall(request), destination, maxBytes, timeoutSeconds)
    }

    @OptIn(InternalCoroutinesApi::class)
    private suspend fun awaitResponse(call: Call, maxBytes: Int, timeoutSeconds: Long): QqOfficialHttpResponse =
        suspendCancellableCoroutine { continuation ->
            call.timeout().timeout(timeoutSeconds, TimeUnit.SECONDS)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val failure = if (e is SocketTimeoutException) QqOfficialHttpFailure.Timeout
                    else QqOfficialHttpFailure.Network
                    val token = continuation.tryResumeWithException(failure)
                    if (token != null) continuation.completeResume(token)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            val body = it.body?.byteStream()?.use { stream -> stream.readBounded(maxBytes) }
                                ?: ByteArray(0)
                            QqOfficialHttpResponse(it.code, it.headers, body)
                        }
                    } catch (e: QqOfficialHttpFailure) {
                        val token = continuation.tryResumeWithException(e)
                        if (token != null) continuation.completeResume(token)
                        return
                    } catch (_: Exception) {
                        val token = continuation.tryResumeWithException(QqOfficialHttpFailure.InvalidResponse)
                        if (token != null) continuation.completeResume(token)
                        return
                    }
                    val token = continuation.tryResume(result)
                    if (token != null) continuation.completeResume(token)
                }
            })
        }

    @OptIn(InternalCoroutinesApi::class)
    private suspend fun awaitDownload(
        call: Call,
        destination: OutputStream,
        maxBytes: Long,
        timeoutSeconds: Long,
    ): DownloadResult = suspendCancellableCoroutine { continuation ->
        call.timeout().timeout(timeoutSeconds, TimeUnit.SECONDS)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                val failure = if (e is SocketTimeoutException) QqOfficialHttpFailure.Timeout
                else QqOfficialHttpFailure.Network
                val token = continuation.tryResumeWithException(failure)
                if (token != null) continuation.completeResume(token)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use {
                        if (it.code !in 200..299) return@use DownloadResult.HttpFailure(it.code)
                        val body = it.body ?: return@use DownloadResult.Copied(0L, null)
                        if (body.contentLength() > maxBytes) return@use DownloadResult.TooLarge
                        val size = body.byteStream().use { stream -> stream.copyBoundedTo(destination, maxBytes) }
                        if (size == null) DownloadResult.TooLarge
                        else DownloadResult.Copied(size, body.contentType()?.toString())
                    }
                } catch (_: Exception) {
                    DownloadResult.HttpFailure(0)
                }
                val token = continuation.tryResume(result)
                if (token != null) continuation.completeResume(token)
            }
        })
    }

    companion object {
        const val MAX_RESPONSE_BYTES = 1024 * 1024
        const val DEFAULT_CALL_TIMEOUT_SECONDS = 45L
        const val MAX_CALL_TIMEOUT_SECONDS = 120L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()
    }
}

internal sealed interface DownloadResult {
    data class Copied(val sizeBytes: Long, val contentType: String?) : DownloadResult
    data object TooLarge : DownloadResult
    data class HttpFailure(val statusCode: Int) : DownloadResult
}

private fun InputStream.readBounded(maxBytes: Int): ByteArray {
    val output = ByteArrayOutputStream(minOf(maxBytes, 8192))
    val buffer = ByteArray(8192)
    var total = 0
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        if (read == 0) continue
        total += read
        if (total > maxBytes) throw QqOfficialHttpFailure.ResponseTooLarge
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}

private fun InputStream.copyBoundedTo(destination: OutputStream, maxBytes: Long): Long? {
    val buffer = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
        val remaining = maxBytes - total
        val read = read(buffer, 0, minOf(buffer.size.toLong(), remaining + 1).toInt())
        if (read < 0) break
        if (read == 0) continue
        if (read.toLong() > remaining) return null
        destination.write(buffer, 0, read)
        total += read
    }
    destination.flush()
    return total
}

private fun Int.isSuccessfulHttpStatus(): Boolean = this in 200..299
