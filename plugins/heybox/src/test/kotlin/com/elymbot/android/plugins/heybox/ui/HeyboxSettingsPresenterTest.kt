package com.elymbot.android.plugins.heybox.ui

import com.elymbot.core.contract.BotEditor
import com.elymbot.core.contract.BotLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeyboxSettingsPresenterTest {
    @Test
    fun webLoginUsesLocalizedPluginNameAndNoCredentialField() {
        val presenter = HeyboxSettingsPresenter()
        assertEquals("", presenter.credentialKey)
        assertEquals(listOf(BotEditor.OWNER), presenter.editors)
        assertEquals("小黑盒", presenter.text(BotLabel.NAME, "zh"))
        assertEquals("HeyBox", presenter.text(BotLabel.NAME, "en"))
        assertEquals("小黑盒", presenter.text(BotLabel.NAME, "fr"))
        assertTrue(presenter.acceptsUserId("123_a-B"))
        assertFalse(presenter.acceptsUserId("profile/123"))
        assertFalse(presenter.acceptsUserId("a".repeat(81)))
    }
}
