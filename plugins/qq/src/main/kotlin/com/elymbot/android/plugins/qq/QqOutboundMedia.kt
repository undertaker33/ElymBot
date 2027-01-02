package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformOutboundMediaReader
import com.elymbot.core.contract.PlatformOutboundMessage
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.BasicFileAttributeView
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val QQ_MEDIA_TOTAL_BYTES = 150L * 1024 * 1024
internal const val QQ_IMAGES_TOTAL_BYTES = 24L * 1024 * 1024
internal val QQ_MESSAGE_ID_PATTERN = Regex("-?[0-9]{1,20}")

/** NapCat budgets ten seconds plus one second per 256 KiB. Allow five seconds of transport margin. */
internal fun qqMediaActionTimeout(sizeBytes: Long): Long {
    require(sizeBytes in 1..QqMediaKind.VIDEO.limit)
    val seconds = (sizeBytes + 256 * 1024 - 1) / (256 * 1024)
    return minOf(QQ_ONEBOT_MEDIA_MAX_TIMEOUT_MILLIS, 15_000L + seconds * 1_000L)
}

/** Match the action envelope used by the socket, including its UUID echo. */
internal fun qqActionFitsFrame(action: String, params: JsonObject): Boolean =
    buildJsonObject {
        put("action", action)
        put("params", params)
        put("echo", "00000000-0000-0000-0000-000000000000")
    }.toString().toByteArray(Charsets.UTF_8).size <= QQ_ONEBOT_MAX_FRAME_BYTES

internal enum class QqMediaKind(val type: String, val limit: Long) {
    IMAGE("image", 12L * 1024 * 1024),
    AUDIO("record", 100L * 1024 * 1024),
    VIDEO("video", 100L * 1024 * 1024),
    FILE("file", 32L * 1024 * 1024),
}

internal sealed interface QqOutboundPart {
    data class Message(val segments: List<JsonObject>) : QqOutboundPart
    data class Media(val reference: MediaResourceReference, val kind: QqMediaKind) : QqOutboundPart
}

internal fun qqOutboundParts(segments: List<AgentMessageSegment>): List<QqOutboundPart>? {
    val parts = mutableListOf<QqOutboundPart>()
    val text = mutableListOf<AgentMessageSegment>()
    fun flush() {
        qqOutboundChunks(text).forEach { parts += QqOutboundPart.Message(it) }
        text.clear()
    }
    for (segment in segments) {
        val media = when (segment) {
            is AgentMessageSegment.Text, is AgentMessageSegment.Mention -> { text += segment; null }
            is AgentMessageSegment.Image -> QqOutboundPart.Media(segment.resource, QqMediaKind.IMAGE)
            is AgentMessageSegment.Audio -> QqOutboundPart.Media(segment.resource, QqMediaKind.AUDIO)
            is AgentMessageSegment.Video -> QqOutboundPart.Media(segment.resource, QqMediaKind.VIDEO)
            is AgentMessageSegment.File -> QqOutboundPart.Media(segment.resource, QqMediaKind.FILE)
            else -> return null
        }
        if (media != null) {
            flush()
            parts += media
        }
    }
    flush()
    return parts
}

/** Private, bounded staging under the guest root. Only generated guest paths leave this class. */
internal class QqOutboundMediaStaging(private val root: File) {
    private fun directory(): File {
        require(!Files.isSymbolicLink(root.toPath()))
        val base = root.toPath().toRealPath()
        require(base == root.toPath().toAbsolutePath().normalize())
        var path = base
        for (component in listOf("root", ".elymbot", "runtime", "outbound")) {
            path = path.resolve(component)
            try {
                Files.createDirectory(path)
            } catch (_: FileAlreadyExistsException) {
                // Validate existing components before opening any file.
            }
            require(Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path))
        }
        require(path.toRealPath().startsWith(base))
        return path.toFile()
    }

    fun cleanOrphans(nowMillis: Long = System.currentTimeMillis()) {
        try {
            val dir = directory().toPath()
            Files.newDirectoryStream(dir).use { entries ->
                for (path in entries) {
                    if (!STAGED_NAME.matches(path.fileName.toString()) ||
                        !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) ||
                        Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis() > nowMillis - ORPHAN_AGE_MILLIS
                    ) continue
                    try {
                        val unused = FileChannel.open(path, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { channel ->
                            channel.tryLock()?.use { true } ?: false
                        }
                        if (unused) Files.deleteIfExists(path)
                    } catch (_: Exception) {
                        // A live stage or inaccessible file is left for a later cleanup.
                    }
                }
            }
        } catch (_: Exception) {
            // Staging may not be available before the guest root is prepared.
        }
    }

    suspend fun withMedia(
        part: QqOutboundPart.Media,
        reader: PlatformOutboundMediaReader,
        limit: Long,
        send: suspend (JsonObject, Long) -> PlatformDeliveryResult,
    ): PlatformDeliveryResult = withContext(Dispatchers.IO) {
        fun failed(reason: PlatformDeliveryFailure) = PlatformDeliveryResult.Failed(reason, false)
        if (limit <= 0 || part.reference.sizeBytes?.let { it !in 1..limit } == true) {
            return@withContext failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
        }
        if (!reader.isAuthorized(part.reference)) return@withContext failed(PlatformDeliveryFailure.INVALID_TARGET)
        var staged: java.nio.file.Path? = null
        var dispatched = false
        try {
            cleanOrphans()
            val dir = directory().toPath()
            val id = UUID.randomUUID().toString()
            val path = dir.resolve("$id.part")
            require(path.parent == dir && !Files.isSymbolicLink(path))
            var count = 0L
            var exceeded = false
            var extension: String? = null
            FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { channel ->
                staged = path
                channel.lock().use {
                    val output = object : OutputStream() {
                        private val target = Channels.newOutputStream(channel)
                        override fun write(value: Int) {
                            if (count >= limit) { exceeded = true; throw QqMediaLimitExceeded() }
                            target.write(value)
                            count++
                        }
                        override fun write(bytes: ByteArray, offset: Int, length: Int) {
                            if (length < 0 || count > limit - length) { exceeded = true; throw QqMediaLimitExceeded() }
                            target.write(bytes, offset, length)
                            count += length
                        }
                    }
                    val copied = reader.copyMedia(part.reference, output, limit)
                    if (exceeded || copied == PlatformMediaReadResult.TooLarge) return@withContext failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
                    if (copied == PlatformMediaReadResult.NotFound) return@withContext failed(PlatformDeliveryFailure.INVALID_TARGET)
                    if (copied == PlatformMediaReadResult.Failed) return@withContext failed(PlatformDeliveryFailure.INTERNAL)
                    if (copied !is PlatformMediaReadResult.Copied) return@withContext failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
                    if (copied.sizeBytes != count || part.reference.sizeBytes != null && part.reference.sizeBytes != count) {
                        return@withContext failed(PlatformDeliveryFailure.INTERNAL)
                    }
                    if (count == 0L) return@withContext failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
                    val prefix = ByteBuffer.allocate(32)
                    channel.position(0)
                    channel.read(prefix)
                    val actualMime = concreteMediaMime(part.kind, copied.contentType, prefix.array())
                        ?: return@withContext failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
                    extension = mediaExtension(part.kind, actualMime, part.reference.displayName)
                        ?: return@withContext failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
                    val declared = part.reference.mediaType.substringBefore(';').trim()
                    if (part.kind != QqMediaKind.FILE) {
                        val expected = mediaPrefix(part.kind)
                        if (!declared.startsWith(expected, ignoreCase = true) ||
                            !declared.endsWith("/*") && mediaExtension(part.kind, declared, part.reference.displayName) != extension
                        ) return@withContext failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
                    }
                }
            }
            // Closing the writer before rename also permits the guest to open the file on Windows.
            Files.getFileAttributeView(path, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
                .setTimes(FileTime.fromMillis(System.currentTimeMillis()), null, null)
            val name = "$id.${checkNotNull(extension)}"
            val finalPath = dir.resolve(name)
            require(directory().toPath() == dir && !Files.isSymbolicLink(path) &&
                !Files.exists(finalPath, LinkOption.NOFOLLOW_LINKS))
            Files.move(path, finalPath, StandardCopyOption.ATOMIC_MOVE)
            staged = finalPath
            FileChannel.open(finalPath, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
                // A shared lock permits the guest to read while excluding orphan cleanup.
                channel.lock(0, Long.MAX_VALUE, true).use {
                    if (!reader.isAuthorized(part.reference)) return@withContext failed(PlatformDeliveryFailure.INVALID_TARGET)
                    require(directory().toPath() == dir && !Files.isSymbolicLink(finalPath))
                    val segment = buildJsonObject {
                        put("type", part.kind.type)
                        put("data", buildJsonObject {
                            put("file", "file:///root/.elymbot/runtime/outbound/$name")
                            if (part.kind == QqMediaKind.FILE) put("name", safeFileName(part.reference.displayName))
                        })
                    }
                    dispatched = true
                    return@withContext send(segment, count)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: QqMediaLimitExceeded) {
            failed(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
        } catch (_: Exception) {
            if (dispatched) PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST)
            else failed(PlatformDeliveryFailure.INTERNAL)
        } finally {
            staged?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private companion object {
        val STAGED_NAME = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.[a-z0-9]{1,10}")
        const val ORPHAN_AGE_MILLIS = 60_000L
    }
}

private fun safeFileName(name: String?): String = name?.takeIf {
    it.length in 1..128 && it != "." && it != ".." &&
        it.none { char -> char == '/' || char == '\\' || char == ':' || char.isISOControl() }
} ?: "file"

private fun mediaExtension(kind: QqMediaKind, mime: String, name: String?): String? = when (kind) {
    QqMediaKind.IMAGE -> when (mime.substringBefore(';').trim().lowercase()) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        else -> null
    }
    QqMediaKind.AUDIO -> when (mime.substringBefore(';').trim().lowercase()) {
        "audio/mpeg", "audio/mp3" -> "mp3"
        "audio/wav", "audio/x-wav" -> "wav"
        "audio/ogg", "audio/opus" -> "ogg"
        "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
        "audio/aac", "audio/x-aac" -> "aac"
        "audio/flac", "audio/x-flac" -> "flac"
        "audio/amr" -> "amr"
        "audio/silk" -> "silk"
        else -> null
    }
    QqMediaKind.VIDEO -> when (mime.substringBefore(';').trim().lowercase()) {
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        else -> null
    }
    QqMediaKind.FILE -> safeFileName(name).substringAfterLast('.', "bin").lowercase()
        .takeIf { it.matches(Regex("[a-z0-9]{1,10}")) } ?: "bin"
}

private fun concreteMediaMime(kind: QqMediaKind, reported: String, prefix: ByteArray): String? {
    if (kind == QqMediaKind.FILE) return reported
    val mime = reported.substringBefore(';').trim().lowercase()
    if (!mime.startsWith(mediaPrefix(kind))) return null
    if (!mime.endsWith("/*")) return mime.takeIf { mediaExtension(kind, it, null) != null }
    val bytes = prefix.map { it.toInt() and 0xff }
    fun starts(vararg signature: Int) = signature.indices.all { bytes[it] == signature[it] }
    fun ascii(offset: Int, value: String) = value.indices.all { bytes[offset + it] == value[it].code }
    return when (kind) {
        QqMediaKind.IMAGE -> when {
            starts(0xff, 0xd8, 0xff) -> "image/jpeg"
            starts(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) -> "image/png"
            ascii(0, "GIF87a") || ascii(0, "GIF89a") -> "image/gif"
            ascii(0, "RIFF") && ascii(8, "WEBP") -> "image/webp"
            else -> null
        }
        QqMediaKind.AUDIO -> when {
            ascii(0, "RIFF") && ascii(8, "WAVE") -> "audio/wav"
            ascii(0, "OggS") -> "audio/ogg"
            ascii(0, "fLaC") -> "audio/flac"
            ascii(0, "#!AMR") -> "audio/amr"
            ascii(0, "ID3") -> "audio/mpeg"
            bytes[0] == 0xff && (bytes[1] and 0xf6) == 0xf0 -> "audio/aac"
            bytes[0] == 0xff && (bytes[1] and 0xe0) == 0xe0 -> "audio/mpeg"
            ascii(4, "ftyp") -> "audio/mp4"
            else -> null
        }
        QqMediaKind.VIDEO -> when {
            ascii(4, "ftyp") -> "video/mp4"
            starts(0x1a, 0x45, 0xdf, 0xa3) -> "video/webm"
            else -> null
        }
        QqMediaKind.FILE -> reported
    }
}

private fun mediaPrefix(kind: QqMediaKind): String = when (kind) {
    QqMediaKind.IMAGE -> "image/"
    QqMediaKind.AUDIO -> "audio/"
    QqMediaKind.VIDEO -> "video/"
    QqMediaKind.FILE -> ""
}

/** A partial send is never reported as a complete failure or retried automatically. */
internal suspend fun deliverQqParts(
    request: PlatformOutboundMessage,
    reader: PlatformOutboundMediaReader?,
    staging: QqOutboundMediaStaging,
    send: suspend (index: Int, segments: List<JsonObject>, mediaBytes: Long?) -> PlatformDeliveryResult,
): PlatformDeliveryResult {
    fun rejected(reason: PlatformDeliveryFailure) = PlatformDeliveryResult.Failed(reason, retryable = false)
    val parts = qqOutboundParts(request.segments) ?: return rejected(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
    if (parts.isEmpty() || request.reference?.messageId?.let { !QQ_MESSAGE_ID_PATTERN.matches(it) } == true) {
        return rejected(PlatformDeliveryFailure.MESSAGE_REJECTED)
    }
    var declaredTotal = 0L
    var declaredImages = 0L
    var unknownTotal = false
    var unknownImages = false
    val mediaParts = parts.filterIsInstance<QqOutboundPart.Media>()
    for (part in mediaParts) {
        val mediaReader = reader ?: return rejected(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
        if (part.reference.scope != request.target || !mediaReader.isAuthorized(part.reference)) {
            return rejected(PlatformDeliveryFailure.INVALID_TARGET)
        }
        val size = part.reference.sizeBytes
        if (size == null) {
            unknownTotal = true
            if (part.kind == QqMediaKind.IMAGE) unknownImages = true
            continue
        }
        if (size !in 1..part.kind.limit || size > QQ_MEDIA_TOTAL_BYTES - declaredTotal) {
            return rejected(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
        }
        declaredTotal += size
        if (part.kind == QqMediaKind.IMAGE) declaredImages += size
        if (declaredImages > QQ_IMAGES_TOTAL_BYTES) return rejected(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
    }
    if (unknownTotal && declaredTotal >= QQ_MEDIA_TOTAL_BYTES ||
        unknownImages && declaredImages >= QQ_IMAGES_TOTAL_BYTES
    ) return rejected(PlatformDeliveryFailure.UNSUPPORTED_MEDIA)
    var total = 0L
    var images = 0L
    var lastId: String? = null
    for ((index, part) in parts.withIndex()) {
        // The host's reader also checks the current destination grant. Recheck it
        // before later text actions in a mixed message.
        if (mediaParts.isNotEmpty() && !checkNotNull(reader).isAuthorized(mediaParts.first().reference)) {
            val reason = PlatformDeliveryFailure.INVALID_TARGET
            return if (index == 0) rejected(reason) else PlatformDeliveryResult.Unknown(reason)
        }
        val result = when (part) {
            is QqOutboundPart.Message -> send(index, part.segments, null)
            is QqOutboundPart.Media -> {
                val limit = minOf(part.kind.limit, QQ_MEDIA_TOTAL_BYTES - total,
                    if (part.kind == QqMediaKind.IMAGE) QQ_IMAGES_TOTAL_BYTES - images else Long.MAX_VALUE)
                staging.withMedia(part, checkNotNull(reader), limit) { segment, size ->
                    total += size
                    if (part.kind == QqMediaKind.IMAGE) images += size
                    send(index, listOf(segment), size)
                }
            }
        }
        when (result) {
            is PlatformDeliveryResult.Delivered -> lastId = result.remoteMessageId ?: lastId
            is PlatformDeliveryResult.Failed -> return if (index == 0) result else PlatformDeliveryResult.Unknown(result.reason)
            is PlatformDeliveryResult.Unknown -> return result
        }
    }
    return PlatformDeliveryResult.Delivered(lastId)
}

private class QqMediaLimitExceeded : Exception()
