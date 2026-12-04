package com.elymbot.core.tool

import com.elymbot.core.contract.ToolResultStoreErrorCode
import com.elymbot.core.contract.ToolResultStoreException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** A UTF-8 slice whose offsets are absolute byte positions in the original value. */
data class ToolResultUtf8Slice(
    val content: String,
    val offset: Long,
    val nextOffset: Long,
    val eof: Boolean,
)

/** UTF-8 operations shared by the Core reader and the App-owned byte store. */
object ToolResultUtf8 {
    fun encode(value: String): ByteArray = try {
        val encoded = StandardCharsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .encode(CharBuffer.wrap(value))
        ByteArray(encoded.remaining()).also { encoded.get(it) }
    } catch (error: Exception) {
        throw ToolResultStoreException(ToolResultStoreErrorCode.INVALID_CONTENT, error)
    }

    fun byteLength(value: String): Long {
        var bytes = 0L
        var index = 0
        while (index < value.length) {
            val current = value[index]
            bytes += when {
                current.code <= 0x7f -> 1
                current.code <= 0x7ff -> 2
                Character.isHighSurrogate(current) -> {
                    if (index + 1 >= value.length || !Character.isLowSurrogate(value[index + 1])) {
                        throw invalidContent()
                    }
                    index += 1
                    4
                }
                Character.isLowSurrogate(current) -> throw invalidContent()
                else -> 3
            }
            index += 1
        }
        return bytes
    }

    fun prefix(value: String, maxBytes: Int): String {
        require(maxBytes >= 0)
        var index = 0
        var bytes = 0
        while (index < value.length) {
            val current = value[index]
            val width = when {
                current.code <= 0x7f -> 1
                current.code <= 0x7ff -> 2
                Character.isHighSurrogate(current) -> {
                    if (index + 1 >= value.length || !Character.isLowSurrogate(value[index + 1])) {
                        throw invalidContent()
                    }
                    4
                }
                Character.isLowSurrogate(current) -> throw invalidContent()
                else -> 3
            }
            if (bytes + width > maxBytes) break
            bytes += width
            index += if (width == 4) 2 else 1
        }
        return value.substring(0, index)
    }

    fun slice(bytes: ByteArray, offset: Long, maxBytes: Int): ToolResultUtf8Slice {
        require(offset >= 0 && offset <= bytes.size.toLong())
        require(maxBytes >= 0)
        val start = offset.toInt()
        if (!isBoundary(bytes, start)) throw invalidOffset()

        var end = start
        val available = bytes.size - start
        val maximumEnd = start + maxBytes.coerceAtMost(available)
        while (end < maximumEnd) {
            val width = utf8CodePointWidth(bytes[end])
            if (end + width > maximumEnd) break
            if (end + width > bytes.size || (end + 1 until end + width).any {
                    (bytes[it].toInt() and 0xc0) != 0x80
                }
            ) {
                throw invalidContent()
            }
            end += width
        }
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val content = try {
            decoder.decode(ByteBuffer.wrap(bytes, start, end - start)).toString()
        } catch (error: Exception) {
            throw ToolResultStoreException(ToolResultStoreErrorCode.INVALID_CONTENT, error)
        }
        return ToolResultUtf8Slice(
            content = content,
            offset = offset,
            nextOffset = end.toLong(),
            eof = end == bytes.size,
        )
    }

    private fun isBoundary(bytes: ByteArray, offset: Int): Boolean =
        offset == bytes.size || (bytes[offset].toInt() and 0xc0) != 0x80

    private fun utf8CodePointWidth(first: Byte): Int = when {
        first.toInt() and 0x80 == 0 -> 1
        first.toInt() and 0xe0 == 0xc0 -> 2
        first.toInt() and 0xf0 == 0xe0 -> 3
        first.toInt() and 0xf8 == 0xf0 -> 4
        else -> throw invalidContent()
    }

    private fun invalidOffset() = ToolResultStoreException(ToolResultStoreErrorCode.INVALID_OFFSET)

    private fun invalidContent() = ToolResultStoreException(ToolResultStoreErrorCode.INVALID_CONTENT)
}
