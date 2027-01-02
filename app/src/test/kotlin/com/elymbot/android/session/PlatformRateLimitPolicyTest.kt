package com.elymbot.android.session

import com.elymbot.core.contract.QqPlatformRateLimitSettings
import com.elymbot.core.contract.QqPlatformRateLimitStrategy
import com.elymbot.core.contract.QqPlatformSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlatformRateLimitPolicyTest {
    private val rule = PlatformRateLimitSettings(100, 2, PlatformRateLimitStrategy.STASH, 2, 250)

    @Test
    fun slidingWindowReleasesOldestBeforeNewAndKeepsSourcesIndependent() {
        val first = platformRateAcquire(PlatformRateLimitState(), rule, "1", 1_000)
        val second = platformRateAcquire(first.state, rule, "2", 1_020)
        val third = platformRateAcquire(second.state, rule, "3", 1_030)
        assertEquals(PlatformRateDisposition.STASHED, third.disposition)
        assertEquals(1_100L, third.nextWakeAt)
        val fourth = platformRateAcquire(third.state, rule, "4", 1_040)
        assertEquals(PlatformRateDisposition.STASHED, fourth.disposition)
        val full = platformRateAcquire(fourth.state, rule, "5", 1_050)
        assertEquals(PlatformRateDisposition.DROPPED, full.disposition)
        assertEquals(PlatformRateDisposition.DUPLICATE, platformRateAcquire(full.state, rule, "3", 1_050).disposition)
        assertEquals(PlatformRateDisposition.ALLOW,
            platformRateAcquire(PlatformRateLimitState(), rule, "other-member", 1_050).disposition)
        val next = platformRateAcquire(full.state, rule, "6", 1_100)
        assertEquals(listOf("3"), next.readyToReplay)
        assertEquals(PlatformRateDisposition.STASHED, next.disposition)
        assertEquals(listOf("4", "6"), next.state.stashed.map { it.messageId })
        val later = platformRateRelease(next.state, rule, 1_120)
        assertEquals(listOf("4"), later.readyToReplay)
        assertEquals(1_200L, later.nextWakeAt)
        assertEquals(listOf("6"), platformRateRelease(later.state, rule, 1_200).readyToReplay)
    }

    @Test
    fun expiredStashesAreDiscardedAndRemovingRuleDrainsOnlyLiveItems() {
        val limited = rule.copy(maxMessages = 1, maxStashAgeMillis = 30)
        val first = platformRateAcquire(PlatformRateLimitState(), limited, "1", 0)
        val second = platformRateAcquire(first.state, limited, "2", 10)
        val third = platformRateAcquire(second.state, limited, "3", 30)
        val drained = platformRateRelease(third.state, null, 40)
        assertEquals(listOf("2"), drained.discarded)
        assertEquals(listOf("3"), drained.readyToReplay)
        assertEquals(PlatformRateLimitState(), drained.state)
        assertNull(drained.nextWakeAt)
    }

    @Test
    fun dropAndQqSettingsPreserveSeparatePrivateAndGroupPolicies() {
        val drop = rule.copy(strategy = PlatformRateLimitStrategy.DROP)
        val first = platformRateAcquire(PlatformRateLimitState(), drop.copy(maxMessages = 1), "1", 0)
        assertEquals(PlatformRateDisposition.DROPPED,
            platformRateAcquire(first.state, drop.copy(maxMessages = 1), "2", 1).disposition)
        val qq = QqPlatformSettings(
            privateRateLimit = QqPlatformRateLimitSettings(100, 2, QqPlatformRateLimitStrategy.STASH, 2, 250),
            groupRateLimit = QqPlatformRateLimitSettings(200, 1, QqPlatformRateLimitStrategy.DROP, 0, 300),
            commandAliases = mapOf("h" to "help"),
        ).toPlatformAdmissionRules()
        assertEquals(rule, qq.privateRateLimit)
        assertEquals(PlatformRateLimitSettings(200, 1, PlatformRateLimitStrategy.DROP, 0, 300), qq.groupRateLimit)
        assertEquals(mapOf("h" to "help"), qq.commandAliases)
        assertEquals(PlatformRateDisposition.ALLOW, platformRateAcquire(first.state, null, "new", 1).disposition)
    }
}
