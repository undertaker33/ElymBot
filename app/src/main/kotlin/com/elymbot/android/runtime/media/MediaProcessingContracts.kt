package com.elymbot.android.runtime.media

import java.io.File

enum class SharedMediaKind { AUDIO, VIDEO, FILE }

data class MediaTimeRange(val startMs: Long, val endMs: Long)

/** The file is valid for the duration of the host's asset lease. */
data class MediaProcessingRequest(
    val file: File,
    val mediaType: String,
    val displayName: String?,
    val kind: SharedMediaKind,
    val range: MediaTimeRange? = null,
    val platformTranscript: String? = null,
    val maxTextChars: Int = MediaProcessingLimits.TEXT_CHARS,
    val maxFrames: Int = MediaProcessingLimits.VIDEO_FRAMES,
    val maxAnalysisMs: Long = MediaProcessingLimits.ANALYSIS_MS,
)

enum class MediaProjectionSource { PLATFORM_TRANSCRIPT, MODEL_TRANSCRIPT, SUBTITLE, DOCUMENT }

sealed interface MediaProjectionPart {
    data class Text(
        val text: String,
        val source: MediaProjectionSource,
        val range: MediaTimeRange? = null,
    ) : MediaProjectionPart

    /** timeMs is the requested video sample time. page is one-based for PDF pages. */
    data class Frame(
        val bytes: ByteArray,
        val mediaType: String,
        val timeMs: Long? = null,
        val page: Int? = null,
    ) : MediaProjectionPart
}

enum class MediaProcessingIssue {
    UNAUTHORIZED, TOO_LARGE, UNSUPPORTED, FAILED, RANGE_INVALID, TRUNCATED,
    AUDIO_UNAVAILABLE, VIDEO_UNAVAILABLE, SUBTITLE_UNAVAILABLE, TRANSCRIPT_UNAVAILABLE,
}

data class MediaProcessingResult(
    val parts: List<MediaProjectionPart>,
    val issues: Set<MediaProcessingIssue>,
    val analyzedMillis: Long = 0,
)

object MediaProcessingLimits {
    const val IMAGE_BYTES = 12L * 1024 * 1024
    const val IMAGE_TOTAL_BYTES = 24L * 1024 * 1024
    const val AV_BYTES = 100L * 1024 * 1024
    const val ATTACHMENT_TOTAL_BYTES = 150L * 1024 * 1024
    const val FILE_BYTES = 32L * 1024 * 1024
    const val TEXT_CHARS = 40_000
    const val ANALYSIS_MS = 600_000L
    const val VIDEO_FRAMES = 20
}
