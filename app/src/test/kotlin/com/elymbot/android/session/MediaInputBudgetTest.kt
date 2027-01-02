package com.elymbot.android.session

import com.elymbot.android.runtime.media.MediaProcessingLimits
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaInputBudgetTest {
    @Test
    fun mixedAttachmentsShareTheTotalAndImageBudgets() {
        val budget = MediaInputBudget()
        val mib = 1024L * 1024
        assertTrue(budget.reserve(100 * mib, MediaProcessingLimits.AV_BYTES))
        assertTrue(budget.reserve(32 * mib, MediaProcessingLimits.FILE_BYTES))
        assertTrue(budget.reserve(12 * mib, MediaProcessingLimits.IMAGE_BYTES, image = true))
        assertTrue(budget.reserve(6 * mib, MediaProcessingLimits.IMAGE_BYTES, image = true))
        assertFalse(budget.reserve(1, MediaProcessingLimits.FILE_BYTES))
    }
}
