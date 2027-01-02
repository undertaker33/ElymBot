package com.elymbot.android.runtime.media

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Decodes only the requested audio interval and emits bounded mono PCM16 WAV blocks. */
internal object MediaAudio {
    private const val RATE = 16_000
    private const val BLOCK_SAMPLES = RATE * 60
    private const val WAIT_US = 10_000L

    suspend fun decode(
        file: File,
        range: MediaTimeRange,
        stillAuthorized: suspend () -> Boolean,
        consume: suspend (ByteArray, MediaTimeRange) -> Boolean,
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var scratch: WipingBuffer? = null
        val pending = mutableListOf<Pair<ByteArray, MediaTimeRange>>()
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalArgumentException("Audio track unavailable")
            val format = extractor.getTrackFormat(track)
            val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
            extractor.selectTrack(track)
            val startUs = range.startMs * 1000
            val endUs = range.endMs * 1000
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var inputDone = false
            var outputDone = false
            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            var nextUs = startUs
            var blockStartUs = startUs
            var sampleCount = 0
            var lastProgress = SystemClock.elapsedRealtime()
            val pcm = WipingBuffer(BLOCK_SAMPLES * 2)
            scratch = pcm
            val info = MediaCodec.BufferInfo()
            fun stage() {
                if (sampleCount == 0) return
                val raw = pcm.toByteArray()
                val wav = try { wav(raw) } finally { raw.fill(0) }
                val end = minOf(endUs, blockStartUs + sampleCount * 1_000_000L / RATE)
                pending += wav to MediaTimeRange(blockStartUs / 1000, maxOf(blockStartUs + 1000, end) / 1000)
                pcm.wipe()
                sampleCount = 0
                blockStartUs = nextUs
            }
            suspend fun drain(): Boolean {
                try {
                    for ((bytes, time) in pending) {
                        requireMediaAccess(stillAuthorized)
                        if (!consume(bytes, time)) return false
                    }
                    return true
                } finally {
                    pending.forEach { it.first.fill(0) }
                    pending.clear()
                }
            }
            fun acceptPcm(buffer: ByteBuffer, offset: Int, size: Int, presentationTime: Long) {
                require(size <= 1024 * 1024 && sampleRate in 8_000..192_000 && channels in 1..8)
                val bytesPerSample = when (encoding) {
                    AudioFormat.ENCODING_PCM_16BIT -> 2
                    AudioFormat.ENCODING_PCM_FLOAT -> 4
                    else -> throw IllegalArgumentException("Unsupported PCM encoding")
                }
                val data = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                data.position(offset)
                data.limit(offset + size)
                val frames = size / (bytesPerSample * channels)
                for (index in 0 until frames) {
                    val time = presentationTime + index * 1_000_000L / sampleRate
                    val position = offset + index * channels * bytesPerSample
                    if (time < startUs || time >= endUs) continue
                    // Permit upsampling 8 kHz input to 16 kHz.
                    if (nextUs < time - 1_000_000L / sampleRate - 1_000_000L / RATE) nextUs = time
                    if (nextUs > time) continue
                    var sum = 0L
                    for (channel in 0 until channels) {
                        val pos = position + channel * bytesPerSample
                        sum += if (bytesPerSample == 2) data.getShort(pos).toLong()
                        else (data.getFloat(pos).coerceIn(-1f, 1f) * 32767).toLong()
                    }
                    val value = (sum / channels).toInt()
                    while (nextUs <= time && nextUs < endUs) {
                        if (sampleCount == 0) blockStartUs = nextUs
                        pcm.write(value and 255)
                        pcm.write((value shr 8) and 255)
                        sampleCount++
                        nextUs += if (sampleCount % 2 == 0) 63L else 62L
                        if (sampleCount == BLOCK_SAMPLES) stage()
                    }
                }
            }
            if (mime == "audio/raw") {
                if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                }
                val data = ByteBuffer.allocate(1024 * 1024)
                var packets = 0
                while (extractor.sampleTime in 0L until endUs) {
                    currentCoroutineContext().ensureActive()
                    if (packets++ % 64 == 0) requireMediaAccess(stillAuthorized)
                    data.clear()
                    val size = extractor.readSampleData(data, 0)
                    if (size < 0) break
                    acceptPcm(data, 0, size, extractor.sampleTime)
                    if (pending.isNotEmpty() && !drain()) return
                    if (!extractor.advance()) break
                }
                stage()
                if (pending.isNotEmpty()) drain()
                return
            }
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            var iterations = 0
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (iterations++ % 128 == 0) requireMediaAccess(stillAuthorized)
                if (SystemClock.elapsedRealtime() - lastProgress > 10_000) {
                    throw IllegalStateException("Audio decoder stalled")
                }
                if (!inputDone) {
                    val inputIndex = decoder.dequeueInputBuffer(WAIT_US)
                    if (inputIndex >= 0) {
                        val input = requireNotNull(decoder.getInputBuffer(inputIndex))
                        val time = extractor.sampleTime
                        val size = if (time < 0 || time >= endUs) -1 else extractor.readSampleData(input, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inputIndex, 0, size, time, 0)
                            extractor.advance()
                        }
                        lastProgress = SystemClock.elapsedRealtime()
                    }
                }
                when (val outputIndex = decoder.dequeueOutputBuffer(info, WAIT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val actual = decoder.outputFormat
                        sampleRate = if (actual.containsKey(MediaFormat.KEY_SAMPLE_RATE)) actual.getInteger(MediaFormat.KEY_SAMPLE_RATE) else sampleRate
                        channels = if (actual.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) actual.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else channels
                        encoding = if (actual.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            actual.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else AudioFormat.ENCODING_PCM_16BIT
                        lastProgress = SystemClock.elapsedRealtime()
                    }
                    else -> if (outputIndex >= 0) {
                        try {
                            if (info.size > 0) {
                                acceptPcm(requireNotNull(decoder.getOutputBuffer(outputIndex)), info.offset, info.size, info.presentationTimeUs)
                            }
                            outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        } finally {
                            decoder.releaseOutputBuffer(outputIndex, false)
                        }
                        // Release the codec's output buffer before invoking a suspending model call.
                        if (pending.isNotEmpty() && !drain()) return
                        lastProgress = SystemClock.elapsedRealtime()
                    }
                }
            }
            stage()
            if (pending.isNotEmpty()) drain()
            pcm.wipe()
        } finally {
            pending.forEach { it.first.fill(0) }
            scratch?.wipe()
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    private fun wav(pcm: ByteArray): ByteArray {
        val out = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(value: String) { out.put(value.toByteArray(Charsets.US_ASCII)) }
        tag("RIFF"); out.putInt(36 + pcm.size); tag("WAVE"); tag("fmt ")
        out.putInt(16); out.putShort(1); out.putShort(1); out.putInt(RATE)
        out.putInt(RATE * 2); out.putShort(2); out.putShort(16)
        tag("data"); out.putInt(pcm.size); out.put(pcm)
        return out.array()
    }

    private class WipingBuffer(size: Int) : ByteArrayOutputStream(size) {
        fun wipe() {
            buf.fill(0)
            reset()
        }
    }
}
