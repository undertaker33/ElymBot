package com.elymbot.android.plugins.telegram.ui

import com.elymbot.core.contract.BotEditor
import com.elymbot.core.contract.BotLabel
import com.elymbot.core.contract.BotSettingsPresenter
import com.elymbot.core.contract.PlatformDirectoryEntry
import com.elymbot.core.contract.PlatformDirectoryKind
import java.util.Properties

internal class TelegramSettingsPresenter : BotSettingsPresenter {
    override val credentialKey = "token"
    override val editors = listOf(
        BotEditor.OWNER, BotEditor.PERSONA, BotEditor.AUTO_REPLY,
        BotEditor.PRIVATE, BotEditor.GROUPS, BotEditor.CHANNELS,
    )

    private val defaults = strings("values")
    private val english = strings("values-en")

    override fun acceptsUserId(value: String): Boolean =
        value.isNotEmpty() && value.first() in '1'..'9' && value.all { it in '0'..'9' } &&
            value.toLongOrNull()?.let { it < (1L shl 52) } == true

    override fun supportsTopics(groupId: String, directory: List<PlatformDirectoryEntry>): Boolean =
        directory.any { it.kind == PlatformDirectoryKind.TOPIC && it.parentId == groupId }

    override fun text(label: BotLabel, language: String): String =
        (if (language == "en") english[label.name] else null) ?: defaults.getValue(label.name)

    private fun strings(folder: String): Map<String, String> {
        val stream = requireNotNull(javaClass.getResourceAsStream("/telegram/ui/$folder/strings.properties"))
        val data = Properties()
        stream.bufferedReader(Charsets.UTF_8).use { data.load(it) }
        return data.stringPropertyNames().associateWith { data.getProperty(it) }
    }
}
