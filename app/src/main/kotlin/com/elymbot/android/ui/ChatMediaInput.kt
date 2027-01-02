package com.elymbot.android.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.R
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal object ChatMediaInputLimits {
    const val MaxPartsPerTurn: Int = 32
    const val KiB: Long = 1024L
    const val MiB: Long = 1024L * 1024L
    const val MaxTotalAttachmentBytes: Long = 150L * MiB
    const val MaxSingleImageBytes: Long = 12L * MiB
    const val MaxTotalImageBytes: Long = 24L * MiB
    const val MaxSingleAudioVideoBytes: Long = 100L * MiB
    const val MaxSingleFileBytes: Long = 32L * MiB
}

internal sealed interface ChatDraftSegment {
    val id: Long

    data class Text(
        override val id: Long,
        val text: String,
    ) : ChatDraftSegment

    data class Attachment(
        override val id: Long,
        val uriString: String,
        val kind: ChatMediaKind,
        val displayName: String? = null,
        val sizeBytes: Long? = null,
    ) : ChatDraftSegment
}

internal data class ChatDraftState(
    val segments: List<ChatDraftSegment> = emptyList(),
    val nextSegmentId: Long = 1L,
) {
    val hasAttachments: Boolean
        get() = segments.any { it is ChatDraftSegment.Attachment }

    val hasAnyContent: Boolean
        get() = segments.isNotEmpty()
}

internal data class PickedMediaCandidate(
    val uriString: String,
    val kind: ChatMediaKind,
    val displayName: String? = null,
    val sizeBytes: Long? = null,
)

internal enum class ChatMediaInputRejection {
    MaxPartsExceeded,
    TotalAttachmentSizeExceeded,
    SingleImageSizeExceeded,
    ImageTotalSizeExceeded,
    SingleAudioVideoSizeExceeded,
    SingleFileSizeExceeded,
    UnsupportedSource,
}

internal class ChatMediaLimitException(val reason: ChatMediaInputRejection) : Exception()

internal data class ChatMediaInputFeedback(
    val rejection: ChatMediaInputRejection? = null,
    val skippedCount: Int = 0,
    val pickerUnavailable: Boolean = false,
)

internal data class ChatMediaAppendResult(
    val state: ChatDraftState,
    val remainingDraftText: String,
    val draftCleared: Boolean,
    val addedCount: Int,
    val rejectedCount: Int,
    val primaryRejection: ChatMediaInputRejection?,
)

internal data class ChatDraftRemoveResult(
    val state: ChatDraftState,
    val restoredDraftText: String?,
)

internal sealed interface ChatDraftSubmissionPart {
    data class Text(val text: String) : ChatDraftSubmissionPart
    data class Attachment(val uriString: String, val kind: ChatMediaKind) : ChatDraftSubmissionPart
}

internal sealed interface ChatDraftValidationResult {
    data object Empty : ChatDraftValidationResult
    data class Valid(val parts: List<ChatDraftSubmissionPart>) : ChatDraftValidationResult
    data class Rejected(val reason: ChatMediaInputRejection) : ChatDraftValidationResult
}

internal fun extractUriScheme(uriString: String): String? {
    val colon = uriString.indexOf(':')
    if (colon <= 0) return null
    val scheme = uriString.substring(0, colon)
    if (!scheme[0].isLetter()) return null
    for (i in 1 until scheme.length) {
        val ch = scheme[i]
        if (!ch.isLetterOrDigit() && ch != '+' && ch != '-' && ch != '.') return null
    }
    return scheme
}

private fun singleAttachmentRejection(
    kind: ChatMediaKind,
    sizeBytes: Long?,
): ChatMediaInputRejection? {
    if (sizeBytes == null || sizeBytes < 0L) return null
    return when (kind) {
        ChatMediaKind.IMAGE -> if (sizeBytes > ChatMediaInputLimits.MaxSingleImageBytes) {
            ChatMediaInputRejection.SingleImageSizeExceeded
        } else {
            null
        }
        ChatMediaKind.VOICE,
        ChatMediaKind.AUDIO,
        ChatMediaKind.VIDEO,
        -> if (sizeBytes > ChatMediaInputLimits.MaxSingleAudioVideoBytes) {
            ChatMediaInputRejection.SingleAudioVideoSizeExceeded
        } else {
            null
        }
        ChatMediaKind.FILE -> if (sizeBytes > ChatMediaInputLimits.MaxSingleFileBytes) {
            ChatMediaInputRejection.SingleFileSizeExceeded
        } else {
            null
        }
    }
}

internal fun appendPickedMedia(
    currentState: ChatDraftState,
    currentDraftText: String,
    candidates: List<PickedMediaCandidate>,
): ChatMediaAppendResult {
    if (candidates.isEmpty()) {
        return ChatMediaAppendResult(
            state = currentState,
            remainingDraftText = currentDraftText,
            draftCleared = false,
            addedCount = 0,
            rejectedCount = 0,
            primaryRejection = null,
        )
    }

    val shouldCommitDraftText = currentDraftText.isNotEmpty()

    var partCount = currentState.segments.size + if (shouldCommitDraftText) 1 else 0
    var totalAttachmentBytes = currentState.segments
        .filterIsInstance<ChatDraftSegment.Attachment>()
        .sumOf { it.sizeBytes?.coerceAtLeast(0L) ?: 0L }
    var totalImageBytes = currentState.segments
        .filterIsInstance<ChatDraftSegment.Attachment>()
        .filter { it.kind == ChatMediaKind.IMAGE }
        .sumOf { it.sizeBytes?.coerceAtLeast(0L) ?: 0L }

    val accepted = mutableListOf<PickedMediaCandidate>()
    var primaryRejection: ChatMediaInputRejection? = null
    var rejectedCount = 0

    for (candidate in candidates) {
        val scheme = extractUriScheme(candidate.uriString)
        val rejection = when {
            !isAllowedChatMediaUriScheme(scheme) -> ChatMediaInputRejection.UnsupportedSource
            singleAttachmentRejection(candidate.kind, candidate.sizeBytes) != null ->
                singleAttachmentRejection(candidate.kind, candidate.sizeBytes)
            partCount + 1 > ChatMediaInputLimits.MaxPartsPerTurn -> ChatMediaInputRejection.MaxPartsExceeded
            candidate.kind == ChatMediaKind.IMAGE &&
                candidate.sizeBytes != null &&
                candidate.sizeBytes > 0L &&
                totalImageBytes + candidate.sizeBytes > ChatMediaInputLimits.MaxTotalImageBytes ->
                ChatMediaInputRejection.ImageTotalSizeExceeded
            candidate.sizeBytes != null &&
                candidate.sizeBytes > 0L &&
                totalAttachmentBytes + candidate.sizeBytes > ChatMediaInputLimits.MaxTotalAttachmentBytes ->
                ChatMediaInputRejection.TotalAttachmentSizeExceeded
            else -> null
        }

        if (rejection != null) {
            if (primaryRejection == null) primaryRejection = rejection
            rejectedCount += 1
            continue
        }

        accepted += candidate
        partCount += 1
        val knownSize = candidate.sizeBytes?.takeIf { it > 0L } ?: 0L
        totalAttachmentBytes += knownSize
        if (candidate.kind == ChatMediaKind.IMAGE) {
            totalImageBytes += knownSize
        }
    }

    if (accepted.isEmpty()) {
        return ChatMediaAppendResult(
            state = currentState,
            remainingDraftText = currentDraftText,
            draftCleared = false,
            addedCount = 0,
            rejectedCount = rejectedCount,
            primaryRejection = primaryRejection,
        )
    }

    var nextId = currentState.nextSegmentId
    val updatedSegments = ArrayList<ChatDraftSegment>(
        currentState.segments.size + (if (shouldCommitDraftText) 1 else 0) + accepted.size,
    )
    updatedSegments.addAll(currentState.segments)
    if (shouldCommitDraftText) {
        updatedSegments.add(ChatDraftSegment.Text(id = nextId++, text = currentDraftText))
    }
    for (item in accepted) {
        updatedSegments.add(
            ChatDraftSegment.Attachment(
                id = nextId++,
                uriString = item.uriString,
                kind = item.kind,
                displayName = sanitizeMediaDisplayName(item.displayName),
                sizeBytes = item.sizeBytes?.takeIf { it >= 0L },
            ),
        )
    }

    return ChatMediaAppendResult(
        state = ChatDraftState(segments = updatedSegments, nextSegmentId = nextId),
        remainingDraftText = if (shouldCommitDraftText) "" else currentDraftText,
        draftCleared = shouldCommitDraftText,
        addedCount = accepted.size,
        rejectedCount = rejectedCount,
        primaryRejection = primaryRejection,
    )
}

internal fun removeDraftSegment(
    currentState: ChatDraftState,
    currentDraftText: String,
    segmentId: Long,
): ChatDraftRemoveResult {
    val remaining = currentState.segments.filterNot { it.id == segmentId }
    if (remaining.size == currentState.segments.size) {
        return ChatDraftRemoveResult(state = currentState, restoredDraftText = null)
    }
    val trailingText = remaining.lastOrNull() as? ChatDraftSegment.Text
    if (trailingText != null && currentDraftText.isEmpty()) {
        return ChatDraftRemoveResult(
            state = currentState.copy(segments = remaining.dropLast(1)),
            restoredDraftText = trailingText.text,
        )
    }
    return ChatDraftRemoveResult(
        state = currentState.copy(segments = remaining),
        restoredDraftText = null,
    )
}

internal fun pullBackTrailingTextSegment(
    currentState: ChatDraftState,
    currentDraftText: String,
    segmentId: Long,
    maxDraftLength: Int = MaxComposerDraftLength,
): ChatDraftRemoveResult {
    val last = currentState.segments.lastOrNull() as? ChatDraftSegment.Text
        ?: return ChatDraftRemoveResult(state = currentState, restoredDraftText = null)
    if (last.id != segmentId) {
        return ChatDraftRemoveResult(state = currentState, restoredDraftText = null)
    }
    val merged = if (currentDraftText.isEmpty()) {
        last.text
    } else {
        "${last.text}\n$currentDraftText"
    }
    if (merged.length > maxDraftLength) {
        return ChatDraftRemoveResult(state = currentState, restoredDraftText = null)
    }
    return ChatDraftRemoveResult(
        state = currentState.copy(segments = currentState.segments.dropLast(1)),
        restoredDraftText = merged,
    )
}

internal fun buildDraftSubmissionParts(
    state: ChatDraftState,
    draftText: String,
): List<ChatDraftSubmissionPart> = buildList {
    for (segment in state.segments) {
        when (segment) {
            is ChatDraftSegment.Text -> {
                if (segment.text.isNotEmpty()) add(ChatDraftSubmissionPart.Text(segment.text))
            }
            is ChatDraftSegment.Attachment -> {
                add(ChatDraftSubmissionPart.Attachment(segment.uriString, segment.kind))
            }
        }
    }
    val tail = if (state.segments.isEmpty()) draftText.trim() else draftText
    if (tail.isNotEmpty()) {
        add(ChatDraftSubmissionPart.Text(tail))
    }
}

internal fun validateDraftForSubmission(
    state: ChatDraftState,
    draftText: String,
): ChatDraftValidationResult {
    val parts = buildDraftSubmissionParts(state, draftText)
    if (parts.isEmpty() || parts.all { it is ChatDraftSubmissionPart.Text && it.text.isBlank() }) {
        return ChatDraftValidationResult.Empty
    }
    if (parts.size > ChatMediaInputLimits.MaxPartsPerTurn) {
        return ChatDraftValidationResult.Rejected(ChatMediaInputRejection.MaxPartsExceeded)
    }
    var totalAttachmentBytes = 0L
    var totalImageBytes = 0L
    for (segment in state.segments) {
        if (segment !is ChatDraftSegment.Attachment) continue
        if (!isAllowedChatMediaUriScheme(extractUriScheme(segment.uriString))) {
            return ChatDraftValidationResult.Rejected(ChatMediaInputRejection.UnsupportedSource)
        }
        singleAttachmentRejection(segment.kind, segment.sizeBytes)?.let {
            return ChatDraftValidationResult.Rejected(it)
        }
        val knownSize = segment.sizeBytes?.takeIf { it > 0L } ?: 0L
        totalAttachmentBytes += knownSize
        if (segment.kind == ChatMediaKind.IMAGE) {
            totalImageBytes += knownSize
            if (totalImageBytes > ChatMediaInputLimits.MaxTotalImageBytes) {
                return ChatDraftValidationResult.Rejected(ChatMediaInputRejection.ImageTotalSizeExceeded)
            }
        }
        if (totalAttachmentBytes > ChatMediaInputLimits.MaxTotalAttachmentBytes) {
            return ChatDraftValidationResult.Rejected(ChatMediaInputRejection.TotalAttachmentSizeExceeded)
        }
    }
    return ChatDraftValidationResult.Valid(parts)
}

internal fun canUseLegacySingleSend(
    parts: List<ChatDraftSubmissionPart>,
    replyToMessageId: String? = null,
): Boolean {
    if (replyToMessageId != null) return false
    return parts.size == 1 && parts[0] is ChatDraftSubmissionPart.Text
}

internal fun toChatInputParts(parts: List<ChatDraftSubmissionPart>): List<ChatInputPart> =
    parts.map { part ->
        when (part) {
            is ChatDraftSubmissionPart.Text -> ChatInputPart.Text(part.text)
            is ChatDraftSubmissionPart.Attachment -> ChatInputPart.Attachment(Uri.parse(part.uriString), part.kind)
        }
    }

internal sealed interface SentPartSignature {
    data class Text(val text: String) : SentPartSignature
    data class Attachment(val kind: ChatMediaKind) : SentPartSignature
}

internal data class SentDraft(
    val parts: List<SentPartSignature>,
    val knownEchoIds: Set<String> = emptySet(),
    val expectedEchoes: Int = 1,
) {
    fun watchNewEcho(messages: List<ChatMessage>, pending: SentDraft?): SentDraft {
        val known = messages.asSequence().filter(::matches).map(ChatMessage::id).toSet()
        val unseen = if (pending != null && parts == pending.parts) {
            (pending.expectedEchoes - known.count { it !in pending.knownEchoIds }).coerceAtLeast(0)
        } else {
            0
        }
        return copy(knownEchoIds = known, expectedEchoes = unseen + 1)
    }

    fun hasNewEcho(messages: List<ChatMessage>): Boolean =
        messages.count { matches(it) && it.id !in knownEchoIds } >= expectedEchoes

    internal fun matches(message: ChatMessage): Boolean {
        if (message.assistant) return false
        val resolvedParts = resolveChatDisplayParts(message)
        val messageSignatures = resolvedParts.mapNotNull { part ->
            when (part) {
                is ChatDisplayPart.Text -> part.text.trim().takeIf { it.isNotEmpty() }?.let(SentPartSignature::Text)
                is ChatDisplayPart.Attachment -> SentPartSignature.Attachment(part.kind)
                is ChatDisplayPart.Unsupported -> null
            }
        }
        if (messageSignatures == parts) return true
        // Legacy fallback: single [Text, Image] echoed via legacy (image, text) fields without explicit parts.
        if (
            message.parts.isEmpty() &&
            parts.size == 2 &&
            parts[0] is SentPartSignature.Text &&
            parts[1] == SentPartSignature.Attachment(ChatMediaKind.IMAGE)
        ) {
            return messageSignatures == listOf(parts[1], parts[0])
        }
        return false
    }

    companion object {
        fun fromText(text: String): SentDraft {
            val trimmed = text.trim()
            return SentDraft(
                parts = if (trimmed.isEmpty()) emptyList() else listOf(SentPartSignature.Text(trimmed)),
            )
        }

        fun fromSubmissionParts(parts: List<ChatDraftSubmissionPart>): SentDraft =
            SentDraft(
                parts = parts.mapNotNull { part ->
                    when (part) {
                        is ChatDraftSubmissionPart.Text ->
                            part.text.trim().takeIf { it.isNotEmpty() }?.let(SentPartSignature::Text)
                        is ChatDraftSubmissionPart.Attachment ->
                            SentPartSignature.Attachment(part.kind)
                    }
                },
            )
    }
}

internal data class ChatSessionDraftEntry(
    val textFieldValue: TextFieldValue = TextFieldValue(),
    val draftState: ChatDraftState = ChatDraftState(),
) {
    val isEmpty: Boolean
        get() = textFieldValue.text.isEmpty() && draftState.segments.isEmpty()
}

@Stable
internal class ChatSessionDraftStore(
    initialEntries: Map<String, ChatSessionDraftEntry> = emptyMap(),
) {
    private val entries = mutableStateMapOf<String, ChatSessionDraftEntry>().apply {
        putAll(initialEntries)
    }

    fun get(sessionId: String): ChatSessionDraftEntry = entries[sessionId] ?: ChatSessionDraftEntry()

    fun update(sessionId: String, entry: ChatSessionDraftEntry) {
        if (entry.isEmpty) {
            entries.remove(sessionId)
        } else {
            entries[sessionId] = entry
        }
    }

    fun updateText(sessionId: String, value: TextFieldValue) {
        val current = get(sessionId)
        update(sessionId, current.copy(textFieldValue = value))
    }

    fun updateDraftState(sessionId: String, state: ChatDraftState) {
        val current = get(sessionId)
        update(sessionId, current.copy(draftState = state))
    }

    fun clearIfMatches(
        sessionId: String,
        expectedTrimmedText: String,
        expectedSegments: List<ChatDraftSegment>,
    ) {
        val current = get(sessionId)
        if (current.textFieldValue.text.trim() == expectedTrimmedText && current.draftState.segments == expectedSegments) {
            entries.remove(sessionId)
        }
    }

    fun clearTextOnlyIfMatches(
        sessionId: String,
        expectedTrimmedText: String,
    ) {
        val current = get(sessionId)
        if (current.textFieldValue.text.trim() == expectedTrimmedText) {
            update(sessionId, current.copy(textFieldValue = TextFieldValue()))
        }
    }

    fun snapshot(): Map<String, ChatSessionDraftEntry> = entries.toMap()

    companion object {
        val Saver: Saver<ChatSessionDraftStore, Any> = listSaver<ChatSessionDraftStore, String>(
            save = { store -> encodeChatSessionDraftStore(store) },
            restore = { saved -> decodeChatSessionDraftStore(saved) },
        )
    }
}

internal fun encodeChatSessionDraftStore(store: ChatSessionDraftStore): List<String> = buildList {
    val entries = store.snapshot()
    add(entries.size.toString())
    for ((sessionId, entry) in entries) {
        add(sessionId)
        add(entry.textFieldValue.text)
        add(entry.textFieldValue.selection.start.toString())
        add(entry.textFieldValue.selection.end.toString())
        add(entry.draftState.nextSegmentId.toString())
        add(entry.draftState.segments.size.toString())
        for (segment in entry.draftState.segments) {
            when (segment) {
                is ChatDraftSegment.Text -> {
                    add("T")
                    add(segment.id.toString())
                    add(segment.text)
                }
                is ChatDraftSegment.Attachment -> {
                    add("A")
                    add(segment.id.toString())
                    add(segment.uriString)
                    add(segment.kind.name)
                    add(segment.displayName.orEmpty())
                    add((segment.sizeBytes ?: -1L).toString())
                }
            }
        }
    }
}

internal fun decodeChatSessionDraftStore(saved: List<String>): ChatSessionDraftStore {
    if (saved.isEmpty()) return ChatSessionDraftStore()
    var cursor = 0
    fun next(): String? = saved.getOrNull(cursor++)
    val entryCount = next()?.toIntOrNull()?.takeIf { it >= 0 } ?: return ChatSessionDraftStore()
    val restored = LinkedHashMap<String, ChatSessionDraftEntry>(entryCount)
    repeat(entryCount) {
        val sessionId = next() ?: return ChatSessionDraftStore(restored)
        val text = next() ?: return ChatSessionDraftStore(restored)
        val rawStart = next()?.toIntOrNull() ?: text.length
        val rawEnd = next()?.toIntOrNull() ?: text.length
        val selStart = rawStart.coerceIn(0, text.length)
        val selEnd = rawEnd.coerceIn(0, text.length)
        val nextSegmentId = next()?.toLongOrNull()?.coerceAtLeast(1L) ?: 1L
        val segmentCount = next()?.toIntOrNull()?.takeIf { it >= 0 } ?: return ChatSessionDraftStore(restored)
        val segments = ArrayList<ChatDraftSegment>(segmentCount)
        var maxId = 0L
        repeat(segmentCount) {
            val tag = next() ?: return ChatSessionDraftStore(restored)
            when (tag) {
                "T" -> {
                    val segId = next()?.toLongOrNull() ?: return ChatSessionDraftStore(restored)
                    val segText = next() ?: return ChatSessionDraftStore(restored)
                    if (segId > maxId) maxId = segId
                    segments += ChatDraftSegment.Text(id = segId, text = segText)
                }
                "A" -> {
                    val segId = next()?.toLongOrNull() ?: return ChatSessionDraftStore(restored)
                    val uriString = next() ?: return ChatSessionDraftStore(restored)
                    val kindName = next() ?: return ChatSessionDraftStore(restored)
                    val displayName = next()?.takeIf { it.isNotEmpty() }
                    val sizeBytes = next()?.toLongOrNull()?.takeIf { it >= 0L }
                    val kind = runCatching { ChatMediaKind.valueOf(kindName) }.getOrNull()
                        ?: return ChatSessionDraftStore(restored)
                    if (segId > maxId) maxId = segId
                    segments += ChatDraftSegment.Attachment(
                        id = segId,
                        uriString = uriString,
                        kind = kind,
                        displayName = displayName,
                        sizeBytes = sizeBytes,
                    )
                }
                else -> return ChatSessionDraftStore(restored)
            }
        }
        val entry = ChatSessionDraftEntry(
            textFieldValue = TextFieldValue(text = text, selection = TextRange(selStart, selEnd)),
            draftState = ChatDraftState(
                segments = segments,
                nextSegmentId = maxOf(nextSegmentId, maxId + 1L),
            ),
        )
        if (!entry.isEmpty) {
            restored[sessionId] = entry
        }
    }
    return ChatSessionDraftStore(restored)
}

internal class OpenMultipleChatDocumentsContract : ActivityResultContract<Array<String>, List<Uri>>() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            if (input.isNotEmpty()) {
                putExtra(Intent.EXTRA_MIME_TYPES, input)
            }
        }

    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> {
        if (resultCode != Activity.RESULT_OK || intent == null) return emptyList()
        return extractPickedDocumentUris(intent)
    }
}

internal fun extractPickedDocumentUris(intent: Intent): List<Uri> {
    val clipData = intent.clipData
    if (clipData != null && clipData.itemCount > 0) {
        return buildList(clipData.itemCount) {
            for (index in 0 until clipData.itemCount) {
                clipData.getItemAt(index)?.uri?.let(::add)
            }
        }
    }
    return listOfNotNull(intent.data)
}

internal suspend fun inspectPickedMediaCandidates(
    context: Context,
    uris: List<Uri>,
    kind: ChatMediaKind,
): List<PickedMediaCandidate> = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    uris.map { uri ->
        val uriString = uri.toString()
        if (!isAllowedChatMediaUriScheme(uri.scheme)) {
            return@map PickedMediaCandidate(
                uriString = uriString,
                kind = kind,
                displayName = null,
                sizeBytes = null,
            )
        }
        var rawName: String? = null
        var sizeBytes: Long? = null
        try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        rawName = cursor.getString(nameIdx)
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx).takeIf { it >= 0L }
                    }
                }
            }
        } catch (_: SecurityException) {
            Unit
        } catch (_: IllegalArgumentException) {
            Unit
        } catch (_: UnsupportedOperationException) {
            Unit
        }

        if (uri.scheme.equals("file", ignoreCase = true)) {
            val file = uri.path?.let(::File)?.takeIf(File::isFile)
            if (rawName == null && file != null) {
                rawName = file.name
            }
            if (sizeBytes == null && file != null) {
                sizeBytes = file.length().takeIf { it >= 0L }
            }
        } else if (sizeBytes == null) {
            sizeBytes = try {
                resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                    descriptor.length.takeIf { it >= 0L }
                }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: UnsupportedOperationException) {
                null
            }
        }

        PickedMediaCandidate(
            uriString = uriString,
            kind = kind,
            displayName = sanitizeMediaDisplayName(rawName),
            sizeBytes = sizeBytes,
        )
    }
}

@Composable
internal fun formatChatMediaInputFeedback(feedback: ChatMediaInputFeedback): String {
    if (feedback.pickerUnavailable) {
        return stringResource(R.string.chat_input_picker_unavailable)
    }
    val reason = when (feedback.rejection) {
        ChatMediaInputRejection.MaxPartsExceeded ->
            stringResource(R.string.chat_input_limit_max_parts, ChatMediaInputLimits.MaxPartsPerTurn)
        ChatMediaInputRejection.TotalAttachmentSizeExceeded ->
            stringResource(
                R.string.chat_input_limit_total_size,
                (ChatMediaInputLimits.MaxTotalAttachmentBytes / ChatMediaInputLimits.MiB).toInt(),
            )
        ChatMediaInputRejection.SingleImageSizeExceeded ->
            stringResource(
                R.string.chat_input_limit_single_image,
                (ChatMediaInputLimits.MaxSingleImageBytes / ChatMediaInputLimits.MiB).toInt(),
            )
        ChatMediaInputRejection.ImageTotalSizeExceeded ->
            stringResource(
                R.string.chat_input_limit_total_images,
                (ChatMediaInputLimits.MaxTotalImageBytes / ChatMediaInputLimits.MiB).toInt(),
            )
        ChatMediaInputRejection.SingleAudioVideoSizeExceeded ->
            stringResource(
                R.string.chat_input_limit_single_av,
                (ChatMediaInputLimits.MaxSingleAudioVideoBytes / ChatMediaInputLimits.MiB).toInt(),
            )
        ChatMediaInputRejection.SingleFileSizeExceeded ->
            stringResource(
                R.string.chat_input_limit_single_file,
                (ChatMediaInputLimits.MaxSingleFileBytes / ChatMediaInputLimits.MiB).toInt(),
            )
        ChatMediaInputRejection.UnsupportedSource, null ->
            stringResource(R.string.chat_input_unsupported_source)
    }
    return if (feedback.skippedCount > 0) {
        pluralStringResource(R.plurals.chat_input_partial_skipped, feedback.skippedCount, feedback.skippedCount, reason)
    } else {
        reason
    }
}

@Composable
private fun formatMediaSizeLabel(sizeBytes: Long): String {
    val safe = sizeBytes.coerceAtLeast(0L)
    return when {
        safe >= ChatMediaInputLimits.MiB -> {
            val mib = safe.toDouble() / ChatMediaInputLimits.MiB.toDouble()
            stringResource(R.string.chat_input_size_mib, String.format(Locale.US, "%.1f", mib))
        }
        safe >= ChatMediaInputLimits.KiB -> {
            val kib = safe.toDouble() / ChatMediaInputLimits.KiB.toDouble()
            stringResource(R.string.chat_input_size_kib, String.format(Locale.US, "%.0f", kib))
        }
        else -> stringResource(R.string.chat_input_size_bytes, safe)
    }
}

@Composable
internal fun ChatDraftPreviewStrip(
    segments: List<ChatDraftSegment>,
    enabled: Boolean,
    onRemoveSegment: (Long) -> Unit,
    onPullBackTextSegment: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (segments.isEmpty()) return
    val reduced = LocalReducedMotion.current
    val listState = rememberLazyListState()
    var previousSize by remember { mutableIntStateOf(segments.size) }
    LaunchedEffect(segments.size) {
        if (segments.size > previousSize && segments.isNotEmpty()) {
            val target = segments.lastIndex
            if (reduced) {
                listState.scrollToItem(target)
            } else {
                listState.animateScrollToItem(target)
            }
        }
        previousSize = segments.size
    }
    val imageCount = remember(segments) {
        segments.count { it is ChatDraftSegment.Attachment && it.kind == ChatMediaKind.IMAGE }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = SurfaceColor,
        border = BorderStroke(1.dp, Line),
        shadowElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (segments.size > 1) {
                ChatDraftCountPill(
                    count = segments.size,
                    maxCount = ChatMediaInputLimits.MaxPartsPerTurn,
                    modifier = Modifier.padding(start = 10.dp, end = 2.dp),
                )
            }
            LazyRow(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(
                    start = if (segments.size > 1) 6.dp else 10.dp,
                    end = 10.dp,
                    top = 8.dp,
                    bottom = 8.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(segments, key = { _, item -> item.id }) { index, segment ->
                    when (segment) {
                        is ChatDraftSegment.Text -> {
                            val isTrailing = index == segments.lastIndex
                            ChatDraftTextSegmentChip(
                                segment = segment,
                                enabled = enabled,
                                canPullBack = isTrailing,
                                onPullBack = { onPullBackTextSegment(segment.id) },
                                onRemove = { onRemoveSegment(segment.id) },
                            )
                        }
                        is ChatDraftSegment.Attachment -> {
                            ChatDraftAttachmentChip(
                                segment = segment,
                                singleImageInDraft = segment.kind == ChatMediaKind.IMAGE && imageCount == 1,
                                enabled = enabled,
                                onRemove = { onRemoveSegment(segment.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatDraftCountPill(
    count: Int,
    maxCount: Int,
    modifier: Modifier = Modifier,
) {
    Text(
        text = stringResource(R.string.chat_input_segment_count, count, maxCount),
        color = Accent,
        style = TextStyle(
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Bold,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
            lineHeightStyle = LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Center,
                trim = LineHeightStyle.Trim.Both,
            ),
        ),
        maxLines = 1,
        modifier = modifier
            .clip(CircleShape)
            .background(Soft)
            .padding(horizontal = 8.dp, vertical = 5.dp),
    )
}

@Composable
private fun ChatDraftTextSegmentChip(
    segment: ChatDraftSegment.Text,
    enabled: Boolean,
    canPullBack: Boolean,
    onPullBack: () -> Unit,
    onRemove: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val pullBackLabel = stringResource(R.string.chat_input_edit_text_segment)
    val removeLabel = stringResource(R.string.chat_input_remove_text_segment)
    Row(
        modifier = Modifier
            .height(56.dp)
            .clip(shape)
            .background(Soft.copy(alpha = 0.72f))
            .border(1.dp, Accent.copy(alpha = 0.22f), shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .widthIn(min = 44.dp, max = 160.dp)
                .height(56.dp)
                .then(
                    if (canPullBack) {
                        Modifier.clickable(
                            enabled = enabled,
                            role = Role.Button,
                            onClickLabel = pullBackLabel,
                            onClick = onPullBack,
                        )
                    } else {
                        Modifier
                    },
                )
                .padding(start = 10.dp, end = 2.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = segment.text,
                color = Ink,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DraftSegmentRemoveButton(
            label = removeLabel,
            enabled = enabled,
            onClick = onRemove,
        )
    }
}

@Composable
private fun ChatDraftAttachmentChip(
    segment: ChatDraftSegment.Attachment,
    singleImageInDraft: Boolean,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val safeName = sanitizeMediaDisplayName(segment.displayName)
    val kindLabel = stringResource(chatMediaKindLabelRes(segment.kind))
    val sizeLabel = segment.sizeBytes?.let { formatMediaSizeLabel(it) }
    val removeLabel = when {
        segment.kind == ChatMediaKind.IMAGE && (singleImageInDraft || safeName == null) ->
            stringResource(R.string.elym_remove_image)
        else ->
            stringResource(R.string.chat_input_remove_item, safeName ?: kindLabel)
    }

    Row(
        modifier = Modifier
            .height(56.dp)
            .clip(shape)
            .background(PaperTop)
            .border(1.dp, Line.copy(alpha = 0.85f), shape)
            .padding(start = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (segment.kind == ChatMediaKind.IMAGE) {
            DraftImageThumbnail(uriString = segment.uriString)
        } else {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Soft),
                contentAlignment = Alignment.Center,
            ) {
                ChatInputMediaGlyph(kind = segment.kind, color = Accent, size = 18.dp)
            }
        }
        Column(
            modifier = Modifier.widthIn(min = 36.dp, max = 132.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            val primaryText = safeName ?: if (segment.kind == ChatMediaKind.IMAGE) {
                stringResource(R.string.elym_attachment)
            } else {
                kindLabel
            }
            val secondaryText = when {
                safeName != null && sizeLabel != null ->
                    stringResource(R.string.chat_input_media_meta, kindLabel, sizeLabel)
                safeName != null -> kindLabel
                sizeLabel != null -> sizeLabel
                else -> null
            }
            Text(
                text = primaryText,
                color = Ink,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (secondaryText != null) {
                Text(
                    text = secondaryText,
                    color = Muted,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        DraftSegmentRemoveButton(
            label = removeLabel,
            enabled = enabled,
            onClick = onRemove,
        )
    }
}

@Composable
private fun DraftImageThumbnail(uriString: String) {
    val parsed = remember(uriString) {
        if (isAllowedChatMediaUriScheme(extractUriScheme(uriString))) Uri.parse(uriString) else null
    }
    val state = rememberChatMediaBitmapState(parsed, maxDimension = 256)
    val thumbShape = RoundedCornerShape(10.dp)
    when (state) {
        is ChatMediaBitmapState.Ready -> {
            Image(
                bitmap = state.bitmap,
                contentDescription = stringResource(R.string.elym_attachment),
                modifier = Modifier
                    .size(40.dp)
                    .clip(thumbShape)
                    .border(1.dp, Line.copy(alpha = 0.75f), thumbShape),
                contentScale = ContentScale.Crop,
            )
        }
        ChatMediaBitmapState.Loading, ChatMediaBitmapState.Unavailable -> {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(thumbShape)
                    .background(Soft)
                    .border(1.dp, Line.copy(alpha = 0.75f), thumbShape),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(
                    R.drawable.elym_photo,
                    Modifier.size(18.dp),
                    color = if (state is ChatMediaBitmapState.Loading) Accent else Muted,
                )
            }
        }
    }
}

@Composable
private fun DraftSegmentRemoveButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            )
            .semanticsLabel(label),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            R.drawable.elym_close,
            Modifier.size(16.dp),
            color = if (enabled) Muted else Muted.copy(alpha = 0.45f),
        )
    }
}

@Composable
internal fun ChatInputMenuItem(
    label: String,
    icon: @Composable (Color) -> Unit,
    index: Int = 0,
    enabled: Boolean = true,
    upward: Boolean = false,
    onClick: () -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val enter = remember { Animatable(if (reduced) 1f else 0f) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale = animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) 0.96f else 1f,
        animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
        label = "Chat input menu item press",
    )
    LaunchedEffect(reduced) {
        if (!reduced) {
            delay(ElymBotMotion.PopupItemDelayBaseMillis + index * ElymBotMotion.PopupItemStaggerMillis)
            enter.animateTo(1f, tween(ElymBotMotion.PopupItemMillis, easing = ElymBotMotion.PopupItemEasing))
        }
    }
    val tint = if (enabled) Ink else Muted.copy(alpha = 0.5f)
    val startShift = if (upward) 8f else -8f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .graphicsLayer {
                val p = enter.value
                alpha = p.coerceIn(0f, 1f)
                translationY = (1f - p) * startShift
                val s = (0.94f + 0.06f * p) * pressScale.value
                scaleX = s
                scaleY = s
            }
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(start = 12.dp, end = 18.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        icon(tint)
        Text(
            text = label,
            color = tint,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun ChatInputMediaGlyph(
    kind: ChatMediaKind,
    color: Color,
    size: Dp = 18.dp,
) {
    when (kind) {
        ChatMediaKind.IMAGE -> Glyph(R.drawable.elym_photo, Modifier.size(size), color = color)
        ChatMediaKind.VOICE -> InputVoiceGlyph(color = color, modifier = Modifier.size(size))
        ChatMediaKind.AUDIO -> InputAudioGlyph(color = color, modifier = Modifier.size(size))
        ChatMediaKind.VIDEO -> InputVideoGlyph(color = color, modifier = Modifier.size(size))
        ChatMediaKind.FILE -> InputFileGlyph(color = color, modifier = Modifier.size(size))
    }
}

@Composable
private fun InputVoiceGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        val stroke = Stroke(width = 1.75f * minOf(sx, sy), cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(9f * sx, 3.5f * sy),
            size = Size(6f * sx, 10f * sy),
            cornerRadius = CornerRadius(3f * sx, 3f * sy),
            style = stroke,
        )
        val cradle = Path().apply {
            arcTo(
                rect = Rect(6f * sx, 6.5f * sy, 18f * sx, 16.5f * sy),
                startAngleDegrees = 0f,
                sweepAngleDegrees = 180f,
                forceMoveTo = true,
            )
        }
        drawPath(cradle, color = color, style = stroke)
        drawLine(color, Offset(12f * sx, 16.5f * sy), Offset(12f * sx, 20.5f * sy), strokeWidth = stroke.width, cap = StrokeCap.Round)
        drawLine(color, Offset(9f * sx, 20.5f * sy), Offset(15f * sx, 20.5f * sy), strokeWidth = stroke.width, cap = StrokeCap.Round)
    }
}

@Composable
private fun InputAudioGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        val strokeWidth = 1.9f * minOf(sx, sy)
        val bars = listOf(
            4.5f to (9.5f to 14.5f),
            8.25f to (6.5f to 17.5f),
            12f to (4.5f to 19.5f),
            15.75f to (7.5f to 16.5f),
            19.5f to (10f to 14f),
        )
        for ((x, span) in bars) {
            drawLine(
                color = color,
                start = Offset(x * sx, span.first * sy),
                end = Offset(x * sx, span.second * sy),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
private fun InputVideoGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        val stroke = Stroke(width = 1.75f * minOf(sx, sy), cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(3.5f * sx, 5f * sy),
            size = Size(17f * sx, 14f * sy),
            cornerRadius = CornerRadius(2.5f * sx, 2.5f * sy),
            style = stroke,
        )
        drawLine(color, Offset(7.5f * sx, 5f * sy), Offset(7.5f * sx, 19f * sy), strokeWidth = stroke.width)
        drawLine(color, Offset(16.5f * sx, 5f * sy), Offset(16.5f * sx, 19f * sy), strokeWidth = stroke.width)
        drawLine(color, Offset(3.5f * sx, 9.5f * sy), Offset(7.5f * sx, 9.5f * sy), strokeWidth = stroke.width)
        drawLine(color, Offset(3.5f * sx, 14.5f * sy), Offset(7.5f * sx, 14.5f * sy), strokeWidth = stroke.width)
        drawLine(color, Offset(16.5f * sx, 9.5f * sy), Offset(20.5f * sx, 9.5f * sy), strokeWidth = stroke.width)
        drawLine(color, Offset(16.5f * sx, 14.5f * sy), Offset(20.5f * sx, 14.5f * sy), strokeWidth = stroke.width)
    }
}

@Composable
private fun InputFileGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        val stroke = Stroke(width = 1.75f * minOf(sx, sy), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val outline = Path().apply {
            moveTo(6f * sx, 3.5f * sy)
            lineTo(14f * sx, 3.5f * sy)
            lineTo(18.5f * sx, 8f * sy)
            lineTo(18.5f * sx, 20.5f * sy)
            lineTo(6f * sx, 20.5f * sy)
            close()
        }
        drawPath(outline, color = color, style = stroke)
        val fold = Path().apply {
            moveTo(14f * sx, 3.5f * sy)
            lineTo(14f * sx, 8f * sy)
            lineTo(18.5f * sx, 8f * sy)
        }
        drawPath(fold, color = color, style = stroke)
        drawLine(color, Offset(9f * sx, 12.5f * sy), Offset(15.5f * sx, 12.5f * sy), strokeWidth = stroke.width, cap = StrokeCap.Round)
        drawLine(color, Offset(9f * sx, 16f * sy), Offset(13.5f * sx, 16f * sy), strokeWidth = stroke.width, cap = StrokeCap.Round)
    }
}
