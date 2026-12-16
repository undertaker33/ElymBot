package com.elymbot.core.contract

import kotlinx.coroutines.flow.StateFlow

/** Optional App-facing settings capability implemented only by the QQ platform plugin. */
interface QqPlatformSettingsHandle : PluginHandle {
    val settings: StateFlow<QqPlatformSettingsSnapshot>

    /** App user changes are applied atomically against the observed revision. */
    suspend fun updateSettings(
        expectedRevision: Long,
        settings: QqPlatformSettings,
    ): QqPlatformSettingsUpdateResult
}

/** Settings and command policy are selected by the verified QQ account. */
interface QqAccountScopedSettingsHandle : QqPlatformSettingsHandle

/** Optional QQ login preference; plugins without this capability keep the existing auto-login behavior. */
interface QqAutoLoginSettingsHandle : PluginHandle {
    val autoLoginSettings: StateFlow<QqAutoLoginSettingsSnapshot>

    /** Updates the preference only if [expectedRevision] is still current. */
    suspend fun updateAutoLogin(
        enabled: Boolean,
        expectedRevision: Long,
    ): QqAutoLoginSettingsUpdateResult
}

data class QqAutoLoginSettingsSnapshot(
    val revision: Long,
    /** Missing values in older stores default to true to preserve existing startup behavior. */
    val enabled: Boolean = true,
)

sealed interface QqAutoLoginSettingsUpdateResult {
    data class Saved(val snapshot: QqAutoLoginSettingsSnapshot) : QqAutoLoginSettingsUpdateResult

    data class Conflict(val current: QqAutoLoginSettingsSnapshot) : QqAutoLoginSettingsUpdateResult

    data class Rejected(val reason: QqAutoLoginSettingsRejection) : QqAutoLoginSettingsUpdateResult
}

enum class QqAutoLoginSettingsRejection {
    STORE_UNAVAILABLE,
}

data class QqPlatformSettingsSnapshot(
    val revision: Long,
    val settings: QqPlatformSettings,
)

/** Persistent inbound and history policy. New installations begin with no allowed sender. */
data class QqPlatformSettings(
    // Shared inbound-policy fields.
    val ignoreSelfMessageEnabled: Boolean = false,
    // QQ-specific: ignore @all events.
    val ignoreAtAllEventEnabled: Boolean = true,
    // Shared inbound-policy fields continue.
    val whitelistEnabled: Boolean = true,
    /** Preserves the D07 user entry semantics: this sender is allowed in private and group chats. */
    val allowedUserIds: Set<String> = emptySet(),
    /** Narrow private-chat grant used when App binds one selected owner DM. */
    val allowedPrivateUserIds: Set<String> = emptySet(),
    val allowedGroupIds: Set<String> = emptySet(),
    val allowedGroupMembers: Set<QqGroupMember> = emptySet(),
    val adminUserIds: Set<String> = emptySet(),
    val adminGroupBypassWhitelistEnabled: Boolean = true,
    val adminPrivateBypassWhitelistEnabled: Boolean = true,
    val privateChatRequiresWakeWord: Boolean = false,
    // QQ-specific: allow an @only group message to trigger a reply.
    val replyOnAtOnlyEnabled: Boolean = true,
    // Shared inbound-policy fields continue.
    val wakeWordsAdminOnlyEnabled: Boolean = false,
    val wakeWords: List<String> = emptyList(),
    val triggerWords: List<String> = emptyList(),
    val keywordDetectionEnabled: Boolean = false,
    val keywordPatterns: List<String> = emptyList(),
    val publicGroupHistoryGroupIds: Set<String> = emptySet(),
    val commandAliases: Map<String, String> = emptyMap(),
    val privateRateLimit: QqPlatformRateLimitSettings? = null,
    val groupRateLimit: QqPlatformRateLimitSettings? = null,
)

data class QqGroupMember(
    val userId: String,
    val groupId: String,
)

data class QqPlatformRateLimitSettings(
    val windowMillis: Long,
    val maxMessages: Int,
    val strategy: QqPlatformRateLimitStrategy,
    val maxStashedMessages: Int,
    val maxStashAgeMillis: Long,
)

enum class QqPlatformRateLimitStrategy {
    DROP,
    STASH,
}

sealed interface QqPlatformSettingsUpdateResult {
    data class Saved(val snapshot: QqPlatformSettingsSnapshot) : QqPlatformSettingsUpdateResult

    data class Conflict(val current: QqPlatformSettingsSnapshot) : QqPlatformSettingsUpdateResult

    data class Rejected(val reason: QqPlatformSettingsRejection) : QqPlatformSettingsUpdateResult
}

enum class QqPlatformSettingsRejection {
    INVALID_SETTINGS,
    STORE_UNAVAILABLE,
    INVALID_KEYWORD_PATTERN,
    INVALID_COMMAND_ALIAS,
    INVALID_RATE_LIMIT,
}
