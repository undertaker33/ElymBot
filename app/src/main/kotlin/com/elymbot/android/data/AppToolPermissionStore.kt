package com.elymbot.android.data

import android.content.Context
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

    fun effective(key: ToolPermissionKey): ToolPermissionLevel =
        AppToolPermissionMatrix.effective(key, permissions.value)

    suspend fun set(key: ToolPermissionKey, level: ToolPermissionLevel) {
        require(level in AppToolPermissionMatrix.levels(key)) { "Unsupported tool permission" }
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

    private companion object {
        fun encodeKey(key: ToolPermissionKey): String = "${key.source.name}/${key.toolId}"

        fun decode(values: Map<String, String>): Map<ToolPermissionKey, ToolPermissionLevel> = buildMap {
            for ((storedKey, value) in values) {
                val separator = storedKey.indexOf('/')
                if (separator <= 0 || separator == storedKey.lastIndex) continue
                val source = ToolPermissionSource.entries.firstOrNull { it.name == storedKey.substring(0, separator) }
                    ?: continue
                val key = ToolPermissionKey(storedKey.substring(separator + 1), source)
                val level = ToolPermissionLevel.entries.firstOrNull { it.name == value }
                // Corrupt or obsolete values never expand access.
                put(key, level?.takeIf { it in AppToolPermissionMatrix.levels(key) } ?: ToolPermissionLevel.DENY)
            }
        }
    }
}

private class SharedPreferencesToolPermissionStorage(context: Context) : ToolPermissionStorage {
    private val preferences = context.applicationContext.getSharedPreferences("elymbot_tool_permissions", Context.MODE_PRIVATE)

    override fun read(): Map<String, String> = preferences.all.mapValues { (_, value) -> value as? String ?: "" }

    override fun write(key: String, value: String): Boolean = preferences.edit().putString(key, value).commit()
}
