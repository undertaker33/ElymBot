package com.elymbot.android.heyboxqa

import android.content.Context
import android.content.SharedPreferences
import com.elymbot.android.data.AppToolPermissionStore
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.ui.ElymBotUiService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Restores only keys owned by this empty, opt-in QA run. The host has no remove-key API. */
internal class HeyboxQaPermissionRollback private constructor(
    private val preferences: SharedPreferences,
    private val mutex: Mutex,
    private val permissions: MutableStateFlow<Map<ToolPermissionKey, ToolPermissionLevel>>,
    private val encode: (ToolPermissionKey) -> String,
) {
    private val owned = linkedMapOf<ToolPermissionKey, ToolPermissionLevel?>()

    /** Call before each host write, including writes that might fail after persisting. */
    fun own(key: ToolPermissionKey, level: ToolPermissionLevel? = null) {
        check(key !in owned) { "Duplicate QA permission" }
        owned[key] = level
    }

    suspend fun restore() = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            if (owned.isEmpty()) return@withLock
            val current = permissions.value
            val removable = owned.filter { (key, expected) ->
                val stored = preferences.getString(encode(key), null)
                expected == null || ((stored == null || stored == expected.name) &&
                    (current[key] == null || current[key] == expected))
            }.keys
            val edit = preferences.edit()
            removable.forEach { edit.remove(encode(it)) }
            if (!edit.commit()) {
                permissions.value = current + removable.associateWith { ToolPermissionLevel.DENY }
                error("QA permission persistence cleanup failed")
            }
            permissions.value = current - removable
            check(removable.size == owned.size) { "QA permission changed during cleanup" }
            owned.clear()
        }
    }

    companion object {
        fun create(context: Context, ui: ElymBotUiService): HeyboxQaPermissionRollback {
            val store = field(ui, "toolPermissionStore") as? AppToolPermissionStore
                ?: error("The host permission store is unavailable")
            val preferences = context.getSharedPreferences("elymbot_tool_permissions", Context.MODE_PRIVATE)
            check(store.permissions.value.isEmpty() && store.platformTools.value.isEmpty() && preferences.all.isEmpty()) {
                "Permission rollback requires an empty isolated QA store"
            }
            val mutex = field(store, "writeMutex") as? Mutex ?: error("The host permission lock is unavailable")
            @Suppress("UNCHECKED_CAST")
            val permissions = field(store, "mutablePermissions") as? MutableStateFlow<Map<ToolPermissionKey, ToolPermissionLevel>>
                ?: error("The host permission flow is unavailable")
            val companion = AppToolPermissionStore::class.java.getDeclaredField("Companion").apply { isAccessible = true }.get(null)
                ?: error("The host permission encoder is unavailable")
            val method = companion.javaClass.getDeclaredMethod("encodeKey", ToolPermissionKey::class.java)
                .apply { isAccessible = true }
            return HeyboxQaPermissionRollback(preferences, mutex, permissions) { key ->
                method.invoke(companion, key) as? String ?: error("The host permission key could not be encoded")
            }
        }

        private fun field(instance: Any, name: String): Any? =
            instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance)
    }
}
