package com.elymbot.android.plugins.heybox.ui

import com.elymbot.core.contract.BotEditor
import com.elymbot.core.contract.BotLabel
import com.elymbot.core.contract.CommunitySettingsPresenter
import com.elymbot.core.contract.PlatformDirectoryEntry
import java.util.Properties

internal class HeyboxSettingsPresenter : CommunitySettingsPresenter {
    override val credentialKey = ""
    override val editors = listOf(BotEditor.OWNER)

    private val defaults = strings("values")
    private val english = strings("values-en")

    override fun acceptsUserId(value: String): Boolean = PROFILE_ID.matches(value)

    override fun supportsTopics(groupId: String, directory: List<PlatformDirectoryEntry>) = false

    override fun text(label: BotLabel, language: String): String =
        (if (language == "en") english.getProperty(label.name) else null)
            ?: defaults.getProperty(label.name).orEmpty()

    private fun strings(folder: String) = Properties().apply {
        val stream = requireNotNull(HeyboxSettingsPresenter::class.java.getResourceAsStream("/heybox/ui/$folder/strings.properties"))
        stream.bufferedReader(Charsets.UTF_8).use { load(it) }
    }

    private companion object {
        val PROFILE_ID = Regex("[A-Za-z0-9_-]{1,80}")
    }
}
