package com.elymbot.android.plugins.wechat

import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformOutboundMediaReader
import java.io.File
import java.io.OutputStream
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal enum class WechatMediaKind(val limit: Long) {
    IMAGE(12L * 1024 * 1024),
    VOICE(100L * 1024 * 1024),
    AUDIO(100L * 1024 * 1024),
    VIDEO(100L * 1024 * 1024),
    FILE(32L * 1024 * 1024),
}

internal const val MEDIA_TURN_LIMIT = 150L * 1024 * 1024
internal const val IMAGE_TURN_LIMIT = 24L * 1024 * 1024

internal class WechatMediaSource(
    val url: String,
    val key: ByteArray,
    val kind: WechatMediaKind,
    val mime: String,
    val name: String? = null,
    val size: Long? = null,
)
internal class WechatUploaded(val item: JsonObject, val size: Long)

internal fun parseMediaSource(item: JsonObject, kind: WechatMediaKind): WechatMediaSource? {
    val field = when (kind) {
        WechatMediaKind.IMAGE -> "image_item"
        WechatMediaKind.VOICE -> "voice_item"
        WechatMediaKind.AUDIO -> "file_item"
        WechatMediaKind.VIDEO -> "video_item"
        WechatMediaKind.FILE -> "file_item"
    }
    val data = item.obj(field) ?: return null
    val media = data.obj("media") ?: return null
    val key = (if (kind == WechatMediaKind.IMAGE) data.string("aeskey")?.let(::hexBytes) else null)
        ?: media.string("aes_key")?.takeIf { it.length <= 64 }?.let { encoded ->
            try {
                val decoded = Base64.getDecoder().decode(encoded)
                when (decoded.size) {
                    16 -> decoded
                    32 -> hexBytes(decoded.toString(Charsets.US_ASCII))
                    else -> null
                }
            } catch (_: IllegalArgumentException) { null }
        } ?: return null
    if (key.size != 16) return null
    val url = media.string("full_url")?.takeIf { it.length <= 65536 && trustedWechatCdnUrl(it) }
        ?: media.string("encrypt_query_param")?.takeIf { it.isNotBlank() && it.length <= 65536 }
            ?.let { "$CDN_BASE/download?encrypted_query_param=${encodeQuery(it)}" }
        ?: return null
    val mime = when (kind) {
        WechatMediaKind.IMAGE -> "image/unknown"
        WechatMediaKind.VOICE -> when (data.string("encode_type")) {
            "1" -> "audio/pcm"
            "2" -> "audio/adpcm"
            "4" -> "audio/speex"
            "5" -> "audio/amr"
            "6" -> "audio/silk"
            "7" -> "audio/mpeg"
            "8" -> "audio/ogg"
            else -> "audio/unknown"
        }
        WechatMediaKind.AUDIO -> audioMime(data.string("file_name")) ?: "audio/unknown"
        WechatMediaKind.VIDEO -> "video/mp4"
        WechatMediaKind.FILE -> "application/octet-stream"
    }
    val name = if (kind in setOf(WechatMediaKind.FILE, WechatMediaKind.AUDIO)) safeMediaName(data.string("file_name")) else null
    val size = if (kind in setOf(WechatMediaKind.FILE, WechatMediaKind.AUDIO)) data.string("len")?.toLongOrNull()?.takeIf { it >= 0 } else null
    return WechatMediaSource(url, key, kind, mime, name, size)
}

internal fun safeMediaName(value: String?): String? = value?.takeLast(512)?.substringAfterLast('/')
    ?.substringAfterLast('\\')?.filterNot { it.isISOControl() || it in ":*?\"<>|" }
    ?.trim()?.trim('.')?.take(120)?.takeIf { it.isNotBlank() }

internal fun audioMime(name: String?): String? = when (name?.takeLast(512)?.substringAfterLast('.', "")?.lowercase()) {
    "mp3" -> "audio/mpeg"
    "wav" -> "audio/wav"
    "m4a", "aac" -> "audio/mp4"
    "ogg", "opus" -> "audio/ogg"
    "flac" -> "audio/flac"
    else -> null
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

internal class MediaLimitExceeded : java.io.IOException()

/** A private ciphertext file remains locked until its transfer and cleanup finish. */
private class WechatMediaTemp private constructor(
    val file: File,
    private val channel: FileChannel,
    private val lock: java.nio.channels.FileLock,
) : java.io.Closeable {
    override fun close() {
        try {
            lock.release()
        } finally {
            try { channel.close() } finally {
                try { Files.deleteIfExists(file.toPath()) } finally { Files.deleteIfExists(lockPath(file.toPath())) }
            }
        }
    }

    companion object {
        fun create(directory: File): WechatMediaTemp {
            check(directory.isDirectory || directory.mkdirs())
            val path = Files.createTempFile(directory.toPath(), ".wechat-media-", ".enc")
            try {
                val channel = FileChannel.open(lockPath(path), StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
                try {
                    return WechatMediaTemp(path.toFile(), channel, channel.lock())
                } catch (failure: Throwable) {
                    channel.close()
                    throw failure
                }
            } catch (failure: Throwable) {
                Files.deleteIfExists(path)
                Files.deleteIfExists(lockPath(path))
                throw failure
            }
        }

        private fun lockPath(path: java.nio.file.Path) = path.resolveSibling(path.fileName.toString() + ".lock")

        fun cleanOrphans(directory: File) {
            if (!directory.isDirectory) return
            val cutoff = System.currentTimeMillis() - 60 * 60 * 1000L
            Files.newDirectoryStream(directory.toPath()).use { paths ->
                for (path in paths) {
                    if (!path.fileName.toString().matches(Regex("""\.wechat-media-[-0-9]+\.enc""")) ||
                        !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) ||
                        Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis() >= cutoff
                    ) continue
                    val unused = try {
                        FileChannel.open(lockPath(path), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                            LinkOption.NOFOLLOW_LINKS).use { channel ->
                            channel.tryLock()?.use { true } ?: false
                        }
                    } catch (_: OverlappingFileLockException) {
                        false
                    } catch (_: java.io.IOException) {
                        false
                    }
                    if (unused) {
                        Files.deleteIfExists(path)
                        Files.deleteIfExists(lockPath(path))
                    }
                }
            }
        }
    }
}

/** Counts bytes before forwarding, including writes made by a host reader. */
internal class LimitedMediaOutput(private val destination: OutputStream, private val limit: Long) : OutputStream() {
    var count = 0L
        private set
    override fun write(value: Int) {
        if (count >= limit) throw MediaLimitExceeded()
        destination.write(value)
        count++
    }
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (length < 0 || count > limit - length) throw MediaLimitExceeded()
        destination.write(bytes, offset, length)
        count += length
    }
    override fun flush() = destination.flush()
}

internal class WechatMedia(private val transport: WechatTransport, private val directory: File) {
    private val random = SecureRandom()

    fun cleanOrphans() = WechatMediaTemp.cleanOrphans(directory)

    suspend fun copy(source: WechatMediaSource, destination: OutputStream, maxBytes: Long): PlatformMediaReadResult =
        withContext(Dispatchers.IO) {
        val limit = minOf(maxBytes, source.kind.limit)
        if (limit <= 0 || source.size != null && source.size > limit) return@withContext PlatformMediaReadResult.TooLarge
        try {
            WechatMediaTemp.create(directory).use { temp ->
                temp.file.outputStream().use { transport.download(source.url, LimitedMediaOutput(it, limit + 16), limit + 16) }
                val encryptedSize = temp.file.length()
                if (encryptedSize == 0L || encryptedSize % 16L != 0L) return@withContext PlatformMediaReadResult.Failed
                val prefix = java.io.ByteArrayOutputStream(12)
                val inspect = object : OutputStream() {
                    override fun write(value: Int) { if (prefix.size() < 12) prefix.write(value) }
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        if (prefix.size() < 12) prefix.write(bytes, offset, minOf(length, 12 - prefix.size()))
                    }
                }
                val checked = decrypt(temp.file, source.key, inspect, limit)
                if (source.size != null && source.size != checked) return@withContext PlatformMediaReadResult.Failed
                val mime = if (source.kind == WechatMediaKind.IMAGE) imageMime(prefix.toByteArray())
                    ?: return@withContext PlatformMediaReadResult.Unsupported else source.mime
                // Publish only after padding, size and image format have been verified.
                val copied = decrypt(temp.file, source.key, destination, limit)
                PlatformMediaReadResult.Copied(mime, copied, source.name)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: MediaLimitExceeded) {
            PlatformMediaReadResult.TooLarge
        } catch (_: Exception) {
            PlatformMediaReadResult.Failed
        }
    }

    private suspend fun decrypt(file: File, key: ByteArray, destination: OutputStream, limit: Long): Long {
        val encryptedSize = file.length()
        if (encryptedSize == 0L || encryptedSize % 16L != 0L) throw WechatMediaRejected()
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        }
        val bounded = LimitedMediaOutput(destination, limit)
        val buffer = ByteArray(8192)
        fun publish(bytes: ByteArray?) {
            if (bytes == null) return
            try { if (bytes.isNotEmpty()) bounded.write(bytes) } finally { bytes.fill(0) }
        }
        try {
            file.inputStream().use { input ->
                val context = currentCoroutineContext()
                while (true) {
                    context.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    publish(cipher.update(buffer, 0, count))
                }
            }
            publish(cipher.doFinal())
            if (bounded.count == 0L) throw WechatMediaRejected()
            return bounded.count
        } finally { buffer.fill(0) }
    }

    /** The temporary file contains ciphertext only and is removed on every exit. */
    suspend fun upload(
        account: WechatAccount,
        reference: com.elymbot.core.contract.MediaResourceReference,
        kind: WechatMediaKind,
        reader: PlatformOutboundMediaReader,
        limit: Long,
    ): WechatUploaded = withContext(Dispatchers.IO) {
        require(kind != WechatMediaKind.VOICE && limit in 1..kind.limit)
        val key = ByteArray(16).also(random::nextBytes)
        try { WechatMediaTemp.create(directory).use { temporary ->
            val temp = temporary.file
            val digest = MessageDigest.getInstance("MD5")
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
            }
            var size = 0L
            val prefix = java.io.ByteArrayOutputStream(12)
            temp.outputStream().use { file ->
                CipherOutputStream(file, cipher).use { encrypted ->
                    val hashing = java.security.DigestOutputStream(encrypted, digest)
                    val inspected = object : OutputStream() {
                        override fun write(value: Int) {
                            if (prefix.size() < 12) prefix.write(value)
                            hashing.write(value)
                        }
                        override fun write(bytes: ByteArray, offset: Int, length: Int) {
                            if (prefix.size() < 12) prefix.write(bytes, offset, minOf(length, 12 - prefix.size()))
                            hashing.write(bytes, offset, length)
                        }
                    }
                    val bounded = LimitedMediaOutput(inspected, limit)
                    val copied = reader.copyMedia(reference, bounded, limit)
                    if (copied == PlatformMediaReadResult.NotFound) throw WechatMediaDenied()
                    if (copied == PlatformMediaReadResult.TooLarge) throw MediaLimitExceeded()
                    if (copied !is PlatformMediaReadResult.Copied || copied.sizeBytes != bounded.count || bounded.count == 0L) {
                        throw WechatMediaRejected()
                    }
                    if (kind == WechatMediaKind.IMAGE && imageMime(prefix.toByteArray()) == null ||
                        kind == WechatMediaKind.VIDEO && !copied.contentType.startsWith("video/") ||
                        kind == WechatMediaKind.AUDIO && !copied.contentType.startsWith("audio/")
                    ) throw WechatMediaRejected()
                    size = bounded.count
                }
            }
            if (!reader.isAuthorized(reference)) throw WechatMediaDenied()
            val mediaType = when (kind) {
                WechatMediaKind.IMAGE -> 1
                WechatMediaKind.VIDEO -> 2
                WechatMediaKind.AUDIO, WechatMediaKind.FILE -> 3
                WechatMediaKind.VOICE -> throw WechatMediaRejected()
            }
            val fileKey = ByteArray(16).also(random::nextBytes).hex()
            val request = buildJsonObject {
                put("filekey", fileKey)
                put("media_type", mediaType)
                put("to_user_id", account.peerId)
                put("rawsize", size)
                put("rawfilemd5", digest.digest().hex())
                put("filesize", temp.length())
                put("no_need_thumb", true)
                put("aeskey", key.hex())
                put("base_info", baseInfo())
            }
            val result = transport.api(account.baseUrl, "ilink/bot/getuploadurl", account.token, request)
            requireApiSuccess(result)
            val url = result.string("upload_full_url")?.takeIf(::trustedWechatCdnUrl)
                ?: result.string("upload_param")?.takeIf { it.isNotBlank() && it.length <= 65536 }
                    ?.let { "$CDN_BASE/upload?encrypted_query_param=${encodeQuery(it)}&filekey=$fileKey" }
                ?: throw WechatHttpFailure()
            if (!reader.isAuthorized(reference)) throw WechatMediaDenied()
            val param = transport.upload(url, temp)
            val media = buildJsonObject {
                put("encrypt_query_param", param)
                put("aes_key", Base64.getEncoder().encodeToString(key.hex().toByteArray(Charsets.US_ASCII)))
                put("encrypt_type", 1)
            }
            val item = buildJsonObject {
                put("type", when (kind) { WechatMediaKind.IMAGE -> 2; WechatMediaKind.VIDEO -> 5; else -> 4 })
                when (kind) {
                    WechatMediaKind.IMAGE -> put("image_item", buildJsonObject { put("media", media); put("mid_size", temp.length()) })
                    WechatMediaKind.VIDEO -> put("video_item", buildJsonObject { put("media", media); put("video_size", temp.length()) })
                    else -> put("file_item", buildJsonObject {
                        put("media", media)
                        put("file_name", safeMediaName(reference.displayName) ?: if (kind == WechatMediaKind.AUDIO) "audio" else "file")
                        put("len", size.toString())
                    })
                }
            }
            WechatUploaded(item, size)
        }
        } finally {
            key.fill(0)
        }
    }
}

internal class WechatMediaRejected : Exception("Media unavailable")
internal class WechatMediaDenied : Exception("Media authorization unavailable")

internal fun requireApiSuccess(result: JsonObject) {
    val ret = result.string("ret")
    val err = result.string("errcode")
    if (ret != null && ret != "0" || err != null && err != "0") throw WechatApiRejected(err ?: ret)
}

internal class WechatApiRejected(val code: String?) : Exception("WeChat request rejected")
