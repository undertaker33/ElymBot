package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.QqGroupMember
import com.elymbot.core.contract.QqPlatformRateLimitSettings
import com.elymbot.core.contract.QqPlatformRateLimitStrategy
import com.elymbot.core.contract.QqPlatformSettings

internal enum class QqInboundDropReason {
    SELF_MESSAGE,
    AT_ALL_IGNORED,
    NOT_ALLOWED,
    WAKE_WORD_REQUIRED,
    KEYWORD_BLOCKED,
    NO_TRIGGER,
}

internal sealed interface QqInboundDecision {
    data class Trigger(
        val envelope: PlatformInboundEnvelope,
        val event: OneBotInboundEvent,
        val rateLimitKey: String,
        val rateLimitRule: QqRateLimitRule?,
    ) : QqInboundDecision

    data class ContextOnly(
        val envelope: PlatformInboundEnvelope,
        val event: OneBotInboundEvent,
    ) : QqInboundDecision

    data class Dropped(val reason: QqInboundDropReason) : QqInboundDecision
}

/** Applies the accepted D07 rules before a normalized event reaches the host. */
internal class QqInboundPolicy {
    fun allowsHistory(
        event: OneBotInboundEvent,
        scope: OneBotHistoryScope,
        configuration: QqPlatformSettings,
    ): Boolean {
        if (event.accountId != scope.accountId || event.senderId == event.accountId ||
            configuration.ignoreAtAllEventEnabled && event.mentionsAll
        ) return false
        if (event.conversationKind != scope.conversationKind ||
            event.message.origin.accountId != scope.accountId
        ) return false
        val routeMatches = when (scope.conversationKind) {
            OneBotConversationKind.PRIVATE ->
                scope.historyVisibility == PlatformHistoryVisibility.PRIVATE &&
                    event.senderId == scope.conversationId &&
                    event.message.origin.conversationId == scope.canonicalConversationId
            OneBotConversationKind.GROUP ->
                scope.historyVisibility == PlatformHistoryVisibility.GROUP_PUBLIC &&
                    event.groupId == scope.conversationId &&
                    scope.conversationId in configuration.publicGroupHistoryGroupIds
        }
        return routeMatches && isAllowed(
            event,
            configuration,
            isAdmin = event.senderId in configuration.adminUserIds,
        )
    }

    fun evaluate(
        inbound: OneBotInboundEvent,
        configuration: QqPlatformSettings,
    ): QqInboundDecision {
        if (configuration.ignoreSelfMessageEnabled && inbound.senderId == inbound.accountId) {
            return QqInboundDecision.Dropped(QqInboundDropReason.SELF_MESSAGE)
        }
        if (configuration.ignoreAtAllEventEnabled && inbound.mentionsAll) {
            return QqInboundDecision.Dropped(QqInboundDropReason.AT_ALL_IGNORED)
        }

        val isAdmin = inbound.senderId in configuration.adminUserIds
        if (!isAllowed(inbound, configuration, isAdmin)) {
            return QqInboundDecision.Dropped(QqInboundDropReason.NOT_ALLOWED)
        }

        val normalizedCommand = QqCommandAliasNormalizer.normalize(inbound.text, configuration.commandAliases)
        val event = if (normalizedCommand == null || normalizedCommand == inbound.text) {
            inbound
        } else {
            inbound.withText(normalizedCommand)
        }
        val wakeMatched = QqWakeWordPolicy.matches(
            text = event.text,
            wakeWords = configuration.wakeWords + configuration.triggerWords,
            adminOnlyEnabled = configuration.wakeWordsAdminOnlyEnabled,
            isAdmin = isAdmin,
        )
        val isCommand = QqCommandAliasNormalizer.isCommand(event.text)
        val isTriggered = when (inbound.conversationKind) {
            OneBotConversationKind.PRIVATE -> isCommand || !configuration.privateChatRequiresWakeWord || wakeMatched
            OneBotConversationKind.GROUP -> isCommand ||
                (inbound.mentionsSelf &&
                    (event.text.isNotBlank() || inbound.mediaSources.isNotEmpty() || configuration.replyOnAtOnlyEnabled)) ||
                inbound.mentionsAll ||
                wakeMatched
        }

        if (!isTriggered) {
            return if (inbound.conversationKind == OneBotConversationKind.GROUP &&
                inbound.groupId?.let { it in configuration.publicGroupHistoryGroupIds } == true
            ) {
                QqInboundDecision.ContextOnly(
                    envelope = event.toEnvelope(
                        processing = PlatformInboundProcessing.CONTEXT_ONLY,
                        historyVisibility = PlatformHistoryVisibility.GROUP_PUBLIC,
                    ),
                    event = event,
                )
            } else if (inbound.conversationKind == OneBotConversationKind.PRIVATE &&
                configuration.privateChatRequiresWakeWord && !wakeMatched && !isCommand
            ) {
                QqInboundDecision.Dropped(QqInboundDropReason.WAKE_WORD_REQUIRED)
            } else {
                QqInboundDecision.Dropped(QqInboundDropReason.NO_TRIGGER)
            }
        }

        if (configuration.keywordDetectionEnabled && QqKeywordDetector(configuration.keywordPatterns).matches(event.text)) {
            return QqInboundDecision.Dropped(QqInboundDropReason.KEYWORD_BLOCKED)
        }

        val historyVisibility = when (inbound.conversationKind) {
            OneBotConversationKind.PRIVATE -> PlatformHistoryVisibility.PRIVATE
            OneBotConversationKind.GROUP -> PlatformHistoryVisibility.GROUP_MEMBER
        }
        return QqInboundDecision.Trigger(
            envelope = event.toEnvelope(
                processing = PlatformInboundProcessing.TRIGGER_AGENT,
                historyVisibility = historyVisibility,
            ),
            event = event,
            rateLimitKey = buildRateLimitKey(event),
            rateLimitRule = when (inbound.conversationKind) {
                OneBotConversationKind.PRIVATE -> configuration.privateRateLimit?.toQqRateLimitRule()
                OneBotConversationKind.GROUP -> configuration.groupRateLimit?.toQqRateLimitRule()
            },
        )
    }

    private fun isAllowed(
        inbound: OneBotInboundEvent,
        configuration: QqPlatformSettings,
        isAdmin: Boolean,
    ): Boolean {
        if (!configuration.whitelistEnabled) return true
        val adminBypassEnabled = isAdmin && when (inbound.conversationKind) {
            OneBotConversationKind.PRIVATE -> configuration.adminPrivateBypassWhitelistEnabled
            OneBotConversationKind.GROUP -> configuration.adminGroupBypassWhitelistEnabled
        }
        if (adminBypassEnabled) return true

        if (inbound.conversationKind == OneBotConversationKind.PRIVATE) {
            return inbound.senderId in configuration.allowedPrivateUserIds ||
                inbound.senderId in configuration.allowedUserIds
        }
        val groupId = inbound.groupId ?: return false
        return inbound.senderId in configuration.allowedUserIds ||
            groupId in configuration.allowedGroupIds ||
            QqGroupMember(userId = inbound.senderId, groupId = groupId) in configuration.allowedGroupMembers
    }

    private fun buildRateLimitKey(inbound: OneBotInboundEvent): String = buildString {
        append(inbound.accountId)
        append(':')
        append(inbound.conversationKind.name.lowercase())
        append(':')
        inbound.groupId?.let {
            append(it)
            append(':')
        }
        append(inbound.senderId)
    }
}

private fun QqPlatformRateLimitSettings.toQqRateLimitRule() = QqRateLimitRule(
    windowMillis = windowMillis,
    maxMessages = maxMessages,
    strategy = when (strategy) {
        QqPlatformRateLimitStrategy.DROP -> QqRateLimitStrategy.DROP
        QqPlatformRateLimitStrategy.STASH -> QqRateLimitStrategy.STASH
    },
    maxStashedMessages = maxStashedMessages,
    maxStashAgeMillis = maxStashAgeMillis,
)

internal object QqCommandAliasNormalizer {
    private val builtInCommands = setOf("help", "persona", "checkpoint", "reset", "mark", "op", "deop", "wl", "dwl")
    private val protectedCommands = setOf("op", "deop", "wl", "dwl")
    private val slashCommand = Regex("^/([^\\s]+)(.*)$", RegexOption.IGNORE_CASE)
    private const val MAX_COMMAND_TOKEN_LENGTH = 64

    /** Maps configured slash aliases to the Core command names while retaining arguments. */
    fun normalize(text: String, aliases: Map<String, String>): String? {
        val match = slashCommand.matchEntire(text.trim()) ?: return null
        val alias = match.groupValues[1].lowercase()
        val configured = aliases.entries.firstOrNull { normalizeCommandToken(it.key)?.equals(alias, true) == true }
            ?.value
            ?.let(::normalizeCommandToken)
        val canonical = when {
            alias in protectedCommands -> alias
            configured != null -> configured
            alias in builtInCommands -> alias
            else -> return null
        }
        if (canonical.isBlank()) return null
        return "/$canonical${match.groupValues[2]}"
    }

    /** Alias names are single slash-command tokens; reserved QQ management names remain canonical. */
    fun isValidAliasMap(aliases: Map<String, String>): Boolean {
        val normalizedNames = mutableSetOf<String>()
        return aliases.all { (alias, command) ->
            val normalizedAlias = normalizeCommandToken(alias)?.lowercase() ?: return@all false
            val normalizedCommand = normalizeCommandToken(command) ?: return@all false
            normalizedAlias !in protectedCommands && normalizedCommand.isNotBlank() &&
                normalizedNames.add(normalizedAlias)
        }
    }

    /** Drops legacy entries that could never be honored safely without discarding unrelated policy. */
    fun sanitizeStoredAliases(aliases: Map<String, String>): Map<String, String> {
        val sanitized = linkedMapOf<String, String>()
        aliases.forEach { (alias, command) ->
            val normalizedAlias = normalizeCommandToken(alias)?.lowercase() ?: return@forEach
            val normalizedCommand = normalizeCommandToken(command) ?: return@forEach
            if (normalizedAlias in protectedCommands ||
                sanitized.keys.any { normalizeCommandToken(it)?.equals(normalizedAlias, ignoreCase = true) == true }
            ) return@forEach
            sanitized[alias] = command
        }
        return sanitized
    }

    private fun normalizeCommandToken(value: String): String? {
        if (value.isBlank() || value.length > MAX_COMMAND_TOKEN_LENGTH || value.any(Char::isWhitespace)) return null
        return value.trimStart('/').takeIf(String::isNotBlank)
    }

    fun isCommand(text: String): Boolean {
        val trimmed = text.trim()
        if (!trimmed.startsWith('/')) return false
        val commandToken = trimmed.split(Regex("\\s+"), limit = 2).firstOrNull().orEmpty()
        return commandToken.removePrefix("/").isNotBlank()
    }
}

internal object QqWakeWordPolicy {
    fun matches(
        text: String,
        wakeWords: List<String>,
        adminOnlyEnabled: Boolean,
        isAdmin: Boolean,
    ): Boolean {
        if (adminOnlyEnabled && !isAdmin) return false
        val normalizedText = text.lowercase()
        return wakeWords.asSequence()
            .map { it.trim().lowercase() }
            .filter(String::isNotEmpty)
            .any { wakeWord -> normalizedText.contains(wakeWord) }
    }
}

internal class QqKeywordDetector(patterns: List<String>) {
    private val regexes = patterns.mapNotNull { pattern ->
        runCatching { Regex(pattern) }.getOrNull()
    }

    fun matches(text: String): Boolean = regexes.any { it.containsMatchIn(text) }
}
