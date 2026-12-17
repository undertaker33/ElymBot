package com.elymbot.android.session

/** Sliding-window policy for triggered messages. A null rule disables the limit. */
data class PlatformRateLimitSettings(
    val windowMillis: Long,
    val maxMessages: Int,
    val strategy: PlatformRateLimitStrategy,
    val maxStashedMessages: Int,
    val maxStashAgeMillis: Long,
) {
    init {
        require(windowMillis in 1..MAX_WINDOW_MILLIS)
        require(maxMessages in 1..100_000)
        require(maxStashedMessages in 0..1_024)
        require(maxStashAgeMillis in 1..MAX_WINDOW_MILLIS)
        require(strategy != PlatformRateLimitStrategy.STASH || maxStashedMessages > 0)
    }

    private companion object {
        const val MAX_WINDOW_MILLIS = 7L * 24 * 60 * 60 * 1_000
    }
}

enum class PlatformRateLimitStrategy { DROP, STASH }

data class PlatformRateStash(val messageId: String, val createdAt: Long, val maxAgeMillis: Long)

/** Store per installation, account, scene, conversation and actor. Stashes refer to durable inbox IDs. */
data class PlatformRateLimitState(
    val acceptedAt: List<Long> = emptyList(),
    val stashed: List<PlatformRateStash> = emptyList(),
)

enum class PlatformRateDisposition { ALLOW, STASHED, DROPPED, DUPLICATE }

data class PlatformRateLimitDecision(
    val state: PlatformRateLimitState,
    val disposition: PlatformRateDisposition?,
    val readyToReplay: List<String> = emptyList(),
    val discarded: List<String> = emptyList(),
    val nextWakeAt: Long? = null,
)

/**
 * Release older messages before admitting the new one. Persist the returned state and inbox
 * dispositions atomically. Recheck current admission and hosting before replaying any ID.
 */
fun platformRateAcquire(
    state: PlatformRateLimitState,
    rule: PlatformRateLimitSettings?,
    messageId: String,
    nowMillis: Long,
): PlatformRateLimitDecision {
    if (messageId.isBlank()) return PlatformRateLimitDecision(state, PlatformRateDisposition.DROPPED)
    if (state.stashed.any { it.messageId == messageId }) {
        return PlatformRateLimitDecision(state, PlatformRateDisposition.DUPLICATE)
    }
    val released = platformRateRelease(state, rule, nowMillis)
    if (rule == null) return released.copy(disposition = PlatformRateDisposition.ALLOW)
    val live = released.state
    val now = maxOf(nowMillis, live.acceptedAt.lastOrNull() ?: nowMillis)
    if (live.acceptedAt.size < rule.maxMessages) {
        val updated = live.copy(acceptedAt = live.acceptedAt + now)
        return released.copy(state = updated, disposition = PlatformRateDisposition.ALLOW, nextWakeAt = nextWake(updated, rule))
    }
    val stash = rule.strategy == PlatformRateLimitStrategy.STASH && live.stashed.size < rule.maxStashedMessages
    val updated = if (stash) live.copy(stashed = live.stashed + PlatformRateStash(messageId, now, rule.maxStashAgeMillis)) else live
    return released.copy(
        state = updated,
        disposition = if (stash) PlatformRateDisposition.STASHED else PlatformRateDisposition.DROPPED,
        nextWakeAt = nextWake(updated, rule),
    )
}

/** A removed rule drains pending messages in FIFO order. Expired messages are discarded first. */
fun platformRateRelease(
    state: PlatformRateLimitState,
    rule: PlatformRateLimitSettings?,
    nowMillis: Long,
): PlatformRateLimitDecision {
    val expired = state.stashed.filter { nowMillis >= boundedAdd(it.createdAt, it.maxAgeMillis) }
    val pending = state.stashed.filterNot { nowMillis >= boundedAdd(it.createdAt, it.maxAgeMillis) }
    if (rule == null) return PlatformRateLimitDecision(
        PlatformRateLimitState(), null, pending.map { it.messageId }, expired.map { it.messageId },
    )
    val timestamps = state.acceptedAt.filter { nowMillis < boundedAdd(it, rule.windowMillis) }.sorted()
    val count = minOf((rule.maxMessages - timestamps.size).coerceAtLeast(0), pending.size)
    val now = maxOf(nowMillis, timestamps.lastOrNull() ?: nowMillis)
    val updated = PlatformRateLimitState(timestamps + List(count) { now }, pending.drop(count))
    return PlatformRateLimitDecision(updated, null, pending.take(count).map { it.messageId },
        expired.map { it.messageId }, nextWake(updated, rule))
}

private fun nextWake(state: PlatformRateLimitState, rule: PlatformRateLimitSettings): Long? {
    if (state.stashed.isEmpty()) return null
    val availableAt = state.acceptedAt.firstOrNull()?.let { boundedAdd(it, rule.windowMillis) }
    val expiresAt = state.stashed.minOf { boundedAdd(it.createdAt, it.maxAgeMillis) }
    return if (availableAt == null) expiresAt else minOf(availableAt, expiresAt)
}

private fun boundedAdd(value: Long, duration: Long): Long =
    if (duration > 0 && value > Long.MAX_VALUE - duration) Long.MAX_VALUE else value + duration
