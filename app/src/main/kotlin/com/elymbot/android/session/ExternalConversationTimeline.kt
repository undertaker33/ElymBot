package com.elymbot.android.session

import com.elymbot.android.ui.ChatMessage

internal data class ExternalConversationTimelineItem(
    val message: ChatMessage,
    val occurredAtEpochMillis: Long,
    val eventPriority: Int,
    val turnSequence: Long?,
    val messageIndex: Int?,
    val stableId: String = message.id,
)

internal fun mergeExternalConversationTimeline(
    formalMessages: List<ExternalConversationTimelineItem>,
    groupPublicMessages: List<ExternalConversationTimelineItem>,
): List<ChatMessage> = (formalMessages + groupPublicMessages)
    .sortedWith(
        compareBy<ExternalConversationTimelineItem> { it.occurredAtEpochMillis }
            .thenBy { it.eventPriority }
            .thenBy { it.turnSequence ?: Long.MAX_VALUE }
            .thenBy { it.messageIndex ?: Int.MAX_VALUE }
            .thenBy(ExternalConversationTimelineItem::stableId),
    )
    .map(ExternalConversationTimelineItem::message)
