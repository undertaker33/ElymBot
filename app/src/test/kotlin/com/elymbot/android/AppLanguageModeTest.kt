package com.elymbot.android

import org.junit.Assert.assertEquals
import org.junit.Test

class AppLanguageModeTest {
    @Test
    fun localeTagsMatchTheAvailableLanguageChoices() {
        assertEquals("", AppLanguageMode.SYSTEM.localeTags)
        assertEquals("zh-CN", AppLanguageMode.SIMPLIFIED_CHINESE.localeTags)
        assertEquals("en", AppLanguageMode.ENGLISH.localeTags)
    }

    @Test
    fun localeTagsResolveToTheirLanguageMode() {
        assertEquals(AppLanguageMode.SYSTEM, AppLanguageMode.fromLocaleTags(""))
        assertEquals(AppLanguageMode.SIMPLIFIED_CHINESE, AppLanguageMode.fromLocaleTags("zh-CN"))
        assertEquals(AppLanguageMode.ENGLISH, AppLanguageMode.fromLocaleTags("en"))
    }

    @Test
    fun unsupportedLocalesFallBackToSystemMode() {
        assertEquals(AppLanguageMode.SYSTEM, AppLanguageMode.fromLocaleTags("fr"))
        assertEquals(AppLanguageMode.SYSTEM, AppLanguageMode.fromLocaleTags(""))
    }
}
