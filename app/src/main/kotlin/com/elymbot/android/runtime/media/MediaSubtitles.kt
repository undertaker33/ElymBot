package com.elymbot.android.runtime.media

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object MediaSubtitles {
    data class Result(val items: List<Pair<String, MediaTimeRange>>, val truncated: Boolean = false)

    suspend fun read(
        file: File,
        range: MediaTimeRange,
        stillAuthorized: suspend () -> Boolean,
    ): Result {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                val mime = extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                mime.startsWith("text/") || mime == "application/x-subrip" ||
                    mime == "application/ttml+xml" || mime == "application/x-quicktime-tx3g"
            } ?: return Result(emptyList())
            val mime = extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
            val timedText = mime == "text/3gpp" || mime == "application/x-quicktime-tx3g"
            extractor.selectTrack(track)
            val start = range.startMs * 1000
            val end = range.endMs * 1000
            extractor.seekTo(start, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buffer = ByteBuffer.allocate(64 * 1024)
            val output = mutableListOf<Pair<String, MediaTimeRange>>()
            var pending: Pair<String, Long>? = null
            var chars = 0
            var truncated = false
            fun finish(until: Long) {
                val (text, from) = pending ?: return
                val boundedEnd = minOf(until, end)
                if (boundedEnd > maxOf(from, start) && chars < MediaProcessingLimits.TEXT_CHARS) {
                    val value = text.take(MediaProcessingLimits.TEXT_CHARS - chars)
                    if (value.length < text.length) truncated = true
                    output += value to MediaTimeRange(maxOf(from, start) / 1000, boundedEnd / 1000)
                    chars += value.length
                }
            }
            repeat(4096) { index ->
                currentCoroutineContext().ensureActive()
                if (index % 64 == 0) requireMediaAccess(stillAuthorized)
                val time = extractor.sampleTime
                if (time < 0 || time >= end) {
                    finish(end)
                    return Result(output, truncated)
                }
                finish(time)
                pending = null
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) {
                    finish(end)
                    return Result(output, truncated)
                }
                require(size <= buffer.capacity()) { "Subtitle sample exceeds limit" }
                val bytes = ByteArray(size)
                buffer.position(0)
                buffer.get(bytes)
                val text = decodeSubtitle(bytes, timedText).trim()
                if (text.isNotEmpty()) pending = text to time
                if (!extractor.advance()) {
                    finish(end)
                    return Result(output, truncated)
                }
                if (chars >= MediaProcessingLimits.TEXT_CHARS) return Result(output, true)
            }
            return Result(output, true)
        } finally {
            extractor.release()
        }
    }

    internal fun decodeSubtitle(bytes: ByteArray, timedText: Boolean): String {
        if (!timedText) return bytes.toString(Charsets.UTF_8)
        require(bytes.size >= 2) { "Invalid timed text sample" }
        val length = (bytes[0].toInt() and 255) * 256 + (bytes[1].toInt() and 255)
        require(length <= bytes.size - 2) { "Invalid timed text length" }
        if (length >= 2) {
            val first = bytes[2].toInt() and 255
            val second = bytes[3].toInt() and 255
            if (first == 0xfe && second == 0xff) return String(bytes, 4, length - 2, Charsets.UTF_16BE)
            if (first == 0xff && second == 0xfe) return String(bytes, 4, length - 2, Charsets.UTF_16LE)
        }
        // Additional bytes contain formatting boxes and are not subtitle text.
        return String(bytes, 2, length, Charsets.UTF_8)
    }
}
