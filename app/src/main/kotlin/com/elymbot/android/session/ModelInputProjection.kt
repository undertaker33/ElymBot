package com.elymbot.android.session

import com.elymbot.android.data.AgentMessageJson
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.SessionFrameSource
import com.elymbot.android.data.SessionHistoryAttachment
import com.elymbot.android.runtime.media.MediaProcessingLimits
import com.elymbot.android.runtime.media.MediaProcessingRequest
import com.elymbot.android.runtime.media.MediaProjectionPart
import com.elymbot.android.runtime.media.MediaRangeParseResult
import com.elymbot.android.runtime.media.MediaTimeRangeParser
import com.elymbot.android.runtime.media.MediaProcessingIssue
import com.elymbot.android.runtime.media.SharedMediaKind
import com.elymbot.android.runtime.media.SharedMediaProcessor
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.ModelAudioFormat
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformSegmentDetails
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.CancellationException

internal data class InputProjectionSource(
    val message: AgentMessage,
    val details: Map<Int, PlatformSegmentDetails>,
    val attachments: Map<Int, SessionHistoryAttachment>,
    val tooLargeIndices: Set<Int> = emptySet(),
    val platformInbox: PlatformInboundInboxEntity? = null,
)

/** Replaces the QQ Official self-mention only in a host-verified model projection. */
internal fun projectQqOfficialSelfMentionForModel(
    inbox: PlatformInboundInboxEntity?,
    message: AgentMessage,
): AgentMessage {
    val row = inbox ?: return message
    val origin = message.origin
    val installation = ToolInstallationIdentity(QQ_OFFICIAL_PLUGIN_ID, row.installationInstanceId)
    if (row.pluginId != QQ_OFFICIAL_PLUGIN_ID || row.channelId != QQ_OFFICIAL_PLUGIN_ID ||
        row.installationInstanceId.isBlank() || row.accountId.isBlank() || row.sessionId.isBlank() ||
        row.messageId.isBlank() || message.messageId != row.messageId ||
        row.historyVisibility !in setOf(
            PlatformHistoryVisibility.GROUP_MEMBER.name,
            PlatformHistoryVisibility.GROUP_PUBLIC.name,
        ) ||
        origin.installationIdentity != installation || origin.channelId != row.channelId ||
        origin.accountId != row.accountId || origin.conversationId != row.conversationId ||
        origin.actorId != row.actorId || origin.scene != PlatformMessageScene.GROUP
    ) return message

    val targetMatches = when (row.processing) {
        PlatformInboundProcessing.TRIGGER_AGENT.name -> {
            val target = message.target
            target != null &&
                row.targetChannelId == target.channelId && target.channelId == origin.channelId &&
                row.targetConversationId == target.conversationId && target.conversationId == origin.conversationId &&
                row.targetAccountId == target.accountId && target.accountId == origin.accountId &&
                row.targetActorId == null && target.actorId == null &&
                target.installationIdentity == installation && target.scene == PlatformMessageScene.GROUP &&
                target.copy(actorId = null) == origin.copy(actorId = null)
        }

        PlatformInboundProcessing.CONTEXT_ONLY.name -> message.target == null &&
            row.targetChannelId == null && row.targetConversationId == null &&
            row.targetAccountId == null && row.targetActorId == null

        else -> false
    }
    if (!targetMatches) return message

    var changed = false
    val segments = message.segments.map { segment ->
        if (segment is AgentMessageSegment.Mention && !segment.all && segment.accountId == row.accountId) {
            changed = true
            AgentMessageSegment.Text(
                segment.displayName?.trim()?.takeIf { it.isNotEmpty() && row.accountId !in it }?.let { "@$it" }
                    ?: "[The bot was mentioned]",
            )
        } else {
            segment
        }
    }
    return if (changed) message.copy(segments = segments) else message
}

/** Excludes inline quotations, attachments, and their extracted contents. */
internal fun currentUserProse(source: InputProjectionSource, includeVoiceTranscript: Boolean = false): String =
    source.message.segments.mapIndexedNotNull { index, segment ->
        val detail = source.details[index]
        if (detail?.inlineQuote == true) null
        else when (segment) {
            is AgentMessageSegment.Text -> segment.value
            is AgentMessageSegment.Audio -> detail?.transcript?.takeIf { includeVoiceTranscript && detail.voice }
            else -> null
        }
    }.joinToString("\n")

/** Shared by current and referenced input. Failed reservations leave the budget unchanged. */
internal class MediaInputBudget {
    private var remaining = MediaProcessingLimits.ATTACHMENT_TOTAL_BYTES
    private var imageRemaining = MediaProcessingLimits.IMAGE_TOTAL_BYTES

    fun canReserve(size: Long, limit: Long, image: Boolean = false): Boolean =
        size in 1..minOf(remaining, limit, if (image) imageRemaining else Long.MAX_VALUE)

    fun reserve(size: Long, limit: Long, image: Boolean = false): Boolean {
        if (!canReserve(size, limit, image)) return false
        remaining -= size
        if (image) imageRemaining -= size
        return true
    }
}

/** Keeps source coordinates for continuation and applies the same limits to quoted and current input. */
internal class ModelInputProjection(
    private val assets: PrivateAssetStore,
    private val stillAuthorized: suspend () -> Boolean,
    private val transcribe: suspend (ByteArray, ModelAudioFormat) -> String?,
    private val allowDerivedFrames: Boolean,
) {
    val parts = mutableListOf<ModelContentPart>()
    val imagePaths = mutableListOf<String>()
    val frameSources = mutableMapOf<Int, SessionFrameSource>()
    private var textRemaining = MediaProcessingLimits.TEXT_CHARS
    private var framesRemaining = MediaProcessingLimits.VIDEO_FRAMES
    private val budget = MediaInputBudget()
    private var analysisRemaining = MediaProcessingLimits.ANALYSIS_MS

    suspend fun append(
        source: InputProjectionSource,
        referenced: Boolean,
        rangeText: String,
        includeInlineQuote: Boolean = true,
    ) {
        if (referenced) parts += ModelContentPart.Text("[Referenced message]\n")
        val range = MediaTimeRangeParser.parseResult(rangeText)
        var inline = false
        val message = projectQqOfficialSelfMentionForModel(source.platformInbox, source.message)
        if (!referenced) message.communityContext?.let { context ->
            if (!stillAuthorized()) throw IllegalStateException("Input authorization changed")
            val body = context.postBody.take(minOf(textRemaining / 2, 16_384))
            textRemaining -= body.length
            if (body.isNotEmpty()) parts += ModelContentPart.Text("[Public post by ${context.postAuthorId}]\n$body\n[Comment]\n")
        }
        for ((index, segment) in message.segments.withIndex()) {
            if (!includeInlineQuote && source.details[index]?.inlineQuote == true) continue
            if (!stillAuthorized()) throw IllegalStateException("Input authorization changed")
            val details = source.details[index]
            if ((details?.inlineQuote == true) != inline) {
                inline = !inline
                parts += ModelContentPart.Text(when {
                    inline -> "[Referenced content]\n"
                    referenced -> "\n[Referenced message]\n"
                    else -> "\n[Current message]\n"
                })
            }
            when (segment) {
                is AgentMessageSegment.Image -> {
                    if (index in source.tooLargeIndices) {
                        parts += ModelContentPart.Text("[Image exceeds the input limit]")
                        continue
                    }
                    val attachment = source.attachments[index]
                    val bytes = attachment?.takeIf {
                        budget.canReserve(it.byteSize, MediaProcessingLimits.IMAGE_BYTES, image = true)
                    }?.let { readImage(it) }
                    if (bytes == null) parts += ModelContentPart.Text("[Image unavailable]")
                    else {
                        val image = requireNotNull(attachment)
                        check(budget.reserve(image.byteSize, MediaProcessingLimits.IMAGE_BYTES, image = true))
                        imagePaths += image.privatePath
                        parts += ModelContentPart.Image(bytes, image.mediaType)
                    }
                }
                is AgentMessageSegment.Audio, is AgentMessageSegment.Video, is AgentMessageSegment.File -> {
                    val attachment = source.attachments[index]
                    val platformVoice = segment is AgentMessageSegment.Audio && details?.voice == true &&
                        !details.transcript.isNullOrBlank()
                    val voiceOriginalAvailable = !platformVoice || attachment?.let { assets.isAvailable(it.privatePath) } == true
                    if (!stillAuthorized()) throw IllegalStateException("Input authorization changed")
                    if (platformVoice && range == MediaRangeParseResult.None) {
                        val duration = details?.durationMillis
                        val canUseTranscript = duration != null && duration in 1..analysisRemaining ||
                            duration == null && !voiceOriginalAvailable && analysisRemaining > 0
                        if (canUseTranscript && textRemaining > 0) {
                            val fullTranscript = requireNotNull(details?.transcript)
                            val transcript = fullTranscript.take(textRemaining)
                            parts += ModelContentPart.Text("[Platform transcript]\n$transcript")
                            textRemaining -= transcript.length
                            if (duration != null) analysisRemaining -= duration
                            if (transcript.length < fullTranscript.length) parts += ModelContentPart.Text("[Text extraction limit reached]")
                            if (!voiceOriginalAvailable) parts += ModelContentPart.Text(
                                if (index in source.tooLargeIndices) "[Audio exceeds the input limit]" else "[Audio original unavailable]",
                            )
                            continue
                        }
                    }
                    if (platformVoice && range != MediaRangeParseResult.None && !voiceOriginalAvailable) {
                        parts += ModelContentPart.Text("[Time range unavailable for untimed platform transcript]")
                        if (attachment == null) parts += ModelContentPart.Text(
                            if (index in source.tooLargeIndices) "[Audio exceeds the input limit]" else "[Audio original unavailable]",
                        )
                        continue
                    }
                    if (platformVoice && !voiceOriginalAvailable) {
                        parts += ModelContentPart.Text("[Platform transcript exceeds the analysis limit]")
                        parts += ModelContentPart.Text(
                            if (index in source.tooLargeIndices) "[Audio exceeds the input limit]" else "[Audio original unavailable]",
                        )
                        continue
                    }
                    if (index in source.tooLargeIndices) {
                        parts += ModelContentPart.Text("[Attachment exceeds the input limit]")
                        continue
                    }
                    if (attachment == null) {
                        parts += ModelContentPart.Text("[Attachment unavailable]")
                        continue
                    }
                    val kind = when (segment) {
                        is AgentMessageSegment.Audio -> SharedMediaKind.AUDIO
                        is AgentMessageSegment.Video -> SharedMediaKind.VIDEO
                        else -> SharedMediaKind.FILE
                    }
                    if (range is MediaRangeParseResult.Invalid && kind != SharedMediaKind.FILE) {
                        parts += ModelContentPart.Text("[Invalid media time range]")
                        continue
                    }
                    val limit = if (kind == SharedMediaKind.FILE) MediaProcessingLimits.FILE_BYTES else MediaProcessingLimits.AV_BYTES
                    if (!budget.reserve(attachment.byteSize, limit)) {
                        parts += ModelContentPart.Text("[Attachment exceeds the remaining input limit]")
                        continue
                    }
                    if (kind == SharedMediaKind.FILE && textRemaining == 0 && framesRemaining == 0 ||
                        kind != SharedMediaKind.FILE && analysisRemaining <= 0) {
                        parts += ModelContentPart.Text("[Media analysis limit reached]")
                        continue
                    }
                    val result = try {
                        assets.withAssetFile(attachment.privatePath, limit) { file ->
                            SharedMediaProcessor.process(
                                MediaProcessingRequest(file, attachment.mediaType, when (segment) {
                                    is AgentMessageSegment.Audio -> segment.resource.displayName
                                    is AgentMessageSegment.Video -> segment.resource.displayName
                                    is AgentMessageSegment.File -> segment.resource.displayName
                                    else -> null
                                }, kind, (range as? MediaRangeParseResult.Valid)?.range?.takeIf { kind != SharedMediaKind.FILE },
                                    details?.transcript?.takeIf { range == MediaRangeParseResult.None }, maxTextChars = textRemaining,
                                    maxFrames = if (allowDerivedFrames) framesRemaining else 0,
                                    maxAnalysisMs = analysisRemaining),
                                stillAuthorized,
                            ) { bytes, format ->
                                if (stillAuthorized() && (!platformVoice || range is MediaRangeParseResult.Valid)) transcribe(bytes, format) else null
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    if (result == null) {
                        parts += ModelContentPart.Text("[Attachment unavailable]")
                        continue
                    }
                    check(stillAuthorized() && MediaProcessingIssue.UNAUTHORIZED !in result.issues) {
                        "Input authorization changed"
                    }
                    analysisRemaining = (analysisRemaining - result.analyzedMillis.coerceAtLeast(0)).coerceAtLeast(0)
                    for (part in result.parts) {
                        when (part) {
                            is MediaProjectionPart.Text -> {
                                val text = part.text.take(textRemaining)
                                textRemaining -= text.length
                                if (text.isNotEmpty()) parts += ModelContentPart.Text(
                                    "[${part.source.name}${part.range?.let { " ${it.startMs}-${it.endMs}ms" }.orEmpty()}]\n$text",
                                )
                            }
                            is MediaProjectionPart.Frame -> {
                                if (allowDerivedFrames && framesRemaining > 0) {
                                    framesRemaining--
                                    parts += ModelContentPart.Text(
                                        part.timeMs?.let { "[Video frame near ${it}ms]" }
                                            ?: part.page?.let { "[Document page $it]" } ?: "[Media frame]",
                                    )
                                    frameSources[imagePaths.size] = SessionFrameSource(attachment.privatePath, part.timeMs, part.page)
                                    imagePaths += attachment.privatePath
                                    parts += ModelContentPart.Image(part.bytes, part.mediaType)
                                }
                            }
                        }
                    }
                    if (result.issues.isNotEmpty()) parts += ModelContentPart.Text(
                        "[Media limitations: ${result.issues.joinToString { it.name }}]",
                    )
                    if (!allowDerivedFrames && (kind == SharedMediaKind.VIDEO ||
                            attachment.mediaType.equals("application/pdf", true))) {
                        parts += ModelContentPart.Text("[Visual content unavailable]")
                    }
                    if (textRemaining == 0) parts += ModelContentPart.Text("[Text extraction limit reached]")
                    if (framesRemaining == 0) parts += ModelContentPart.Text("[Frame limit reached]")
                }
                else -> parts += ModelContentPart.Text(AgentMessageJson.describe(segment))
            }
        }
    }

    private suspend fun readImage(attachment: SessionHistoryAttachment): ByteArray? = try {
        assets.withAssetInput(attachment.privatePath, MediaProcessingLimits.IMAGE_BYTES) { input ->
            if (!stillAuthorized()) null else input.readBytes()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
