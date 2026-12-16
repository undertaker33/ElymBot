package com.elymbot.android.plugins.qq

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class QqLoginThrottleTest {
    private fun seconds(value: Long) = value * 1_000_000_000L

    @Test fun checksBackOffAndSignalsCannotBypassTheBudget() {
        val throttle = QqLoginThrottle()
        throttle.newIntent(0)
        for (second in listOf(0L, 2, 7, 17, 32, 47)) {
            assertTrue(throttle.reserveCheck(seconds(second)))
            assertFalse(throttle.reserveCheck(seconds(second)))
        }
        assertFalse(throttle.reserveCheck(seconds(60)))
        assertTrue(throttle.reserveCheck(seconds(60), deadline = true))
        assertFalse(throttle.reserveCheck(seconds(60), deadline = true))
        val storm = QqLoginThrottle()
        storm.newIntent(0)
        assertTrue(storm.reserveCheck(0))
        storm.requestUrgent(seconds(2))
        assertTrue(storm.reserveCheck(seconds(2)))
        storm.requestUrgent(seconds(3))
        assertFalse(storm.reserveCheck(seconds(3), urgent = true))
        assertTrue(storm.reserveCheck(seconds(4)))
        for (second in 5L..13L) {
            storm.requestUrgent(seconds(second))
            assertFalse(storm.reserveCheck(seconds(second), urgent = true))
        }
        assertTrue(storm.reserveCheck(seconds(14)))
    }

    @Test fun actionBudgetsAndManualCooldownSurviveFailuresAndRestarts() {
        val throttle = QqLoginThrottle()
        throttle.newIntent(0)
        assertTrue(throttle.reserveQuick(0))
        assertFalse(throttle.reserveQuick(seconds(1)))
        assertFalse(throttle.reserveAutomaticQr(seconds(14)))
        assertTrue(throttle.reserveAutomaticQr(seconds(15)))
        assertFalse(throttle.reserveAutomaticQr(seconds(30)))
        throttle.observeLogin(loggedIn = false, offline = false)
        assertFalse(throttle.reserveManualQr(seconds(29)))
        assertTrue(throttle.reserveManualQr(seconds(30)))
        assertFalse(throttle.reserveManualQr(seconds(31)))
        throttle.block(seconds(31), restricted = true)
        assertFalse(throttle.reserveManualQr(seconds(100)))
        throttle.newIntent(seconds(100))
        assertFalse(throttle.reserveQuick(seconds(100)))
        assertTrue(throttle.newIntent(seconds(331), explicit = true))
        assertTrue(throttle.reserveQuick(seconds(331)))
    }

    @Test fun persistedRestrictionRequiresExpiryAndExplicitRecovery() {
        val directory = Files.createTempDirectory("qq-cooldown-test").toFile()
        var wall = 1_000L
        try {
            val first = QqLoginThrottle(directory) { wall }
            assertTrue(first.newIntent(0))
            assertTrue(first.reserveQuick(0))
            first.block(0, restricted = true, retryAfterSeconds = 600)
            val restored = QqLoginThrottle(directory) { wall }
            assertFalse(restored.newIntent(0, explicit = true))
            wall += 600_000
            assertFalse(restored.newIntent(seconds(600)))
            assertTrue(restored.newIntent(seconds(600), explicit = true))
            assertTrue(restored.reserveQuick(seconds(600)))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun recoveryDoesNotRearmActionsUntilAStableConnection() {
        val throttle = QqLoginThrottle()
        throttle.newIntent(0)
        assertTrue(throttle.reserveQuick(0))
        assertTrue(throttle.allowGuestRecovery(seconds(5)))
        assertFalse(throttle.reserveQuick(seconds(20)))
        assertFalse(throttle.allowGuestRecovery(seconds(21)))
        throttle.connected(seconds(30))
        throttle.disconnected(seconds(90))
        assertTrue(throttle.allowGuestRecovery(seconds(91)))
        assertTrue(throttle.reserveQuick(seconds(91)))
        assertFalse(throttle.allowGuestRecovery(seconds(92)))
    }

    @Test fun manualRefreshRequiresAnEligibleObservedState() {
        val throttle = QqLoginThrottle()
        throttle.newIntent(0)
        assertFalse(throttle.reserveManualQr(0))
        throttle.observeLogin(loggedIn = true, offline = false)
        assertFalse(throttle.reserveManualQr(0))
        throttle.observeLogin(loggedIn = false, offline = true)
        assertFalse(throttle.reserveManualQr(0))
        throttle.observeLogin(loggedIn = false, offline = false)
        assertTrue(throttle.reserveManualQr(0))
        assertFalse(throttle.reserveQuick(seconds(20)))
    }
}
