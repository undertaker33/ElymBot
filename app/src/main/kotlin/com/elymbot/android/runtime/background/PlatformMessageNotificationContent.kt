package com.elymbot.android.runtime.background

/** Ephemeral display data. The host only retains it in memory while a notification is active. */
internal class PlatformMessageNotificationContent(
    personaName: String?,
    conversationName: String?,
    senderName: String?,
    body: String,
    val createdAtEpochMillis: Long,
    val isGroupConversation: Boolean = false,
    scheduledTaskName: String? = null,
) {
    val personaName: String? = personaName?.notificationSafeTextOrNull()
    val conversationName: String? = conversationName?.notificationSafeTextOrNull()
    val senderName: String? = senderName?.notificationSafeTextOrNull()
    val body: String = body.notificationSafeText()
    val scheduledTaskName: String? = scheduledTaskName?.notificationSafeTextOrNull()

    override fun toString(): String =
        "PlatformMessageNotificationContent(hasBody=${body.isNotEmpty()}, isGroupConversation=$isGroupConversation)"
}

internal fun platformNotificationBodyText(
    text: String,
    attachmentLabels: List<String>,
    fallback: String,
): String {
    val safeLabels = attachmentLabels.mapNotNull { it.notificationSafeTextOrNull() }.distinct()
    if (safeLabels.isEmpty()) return text.notificationSafeText()
        .takeCodePoints(MAX_NOTIFICATION_TEXT_CODE_POINTS)
        .ifBlank { fallback.notificationSafeText() }

    val suffix = safeLabels.joinToString(separator = " · ")
    val safeText = text.notificationSafeText()
    if (safeText.isBlank()) return suffix.takeCodePoints(MAX_NOTIFICATION_TEXT_CODE_POINTS)
    val suffixLength = suffix.codePointCount(0, suffix.length)
    val textBudget = (MAX_NOTIFICATION_TEXT_CODE_POINTS - suffixLength - 4).coerceAtLeast(0)
    val visibleText = safeText.takeCodePoints(textBudget)
    return when {
        visibleText.isEmpty() -> suffix.takeCodePoints(MAX_NOTIFICATION_TEXT_CODE_POINTS)
        visibleText.codePointCount(0, visibleText.length) < safeText.codePointCount(0, safeText.length) ->
            "$visibleText… · $suffix"
        else -> "$visibleText · $suffix"
    }.takeCodePoints(MAX_NOTIFICATION_TEXT_CODE_POINTS)
}

internal class PlatformMessageNotificationEntry(
    val origin: PlatformNotificationEventOrigin,
    val content: PlatformMessageNotificationContent,
) {
    override fun toString(): String = "PlatformMessageNotificationEntry(origin=$origin, content=$content)"
}

internal fun String.notificationSafeTextOrNull(): String? = notificationSafeText().takeIf(String::isNotEmpty)

internal fun String.notificationSafeText(): String {
    val normalized = buildString(length) {
        for (character in this@notificationSafeText) {
            append(if (character.isISOControl()) ' ' else character)
        }
    }.replace(WHITESPACE, " ").trim()
    if (normalized.isEmpty()) return normalized
    val codePointCount = normalized.codePointCount(0, normalized.length)
    if (codePointCount <= MAX_NOTIFICATION_TEXT_CODE_POINTS) return normalized
    return normalized.takeCodePoints(MAX_NOTIFICATION_TEXT_CODE_POINTS - 1) + ELLIPSIS
}

private fun String.takeCodePoints(limit: Int): String {
    if (limit <= 0 || isEmpty()) return ""
    val count = codePointCount(0, length)
    if (count <= limit) return this
    return substring(0, offsetByCodePoints(0, limit))
}

private val WHITESPACE = Regex("\\s+")
private const val MAX_NOTIFICATION_TEXT_CODE_POINTS = 240
private const val ELLIPSIS = "…"
