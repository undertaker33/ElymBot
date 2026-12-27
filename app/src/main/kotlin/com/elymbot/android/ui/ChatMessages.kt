package com.elymbot.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.R
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.launch

internal const val ChatTimeGroupGapMillis: Long = 5L * 60L * 1000L
internal const val ChatTimeRecentCalendarDays: Long = 6L
private val ChatTimeHourMinuteFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

internal sealed interface ChatTimeLabel {
    val timeText: String

    data class Weekday(val dayOfWeek: DayOfWeek, override val timeText: String) : ChatTimeLabel

    data class MonthDay(val month: Int, val dayOfMonth: Int, override val timeText: String) : ChatTimeLabel

    data class YearMonthDay(
        val year: Int,
        val month: Int,
        val dayOfMonth: Int,
        override val timeText: String,
    ) : ChatTimeLabel
}

internal fun resolveChatTimeLabel(
    timestampEpochMillis: Long,
    nowEpochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): ChatTimeLabel {
    val messageZoned = Instant.ofEpochMilli(timestampEpochMillis).atZone(zoneId)
    val nowDate = Instant.ofEpochMilli(nowEpochMillis).atZone(zoneId).toLocalDate()
    val messageDate = messageZoned.toLocalDate()
    val timeText = ChatTimeHourMinuteFormatter.format(messageZoned)
    val daysAgo = ChronoUnit.DAYS.between(messageDate, nowDate)
    return when {
        daysAgo in 0L..ChatTimeRecentCalendarDays -> ChatTimeLabel.Weekday(messageZoned.dayOfWeek, timeText)
        messageDate.year == nowDate.year -> ChatTimeLabel.MonthDay(messageDate.monthValue, messageDate.dayOfMonth, timeText)
        else -> ChatTimeLabel.YearMonthDay(messageDate.year, messageDate.monthValue, messageDate.dayOfMonth, timeText)
    }
}

internal fun computeChatTimeGroupHeaders(
    messages: List<ChatMessage>,
    nowEpochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): Map<String, ChatTimeLabel> {
    if (messages.isEmpty()) return emptyMap()
    val headers = LinkedHashMap<String, ChatTimeLabel>()
    var previousKnownTimestamp: Long? = null
    for (message in messages) {
        val timestamp = message.timestampEpochMillis
        if (message.localReceipt || timestamp == null) continue
        val previous = previousKnownTimestamp
        if (previous == null || exceedsChatTimeGroupGap(previous, timestamp)) {
            headers[message.id] = resolveChatTimeLabel(timestamp, nowEpochMillis, zoneId)
        }
        previousKnownTimestamp = timestamp
    }
    return headers
}

private fun exceedsChatTimeGroupGap(previous: Long, current: Long): Boolean {
    val delta = if (current >= previous) {
        current.toULong() - previous.toULong()
    } else {
        previous.toULong() - current.toULong()
    }
    return delta > ChatTimeGroupGapMillis.toULong()
}

internal fun DayOfWeek.chatWeekdayLabelRes(): Int = when (this) {
    DayOfWeek.MONDAY -> R.string.elym_chat_weekday_monday
    DayOfWeek.TUESDAY -> R.string.elym_chat_weekday_tuesday
    DayOfWeek.WEDNESDAY -> R.string.elym_chat_weekday_wednesday
    DayOfWeek.THURSDAY -> R.string.elym_chat_weekday_thursday
    DayOfWeek.FRIDAY -> R.string.elym_chat_weekday_friday
    DayOfWeek.SATURDAY -> R.string.elym_chat_weekday_saturday
    DayOfWeek.SUNDAY -> R.string.elym_chat_weekday_sunday
}

@Composable
internal fun formatChatTimeLabel(label: ChatTimeLabel): String = when (label) {
    is ChatTimeLabel.Weekday -> stringResource(
        R.string.elym_chat_time_weekday,
        stringResource(label.dayOfWeek.chatWeekdayLabelRes()),
        label.timeText,
    )
    is ChatTimeLabel.MonthDay -> stringResource(
        R.string.elym_chat_time_month_day,
        label.month,
        label.dayOfMonth,
        label.timeText,
    )
    is ChatTimeLabel.YearMonthDay -> stringResource(
        R.string.elym_chat_time_year_month_day,
        label.year,
        label.month,
        label.dayOfMonth,
        label.timeText,
    )
}

@Composable
internal fun ChatTimeGroupHeader(
    label: ChatTimeLabel,
    modifier: Modifier = Modifier,
) {
    val text = formatChatTimeLabel(label)
    Box(
        modifier = modifier.fillMaxWidth().padding(top = 4.dp, bottom = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = Muted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun LocalChatReceipt(text: String) {
    val multiline = '\n' in text
    val shape = if (multiline) RoundedCornerShape(14.dp) else CircleShape
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(
            modifier = if (multiline) Modifier.fillMaxWidth().padding(horizontal = 12.dp) else Modifier,
            shape = shape,
            color = SurfaceColor,
            border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        ) {
            SelectionContainer {
                Text(
                    text,
                    Modifier.padding(horizontal = 12.dp, vertical = if (multiline) 10.dp else 6.dp),
                    color = if (multiline) Ink else Muted,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    textAlign = if (multiline) TextAlign.Start else TextAlign.Center,
                )
            }
        }
    }
}

@Composable
internal fun MessageBubble(
    message: ChatMessage,
    persona: String,
    modifier: Modifier = Modifier,
    onRetryDelivery: ((String) -> Unit)?,
    readOnlyExternal: Boolean = false,
    popIn: Boolean = false,
    highlighted: Boolean = false,
    highlightedRecordId: String? = null,
) {
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val manual = message.deliveryTargets.any { it.manual }
    val onLeft = !manual && if (readOnlyExternal) !message.assistant else message.assistant
    val authorLabel = when {
        manual -> stringResource(R.string.pc_manual)
        readOnlyExternal -> if (!message.assistant) message.author?.takeIf { it.isNotBlank() } else null
        message.assistant -> message.author ?: persona
        else -> null
    }
    val shouldAnimate = popIn && !reduced
    val startShiftX = with(density) { (if (onLeft) -10.dp else 10.dp).toPx() }
    val overShiftX = with(density) { (if (onLeft) 1.dp else -1.dp).toPx() }
    val startShiftY = with(density) { 14.dp.toPx() }
    val overShiftY = with(density) { (-1.5).dp.toPx() }
    val animAlpha = remember(message.id) { Animatable(if (shouldAnimate) 0f else 1f) }
    val animScale = remember(message.id) { Animatable(if (shouldAnimate) 0.88f else 1f) }
    val animTx = remember(message.id) { Animatable(if (shouldAnimate) startShiftX else 0f) }
    val animTy = remember(message.id) { Animatable(if (shouldAnimate) startShiftY else 0f) }

    LaunchedEffect(message.id, shouldAnimate) {
        if (shouldAnimate) {
            val decel = CubicBezierEasing(0.20f, 0.96f, 0.34f, 1f)
            launch {
                animAlpha.animateTo(1f, tween(336, easing = decel))
            }
            launch {
                animScale.animateTo(
                    1f,
                    keyframes {
                        durationMillis = ElymBotMotion.BubbleInMillis
                        0.88f at 0 using decel
                        1.02f at 336 using FastOutSlowInEasing
                        0.996f at 470 using LinearOutSlowInEasing
                        1f at ElymBotMotion.BubbleInMillis
                    },
                )
            }
            launch {
                animTx.animateTo(
                    0f,
                    keyframes {
                        durationMillis = ElymBotMotion.BubbleInMillis
                        startShiftX at 0 using decel
                        overShiftX at 336 using FastOutSlowInEasing
                        0f at 470
                    },
                )
            }
            launch {
                animTy.animateTo(
                    0f,
                    keyframes {
                        durationMillis = ElymBotMotion.BubbleInMillis
                        startShiftY at 0 using decel
                        overShiftY at 336 using FastOutSlowInEasing
                        0f at 470
                    },
                )
            }
        }
    }

    val shape = if (onLeft) RoundedCornerShape(6.dp, 20.dp, 20.dp, 20.dp) else RoundedCornerShape(20.dp, 6.dp, 20.dp, 20.dp)
    Column(
        modifier
            .fillMaxWidth()
            .graphicsLayer {
                transformOrigin = TransformOrigin(if (onLeft) 0f else 1f, 1f)
                alpha = animAlpha.value
                scaleX = animScale.value
                scaleY = animScale.value
                translationX = animTx.value
                translationY = animTy.value
            },
        horizontalAlignment = if (onLeft) Alignment.Start else Alignment.End,
    ) {
        if (authorLabel != null) {
            Text(
                authorLabel,
                Modifier.padding(start = 6.dp, bottom = 4.dp),
                color = Muted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        Column(
            Modifier.widthIn(max = 345.dp)
                .then(if (highlighted) Modifier.testTag("chat_anchor_highlighted_${message.id}") else Modifier)
                .background(if (onLeft) SurfaceColor else Soft, shape)
                .then(
                    when {
                        highlighted -> Modifier.border(2.dp, Accent, shape)
                        onLeft -> Modifier.border(1.dp, Line, shape)
                        else -> Modifier
                    },
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (highlighted) {
                Text(
                    text = stringResource(R.string.ms_original_message_tag),
                    color = Accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            val displayParts = resolveChatDisplayParts(message)
            val reference = message.reference
            if (reference != null) {
                ChatReferencePreview(
                    reference = reference,
                    onLeft = onLeft,
                )
                if (displayParts.isNotEmpty() || message.status == MessageStatus.Waiting) {
                    Spacer(Modifier.height(8.dp))
                }
            }
            if (displayParts.isNotEmpty()) {
                displayParts.forEachIndexed { index, part ->
                    if (index > 0) Spacer(Modifier.height(8.dp))
                    ChatDisplayPartItem(
                        part = part,
                        onLeft = onLeft,
                        modifier = if (part is ChatDisplayPart.Attachment && highlightedRecordId != null && part.recordId == highlightedRecordId) {
                            Modifier.testTag("chat_anchor_attachment_$highlightedRecordId").border(2.dp, Accent, RoundedCornerShape(12.dp))
                        } else Modifier,
                    )
                }
            } else if (message.status == MessageStatus.Waiting) {
                WaitingDots(Modifier.semanticsLabel(stringResource(R.string.elym_waiting)))
            }
            MessageDeliveryStatusIndicator(
                targets = message.deliveryTargets,
                onLeft = onLeft,
                onRetryDelivery = onRetryDelivery,
                modifier = Modifier.align(Alignment.End).padding(top = 4.dp),
            )
        }
        val status = when (message.status) {
            MessageStatus.Stopped -> R.string.elym_stopped
            MessageStatus.Interrupted -> R.string.elym_interrupted
            else -> null
        }
        if (status != null) Text(stringResource(status), Modifier.padding(horizontal = 4.dp, vertical = 5.dp), color = Muted, fontSize = 11.sp)
    }
}

@Composable
internal fun ChatMessageBody(source: String) {
    val context = LocalContext.current
    val label = stringResource(R.string.elym_chat_copy_original)
    SelectionContainer(
        Modifier.appendTextContextMenuComponents {
            item(R.string.elym_chat_copy_original, label) {
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(label, source))
                close()
            }
        },
    ) {
        Text(source, color = Ink, fontSize = 15.sp, lineHeight = 24.sp)
    }
}

private fun deliveryStatusLabelRes(status: ChatDeliveryStatus): Int? = when (status) {
    ChatDeliveryStatus.Pending, ChatDeliveryStatus.Sending -> null
    ChatDeliveryStatus.Delivered -> R.string.elym_reply_delivery_delivered
    ChatDeliveryStatus.Failed -> R.string.elym_reply_delivery_failed
    ChatDeliveryStatus.Unknown -> R.string.elym_reply_delivery_unknown
    ChatDeliveryStatus.Cancelled -> R.string.elym_reply_delivery_cancelled
    ChatDeliveryStatus.Stale -> R.string.elym_reply_delivery_stale
}

@Composable
private fun deliveryTargetPlatformLabel(channelId: String?, accountId: String?, conversationId: String?): String {
    val platform = when {
        channelId == null -> stringResource(R.string.elym_reply_target_app)
        channelId.equals("qq", ignoreCase = true) -> stringResource(R.string.elym_channel_qq)
        channelId.equals(WechatPluginId, ignoreCase = true) -> stringResource(R.string.wx_name)
        else -> platformDisplayName(channelId)
    }
    return if (channelId == null) platform else listOfNotNull(platform, accountId, conversationId).joinToString(" · ")
}

private fun deliveryPrimaryStatus(targets: List<ChatDeliveryTarget>): ChatDeliveryStatus = when {
    targets.any { it.status == ChatDeliveryStatus.Failed } -> ChatDeliveryStatus.Failed
    targets.any { it.status == ChatDeliveryStatus.Unknown } -> ChatDeliveryStatus.Unknown
    targets.any { it.status == ChatDeliveryStatus.Stale } -> ChatDeliveryStatus.Stale
    targets.any { it.status == ChatDeliveryStatus.Cancelled } -> ChatDeliveryStatus.Cancelled
    else -> ChatDeliveryStatus.Delivered
}

@Composable
private fun DeliveryStatusGlyph(
    status: ChatDeliveryStatus,
    size: Dp = 14.dp,
    modifier: Modifier = Modifier,
) {
    val color = if (status == ChatDeliveryStatus.Failed) Danger else Muted
    when (status) {
        ChatDeliveryStatus.Delivered -> {
            val shift = size * 0.36f
            Box(modifier.width(size + shift).height(size), contentAlignment = Alignment.CenterStart) {
                Glyph(R.drawable.elym_check, Modifier.size(size), color = color)
                Glyph(R.drawable.elym_check, Modifier.offset(x = shift).size(size), color = color)
            }
        }
        ChatDeliveryStatus.Failed -> Glyph(R.drawable.elym_info, modifier.size(size), color = color)
        ChatDeliveryStatus.Unknown -> Glyph(R.drawable.elym_help, modifier.size(size), color = color)
        ChatDeliveryStatus.Cancelled -> Glyph(R.drawable.elym_close, modifier.size(size), color = color)
        ChatDeliveryStatus.Stale -> Glyph(R.drawable.elym_clock, modifier.size(size), color = color)
        ChatDeliveryStatus.Pending, ChatDeliveryStatus.Sending -> Unit
    }
}

@Composable
private fun MessageDeliveryStatusIndicator(
    targets: List<ChatDeliveryTarget>,
    onLeft: Boolean,
    onRetryDelivery: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val visibleTargets = targets.filter { target ->
        deliveryStatusLabelRes(target.status) != null &&
            (target.channelId != null || target.status != ChatDeliveryStatus.Delivered)
    }
    if (visibleTargets.isEmpty()) return

    var expanded by remember { mutableStateOf(false) }
    val primaryStatus = deliveryPrimaryStatus(visibleTargets)
    val primaryStatusLabel = deliveryStatusLabelRes(primaryStatus)?.let { stringResource(it) }.orEmpty()
    val primaryTarget = visibleTargets.firstOrNull { it.status == primaryStatus } ?: visibleTargets.first()
    val summaryLabel = stringResource(
        R.string.elym_reply_target_status,
        deliveryTargetPlatformLabel(primaryTarget.channelId, primaryTarget.accountId, primaryTarget.conversationId),
        primaryStatusLabel,
    )

    Box(modifier) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { expanded = true }
                .padding(horizontal = 3.dp, vertical = 2.dp)
                .semanticsLabel(summaryLabel),
            contentAlignment = Alignment.Center,
        ) {
            DeliveryStatusGlyph(status = primaryStatus, size = 13.dp)
        }
        FlClashAnchoredMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            alignment = if (onLeft) Alignment.BottomStart else Alignment.BottomEnd,
            upward = true,
            maxWidth = 220.dp,
        ) {
            visibleTargets.forEach { target ->
                val platformLabel = deliveryTargetPlatformLabel(target.channelId, target.accountId, target.conversationId)
                val statusLabel = deliveryStatusLabelRes(target.status)?.let { stringResource(it) }.orEmpty()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        platformLabel,
                        modifier = Modifier.weight(1f),
                        color = if (target.status == ChatDeliveryStatus.Failed) Danger else Ink,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    if (target.status == ChatDeliveryStatus.Failed && (!target.manual || target.retryable) && onRetryDelivery != null) {
                        Text(
                            stringResource(R.string.elym_retry),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    expanded = false
                                    onRetryDelivery(target.id)
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                .semanticsLabel(stringResource(R.string.elym_reply_retry_target, platformLabel)),
                            color = Accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    DeliveryStatusGlyph(
                        status = target.status,
                        size = 14.dp,
                        modifier = Modifier.semanticsLabel(
                            stringResource(R.string.elym_reply_target_status, platformLabel, statusLabel),
                        ),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ReplyDeliveryStatusLine(
    channelId: String?,
    conversationId: String?,
    status: ChatDeliveryStatus,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    accountId: String? = null,
) {
    val statusLabel = deliveryStatusLabelRes(status) ?: return
    val target = deliveryTargetPlatformLabel(channelId, accountId, conversationId)
    Row(modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.elym_reply_target_status, target, stringResource(statusLabel)),
            Modifier.weight(1f, fill = false),
            color = if (status == ChatDeliveryStatus.Failed) Danger else Muted,
            fontSize = 12.sp,
        )
        if (onRetry != null) {
            TextButton(
                onClick = onRetry,
                modifier = Modifier.semanticsLabel(stringResource(R.string.elym_reply_retry_target, target)),
            ) { Text(stringResource(R.string.elym_retry)) }
        }
    }
}

@Composable
internal fun TypingDots(
    modifier: Modifier = Modifier,
    dotSize: Dp = 4.5.dp,
    spacing: Dp = 3.dp,
) {
    val reduced = LocalReducedMotion.current
    if (reduced) {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(spacing), verticalAlignment = Alignment.CenterVertically) {
            repeat(3) {
                Box(Modifier.size(dotSize).background(Accent.copy(alpha = 0.7f), CircleShape))
            }
        }
        return
    }
    val pulse = rememberInfiniteTransition(label = "Typing dots")
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(3) { index ->
            val phase = pulse.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(625, easing = CubicBezierEasing(0.32f, 1.26f, 0.48f, 1f)),
                    repeatMode = RepeatMode.Reverse,
                    initialStartOffset = StartOffset(index * 180),
                ),
                label = "Typing dot ${index + 1}",
            )
            Box(
                Modifier
                    .size(dotSize)
                    .graphicsLayer {
                        val p = phase.value
                        alpha = 0.45f + 0.55f * p
                        val s = 1f + 0.14f * p
                        scaleX = s
                        scaleY = s
                        translationY = -p * 3.5f
                    }
                    .background(Accent, CircleShape),
            )
        }
    }
}

@Composable
private fun WaitingDots(modifier: Modifier = Modifier) {
    TypingDots(modifier = modifier.padding(vertical = 4.dp), dotSize = 5.dp, spacing = 4.dp)
}
