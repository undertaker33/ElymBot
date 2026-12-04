package com.elymbot.android.session

import com.elymbot.android.ui.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Test

class ExternalConversationTimelineTest {
    @Test
    fun mergesFormalAndGroupMessagesByOccurrenceTime() {
        val result = mergeExternalConversationTimeline(
            formalMessages = listOf(
                item("formal-later", occurredAt = 300L),
                item("formal-earlier", occurredAt = 100L),
            ),
            groupPublicMessages = listOf(
                item("group-middle", occurredAt = 200L),
            ),
        )

        assertEquals(
            listOf("formal-earlier", "group-middle", "formal-later"),
            result.map(ChatMessage::id),
        )
    }

    @Test
    fun sameMillisecondUsesEventMetadataAndStableIdAsTieBreakers() {
        val result = mergeExternalConversationTimeline(
            formalMessages = listOf(
                item(
                    id = "priority-two-later-turn",
                    occurredAt = 100L,
                    eventPriority = 2,
                    turnSequence = 7L,
                    messageIndex = 1,
                    stableId = "z",
                ),
                item(
                    id = "priority-one",
                    occurredAt = 100L,
                    eventPriority = 1,
                    turnSequence = 99L,
                    messageIndex = 3,
                ),
                item(
                    id = "same-turn-later-message",
                    occurredAt = 100L,
                    eventPriority = 2,
                    turnSequence = 7L,
                    messageIndex = 0,
                    stableId = "b",
                ),
            ),
            groupPublicMessages = listOf(
                item(
                    id = "earlier-turn",
                    occurredAt = 100L,
                    eventPriority = 2,
                    turnSequence = 3L,
                    messageIndex = 2,
                ),
                item(
                    id = "same-position-stable-a",
                    occurredAt = 100L,
                    eventPriority = 2,
                    turnSequence = 7L,
                    messageIndex = 1,
                    stableId = "a",
                ),
            ),
        )

        assertEquals(
            listOf(
                "priority-one",
                "earlier-turn",
                "same-turn-later-message",
                "same-position-stable-a",
                "priority-two-later-turn",
            ),
            result.map(ChatMessage::id),
        )
    }

    private fun item(
        id: String,
        occurredAt: Long,
        eventPriority: Int = 0,
        turnSequence: Long? = null,
        messageIndex: Int? = null,
        stableId: String = id,
    ) = ExternalConversationTimelineItem(
        message = ChatMessage(id = id),
        occurredAtEpochMillis = occurredAt,
        eventPriority = eventPriority,
        turnSequence = turnSequence,
        messageIndex = messageIndex,
        stableId = stableId,
    )
}
