package com.elymbot.android.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** App-wide preference controlling whether Agent turns may consult the device's current time. */
internal class TimeAwarenessPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )
    private val mutableEnabled = MutableStateFlow(preferences.getBoolean(ENABLED_KEY, DEFAULT_ENABLED))
    private val writeMutex = Mutex()

    val enabled: StateFlow<Boolean> = mutableEnabled.asStateFlow()

    suspend fun setEnabled(enabled: Boolean) = writeMutex.withLock {
        withContext(NonCancellable) {
            val committed = withContext(Dispatchers.IO) {
                preferences.edit().putBoolean(ENABLED_KEY, enabled).commit()
            }
            check(committed)
            mutableEnabled.value = enabled
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "elymbot_time_awareness_preferences"
        const val ENABLED_KEY = "enabled"
        const val DEFAULT_ENABLED = true
    }
}
