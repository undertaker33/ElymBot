package com.elymbot.android.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.R
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val AllowedMediaUriSchemes = setOf("content", "file", "android.resource")
private val PrivateUriSchemePrefixes = listOf("file:", "content:", "android.resource:")
private val PrivatePathSubstrings = listOf("/data/user/", "/data/data/", "/storage/emulated/", "/sdcard/")
private val WhitespaceCollapseRegex = Regex("\\s+")

internal fun <T> resolveChatDisplayPartsCore(
    explicitParts: List<ChatDisplayPart>,
    legacyImage: T?,
    legacyText: String,
    wrapLegacyImage: (T) -> ChatDisplayPart,
): List<ChatDisplayPart> {
    val normalizedExplicit = explicitParts.filterNot { it is ChatDisplayPart.Text && it.text.isEmpty() }
    if (normalizedExplicit.isNotEmpty()) return normalizedExplicit
    return buildList {
        if (legacyImage != null) add(wrapLegacyImage(legacyImage))
        if (legacyText.isNotEmpty()) add(ChatDisplayPart.Text(legacyText))
    }
}

internal fun resolveChatDisplayParts(message: ChatMessage): List<ChatDisplayPart> =
    resolveChatDisplayPartsCore(
        explicitParts = message.parts,
        legacyImage = message.image,
        legacyText = message.text,
    ) { uri ->
        ChatDisplayPart.Attachment(uri = uri, kind = ChatMediaKind.IMAGE)
    }

internal data class ChatReferencePreviewModel(
    val author: String?,
    val parts: List<ChatDisplayPart>,
    val thumbnailIndex: Int?,
    val thumbnailUri: Uri?,
    val isUnavailable: Boolean,
)

internal fun resolveChatReferencePreview(reference: ChatMessageReference): ChatReferencePreviewModel {
    val author = sanitizeReferenceAuthor(reference.author)
    var remaining = 240
    val source = reference.parts.ifEmpty { reference.text?.let { listOf(ChatDisplayPart.Text(it)) }.orEmpty() }
    val parts = buildList {
        for (part in source) {
            if (size >= 8) break
            if (part is ChatDisplayPart.Text) {
                if (remaining <= 0) continue
                val text = sanitizeInlineExcerpt(part.text.take(remaining)) ?: continue
                remaining -= text.length
                add(ChatDisplayPart.Text(text))
            } else add(part)
        }
    }
    val thumbnailIndex = parts.indexOfFirst {
        it is ChatDisplayPart.Attachment && it.kind == ChatMediaKind.IMAGE && it.uri != null && !it.tooLarge
    }.takeIf { it >= 0 }
    val thumbnailUri = thumbnailIndex?.let { (parts[it] as ChatDisplayPart.Attachment).uri }
    return ChatReferencePreviewModel(
        author = author,
        parts = parts,
        thumbnailIndex = thumbnailIndex,
        thumbnailUri = thumbnailUri,
        isUnavailable = parts.isEmpty(),
    )
}

internal fun isAllowedChatMediaUriScheme(scheme: String?): Boolean =
    scheme?.lowercase(Locale.ROOT) in AllowedMediaUriSchemes

internal fun sanitizeMediaDisplayName(raw: String?): String? {
    val cleaned = normalizeSingleLineText(raw) ?: return null
    if (looksLikePrivatePathOrUri(cleaned)) return null
    return cleaned
}

internal fun sanitizeUnsupportedKind(raw: String?): String? {
    val cleaned = normalizeSingleLineText(raw) ?: return null
    if (looksLikePrivatePathOrUri(cleaned)) return null
    return cleaned
}

internal fun sanitizeReferenceAuthor(raw: String?): String? {
    val cleaned = normalizeSingleLineText(raw) ?: return null
    if (looksLikePrivatePathOrUri(cleaned)) return null
    return cleaned
}

internal fun sanitizeInlineExcerpt(raw: String?): String? {
    if (raw == null) return null
    val cleaned = buildString(raw.length) {
        for (ch in raw) {
            append(if (ch.isISOControl() && ch != '\n' && ch != '\t') ' ' else ch)
        }
    }.trim()
    return cleaned.takeIf { it.isNotEmpty() }
}

private fun normalizeSingleLineText(raw: String?): String? {
    if (raw == null) return null
    val cleaned = buildString(raw.length) {
        for (ch in raw) {
            append(if (ch.isISOControl()) ' ' else ch)
        }
    }.replace(WhitespaceCollapseRegex, " ").trim()
    return cleaned.takeIf { it.isNotEmpty() }
}

private fun looksLikePrivatePathOrUri(value: String): Boolean {
    val lower = value.lowercase(Locale.ROOT)
    if (PrivateUriSchemePrefixes.any { lower.startsWith(it) }) return true
    if (value.startsWith("/") || value.startsWith("\\")) return true
    if (value.startsWith("~/") || value.startsWith("~\\")) return true
    if (value.startsWith("./") || value.startsWith(".\\")) return true
    if (value.startsWith("../") || value.startsWith("..\\")) return true
    if (value.length >= 3 && value[0].isLetter() && value[1] == ':' && (value[2] == '\\' || value[2] == '/')) {
        return true
    }
    if (PrivatePathSubstrings.any { it in lower }) return true
    return false
}

internal fun chatMediaKindLabelRes(kind: ChatMediaKind): Int = when (kind) {
    ChatMediaKind.IMAGE -> R.string.elym_media_image
    ChatMediaKind.VOICE -> R.string.elym_media_voice
    ChatMediaKind.AUDIO -> R.string.elym_media_audio
    ChatMediaKind.VIDEO -> R.string.elym_media_video
    ChatMediaKind.FILE -> R.string.elym_media_file
}

internal fun chatMediaUnavailableLabelRes(kind: ChatMediaKind): Int = when (kind) {
    ChatMediaKind.IMAGE -> R.string.elym_media_image_unavailable
    ChatMediaKind.VOICE -> R.string.elym_media_voice_unavailable
    ChatMediaKind.AUDIO -> R.string.elym_media_audio_unavailable
    ChatMediaKind.VIDEO -> R.string.elym_media_video_unavailable
    ChatMediaKind.FILE -> R.string.elym_media_file_unavailable
}

internal sealed interface ChatMediaBitmapState {
    data object Loading : ChatMediaBitmapState
    data class Ready(val bitmap: ImageBitmap) : ChatMediaBitmapState
    data object Unavailable : ChatMediaBitmapState
}

@Composable
internal fun rememberChatMediaBitmapState(uri: Uri?, maxDimension: Int = 1600): ChatMediaBitmapState {
    if (uri == null || !isAllowedChatMediaUriScheme(uri.scheme)) {
        return ChatMediaBitmapState.Unavailable
    }
    val context = LocalContext.current
    return key(uri, maxDimension, context) {
        val state by produceState<ChatMediaBitmapState>(ChatMediaBitmapState.Loading) {
            value = ChatMediaBitmapState.Loading
            value = withContext(Dispatchers.IO) {
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    val boundsStream = context.contentResolver.openInputStream(uri)
                        ?: return@withContext ChatMediaBitmapState.Unavailable
                    boundsStream.use { stream ->
                        BitmapFactory.decodeStream(stream, null, bounds)
                    }
                    currentCoroutineContext().ensureActive()
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                        return@withContext ChatMediaBitmapState.Unavailable
                    }
                    val options = BitmapFactory.Options().apply {
                        while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize.coerceAtLeast(1) > maxDimension.coerceIn(1, 2048)) {
                            inSampleSize = inSampleSize.coerceAtLeast(1) * 2
                        }
                    }
                    val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream, null, options)?.asImageBitmap()
                    } ?: return@withContext ChatMediaBitmapState.Unavailable
                    currentCoroutineContext().ensureActive()
                    decoded.prepareToDraw()
                    ChatMediaBitmapState.Ready(decoded)
                } catch (_: IOException) {
                    ChatMediaBitmapState.Unavailable
                } catch (_: SecurityException) {
                    ChatMediaBitmapState.Unavailable
                } catch (_: IllegalArgumentException) {
                    ChatMediaBitmapState.Unavailable
                }
            }
        }
        state
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatReferencePreview(
    reference: ChatMessageReference,
    onLeft: Boolean,
    modifier: Modifier = Modifier,
) {
    val preview = remember(reference) { resolveChatReferencePreview(reference) }
    val thumbnailState = preview.thumbnailUri?.let { rememberChatMediaBitmapState(it, maxDimension = 256) }
    val referenceShape = RoundedCornerShape(12.dp)
    val referenceBg = if (onLeft) ElymColors.surfaceHigh else PaperTop.copy(alpha = 0.78f)
    val barColor = if (preview.isUnavailable) Muted.copy(alpha = 0.45f) else Accent.copy(alpha = 0.72f)

    Row(
        modifier = modifier
            .clip(referenceShape)
            .background(referenceBg)
            .border(1.dp, Line.copy(alpha = 0.85f), referenceShape)
            .drawWithContent {
                drawContent()
                val barWidth = 3.dp.toPx()
                val insetStart = 6.dp.toPx()
                val insetVertical = 7.dp.toPx()
                val barHeight = (size.height - insetVertical * 2f).coerceAtLeast(0f)
                if (barHeight > 0f) {
                    val barX = if (layoutDirection == LayoutDirection.Rtl) {
                        size.width - insetStart - barWidth
                    } else {
                        insetStart
                    }
                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(barX, insetVertical),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                    )
                }
            }
            .padding(start = 15.dp, top = 7.dp, end = 10.dp, bottom = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.elym_media_reference_label),
                    color = Muted,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                preview.author?.let { author ->
                    Text(
                        text = author,
                        color = Ink,
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (preview.isUnavailable) {
                Text(
                    text = stringResource(R.string.elym_media_reference_unavailable),
                    color = Muted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    preview.parts.forEachIndexed { index, item ->
                        if (item is ChatDisplayPart.Text) {
                            Text(
                                text = item.text,
                                color = Ink.copy(alpha = 0.88f),
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            val isThumbnailItem = preview.thumbnailIndex == index
                            val forceUnavailable = isThumbnailItem && thumbnailState is ChatMediaBitmapState.Unavailable
                            ChatReferenceMediaTag(
                                part = item,
                                forceUnavailable = forceUnavailable,
                                onLeft = onLeft,
                            )
                        }
                    }
                }
            }
        }
        when (thumbnailState) {
            is ChatMediaBitmapState.Ready -> {
                Image(
                    bitmap = thumbnailState.bitmap,
                    contentDescription = stringResource(R.string.elym_media_reference_image),
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .border(1.dp, Line.copy(alpha = 0.8f), RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop,
                )
            }
            ChatMediaBitmapState.Loading -> {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (onLeft) Soft else SurfaceColor)
                        .border(1.dp, Line.copy(alpha = 0.8f), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(R.drawable.elym_photo, Modifier.size(16.dp), color = Muted.copy(alpha = 0.65f))
                }
            }
            ChatMediaBitmapState.Unavailable, null -> Unit
        }
    }
}

@Composable
private fun ChatReferenceMediaTag(
    part: ChatDisplayPart,
    forceUnavailable: Boolean,
    onLeft: Boolean,
) {
    val chipBg = if (onLeft) SurfaceColor else Soft.copy(alpha = 0.65f)
    val chipShape = RoundedCornerShape(8.dp)
    when (part) {
        is ChatDisplayPart.Attachment -> {
            val available = part.uri != null && !forceUnavailable && !part.tooLarge
            val typeLabel = if (part.tooLarge) {
                stringResource(R.string.elym_media_too_large, stringResource(chatMediaKindLabelRes(part.kind)))
            } else stringResource(if (available) chatMediaKindLabelRes(part.kind) else chatMediaUnavailableLabelRes(part.kind))
            val safeName = sanitizeMediaDisplayName(part.name)
            val displayText = if (safeName != null) {
                stringResource(R.string.elym_media_named_summary, typeLabel, safeName)
            } else {
                typeLabel
            }
            Row(
                modifier = Modifier
                    .clip(chipShape)
                    .background(chipBg)
                    .border(1.dp, Line.copy(alpha = 0.75f), chipShape)
                    .padding(horizontal = 7.dp, vertical = 3.dp)
                    .semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChatMediaGlyph(
                    kind = part.kind,
                    color = if (available) Accent else Muted,
                    size = 13.dp,
                )
                Text(
                    text = displayText,
                    color = if (available) Ink else Muted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        is ChatDisplayPart.Unsupported -> {
            val safeKind = sanitizeUnsupportedKind(part.kind)
            val label = if (safeKind != null) {
                stringResource(R.string.elym_media_unsupported_kind, safeKind)
            } else {
                stringResource(R.string.elym_media_unsupported)
            }
            Row(
                modifier = Modifier
                    .clip(chipShape)
                    .background(chipBg)
                    .border(1.dp, Line.copy(alpha = 0.75f), chipShape)
                    .padding(horizontal = 7.dp, vertical = 3.dp)
                    .semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(R.drawable.elym_info, Modifier.size(13.dp), color = Muted)
                Text(
                    text = label,
                    color = Muted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        is ChatDisplayPart.Text -> Unit
    }
}

@Composable
internal fun ChatDisplayPartItem(
    part: ChatDisplayPart,
    onLeft: Boolean,
    modifier: Modifier = Modifier,
) {
    when (part) {
        is ChatDisplayPart.Text -> ChatMessageBody(part.text)
        is ChatDisplayPart.Attachment -> {
            if (part.kind == ChatMediaKind.IMAGE && !part.tooLarge) {
                ChatImageDisplayPart(part = part, onLeft = onLeft, modifier = modifier)
            } else {
                ChatReadOnlyMediaCard(
                    kind = part.kind,
                    safeName = sanitizeMediaDisplayName(part.name),
                    available = part.uri != null && !part.tooLarge,
                    tooLarge = part.tooLarge,
                    onLeft = onLeft,
                    modifier = modifier,
                )
            }
        }
        is ChatDisplayPart.Unsupported -> {
            ChatUnsupportedPartCard(kind = part.kind, onLeft = onLeft, modifier = modifier)
        }
    }
}

@Composable
private fun ChatImageDisplayPart(
    part: ChatDisplayPart.Attachment,
    onLeft: Boolean,
    modifier: Modifier = Modifier,
) {
    val state = rememberChatMediaBitmapState(part.uri, maxDimension = 1600)
    when (state) {
        is ChatMediaBitmapState.Ready -> {
            Image(
                bitmap = state.bitmap,
                contentDescription = stringResource(R.string.elym_attachment),
                modifier = modifier
                    .widthIn(max = 210.dp)
                    .heightIn(max = 175.dp)
                    .clip(RoundedCornerShape(10.dp)),
                contentScale = ContentScale.Fit,
            )
        }
        ChatMediaBitmapState.Loading -> {
            val shape = RoundedCornerShape(10.dp)
            Box(
                modifier = modifier
                    .size(width = 140.dp, height = 96.dp)
                    .clip(shape)
                    .background(if (onLeft) ElymColors.surfaceHigh else PaperTop.copy(alpha = 0.72f))
                    .border(1.dp, Line.copy(alpha = 0.85f), shape),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(R.drawable.elym_photo, Modifier.size(22.dp), color = Muted.copy(alpha = 0.6f))
            }
        }
        ChatMediaBitmapState.Unavailable -> {
            ChatReadOnlyMediaCard(
                kind = ChatMediaKind.IMAGE,
                safeName = sanitizeMediaDisplayName(part.name),
                available = false,
                onLeft = onLeft,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun ChatReadOnlyMediaCard(
    kind: ChatMediaKind,
    safeName: String?,
    available: Boolean,
    onLeft: Boolean,
    modifier: Modifier = Modifier,
    tooLarge: Boolean = false,
) {
    val cardShape = RoundedCornerShape(12.dp)
    val cardBg = if (onLeft) PaperTop else SurfaceColor.copy(alpha = 0.76f)
    val badgeBg = if (onLeft) Soft else PaperTop
    val statusLabel = if (tooLarge) {
        stringResource(R.string.elym_media_too_large, stringResource(chatMediaKindLabelRes(kind)))
    } else stringResource(if (available) chatMediaKindLabelRes(kind) else chatMediaUnavailableLabelRes(kind))

    Row(
        modifier = modifier
            .widthIn(min = 132.dp, max = 317.dp)
            .clip(cardShape)
            .background(cardBg)
            .border(1.dp, Line.copy(alpha = 0.85f), cardShape)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(badgeBg),
            contentAlignment = Alignment.Center,
        ) {
            ChatMediaGlyph(
                kind = kind,
                color = if (available) Accent else Muted,
                size = 18.dp,
            )
        }
        Column(
            modifier = Modifier.weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (safeName != null) {
                Text(
                    text = safeName,
                    color = if (available) Ink else Muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusLabel,
                    color = Muted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(
                    text = statusLabel,
                    color = if (available) Ink else Muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ChatUnsupportedPartCard(
    kind: String,
    onLeft: Boolean,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(12.dp)
    val cardBg = if (onLeft) PaperTop else SurfaceColor.copy(alpha = 0.72f)
    val safeKind = sanitizeUnsupportedKind(kind)
    val label = if (safeKind != null) {
        stringResource(R.string.elym_media_unsupported_kind, safeKind)
    } else {
        stringResource(R.string.elym_media_unsupported)
    }

    Row(
        modifier = modifier
            .widthIn(max = 317.dp)
            .clip(cardShape)
            .background(cardBg)
            .border(1.dp, Line.copy(alpha = 0.85f), cardShape)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(R.drawable.elym_info, Modifier.size(16.dp), color = Muted)
        Text(
            text = label,
            color = Muted,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ChatMediaGlyph(
    kind: ChatMediaKind,
    color: Color,
    size: Dp = 18.dp,
) {
    when (kind) {
        ChatMediaKind.IMAGE -> Glyph(R.drawable.elym_photo, Modifier.size(size), color = color)
        ChatMediaKind.VOICE -> VoiceGlyph(color = color, modifier = Modifier.size(size))
        ChatMediaKind.AUDIO -> AudioWaveformGlyph(color = color, modifier = Modifier.size(size))
        ChatMediaKind.VIDEO -> VideoFrameGlyph(color = color, modifier = Modifier.size(size))
        ChatMediaKind.FILE -> FileDocumentGlyph(color = color, modifier = Modifier.size(size))
    }
}

@Composable
private fun VoiceGlyph(color: Color, modifier: Modifier = Modifier) {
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
private fun AudioWaveformGlyph(color: Color, modifier: Modifier = Modifier) {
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
private fun VideoFrameGlyph(color: Color, modifier: Modifier = Modifier) {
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
private fun FileDocumentGlyph(color: Color, modifier: Modifier = Modifier) {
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
