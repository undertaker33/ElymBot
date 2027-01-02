package com.elymbot.android.plugins.qqofficial.ui

import com.elymbot.core.contract.BotEditor
import com.elymbot.core.contract.BotLabel
import com.elymbot.core.contract.BotSettingsPresenter
import com.elymbot.core.contract.PlatformDirectoryEntry
import java.util.Properties

internal class QqOfficialSettingsPresenter : BotSettingsPresenter {
    override val credentialKey = QR_CREDENTIAL_KEY
    override val editors = listOf(
        BotEditor.OWNER,
        BotEditor.PERSONA,
        BotEditor.AUTO_REPLY,
        BotEditor.PRIVATE,
        BotEditor.GROUPS,
    )

    private val defaults = strings("values")
    private val english = strings("values-en")

    override fun acceptsUserId(value: String): Boolean = false

    override fun supportsTopics(groupId: String, directory: List<PlatformDirectoryEntry>): Boolean = false

    override fun text(label: BotLabel, language: String): String =
        (if (language == "en") english[label.name] else null) ?: defaults[label.name] ?: label.name

    private fun strings(folder: String): Map<String, String> {
        val stream = requireNotNull(javaClass.getResourceAsStream("/qqofficial/ui/$folder/strings.properties"))
        val data = Properties()
        stream.bufferedReader(Charsets.UTF_8).use { data.load(it) }
        return data.stringPropertyNames().associateWith { data.getProperty(it) }
    }

    companion object {
        const val QR_CREDENTIAL_KEY = "official-qr"
    }
}
