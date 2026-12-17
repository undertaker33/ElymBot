package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformCommandAllowlistTarget
import com.elymbot.core.contract.PlatformCommandParseResult
import com.elymbot.core.contract.PlatformCommandParser

/** Parses QQ command syntax without reading or changing account settings. */
internal object QqPlatformCommandParser : PlatformCommandParser {
    private val member = Regex("([0-9]{1,20})_([0-9]{1,20})")

    override fun parseCommand(text: String, aliases: Map<String, String>): PlatformCommandParseResult? {
        val normalized = QqCommandAliasNormalizer.normalize(text, aliases) ?: return null
        val token = normalized.drop(1).takeWhile { !it.isWhitespace() }
        val command = token.lowercase()
        if (command !in setOf("op", "deop", "wl", "dwl")) {
            return PlatformCommandParseResult.Session(normalized)
        }
        val argument = normalized.drop(1 + token.length).trim()
        if (command == "op" || command == "deop") {
            if (!QQ_ID_PATTERN.matches(argument)) return PlatformCommandParseResult.Invalid(command)
            return PlatformCommandParseResult.Administrator(argument, grant = command == "op")
        }
        val target = if (QQ_ID_PATTERN.matches(argument)) {
            PlatformCommandAllowlistTarget.UserAndGroup(userId = argument, groupId = "group:$argument")
        } else {
            val match = member.matchEntire(argument) ?: return PlatformCommandParseResult.Invalid(command)
            PlatformCommandAllowlistTarget.GroupMember(groupId = "group:${match.groupValues[2]}", actorId = match.groupValues[1])
        }
        return PlatformCommandParseResult.Allowlist(target, grant = command == "wl")
    }
}
