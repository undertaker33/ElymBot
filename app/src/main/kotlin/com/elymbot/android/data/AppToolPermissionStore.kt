package com.elymbot.android.data

import android.content.Context
import com.elymbot.core.contract.PluginToolAccess
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A platform tool's independent switch for one installation and authenticated account. */
internal data class PlatformToolPermissionKey(val scope: ToolPermissionAccountScope, val toolId: String)

internal interface ToolPermissionStorage {
    fun read(): Map<String, String>
    fun write(key: String, value: String): Boolean
}

/** Stores only restrictions. Installation state and source authentication are checked by the host. */
internal class AppToolPermissionStore(private val storage: ToolPermissionStorage) {
    constructor(context: Context) : this(SharedPreferencesToolPermissionStorage(context))

    private val saved = storage.read()
    private val mutablePermissions = MutableStateFlow(decode(saved))
    private val mutablePlatformTools = MutableStateFlow(decodePlatformTools(saved))
    private val writeMutex = Mutex()

    val permissions: StateFlow<Map<ToolPermissionKey, ToolPermissionLevel>> = mutablePermissions.asStateFlow()
    val platformTools: StateFlow<Map<PlatformToolPermissionKey, Boolean>> = mutablePlatformTools.asStateFlow()

    fun platformToolEnabled(scope: ToolPermissionAccountScope, toolId: String): Boolean =
        mutablePlatformTools.value[PlatformToolPermissionKey(scope, toolId)] ?: true

    suspend fun setPlatformToolEnabled(scope: ToolPermissionAccountScope, toolId: String, enabled: Boolean) {
        require(toolId.isNotBlank())
        val key = PlatformToolPermissionKey(scope, toolId)
        writeMutex.withLock {
            withContext(NonCancellable) {
                val committed = withContext(Dispatchers.IO) { storage.write(encodePlatformToolKey(key), enabled.toString()) }
                check(committed) { "Could not save platform tool switch" }
                mutablePlatformTools.value = mutablePlatformTools.value + (key to enabled)
            }
        }
    }

    fun effective(
        key: ToolPermissionKey, access: PluginToolAccess? = null, requiresAccount: Boolean = false,
    ): ToolPermissionLevel = AppToolPermissionMatrix.effective(key, permissions.value, access, requiresAccount)

    suspend fun set(
        key: ToolPermissionKey, level: ToolPermissionLevel, access: PluginToolAccess? = null, requiresAccount: Boolean = false,
    ) {
        require(level in AppToolPermissionMatrix.levels(key, access, requiresAccount)) { "Unsupported tool permission" }
        writeMutex.withLock {
            withContext(NonCancellable) {
                val committed = withContext(Dispatchers.IO) {
                    storage.write(encodeKey(key), level.name)
                }
                check(committed) { "Could not save tool permission" }
                mutablePermissions.value = mutablePermissions.value + (key to level)
            }
        }
    }

    /** Fail closed if the authority changed while a permission write was in progress. */
    suspend fun deny(key: ToolPermissionKey) {
        writeMutex.withLock {
            withContext(NonCancellable) {
                mutablePermissions.value = mutablePermissions.value + (key to ToolPermissionLevel.DENY)
                val committed = withContext(Dispatchers.IO) { storage.write(encodeKey(key), ToolPermissionLevel.DENY.name) }
                check(committed) { "Could not revoke tool permission" }
            }
        }
    }

    /** A different authenticated account invalidates the old account's source grants. */
    suspend fun revokePlatformScope(scope: ToolPermissionAccountScope) = revoke { it.accountScope == scope }

    /**
     * Reconcile tools belonging to older accounts or installations. Owner authority is
     * revoked separately when the host changes a verified owner binding.
     */
    suspend fun revokeObsoletePlatformScopes(current: ToolPermissionAccountScope) {
        permissions.value.keys.mapNotNull { it.accountScope }
            .filter { it.pluginId == current.pluginId &&
                (it.installationId != current.installationId || it.accountId != current.accountId) }
            .distinct().forEach {
                revokePlatformScope(it)
            }
    }

    /** Changing the owner invalidates only that owner's source grants. */
    suspend fun revokePlatformOwner(scope: ToolPermissionAccountScope) = revoke {
        it.source == ToolPermissionSource.PLATFORM_OWNER &&
            (it.platformId == scope.pluginId || it.platformId == null && it.accountScope == scope)
    }

    private suspend fun revoke(matches: (ToolPermissionKey) -> Boolean) {
        writeMutex.withLock {
            withContext(NonCancellable + Dispatchers.IO) {
                val keys = mutablePermissions.value.filter { (key, level) ->
                    level != ToolPermissionLevel.DENY && matches(key)
                }.keys
                for (key in keys) {
                    check(storage.write(encodeKey(key), ToolPermissionLevel.DENY.name)) { "Could not revoke tool permission" }
                    mutablePermissions.value = mutablePermissions.value + (key to ToolPermissionLevel.DENY)
                }
            }
        }
    }

    private companion object {
        fun encodePart(value: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))

        fun decodePart(value: String): String = String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)

        fun encodePlatformToolKey(key: PlatformToolPermissionKey): String = with(key.scope) {
            "platform-tool/v1/" + listOf(pluginId, installationId, accountId, key.toolId).joinToString("/", transform = ::encodePart)
        }

        fun decodePlatformTools(values: Map<String, String>): Map<PlatformToolPermissionKey, Boolean> = buildMap {
            for ((storedKey, value) in values) {
                val parts = storedKey.split('/')
                if (parts.size != 6 || parts[0] != "platform-tool" || parts[1] != "v1") continue
                val key = try {
                    PlatformToolPermissionKey(
                        ToolPermissionAccountScope(decodePart(parts[2]), decodePart(parts[3]), decodePart(parts[4])),
                        decodePart(parts[5]).takeIf(String::isNotBlank) ?: continue,
                    )
                } catch (_: IllegalArgumentException) { continue }
                put(key, value == "true")
            }
        }

        fun encodeKey(key: ToolPermissionKey): String {
            key.platformId?.let { platform ->
                require(platform.isNotBlank())
                return "v3/${encodePart(platform)}/${encodePart(encodeKey(key.copy(platformId = null)))}"
            }
            val scope = key.accountScope ?: return "${key.source.name}/${key.toolId}"
            fun encode(value: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))
            return "v2/${key.source.name}/${encode(key.toolId)}/${encode(scope.pluginId)}/${encode(scope.installationId)}/${encode(scope.accountId)}"
        }

        fun decode(values: Map<String, String>): Map<ToolPermissionKey, ToolPermissionLevel> = buildMap {
            for ((storedKey, value) in values) {
                if (storedKey.startsWith("v3/")) {
                    val parts = storedKey.split('/')
                    if (parts.size != 3) continue
                    val platform = try { decodePart(parts[1]).takeIf(String::isNotBlank) ?: continue }
                        catch (_: IllegalArgumentException) { continue }
                    val inner = try { decodePart(parts[2]) } catch (_: IllegalArgumentException) { continue }
                    if (inner.startsWith("v3/")) continue
                    for ((key, level) in decode(mapOf(inner to value))) put(key.copy(platformId = platform), level)
                    continue
                }
                if (storedKey.startsWith("v2/")) {
                    val parts = storedKey.split('/')
                    if (parts.size != 6) continue
                    val source = ToolPermissionSource.entries.firstOrNull { it.name == parts[1] } ?: continue
                    fun decodePart(part: String): String = String(Base64.getUrlDecoder().decode(part), Charsets.UTF_8)
                    val key = try {
                        ToolPermissionKey(decodePart(parts[2]), source, ToolPermissionAccountScope(
                            decodePart(parts[3]), decodePart(parts[4]), decodePart(parts[5]),
                        ))
                    } catch (_: IllegalArgumentException) { continue }
                    put(key, ToolPermissionLevel.entries.firstOrNull { it.name == value } ?: ToolPermissionLevel.DENY)
                    continue
                }
                val separator = storedKey.indexOf('/')
                if (separator <= 0 || separator == storedKey.lastIndex) continue
                val source = ToolPermissionSource.entries.firstOrNull { it.name == storedKey.substring(0, separator) }
                    ?: continue
                val key = ToolPermissionKey(storedKey.substring(separator + 1), source)
                val level = ToolPermissionLevel.entries.firstOrNull { it.name == value }
                // Corrupt or obsolete values never expand access.
                put(key, level ?: ToolPermissionLevel.DENY)
            }
            // Preserve explicit App restrictions on built-in tools when the source label changes.
            // Grants and plugin settings never transfer to another platform or account.
            val builtInIds = AppToolPermissionMatrix.builtInCatalog().mapTo(mutableSetOf()) { it.toolId }
            for ((storedKey, value) in values) {
                val separator = storedKey.indexOf('/')
                if (separator <= 0) continue
                val source = when (storedKey.substring(0, separator)) {
                    "QQ_OWNER" -> ToolPermissionSource.PLATFORM_OWNER
                    "QQ_OTHER" -> ToolPermissionSource.PLATFORM_OTHER
                    else -> continue
                }
                val toolId = storedKey.substring(separator + 1)
                if (toolId !in builtInIds) continue
                val level = ToolPermissionLevel.entries.firstOrNull { it.name == value } ?: ToolPermissionLevel.DENY
                if (level == ToolPermissionLevel.DENY || level == ToolPermissionLevel.SESSION_ONLY) {
                    putIfAbsent(ToolPermissionKey(toolId, source), level)
                }
                putIfAbsent(ToolPermissionKey(toolId, source, platformId = "qq"), level)
            }
        }
    }
}

private class SharedPreferencesToolPermissionStorage(context: Context) : ToolPermissionStorage {
    private val preferences = context.applicationContext.getSharedPreferences("elymbot_tool_permissions", Context.MODE_PRIVATE)

    override fun read(): Map<String, String> = preferences.all.mapValues { (_, value) -> value as? String ?: "" }

    override fun write(key: String, value: String): Boolean = preferences.edit().putString(key, value).commit()
}
