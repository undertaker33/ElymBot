package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformLoginChallenge
import com.elymbot.core.contract.PlatformRuntimeFailure
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.PlatformStartupStage
import java.io.ByteArrayInputStream
import java.lang.reflect.Modifier
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqStartupProgressTest {
    @Test
    fun guestProgressMapsTo55Through95AndMissingSamplesKeepTheLastValue() {
        val tracker = QqStartupProgressTracker()
        val attempt = tracker.begin()
        var previous = QqStartupProgressTracker.PREPARATION_START_PERCENT

        for (guestPercent in 0..100) {
            val current = tracker.reportGuestSample(attempt, guestPercent)
                ?: throw AssertionError("active attempt lost its progress")
            assertTrue(current >= previous)
            assertEquals(QqStartupProgressTracker.mapGuestProgress(guestPercent), current)
            previous = current
        }

        assertEquals(55, QqStartupProgressTracker.mapGuestProgress(0))
        assertEquals(77, QqStartupProgressTracker.mapGuestProgress(55))
        assertEquals(81, QqStartupProgressTracker.mapGuestProgress(65))
        assertEquals(95, QqStartupProgressTracker.mapGuestProgress(100))
        assertEquals(95, tracker.reportGuestSample(attempt, null))
        assertEquals(95, tracker.reportGuestSample(attempt, 10))
    }

    @Test
    fun invalidatingStartupClearsProgressAndRejectsStaleUpdates() {
        val tracker = QqStartupProgressTracker()
        val oldAttempt = tracker.begin()
        assertEquals(80, tracker.report(oldAttempt, 80))

        tracker.invalidate(oldAttempt)

        assertNull(tracker.current(oldAttempt))
        val newAttempt = tracker.begin()
        assertEquals(5, tracker.current(newAttempt))
        assertNull(tracker.report(oldAttempt, 100))
        assertEquals(5, tracker.current(newAttempt))
    }

    @Test
    fun platformRuntimeStatePublishesTypedStagesWithoutChangingLegacyJvmSignatures() {
        assertEquals(PlatformStartupStage.PREPARING_ASSETS, state(PlatformRuntimePhase.PREPARING, 5).startupStage)
        assertEquals(PlatformStartupStage.EXTRACTING_ROOTFS, state(PlatformRuntimePhase.PREPARING, 15).startupStage)
        assertEquals(PlatformStartupStage.INITIALIZING_RUNTIME, state(PlatformRuntimePhase.PREPARING, 45).startupStage)
        assertEquals(PlatformStartupStage.STARTING_LOCAL_SERVICE, state(PlatformRuntimePhase.PREPARING, 50).startupStage)
        assertEquals(PlatformStartupStage.STARTING_GUEST, state(PlatformRuntimePhase.STARTING, 55).startupStage)
        assertEquals(PlatformStartupStage.CONNECTING, state(PlatformRuntimePhase.CONNECTING, 95).startupStage)
        assertNull(state(PlatformRuntimePhase.WAITING_FOR_LOGIN, 100).startupStage)
        assertNull(state(PlatformRuntimePhase.CONNECTED, 100).startupStage)
        assertNull(state(PlatformRuntimePhase.FAILED, null).startupStage)

        PlatformRuntimeState::class.java.getDeclaredConstructor(
            PlatformRuntimePhase::class.java,
            java.lang.Integer::class.java,
            String::class.java,
            PlatformLoginChallenge::class.java,
            PlatformRuntimeFailure::class.java,
        )
        val copyDefault = PlatformRuntimeState::class.java.declaredMethods
            .singleOrNull { it.name == "copy\$default" }
            ?: throw AssertionError("legacy PlatformRuntimeState.copy\$default is missing")
        assertTrue(Modifier.isStatic(copyDefault.modifiers))
        assertArrayEquals(
            arrayOf(
                PlatformRuntimeState::class.java,
                PlatformRuntimePhase::class.java,
                java.lang.Integer::class.java,
                String::class.java,
                PlatformLoginChallenge::class.java,
                PlatformRuntimeFailure::class.java,
                Integer.TYPE,
                Any::class.java,
            ),
            copyDefault.parameterTypes,
        )
    }

    @Test
    fun compressedArchiveProgressTracksBytesReadAndStopsBeforeCompletionStage() {
        val progress = mutableListOf<Int>()
        val input = QqCompressedArchiveProgressInputStream(
            input = ByteArrayInputStream(ByteArray(100) { it.toByte() }),
            totalBytes = 100,
            onProgress = { value -> progress += value },
        )
        input.use { stream ->
            val buffer = ByteArray(10)
            while (stream.read(buffer) >= 0) Unit
        }

        assertEquals(listOf(18, 21, 24, 27, 30, 33, 36, 39, 42, 44), progress)
        assertFalse(progress.zipWithNext().any { (previous, current) -> current <= previous })
    }

    private fun state(phase: PlatformRuntimePhase, progress: Int?): PlatformRuntimeState =
        PlatformRuntimeState(
            phase = phase,
            progressPercent = progress,
            failure = if (phase == PlatformRuntimePhase.FAILED) {
                PlatformRuntimeFailure(PlatformRuntimeFailureReason.STARTUP, retryable = true)
            } else {
                null
            },
        )
}
