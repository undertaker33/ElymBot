package com.elymbot.android.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AppearancePreferencesTest {
    @Test
    fun missingOrUnknownMotionPreferenceUsesStandardMode() {
        assertEquals(MotionMode.STANDARD, parseMotionMode(null))
        assertEquals(MotionMode.STANDARD, parseMotionMode("unknown"))
    }

    @Test
    fun storedMotionPreferenceReadsBothSupportedModes() {
        assertEquals(MotionMode.STANDARD, parseMotionMode(MotionMode.STANDARD.name))
        assertEquals(MotionMode.REDUCED, parseMotionMode(MotionMode.REDUCED.name))
    }
}
