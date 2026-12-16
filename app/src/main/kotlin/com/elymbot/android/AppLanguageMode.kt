package com.elymbot.android

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

internal enum class AppLanguageMode(internal val localeTags: String) {
    SYSTEM(""),
    SIMPLIFIED_CHINESE("zh-CN"),
    ENGLISH("en");

    companion object {
        internal fun fromLocaleTags(localeTags: String): AppLanguageMode {
            val firstTag = localeTags.substringBefore(',').trim()
            if (firstTag.isEmpty()) return SYSTEM

            return when (Locale.forLanguageTag(firstTag).language) {
                "zh" -> SIMPLIFIED_CHINESE
                "en" -> ENGLISH
                else -> SYSTEM
            }
        }
    }
}

internal fun currentAppLanguageMode(): AppLanguageMode =
    AppLanguageMode.fromLocaleTags(AppCompatDelegate.getApplicationLocales().toLanguageTags())

internal fun setAppLanguageMode(mode: AppLanguageMode) {
    val locales = if (mode == AppLanguageMode.SYSTEM) {
        LocaleListCompat.getEmptyLocaleList()
    } else {
        LocaleListCompat.forLanguageTags(mode.localeTags)
    }
    AppCompatDelegate.setApplicationLocales(locales)
}
