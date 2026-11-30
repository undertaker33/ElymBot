package com.elymbot.android.data

import android.content.Context

internal enum class AppearanceMode { SYSTEM, LIGHT, DARK }

internal enum class MotionMode { STANDARD, REDUCED }

internal class AppearancePreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    fun read(): AppearanceMode = when (preferences.getString(APPEARANCE_MODE_KEY, null)) {
        AppearanceMode.LIGHT.name -> AppearanceMode.LIGHT
        AppearanceMode.DARK.name -> AppearanceMode.DARK
        else -> AppearanceMode.SYSTEM
    }

    fun write(mode: AppearanceMode) {
        preferences.edit().putString(APPEARANCE_MODE_KEY, mode.name).apply()
    }

    fun readMotionMode(): MotionMode = parseMotionMode(preferences.getString(MOTION_MODE_KEY, null))

    fun writeMotionMode(mode: MotionMode) {
        preferences.edit().putString(MOTION_MODE_KEY, mode.name).apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "elymbot_appearance_preferences"
        const val APPEARANCE_MODE_KEY = "appearance_mode"
        const val MOTION_MODE_KEY = "motion_mode"
    }
}

internal fun parseMotionMode(value: String?): MotionMode = when (value) {
    MotionMode.REDUCED.name -> MotionMode.REDUCED
    else -> MotionMode.STANDARD
}
