package com.elymbot.core.contract

import java.io.File

/** Context supplied by the verified host loader while preparing one installed plugin instance. */
data class PluginHostContext(
    val installationIdentity: ToolInstallationIdentity,
    /** Host-owned private data directory, isolated by plugin and stable across code versions. */
    val dataDirectory: File,
)

/** Implemented by the signed plugin entrypoint declared in its verified package. */
fun interface PluginEntrypoint {
    /** Prepare a candidate runtime; preparation failures propagate to the host loader. */
    fun prepare(context: PluginHostContext): PluginHandle
}

/** Prepared plugin resources and tool contributions owned by the host lifecycle. */
interface PluginHandle {
    /** Sources are contributions only; the host binds them to the verified installation identity. */
    val toolSources: List<ToolSource>

    /** Describes each contributed tool's required host grants and runtime preconditions. */
    val toolDeclarations: List<PluginToolDeclaration>
        get() = emptyList()

    /** Release resources held by the prepared or active plugin instance. */
    fun close()
}

/**
 * A declaration is descriptive. The host verifies it against the active registration and policy.
 * PLATFORM_ACTION requires requiresTarget and the text action arguments documented by
 * PlatformActionArguments. Implementations must use ToolExecutionContext.authorizedPlatformAction
 * for the destination and text, and reject calls without it.
 */
data class PluginToolDeclaration(
    val toolId: String,
    val access: PluginToolAccess,
    val requiresAccount: Boolean = false,
    val requiresTarget: Boolean = false,
    val configurationKeys: Set<String> = emptySet(),
)

enum class PluginToolAccess {
    PUBLIC_READ, ACCOUNT_READ, PLATFORM_ACTION, TASK_MANAGEMENT,
}

/** Only explicitly declared settings are exposed to the App. Secret values are write-only. */
interface PluginConfigurationHandle : PluginHandle {
    suspend fun configuration(): List<PluginConfigurationField>

    suspend fun updateConfiguration(key: String, value: String): PluginConfigurationResult
}

data class PluginConfigurationField(
    val key: String,
    val secret: Boolean,
    val configured: Boolean,
    /** Always null for secrets. */
    val value: String? = null,
) {
    init { require(!secret || value == null) }
}

sealed interface PluginConfigurationResult {
    data object Saved : PluginConfigurationResult
    data class Rejected(val reason: String) : PluginConfigurationResult
}
