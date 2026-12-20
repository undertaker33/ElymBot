package com.elymbot.android.runtime.media

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaSubtitlesTest {
    @Test
    fun timedTextIgnoresTrailingStyleBoxes() {
        val sample = byteArrayOf(0, 5) + "Hello".toByteArray() + byteArrayOf(0, 0, 0, 8, 0x73, 0x74)
        assertEquals("Hello", MediaSubtitles.decodeSubtitle(sample, timedText = true))
    }

    @Test
    fun timedTextSupportsUtf16ByteOrderMark() {
        val sample = byteArrayOf(0, 6, 0xfe.toByte(), 0xff.toByte(), 0, 65, 0, 66, 9)
        assertEquals("AB", MediaSubtitles.decodeSubtitle(sample, timedText = true))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidLength() {
        MediaSubtitles.decodeSubtitle(byteArrayOf(0, 9, 65), timedText = true)
    }
}
