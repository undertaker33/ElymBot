package com.elymbot.android.session

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Run the arm phase, terminate the target process externally, then run the matching verify phase. */
@RunWith(AndroidJUnit4::class)
class PlatformProcessRestartInstrumentedTest {
    @Test
    fun processExitProbe() {
        val phase = InstrumentationRegistry.getArguments().getString("platformRestartProbe")
        assumeTrue(Build.VERSION.SDK_INT >= 30 && phase in setOf("arm", "verify-user"))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("platform-restart-probe", Context.MODE_PRIVATE)
        if (phase == "arm") {
            assertTrue(preferences.edit().clear().commit())
            initializePlatformRunIntent(context, preferences)
            assertTrue(
                preferences.edit()
                    .putBoolean("stopped:qq", false)
                    .putString("running-installation:qq", "probe")
                    .putBoolean("ready", true)
                    .commit(),
            )
            // The controller waits for the ready preference before terminating this process.
            try {
                Thread.sleep(120_000L)
                error("The probe process was not terminated")
            } finally {
                preferences.edit().clear().commit()
            }
        }
        try {
            assertTrue("The arm phase must complete before verification", preferences.getBoolean("ready", false))
            initializePlatformRunIntent(context, preferences)
            assertEquals(phase == "verify-user", preferences.getBoolean("stopped:qq", true))
            // A second initialization in this process must leave a new user intent intact.
            assertTrue(preferences.edit().putBoolean("stopped:qq", false).commit())
            initializePlatformRunIntent(context, preferences)
            assertEquals(false, preferences.getBoolean("stopped:qq", true))
        } finally {
            preferences.edit().clear().commit()
        }
    }
}
