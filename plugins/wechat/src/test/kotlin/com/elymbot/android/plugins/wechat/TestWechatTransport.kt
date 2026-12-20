package com.elymbot.android.plugins.wechat

import java.io.File
import java.io.OutputStream

internal abstract class TestWechatTransport : WechatTransport {
    override suspend fun download(url: String, output: OutputStream, maxBytes: Long): Unit =
        error("Unexpected download")
    override suspend fun upload(url: String, ciphertext: File): String = error("Unexpected upload")
}
