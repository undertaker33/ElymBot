package com.elymbot.android.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlatformDeviceRecommendationTest {
    private val gib = 1024L * 1024 * 1024
    private val platforms = setOf("qq", "wechat", "telegram", "qq-official", "heybox", "bilibili")

    @Test
    fun tiersUseBothProcessorAndAvailableMemory() {
        val high = PlatformDeviceCapacity(8, 4 * gib, 8 * gib, false)
        val middle = PlatformDeviceCapacity(4, 2 * gib, 4 * gib, false)
        val low = PlatformDeviceCapacity(2, gib, 4 * gib, false)
        assertEquals(PlatformDeviceTier.HIGH, recommendPlatformConcurrency(high).tier)
        assertEquals(PlatformDeviceTier.MIDDLE, recommendPlatformConcurrency(middle).tier)
        assertEquals(PlatformDeviceTier.LOW, recommendPlatformConcurrency(low).tier)
        assertEquals(PlatformDeviceTier.LOW, recommendPlatformConcurrency(high.copy(lowMemory = true)).tier)
        assertEquals(PlatformDeviceTier.MIDDLE, recommendPlatformConcurrency(high.copy(availableMemoryBytes = 3 * gib)).tier)
        assertEquals(PlatformDeviceTier.LOW, recommendPlatformConcurrency(high.copy(availableMemoryBytes = gib)).tier)
    }

    @Test
    fun estimatesSeparateOnlineWeightSessionsAndModelRequests() {
        val high = recommendPlatformConcurrency(PlatformDeviceCapacity(8, 4 * gib, 8 * gib, false)).limits
        val middle = recommendPlatformConcurrency(PlatformDeviceCapacity(4, 2 * gib, 4 * gib, false)).limits
        val low = recommendPlatformConcurrency(PlatformDeviceCapacity(2, gib, 4 * gib, false)).limits
        assertEquals(platforms, suggestPlatformSelection(platforms, high))
        assertEquals(3, suggestPlatformSelection(platforms, middle).size)
        assertEquals(1, suggestPlatformSelection(platforms, low).size)
        assertEquals(3, platformOnlineWeight("qq"))
        assertEquals(1, platformOnlineWeight("qq-official"))
        assertEquals(4L, platformSelectionWeight(setOf("qq", "telegram")))
        assertNotEquals(middle.sessions, middle.modelRequests)
    }

    @Test
    fun replacementAndManualBudgetsChangeSuggestionsWithoutForbiddingNapCat() {
        val middle = PlatformConcurrencyLimits(3, 3, 2)
        assertEquals(setOf("a", "b", "c"), suggestPlatformSelection(setOf("a", "b", "c"), middle))
        assertEquals(setOf("a", "b"), suggestPlatformSelection(setOf("qq", "a", "b"), middle))
        assertEquals(setOf("qq"), suggestPlatformSelection(setOf("qq"), PlatformConcurrencyLimits(1, 1, 1)))
        assertEquals(platforms, suggestPlatformSelection(platforms, PlatformConcurrencyLimits(8, 7, 6)))
        assertEquals(emptySet<String>(), suggestPlatformSelection(emptySet(), middle))
    }

    @Test
    fun persistedOverridesRejectMalformedValues() {
        assertEquals(PlatformConcurrencyLimits(8, 5, 4), decodePlatformConcurrencyLimits("8,5,4"))
        listOf(null, "", "1,2", "1,2,3,4", "0,2,3", "1,-2,3", "1,2,invalid", "99999999999,2,3").forEach {
            assertNull(decodePlatformConcurrencyLimits(it))
        }
    }

    @Test
    fun memoryPressureChangesAdviceWithoutChangingAnExplicitSelection() {
        val capacity = PlatformDeviceCapacity(8, 4 * gib, 8 * gib, false)
        val selected = setOf("qq", "telegram")
        val normal = recommendPlatformConcurrency(capacity).limits
        val pressured = recommendPlatformConcurrency(capacity.copy(lowMemory = true)).limits
        assertEquals(4L, platformSelectionWeight(selected))
        assertEquals(selected, suggestPlatformSelection(selected, normal))
        assertEquals(1, suggestPlatformSelection(selected, pressured).size)
        assertEquals(setOf("qq"), suggestPlatformSelection(setOf("qq"), pressured))
        assertEquals(setOf("qq", "telegram"), selected)
    }
}
