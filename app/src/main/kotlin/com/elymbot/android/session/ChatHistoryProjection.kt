package com.elymbot.android.session

import android.net.Uri
import com.elymbot.android.data.AgentMessageJson
import com.elymbot.android.ui.ChatDisplayPart
import com.elymbot.android.ui.ChatMediaKind
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformSegmentDetails

/** A reference without an actor may identify the same conversation, but never another route. */
internal fun matchesReferenceRoute(reference: MessageRoute, origin: MessageRoute): Boolean =
    if (reference.actorId == null) reference == origin.copy(actorId = null) else reference == origin

internal fun chatDisplayParts(
    segments: List<AgentMessageSegment>,
    details: Map<Int, PlatformSegmentDetails>,
    assetAt: (Int) -> Uri?,
    inlineQuote: Boolean,
    tooLargeIndices: Set<Int> = emptySet(),
    recordIdAt: (Int) -> String? = { null },
): List<ChatDisplayPart> = segments.mapIndexedNotNull { index, segment ->
    if ((details[index]?.inlineQuote == true) != inlineQuote) return@mapIndexedNotNull null
    when (segment) {
        is AgentMessageSegment.Text -> ChatDisplayPart.Text(segment.value)
        is AgentMessageSegment.Image -> ChatDisplayPart.Attachment(assetAt(index), ChatMediaKind.IMAGE, segment.resource.displayName, index in tooLargeIndices, recordIdAt(index))
        is AgentMessageSegment.Audio -> ChatDisplayPart.Attachment(
            assetAt(index), if (details[index]?.voice == true) ChatMediaKind.VOICE else ChatMediaKind.AUDIO,
            segment.resource.displayName, index in tooLargeIndices, recordIdAt(index),
        )
        is AgentMessageSegment.Video -> ChatDisplayPart.Attachment(assetAt(index), ChatMediaKind.VIDEO, segment.resource.displayName, index in tooLargeIndices, recordIdAt(index))
        is AgentMessageSegment.File -> ChatDisplayPart.Attachment(assetAt(index), ChatMediaKind.FILE, segment.resource.displayName, index in tooLargeIndices, recordIdAt(index))
        is AgentMessageSegment.Unknown -> ChatDisplayPart.Unsupported(segment.kind)
        else -> ChatDisplayPart.Text(AgentMessageJson.describe(segment))
    }
}
