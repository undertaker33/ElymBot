package com.elymbot.android.plugins.wechat

import com.elymbot.core.contract.PlatformMediaReadResult
import java.io.OutputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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

private fun crypt(data: ByteArray, key: ByteArray, encrypt: Boolean): ByteArray {
    val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
    cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
    return cipher.doFinal(data)
}

internal class WechatMedia(private val transport: WechatTransport) {
    private val random = SecureRandom()

    suspend fun copy(source: WechatImageSource, destination: OutputStream, maxBytes: Long): PlatformMediaReadResult {
        if (maxBytes <= 0) return PlatformMediaReadResult.TooLarge
        return try {
            val encrypted = transport.cdn(source.url).bytes
            if (encrypted.size > minOf(maxBytes, MAX_IMAGE_BYTES.toLong()) + 16) return PlatformMediaReadResult.TooLarge
            val plain = crypt(encrypted, source.key, false)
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

    /** Uploading ciphertext does not deliver a chat message. No upload is retried implicitly. */
    suspend fun upload(account: WechatAccount, bytes: ByteArray): JsonObject {
        require(bytes.size in 1..MAX_IMAGE_BYTES && imageMime(bytes) != null)
        val key = ByteArray(16).also(random::nextBytes)
        val fileKey = ByteArray(16).also(random::nextBytes).hex()
        val encrypted = crypt(bytes, key, true)
        try {
            val request = buildJsonObject {
                put("filekey", fileKey)
                put("media_type", 1)
                put("to_user_id", account.peerId)
                put("rawsize", bytes.size)
                put("rawfilemd5", MessageDigest.getInstance("MD5").digest(bytes).hex())
                put("filesize", encrypted.size)
                put("no_need_thumb", true)
                put("aeskey", key.hex())
                put("base_info", baseInfo())
            }
            val result = transport.api(account.baseUrl, "ilink/bot/getuploadurl", account.token, request)
            requireApiSuccess(result)
            val url = result.string("upload_full_url")?.takeIf(::trustedWechatUrl)
                ?: result.string("upload_param")?.takeIf { it.isNotBlank() && it.length <= 65536 }
                    ?.let { "$CDN_BASE/upload?encrypted_query_param=${encodeQuery(it)}&filekey=$fileKey" }
                ?: throw WechatHttpFailure()
            val param = transport.cdn(url, encrypted).encryptedParam?.takeIf { it.isNotBlank() }
                ?: throw WechatHttpFailure()
            return buildJsonObject {
                put("type", 2)
                put("image_item", buildJsonObject {
                    put("media", buildJsonObject {
                        put("encrypt_query_param", param)
                        // iLink expects base64 of the hexadecimal key for outbound images.
                        put("aes_key", Base64.getEncoder().encodeToString(key.hex().toByteArray(Charsets.US_ASCII)))
                        put("encrypt_type", 1)
                    })
                    put("mid_size", encrypted.size)
                })
            }
        } finally {
            key.fill(0)
            encrypted.fill(0)
        }
    }
}

internal fun requireApiSuccess(result: JsonObject) {
    val ret = result.string("ret")
    val err = result.string("errcode")
    if (ret != null && ret != "0" || err != null && err != "0") throw WechatApiRejected(err ?: ret)
}

internal class WechatApiRejected(val code: String?) : Exception("WeChat request rejected")
