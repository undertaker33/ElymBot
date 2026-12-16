package com.elymbot.android.ui

import com.elymbot.android.R
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatTimeGroupingTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    private fun epochMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0, millis: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, minute, second, millis * 1_000_000, zone)
            .toInstant()
            .toEpochMilli()

    @Test
    fun firstKnownNonReceiptStartsLabelAndSkipsLeadingNullAndReceipts() {
        val now = epochMillis(2026, 12, 6, 12, 0)
        val firstKnown = epochMillis(2026, 12, 6, 11, 10)
        val messages = listOf(
            ChatMessage(id = "r0", text = "Help", localReceipt = true, timestampEpochMillis = epochMillis(2026, 12, 6, 10, 0)),
            ChatMessage(id = "n0", text = "Legacy", timestampEpochMillis = null),
            ChatMessage(id = "m1", text = "Hello", timestampEpochMillis = firstKnown),
            ChatMessage(id = "m2", text = "Hi", assistant = true, timestampEpochMillis = firstKnown + 60_000L),
        )

        val headers = computeChatTimeGroupHeaders(messages, nowEpochMillis = now, zoneId = zone)
        assertEquals(
            mapOf("m1" to ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "11:10")),
            headers,
        )
    }

    @Test
    fun exactFiveMinuteGapStaysInSameGroupWhileFiveMinutesPlusOneMillisSplits() {
        val now = epochMillis(2026, 12, 6, 12, 0)
        val t0 = epochMillis(2026, 12, 6, 10, 0)
        val tExact5m = t0 + ChatTimeGroupGapMillis
        val t5mPlus1Ms = tExact5m + ChatTimeGroupGapMillis + 1L
        val messages = listOf(
            ChatMessage(id = "m1", text = "Start", timestampEpochMillis = t0),
            ChatMessage(id = "m2", text = "At 5m", timestampEpochMillis = tExact5m),
            ChatMessage(id = "m3", text = "At 10m+1ms", timestampEpochMillis = t5mPlus1Ms),
        )

        val headers = computeChatTimeGroupHeaders(messages, nowEpochMillis = now, zoneId = zone)
        assertEquals(
            mapOf(
                "m1" to ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "10:00"),
                "m3" to ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "10:10"),
            ),
            headers,
        )
        assertNull(headers["m2"])
    }

    @Test
    fun midnightCrossingWithinFiveMinutesDoesNotSplitGroup() {
        val now = epochMillis(2026, 12, 6, 8, 0)
        val beforeMidnight = epochMillis(2026, 12, 5, 23, 58)
        val afterMidnightWithin5m = epochMillis(2026, 12, 6, 0, 3)
        val messages = listOf(
            ChatMessage(id = "m1", text = "Late", timestampEpochMillis = beforeMidnight),
            ChatMessage(id = "m2", text = "After midnight", timestampEpochMillis = afterMidnightWithin5m),
        )

        val headers = computeChatTimeGroupHeaders(messages, nowEpochMillis = now, zoneId = zone)
        assertEquals(
            mapOf("m1" to ChatTimeLabel.Weekday(DayOfWeek.SATURDAY, "23:58")),
            headers,
        )
    }

    @Test
    fun nullTimestampsAndLocalReceiptsProduceNoLabelAndPreservePriorAnchor() {
        val now = epochMillis(2026, 12, 6, 12, 0)
        val t0 = epochMillis(2026, 12, 6, 9, 0)
        val messages = listOf(
            ChatMessage(id = "m1", text = "First", timestampEpochMillis = t0),
            ChatMessage(id = "r1", text = "Status", localReceipt = true, timestampEpochMillis = t0 + 10 * 60_000L),
            ChatMessage(id = "n1", text = "Missing ts", timestampEpochMillis = null),
            ChatMessage(id = "m2", text = "Exact 5m after m1", timestampEpochMillis = t0 + ChatTimeGroupGapMillis),
            ChatMessage(id = "r2", text = "Receipt", localReceipt = true, timestampEpochMillis = null),
            ChatMessage(id = "m3", text = "5m+1ms after m2", timestampEpochMillis = t0 + 2 * ChatTimeGroupGapMillis + 1L),
        )

        val headers = computeChatTimeGroupHeaders(messages, nowEpochMillis = now, zoneId = zone)
        assertEquals(
            mapOf(
                "m1" to ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "09:00"),
                "m3" to ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "09:10"),
            ),
            headers,
        )
    }

    @Test
    fun recentWindowFormatsTodayYesterdayAndSixDaysAgoAsWeekdayWithMinutePrecision() {
        // 2026-12-06 is Sunday.
        val now = epochMillis(2026, 12, 6, 18, 30)

        assertEquals(
            ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "08:05"),
            resolveChatTimeLabel(epochMillis(2026, 12, 6, 8, 5, second = 59, millis = 999), now, zone),
        )
        assertEquals(
            ChatTimeLabel.Weekday(DayOfWeek.SATURDAY, "23:59"),
            resolveChatTimeLabel(epochMillis(2026, 12, 5, 23, 59, second = 45), now, zone),
        )
        assertEquals(
            ChatTimeLabel.Weekday(DayOfWeek.MONDAY, "00:00"),
            resolveChatTimeLabel(epochMillis(2026, 11, 30, 0, 0), now, zone),
        )
    }

    @Test
    fun olderDatesFormatAsMonthDayWithinSameYearAndYearMonthDayAcrossYears() {
        val now = epochMillis(2026, 12, 6, 18, 30)

        // 7 calendar days earlier (same year) -> MonthDay
        assertEquals(
            ChatTimeLabel.MonthDay(11, 29, "21:40"),
            resolveChatTimeLabel(epochMillis(2026, 11, 29, 21, 40), now, zone),
        )
        // Earlier calendar year -> YearMonthDay
        assertEquals(
            ChatTimeLabel.YearMonthDay(2025, 12, 31, "23:55"),
            resolveChatTimeLabel(epochMillis(2025, 12, 31, 23, 55), now, zone),
        )
    }

    @Test
    fun recentCrossYearWithinSixDaysUsesWeekdayWhileSevenDaysAgoUsesYearMonthDay() {
        // 2026-01-02 is Friday.
        val now = epochMillis(2026, 1, 2, 10, 0)

        // 2 days earlier (2025-12-31, Wednesday) -> still within recent 6 calendar days.
        assertEquals(
            ChatTimeLabel.Weekday(DayOfWeek.WEDNESDAY, "22:15"),
            resolveChatTimeLabel(epochMillis(2025, 12, 31, 22, 15), now, zone),
        )
        // 6 days earlier (2025-12-27, Saturday) -> still within recent 6 calendar days.
        assertEquals(
            ChatTimeLabel.Weekday(DayOfWeek.SATURDAY, "07:30"),
            resolveChatTimeLabel(epochMillis(2025, 12, 27, 7, 30), now, zone),
        )
        // 7 days earlier (2025-12-26, cross-year) -> YearMonthDay.
        assertEquals(
            ChatTimeLabel.YearMonthDay(2025, 12, 26, "07:30"),
            resolveChatTimeLabel(epochMillis(2025, 12, 26, 7, 30), now, zone),
        )
    }

    @Test
    fun futureTimestampsFallbackToCalendarDateFormat() {
        val now = epochMillis(2026, 12, 6, 10, 0)
        assertEquals(
            ChatTimeLabel.MonthDay(12, 7, "09:00"),
            resolveChatTimeLabel(epochMillis(2026, 12, 7, 9, 0), now, zone),
        )
        assertEquals(
            ChatTimeLabel.YearMonthDay(2027, 1, 1, "00:15"),
            resolveChatTimeLabel(epochMillis(2027, 1, 1, 0, 15), now, zone),
        )
    }

    @Test
    fun zoneIdDeterminesLocalCalendarDateAndHourMinute() {
        val instantMillis = epochMillis(2026, 12, 6, 1, 30) // 2026-12-05 17:30 UTC
        val nowMillis = epochMillis(2026, 12, 6, 10, 0)     // 2026-12-06 02:00 UTC

        assertEquals(
            ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "01:30"),
            resolveChatTimeLabel(instantMillis, nowMillis, ZoneId.of("Asia/Shanghai")),
        )
        assertEquals(
            ChatTimeLabel.Weekday(DayOfWeek.SATURDAY, "17:30"),
            resolveChatTimeLabel(instantMillis, nowMillis, ZoneId.of("UTC")),
        )
    }

    @Test
    fun prependingOlderBatchWithinThresholdRemovesDuplicateBoundaryHeader() {
        val now = epochMillis(2026, 12, 6, 12, 0)
        val tBoundary = epochMillis(2026, 12, 6, 10, 10)
        val currentPage = listOf(
            ChatMessage(id = "m3", text = "Page2 first", timestampEpochMillis = tBoundary),
            ChatMessage(id = "m4", text = "Page2 second", timestampEpochMillis = tBoundary + 2 * 60_000L),
        )
        val initialHeaders = computeChatTimeGroupHeaders(currentPage, now, zone)
        assertEquals(mapOf("m3" to ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "10:10")), initialHeaders)

        // Prepend older batch whose tail (m2) is 3 minutes before m3 (<= 5m) and m1 is 12 minutes before m2 (> 5m).
        val olderPage = listOf(
            ChatMessage(id = "m1", text = "Older group", timestampEpochMillis = tBoundary - 15 * 60_000L),
            ChatMessage(id = "m2", text = "Merged head", timestampEpochMillis = tBoundary - 3 * 60_000L),
        )
        val mergedHeaders = computeChatTimeGroupHeaders(olderPage + currentPage, now, zone)
        assertEquals(
            mapOf(
                "m1" to ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "09:55"),
                "m2" to ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "10:07"),
            ),
            mergedHeaders,
        )
        assertNull(mergedHeaders["m3"])
    }

    @Test
    fun prependingOlderBatchBeyondThresholdKeepsDistinctGroupHeaders() {
        val now = epochMillis(2026, 12, 6, 12, 0)
        val tBoundary = epochMillis(2026, 12, 6, 10, 10)
        val currentPage = listOf(
            ChatMessage(id = "m2", text = "Current head", timestampEpochMillis = tBoundary),
        )
        val olderPage = listOf(
            ChatMessage(id = "m1", text = "Older head", timestampEpochMillis = tBoundary - ChatTimeGroupGapMillis - 1L),
        )
        val mergedHeaders = computeChatTimeGroupHeaders(olderPage + currentPage, now, zone)
        assertEquals(
            mapOf(
                "m1" to ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "10:04"),
                "m2" to ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "10:10"),
            ),
            mergedHeaders,
        )
    }

    @Test
    fun backwardTimestampDeltaUsesAbsoluteGapThreshold() {
        val now = epochMillis(2026, 12, 6, 12, 0)
        val t0 = epochMillis(2026, 12, 6, 10, 20)
        val messages = listOf(
            ChatMessage(id = "m1", text = "Later ts", timestampEpochMillis = t0),
            ChatMessage(id = "m2", text = "Exact 5m earlier", timestampEpochMillis = t0 - ChatTimeGroupGapMillis),
            ChatMessage(id = "m3", text = "5m+1ms earlier", timestampEpochMillis = t0 - 2 * ChatTimeGroupGapMillis - 1L),
        )

        val headers = computeChatTimeGroupHeaders(messages, now, zone)
        assertEquals(
            mapOf(
                "m1" to ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "10:20"),
                "m3" to ChatTimeLabel.Weekday(DayOfWeek.SUNDAY, "10:09"),
            ),
            headers,
        )
    }

    @Test
    fun weekdayResourcesMapAllSevenDaysDistinctly() {
        assertEquals(R.string.elym_chat_weekday_monday, DayOfWeek.MONDAY.chatWeekdayLabelRes())
        assertEquals(R.string.elym_chat_weekday_tuesday, DayOfWeek.TUESDAY.chatWeekdayLabelRes())
        assertEquals(R.string.elym_chat_weekday_wednesday, DayOfWeek.WEDNESDAY.chatWeekdayLabelRes())
        assertEquals(R.string.elym_chat_weekday_thursday, DayOfWeek.THURSDAY.chatWeekdayLabelRes())
        assertEquals(R.string.elym_chat_weekday_friday, DayOfWeek.FRIDAY.chatWeekdayLabelRes())
        assertEquals(R.string.elym_chat_weekday_saturday, DayOfWeek.SATURDAY.chatWeekdayLabelRes())
        assertEquals(R.string.elym_chat_weekday_sunday, DayOfWeek.SUNDAY.chatWeekdayLabelRes())
        assertEquals(7, DayOfWeek.entries.map { it.chatWeekdayLabelRes() }.toSet().size)
    }
}
