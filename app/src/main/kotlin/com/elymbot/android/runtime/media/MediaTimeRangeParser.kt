package com.elymbot.android.runtime.media

sealed interface MediaRangeParseResult {
    data object None : MediaRangeParseResult
    data object Invalid : MediaRangeParseResult
    data class Valid(val range: MediaTimeRange) : MediaRangeParseResult
}

/** Requires a time unit or clock notation, so dates and numeric ranges are ignored. */
object MediaTimeRangeParser {
    private const val MINUTE = """(?:minutes?|mins?|分钟|分)"""
    private const val SECOND = """(?:seconds?|secs?|秒|s\b)"""
    // Include a dangling seconds number so an incomplete endpoint is rejected
    // instead of matching only its minutes prefix.
    private val token = """(?:\d{1,3}\s*$MINUTE\s*\d{1,4}(?:\s*$SECOND)?|\d{1,4}:\d{1,2}(?::\d{1,2})?|\d{1,4}\s*(?:$MINUTE|$SECOND)?)"""
    private val range = Regex(
        """(?i)(?<![\d:./-])(?:第)?($token)\s*(?:至|到|[-–—]|\bto\b|\buntil\b)\s*(?:第)?($token)(?![\d:./-])"""
    )
    private val unit = Regex("""(?i):|minutes?|mins?|分钟|分|seconds?|secs?|秒|s\b""")
    private val minuteUnit = Regex("""(?i)minutes?|mins?|分钟|分""")
    private val compound = Regex("""(?i)^\d{1,3}\s*$MINUTE\s*\d{1,4}\s*$SECOND$""")

    fun parse(text: String): MediaTimeRange? = (parseResult(text) as? MediaRangeParseResult.Valid)?.range

    fun parseResult(text: String): MediaRangeParseResult {
        for (match in range.findAll(text.take(4096))) {
            val first = match.groupValues[1].trim()
            val second = match.groupValues[2].trim()
            if (!unit.containsMatchIn(first) && !unit.containsMatchIn(second)) continue
            val firstBare = first.all(Char::isDigit)
            val secondBare = second.all(Char::isDigit)
            // A shared trailing unit is accepted for simple numbers. Clock and
            // compound forms require both endpoints to be explicit.
            if (secondBare || firstBare && (':' in second || compound.matches(second))) {
                return MediaRangeParseResult.Invalid
            }
            val sharedMinutes = firstBare && minuteUnit.containsMatchIn(second)
            val start = milliseconds(first, sharedMinutes) ?: return MediaRangeParseResult.Invalid
            val end = milliseconds(second, false) ?: return MediaRangeParseResult.Invalid
            if (start >= end || end - start > MediaProcessingLimits.ANALYSIS_MS) return MediaRangeParseResult.Invalid
            return MediaRangeParseResult.Valid(MediaTimeRange(start, end))
        }
        return MediaRangeParseResult.None
    }

    private fun milliseconds(value: String, minutes: Boolean): Long? {
        val numbers = mutableListOf<Long>()
        for (match in Regex("""\d+""").findAll(value)) {
            numbers += match.value.toLongOrNull() ?: return null
        }
        if (numbers.isEmpty()) return null
        val seconds = when {
            ':' in value -> {
                if (numbers.drop(1).any { it > 59 }) return null
                numbers.fold(0L) { total, number -> total * 60 + number }
            }
            numbers.size == 2 -> {
                if (!compound.matches(value) || numbers[1] > 59) return null
                numbers[0] * 60 + numbers[1]
            }
            minutes || minuteUnit.containsMatchIn(value) -> numbers[0] * 60
            else -> numbers[0]
        }
        return (seconds * 1000).takeIf { it <= 86_400_000 }
    }
}
