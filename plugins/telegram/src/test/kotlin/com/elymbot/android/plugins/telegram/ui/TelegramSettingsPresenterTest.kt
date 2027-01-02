package com.elymbot.android.plugins.telegram.ui

import com.elymbot.core.contract.BotEditor
import com.elymbot.core.contract.BotLabel
import com.elymbot.core.contract.PlatformDirectoryEntry
import com.elymbot.core.contract.PlatformDirectoryKind
import org.junit.Assert.*
import org.junit.Test

class TelegramSettingsPresenterTest {
    private val presenter = TelegramSettingsPresenter()

    @Test
    fun credentialsAndEditorsAreLocalizedWithoutAccountData() {
        assertEquals("token", presenter.credentialKey)
        assertEquals(BotEditor.entries.toSet(), presenter.editors.toSet())
        for (label in BotLabel.entries) {
            assertTrue(presenter.text(label, "zh").isNotBlank())
            assertTrue(presenter.text(label, "en").isNotBlank())
        }
        assertNotEquals(presenter.text(BotLabel.OWNER, "zh"), presenter.text(BotLabel.OWNER, "en"))
    }

    @Test
    fun userIdsMustBeCanonicalAndTopicsBelongToTheirGroup() {
        assertTrue(presenter.acceptsUserId("123"))
        listOf("", "0", "-1", "012", "1.2", "4503599627370496").forEach {
            assertFalse(presenter.acceptsUserId(it))
        }
        val topics = listOf(PlatformDirectoryEntry("1", PlatformDirectoryKind.TOPIC, "topic", "-2"))
        assertTrue(presenter.supportsTopics("-2", topics))
        assertFalse(presenter.supportsTopics("-3", topics))
    }
}
