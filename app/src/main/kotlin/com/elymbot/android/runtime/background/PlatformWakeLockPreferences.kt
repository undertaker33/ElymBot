package com.elymbot.android.runtime.background

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val DEFAULT_PLATFORM_WAKE_LOCK_ENABLED = true

internal interface PlatformWakeLockPreferenceStore {
    fun isEnabled(): Boolean

    suspend fun setEnabled(enabled: Boolean): Boolean

    fun addListener(listener: (Boolean) -> Unit): AutoCloseable
}

/** Stores the user's existing foreground wake-lock choice in one app-private preference. */
internal class SharedPreferencesPlatformWakeLockPreferenceStore(
    context: Context,
) : PlatformWakeLockPreferenceStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    override fun isEnabled(): Boolean = preferences.getBoolean(ENABLED_KEY, DEFAULT_PLATFORM_WAKE_LOCK_ENABLED)

    override suspend fun setEnabled(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        preferences.edit().putBoolean(ENABLED_KEY, enabled).commit()
    }

    override fun addListener(listener: (Boolean) -> Unit): AutoCloseable {
        val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { shared, key ->
            if (key == ENABLED_KEY) listener(shared.getBoolean(ENABLED_KEY, DEFAULT_PLATFORM_WAKE_LOCK_ENABLED))
        }
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        return AutoCloseable { preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener) }
    }

    private companion object {
        const val PREFERENCES_NAME = "platform_foreground_preferences"
        const val ENABLED_KEY = "wake_lock_enabled"
    }
}

internal fun shouldHoldForegroundWakeLock(
    serviceIsActive: Boolean,
    preferenceEnabled: Boolean,
): Boolean = serviceIsActive && preferenceEnabled
