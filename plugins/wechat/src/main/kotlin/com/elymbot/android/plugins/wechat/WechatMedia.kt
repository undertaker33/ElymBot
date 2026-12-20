package com.elymbot.android.plugins.wechat

import com.elymbot.core.contract.PlatformMediaReadResult
import java.io.OutputStream
import java.net.URLEncoder
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

internal class WechatImageSource(val url: String, val key: ByteArray)

internal fun parseImageSource(item: JsonObject): WechatImageSource? {
    val image = item.obj("image_item") ?: return null
    val media = image.obj("media") ?: return null
    val key = image.string("aeskey")?.let(::hexBytes) ?: media.string("aes_key")?.let { encoded ->
        try {
            val decoded = Base64.getDecoder().decode(encoded)
            when (decoded.size) {
                16 -> decoded
                32 -> hexBytes(decoded.toString(Charsets.US_ASCII))
                else -> null
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    } ?: return null
    if (key.size != 16) return null
    val url = media.string("full_url")?.takeIf(::trustedWechatUrl)
        ?: media.string("encrypt_query_param")?.takeIf { it.isNotBlank() && it.length <= 65536 }
            ?.let { "$CDN_BASE/download?encrypted_query_param=${encodeQuery(it)}" }
        ?: return null
    return WechatImageSource(url, key)
}

internal fun hexBytes(text: String): ByteArray? {
    if (text.length != 32 || !text.all { it in "0123456789abcdefABCDEF" }) return null
    return ByteArray(16) { index -> text.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
}

internal fun encodeQuery(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }

internal fun imageMime(data: ByteArray): String? {
    fun starts(vararg bytes: Int): Boolean =
        data.size >= bytes.size && bytes.indices.all { (data[it].toInt() and 255) == bytes[it] }
    return when {
        starts(0xff, 0xd8, 0xff) -> "image/jpeg"
        starts(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) -> "image/png"
        starts(0x47, 0x49, 0x46, 0x38) -> "image/gif"
        data.size >= 12 && data.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "RIFF" &&
            data.copyOfRange(8, 12).toString(Charsets.US_ASCII) == "WEBP" -> "image/webp"
        else -> null
    }
}

private fun decryptImage(data: ByteArray, key: ByteArray): ByteArray {
    val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
    return cipher.doFinal(data)
}

internal class WechatMedia(private val transport: WechatTransport) {
    suspend fun copy(source: WechatImageSource, destination: OutputStream, maxBytes: Long): PlatformMediaReadResult {
        if (maxBytes <= 0) return PlatformMediaReadResult.TooLarge
        return try {
            val encrypted = transport.cdn(source.url)
            if (encrypted.size > minOf(maxBytes, MAX_IMAGE_BYTES.toLong()) + 16) return PlatformMediaReadResult.TooLarge
            val plain = decryptImage(encrypted, source.key)
            try {
                if (plain.size > minOf(maxBytes, MAX_IMAGE_BYTES.toLong())) return PlatformMediaReadResult.TooLarge
                val mime = imageMime(plain) ?: return PlatformMediaReadResult.Unsupported
                destination.write(plain)
                PlatformMediaReadResult.Copied(mime, plain.size.toLong())
            } finally {
                plain.fill(0)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PlatformMediaReadResult.Failed
        }
    }

}

internal fun requireApiSuccess(result: JsonObject) {
    val ret = result.string("ret")
    val err = result.string("errcode")
    if (ret != null && ret != "0" || err != null && err != "0") throw WechatApiRejected(err ?: ret)
}

internal class WechatApiRejected(val code: String?) : Exception("WeChat request rejected")
