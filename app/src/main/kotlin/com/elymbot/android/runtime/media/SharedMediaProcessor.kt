package com.elymbot.android.runtime.media

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.ParcelFileDescriptor
import com.elymbot.core.contract.ModelAudioFormat
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class MediaAccessRevoked : Exception()

internal suspend fun requireMediaAccess(stillAuthorized: suspend () -> Boolean) {
    currentCoroutineContext().ensureActive()
    if (!stillAuthorized()) throw MediaAccessRevoked()
}

/** Projects a leased file without retaining it or performing network access itself. */
object SharedMediaProcessor {
    /** Reopens one derived frame from the same leased source. Exactly one locator is required. */
    suspend fun readFrame(
        file: File,
        timeMs: Long?,
        page: Int?,
        stillAuthorized: suspend () -> Boolean,
    ): MediaProjectionPart.Frame? = withContext(Dispatchers.IO) {
        if ((timeMs == null) == (page == null)) return@withContext null
        try {
            requireMediaAccess(stillAuthorized)
            if (!file.isFile || file.length() <= 0) return@withContext null
            val frame = if (page != null) {
                if (page !in 1..64 || file.length() > MediaProcessingLimits.FILE_BYTES) return@withContext null
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                    PdfRenderer(descriptor).use { pdf ->
                        if (page > pdf.pageCount) return@use null
                        pdf.openPage(page - 1).use { pdfPage ->
                            if (pdfPage.width <= 0 || pdfPage.height <= 0) return@use null
                            val scale = 1024.0 / maxOf(pdfPage.width, pdfPage.height)
                            val bitmap = Bitmap.createBitmap(
                                maxOf(1, (pdfPage.width * scale).toInt()),
                                maxOf(1, (pdfPage.height * scale).toInt()), Bitmap.Config.ARGB_8888,
                            )
                            try {
                                bitmap.eraseColor(Color.WHITE)
                                pdfPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                jpeg(bitmap, page = page)
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    }
                }
            } else {
                val time = requireNotNull(timeMs)
                if (time < 0 || file.length() > MediaProcessingLimits.AV_BYTES) return@withContext null
                val duration = mediaDuration(file) ?: return@withContext null
                if (time >= duration) return@withContext null
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(file.absolutePath)
                    if (!safeDimensions(retriever)) return@withContext null
                    videoFrame(retriever, time)
                } finally {
                    runCatching { retriever.release() }
                }
            }
            requireMediaAccess(stillAuthorized)
            frame
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    suspend fun process(
        request: MediaProcessingRequest,
        stillAuthorized: suspend () -> Boolean,
        transcribe: suspend (ByteArray, ModelAudioFormat) -> String?,
    ): MediaProcessingResult = withContext(Dispatchers.IO) {
        val parts = mutableListOf<MediaProjectionPart>()
        val issues = mutableSetOf<MediaProcessingIssue>()
        var remaining = request.maxTextChars.coerceIn(0, MediaProcessingLimits.TEXT_CHARS)
        var analyzedMillis = 0L
        fun addText(text: String?, source: MediaProjectionSource, range: MediaTimeRange? = null) {
            if (text == null) return
            if (text.length > remaining) issues += MediaProcessingIssue.TRUNCATED
            val bounded = text.take(remaining).trim()
            if (bounded.isNotEmpty()) {
                parts += MediaProjectionPart.Text(bounded, source, range)
            }
            remaining -= minOf(text.length, remaining)
        }
        try {
            requireMediaAccess(stillAuthorized)
            val limit = if (request.kind == SharedMediaKind.FILE) MediaProcessingLimits.FILE_BYTES else MediaProcessingLimits.AV_BYTES
            if (!request.file.isFile || request.file.length() <= 0) {
                return@withContext MediaProcessingResult(emptyList(), setOf(MediaProcessingIssue.FAILED))
            }
            if (request.file.length() > limit) {
                return@withContext MediaProcessingResult(emptyList(), setOf(MediaProcessingIssue.TOO_LARGE))
            }
            if (request.kind == SharedMediaKind.FILE) {
                if (remaining == 0) issues += MediaProcessingIssue.TRUNCATED
                else if (request.range != null) issues += MediaProcessingIssue.RANGE_INVALID
                else MediaDocuments.project(request, stillAuthorized, ::addText, parts, issues)
            } else {
                val duration = mediaDuration(request.file)
                val requested = request.range
                val analysisLimit = request.maxAnalysisMs.coerceIn(0, MediaProcessingLimits.ANALYSIS_MS)
                val frameLimit = request.maxFrames.coerceIn(0, MediaProcessingLimits.VIDEO_FRAMES)
                if (analysisLimit == 0L) return@withContext MediaProcessingResult(emptyList(), setOf(MediaProcessingIssue.TRUNCATED))
                if (requested != null && (requested.startMs < 0 || requested.endMs > Long.MAX_VALUE / 1000 ||
                        requested.endMs <= requested.startMs ||
                        requested.endMs - requested.startMs > analysisLimit ||
                        duration != null && requested.endMs > duration)) {
                    return@withContext MediaProcessingResult(emptyList(), setOf(MediaProcessingIssue.RANGE_INVALID))
                }
                val range = requested ?: duration?.let {
                    if (it > analysisLimit) issues.add(MediaProcessingIssue.TRUNCATED)
                    MediaTimeRange(0, minOf(it, analysisLimit))
                }
                if (range == null || range.endMs <= range.startMs) {
                    // A platform transcript can remain useful when the codec cannot inspect the source.
                    if (requested == null) addText(request.platformTranscript, MediaProjectionSource.PLATFORM_TRANSCRIPT)
                    issues += MediaProcessingIssue.UNSUPPORTED
                } else {
                    analyzedMillis = range.endMs - range.startMs
                    if (request.kind == SharedMediaKind.VIDEO) {
                        if (frameLimit == 0) issues += MediaProcessingIssue.TRUNCATED
                        else attempt(issues, MediaProcessingIssue.VIDEO_UNAVAILABLE) {
                            val frames = videoFrames(request, range, frameLimit, stillAuthorized)
                            if (frames.size < minOf(frameLimit.toLong(), range.endMs - range.startMs)) {
                                issues += MediaProcessingIssue.VIDEO_UNAVAILABLE
                            }
                            parts += frames
                        }
                        if (remaining == 0) issues += MediaProcessingIssue.TRUNCATED
                        else attempt(issues, MediaProcessingIssue.SUBTITLE_UNAVAILABLE) {
                            val subtitles = MediaSubtitles.read(request.file, range, stillAuthorized)
                            if (subtitles.items.isEmpty()) issues += MediaProcessingIssue.SUBTITLE_UNAVAILABLE
                            if (subtitles.truncated) issues += MediaProcessingIssue.TRUNCATED
                            subtitles.items.forEach { (text, time) -> addText(text, MediaProjectionSource.SUBTITLE, time) }
                        }
                    }
                    // Untimed platform transcripts cannot establish the contents of a requested excerpt.
                    val platformTranscript = request.platformTranscript?.takeIf { it.isNotBlank() }
                    if (platformTranscript != null && requested == null) {
                        if (duration != null && duration <= analysisLimit) {
                            addText(platformTranscript, MediaProjectionSource.PLATFORM_TRANSCRIPT)
                        } else {
                            // An untimed transcript cannot be safely sliced to the analysis budget.
                            issues += MediaProcessingIssue.TRUNCATED
                            issues += MediaProcessingIssue.TRANSCRIPT_UNAVAILABLE
                        }
                    } else if (remaining <= 0) {
                        issues += MediaProcessingIssue.TRUNCATED
                    } else {
                        var hasTranscript = false
                        attempt(issues, MediaProcessingIssue.AUDIO_UNAVAILABLE) {
                            MediaAudio.decode(request.file, range, stillAuthorized) { bytes, blockRange ->
                                try {
                                    requireMediaAccess(stillAuthorized)
                                    val text = try {
                                        transcribe(bytes, ModelAudioFormat.WAV)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        issues += MediaProcessingIssue.TRANSCRIPT_UNAVAILABLE
                                        null
                                    }
                                    requireMediaAccess(stillAuthorized)
                                    if (text == null || text.isNotEmpty() && text.isBlank()) {
                                        issues += MediaProcessingIssue.TRANSCRIPT_UNAVAILABLE
                                        false
                                    } else {
                                        hasTranscript = true
                                        addText(text, MediaProjectionSource.MODEL_TRANSCRIPT, blockRange)
                                        if (remaining <= 0 && blockRange.endMs < range.endMs) {
                                            issues += MediaProcessingIssue.TRUNCATED
                                        }
                                        remaining > 0
                                    }
                                } finally {
                                    bytes.fill(0)
                                }
                            }
                        }
                        if (!hasTranscript) issues += MediaProcessingIssue.TRANSCRIPT_UNAVAILABLE
                    }
                }
            }
            requireMediaAccess(stillAuthorized)
            MediaProcessingResult(parts.toList(), issues.toSet(), analyzedMillis)
        } catch (_: MediaAccessRevoked) {
            MediaProcessingResult(emptyList(), setOf(MediaProcessingIssue.UNAUTHORIZED))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            MediaProcessingResult(emptyList(), setOf(MediaProcessingIssue.FAILED))
        }
    }

    private suspend fun attempt(
        issues: MutableSet<MediaProcessingIssue>,
        failure: MediaProcessingIssue,
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (revoked: MediaAccessRevoked) {
            throw revoked
        } catch (_: Exception) {
            issues += failure
        }
    }

    private fun mediaDuration(file: java.io.File): Long? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private suspend fun videoFrames(
        request: MediaProcessingRequest,
        range: MediaTimeRange,
        frameLimit: Int,
        stillAuthorized: suspend () -> Boolean,
    ): List<MediaProjectionPart.Frame> {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(request.file.absolutePath)
            if (!safeDimensions(retriever)) return emptyList()
            val frames = mutableListOf<MediaProjectionPart.Frame>()
            val duration = range.endMs - range.startMs
            val count = minOf(frameLimit.toLong(), duration).toInt()
            for (index in 0 until count) {
                requireMediaAccess(stillAuthorized)
                val time = range.startMs + duration * (2L * index + 1) / (2L * count)
                try {
                    videoFrame(retriever, time)?.let(frames::add)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Preserve other frames and tracks when one frame cannot be decoded.
                }
            }
            return frames
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun safeDimensions(retriever: MediaMetadataRetriever): Boolean {
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toLongOrNull() ?: return false
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toLongOrNull() ?: return false
        return width in 1L..8192L && height in 1L..8192L &&
            width * height <= if (Build.VERSION.SDK_INT < 27) 8_000_000 else 33_000_000
    }

    private fun videoFrame(retriever: MediaMetadataRetriever, time: Long): MediaProjectionPart.Frame? {
        val bitmap = if (Build.VERSION.SDK_INT >= 27) {
            retriever.getScaledFrameAtTime(time * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 1024, 1024)
        } else {
            retriever.getFrameAtTime(time * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
        } ?: return null
        return try {
            val scale = minOf(1.0, 1024.0 / maxOf(bitmap.width, bitmap.height))
            if (scale == 1.0) jpeg(bitmap, timeMs = time)
            else {
                val scaled = Bitmap.createScaledBitmap(
                    bitmap, maxOf(1, (bitmap.width * scale).toInt()), maxOf(1, (bitmap.height * scale).toInt()), true,
                )
                try {
                    jpeg(scaled, timeMs = time)
                } finally {
                    scaled.recycle()
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun jpeg(bitmap: Bitmap, timeMs: Long? = null, page: Int? = null): MediaProjectionPart.Frame? =
        ByteArrayOutputStream().use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 80, output)) null
            else MediaProjectionPart.Frame(output.toByteArray(), "image/jpeg", timeMs, page)
        }
}
