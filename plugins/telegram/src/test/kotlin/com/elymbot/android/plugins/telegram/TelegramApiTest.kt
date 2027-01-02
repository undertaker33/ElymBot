package com.elymbot.android.plugins.telegram

import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.*
import org.junit.Test

class TelegramApiTest {
    @Test fun rateLimitPreservesBoundedRetryAfter() = runBlocking {
        val calls = object : Call.Factory {
            override fun newCall(request: Request): Call = object : Call by OkHttpClient().newCall(request) {
                override fun execute(): Response = error("unused")
                override fun enqueue(responseCallback: Callback) {
                    responseCallback.onResponse(this, Response.Builder().request(request)
                        .protocol(Protocol.HTTP_1_1).code(429).message("Too Many Requests")
                        .body("""{"ok":false,"error_code":429,"parameters":{"retry_after":7200}}"""
                            .toResponseBody("application/json".toMediaType())).build())
                }
            }
        }
        try {
            HttpTelegramApi(calls).call("12345:abcdefghijklmnopqrstuvwxyz", "getUpdates")
            fail("Expected rate limit")
        } catch (e: TelegramFailure) {
            assertEquals(429, e.code)
            assertEquals(7200L, e.retryAfter)
        }
    }
}
