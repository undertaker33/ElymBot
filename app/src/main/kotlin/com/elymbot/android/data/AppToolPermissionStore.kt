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

internal interface ToolPermissionStorage {
    fun read(): Map<String, String>
    fun write(key: String, value: String): Boolean
}

/** Stores only restrictions. Installation state and source authentication are checked by the host. */
internal class AppToolPermissionStore(private val storage: ToolPermissionStorage) {
    constructor(context: Context) : this(SharedPreferencesToolPermissionStorage(context))

    private val mutablePermissions = MutableStateFlow(decode(storage.read()))
    private val writeMutex = Mutex()

    val permissions: StateFlow<Map<ToolPermissionKey, ToolPermissionLevel>> = mutablePermissions.asStateFlow()

    fun effective(key: ToolPermissionKey, access: PluginToolAccess? = null): ToolPermissionLevel =
        AppToolPermissionMatrix.effective(key, permissions.value, access)

    suspend fun set(key: ToolPermissionKey, level: ToolPermissionLevel, access: PluginToolAccess? = null) {
        require(level in AppToolPermissionMatrix.levels(key, access)) { "Unsupported tool permission" }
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

    /** Switching accounts invalidates grants for the previous login, including after restart. */
    suspend fun revokePlatformScope(scope: ToolPermissionAccountScope) {
        writeMutex.withLock {
            withContext(NonCancellable + Dispatchers.IO) {
                val keys = mutablePermissions.value.keys.filter { it.accountScope == scope }
                for (key in keys) {
                    check(storage.write(encodeKey(key), ToolPermissionLevel.DENY.name)) { "Could not revoke tool permission" }
                    mutablePermissions.value = mutablePermissions.value + (key to ToolPermissionLevel.DENY)
                }
            }
        }
    }

    private companion object {
        fun encodeKey(key: ToolPermissionKey): String {
            val scope = key.accountScope ?: return "${key.source.name}/${key.toolId}"
            fun encode(value: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))
            return "v2/${key.source.name}/${encode(key.toolId)}/${encode(scope.pluginId)}/${encode(scope.installationId)}/${encode(scope.accountId)}"
        }

        fun decode(values: Map<String, String>): Map<ToolPermissionKey, ToolPermissionLevel> = buildMap {
            for ((storedKey, value) in values) {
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
                if (value != ToolPermissionLevel.DENY.name) continue
                val separator = storedKey.indexOf('/')
                if (separator <= 0) continue
                val source = when (storedKey.substring(0, separator)) {
                    "QQ_OWNER" -> ToolPermissionSource.PLATFORM_OWNER
                    "QQ_OTHER" -> ToolPermissionSource.PLATFORM_OTHER
                    else -> continue
                }
                val toolId = storedKey.substring(separator + 1)
                if (toolId in builtInIds) putIfAbsent(ToolPermissionKey(toolId, source), ToolPermissionLevel.DENY)
            }
        }
    }
}

private class SharedPreferencesToolPermissionStorage(context: Context) : ToolPermissionStorage {
    private val preferences = context.applicationContext.getSharedPreferences("elymbot_tool_permissions", Context.MODE_PRIVATE)

    override fun read(): Map<String, String> = preferences.all.mapValues { (_, value) -> value as? String ?: "" }

    override fun write(key: String, value: String): Boolean = preferences.edit().putString(key, value).commit()
}
