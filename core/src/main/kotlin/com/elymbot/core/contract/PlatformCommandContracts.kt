package com.elymbot.core.contract

/**
 * Optional platform syntax parser. Parsing is side-effect free. The host must independently
 * authorize the actor and apply any management operation to its current account policy.
 */
interface PlatformCommandParser {
    fun parseCommand(text: String, aliases: Map<String, String>): PlatformCommandParseResult?
}

sealed interface PlatformCommandParseResult {
    /** A normalized command for the host's existing session command dispatcher. */
    data class Session(val text: String) : PlatformCommandParseResult

    data class Administrator(val actorId: String, val grant: Boolean) : PlatformCommandParseResult

    data class Allowlist(val target: PlatformCommandAllowlistTarget, val grant: Boolean) : PlatformCommandParseResult

    /** Recognized management command with invalid arguments. */
    data class Invalid(val command: String) : PlatformCommandParseResult
}

sealed interface PlatformCommandAllowlistTarget {
    /** A QQ numeric ID grants both the user and group entries under the existing QQ syntax. */
    data class UserAndGroup(val userId: String, val groupId: String) : PlatformCommandAllowlistTarget

    data class GroupMember(val groupId: String, val actorId: String) : PlatformCommandAllowlistTarget
}
