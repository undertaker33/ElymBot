package com.elymbot.core.contract

/** Optional host capability. Return options only for an explicit user request to send media. */
interface MediaReplySubmitter : ReplySubmitter {
    suspend fun availableMedia(key: AgentExecutionKey): List<ReplyMediaOption>

    /** Revalidate tokens, source, original target and authorization before durable queuing. */
    suspend fun submitMedia(submission: MediaReplySubmission): ReplySubmissionResult
}

enum class ReplyMediaKind { IMAGE, AUDIO, VIDEO, FILE }

enum class ReplyMediaSource { CURRENT, REFERENCE, HISTORY }

/** Token is opaque and bound by the host to the execution and original destination. */
data class ReplyMediaOption(
    val token: String,
    val kind: ReplyMediaKind,
    val displayName: String?,
    val source: ReplyMediaSource,
)

data class MediaReplySubmission(
    val context: ReplySubmissionContext,
    val messages: List<MediaReplyMessage>,
)

data class MediaReplyMessage(
    val segments: List<ReplyMediaSegment>,
    val suggestedDelayMillis: Long,
)

sealed interface ReplyMediaSegment {
    data class Text(val text: String) : ReplyMediaSegment
    data class Existing(val token: String) : ReplyMediaSegment
}
