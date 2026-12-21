package com.elymbot.core.contract

import kotlinx.coroutines.flow.StateFlow

/** Observed platform identities for selection. Entries never grant host authorization. */
interface PlatformDirectoryHandle {
    /** Changes whenever the observed directory for the current account changes. */
    val directoryVersion: StateFlow<Long>

    /** Returns a snapshot scoped to the currently authenticated account. */
    suspend fun observedDirectory(): List<PlatformDirectoryEntry>
}

enum class PlatformDirectoryKind { BOT, USER, GROUP, TOPIC, CHANNEL }

data class PlatformDirectoryEntry(
    val id: String,
    val kind: PlatformDirectoryKind,
    val title: String,
    val parentId: String? = null,
    val username: String? = null,
)

/** Optional credential update that verifies the new platform identity before committing. */
interface PlatformVerifiedConfigurationHandle : PluginHandle {
    /** Verifies a candidate without changing any stored or running configuration. */
    suspend fun verifyConfiguration(key: String, value: String): PlatformVerifiedConfigurationResult

    /** Rechecks and saves the candidate. */
    suspend fun updateVerifiedConfiguration(key: String, value: String, expectedAccountId: String): PlatformVerifiedConfigurationResult

    /** Clears any transient candidate after an interrupted or abandoned update. */
    fun discardVerifiedConfiguration()
}

sealed interface PlatformVerifiedConfigurationResult {
    /** The authenticated account owning the newly saved credential. */
    data class Saved(val accountId: String) : PlatformVerifiedConfigurationResult
    /** The previous configuration remains unchanged. */
    data object Rejected : PlatformVerifiedConfigurationResult
}
