package com.elymbot.core.contract

/** Optional presentation metadata. The returned object must not retain any account or handle. */
interface BotSettingsUiHandle : PluginHandle {
    fun createSettingsPresenter(): BotSettingsPresenter
}

/** Host owns saving, permissions and credentials. Plugin chooses available editors and copy. */
interface BotSettingsPresenter {
    val credentialKey: String
    val editors: List<BotEditor>
    fun acceptsUserId(value: String): Boolean
    fun supportsTopics(groupId: String, directory: List<PlatformDirectoryEntry>): Boolean
    fun text(label: BotLabel, language: String): String
}

/** Opts into the community account settings page with the platform's official foreground sign-in. */
interface CommunitySettingsPresenter : BotSettingsPresenter

enum class BotEditor { OWNER, PERSONA, AUTO_REPLY, PRIVATE, GROUPS, CHANNELS }

enum class BotLabel {
    NAME, TOKEN, CHANGE, CONNECT, MANAGEMENT, TYPE, EXIT, REMOVE_NOTICE, REPLACE_NOTICE,
    IDENTITY, OWNER, PERSONA, AUTO_REPLY, SCOPE, PRIVATE, GROUPS, CHANNELS, OWNER_REQUIRED,
    USER_ID, CANDIDATES, OWNER_ONLY, ALLOWLIST, ALL_PRIVATE, DISABLED, MEMBERS, ALL_MEMBERS,
    SELECT_MEMBERS, TRIGGERS, MENTION, REPLY, COMMAND, ALL_MESSAGES, TOPICS, ALL_TOPICS,
    SELECT_TOPICS, ENABLE_GROUP, DISCOVERED, ENABLED, READ_ONLY, INVALID, EMPTY, UNCONFIGURED,
    STOPPED, ONLINE, OFFLINE, FAILED, START, STOP, SAVE, ADD, FOLLOW, PERMISSIONS, UNBOUND,
}
