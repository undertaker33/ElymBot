package com.elymbot.android.plugins.wechat

import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.fail
import org.junit.Test

class WechatTransportFailureTest {
    private class TestCall(private val request: Request, private val failure: String) :
        Call by OkHttpClient().newCall(request) {
        override fun execute(): Response = error("unused")
        override fun enqueue(responseCallback: Callback) {
            when (failure) {
                "enqueue" -> error("enqueue failed")
                "callback" -> responseCallback.onResponse(this, Response.Builder()
                    .request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("data".toResponseBody()).build())
                else -> error("unused")
            }
        }
        override fun timeout(): Timeout = if (failure == "timeout") error("timeout failed") else Timeout()
        override fun clone(): Call = TestCall(request, failure)
    }

    @Test fun constructionEnqueueAndCallbackFailuresComplete() = runBlocking {
        for (failure in listOf("newCall", "timeout", "enqueue", "callback")) {
            val calls = object : Call.Factory {
                override fun newCall(request: Request): Call =
                    if (failure == "newCall") error("creation failed") else TestCall(request, failure)
            }
            val transport = OkHttpWechatTransport(calls)
            withTimeout(2000) {
                try {
                    if (failure == "callback") {
                        transport.download("$CDN_BASE/download", object : OutputStream() {
                            override fun write(value: Int): Unit = throw IOException()
                            override fun write(bytes: ByteArray, offset: Int, length: Int): Unit = throw IOException()
                        }, 100)
                    } else transport.api(ILINK_BASE, "ilink/bot/getupdates", null)
                    fail("Expected transport failure")
                } catch (_: WechatHttpFailure) { }
            }
        }
    }
}
