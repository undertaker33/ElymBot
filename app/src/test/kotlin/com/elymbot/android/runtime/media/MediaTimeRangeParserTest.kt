package com.elymbot.android.runtime.media

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaTimeRangeParserTest {
    @Test
    fun parsesChineseEnglishAndClockRanges() {
        val cases = mapOf(
            "分析第5秒到第10秒" to MediaTimeRange(5_000, 10_000),
            "from 5 to 10 seconds" to MediaTimeRange(5_000, 10_000),
            "01:20–02:30" to MediaTimeRange(80_000, 150_000),
            "1分30秒至2分10秒" to MediaTimeRange(90_000, 130_000),
            "1 min 20 s to 2 min 30 s" to MediaTimeRange(80_000, 150_000),
            "5分钟 20s 到 6分钟 30s" to MediaTimeRange(320_000, 390_000),
            "5分钟 20秒到6分钟 30秒" to MediaTimeRange(320_000, 390_000),
            "1-2 minutes" to MediaTimeRange(60_000, 120_000),
            "0 to 600 seconds" to MediaTimeRange(0, 600_000),
        )
        cases.forEach { (text, range) ->
            assertEquals(text, MediaRangeParseResult.Valid(range), MediaTimeRangeParser.parseResult(text))
        }
    }

    @Test
    fun ignoresDatesModelsAndNumericRanges() {
        listOf("2026-12-20", "GPT-4-5", "版本 1-2", "范围 10-20", "2026/12/20").forEach {
            assertEquals(it, MediaRangeParseResult.None, MediaTimeRangeParser.parseResult(it))
        }
    }

    @Test
    fun rejectsReversedMalformedAndExcessiveRanges() {
        listOf("10秒到5秒", "00:99至02:00", "0到11分钟", "5秒到5秒",
            "5分钟到10", "1-2:00", "1:00-2", "1-2分30秒", "0 to 601 seconds",
            "5-6分钟 30", "1-2分30", "1 min 20 to 2 min 30 s", "5分钟 60s 到 6分钟 30s").forEach {
            assertEquals(it, MediaRangeParseResult.Invalid, MediaTimeRangeParser.parseResult(it))
        }
    }
}
