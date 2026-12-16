package com.elymbot.android.session

import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.core.contract.PlatformInboundProcessing

/** Context cannot replace a trigger. A live trigger may replace a stored context copy. */
internal fun isDuplicateGroupHistoryCopy(
    copies: List<PlatformInboundInboxEntity>,
    processing: PlatformInboundProcessing,
): Boolean = copies.any { it.processing == PlatformInboundProcessing.TRIGGER_AGENT.name } ||
    copies.isNotEmpty() && processing == PlatformInboundProcessing.CONTEXT_ONLY
