package com.elymbot.android.plugins.qqofficial

import com.elymbot.core.contract.PlatformDirectoryEntry
import com.elymbot.core.contract.PlatformDirectoryKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Session-local directory built only from identity fields observed in this Bot's live events. */
internal class QqOfficialDirectory {
    private val lock = Any()
    private val entries = LinkedHashMap<DirectoryKey, PlatformDirectoryEntry>()
    private val mutableVersion = MutableStateFlow(0L)
    private var activeAppId: String? = null

    val version: StateFlow<Long> = mutableVersion.asStateFlow()

    fun activate(appId: String, botName: String) = synchronized(lock) {
        if (activeAppId != appId) {
            entries.clear()
            activeAppId = appId
        }
        put(
            PlatformDirectoryEntry(
                id = appId,
                kind = PlatformDirectoryKind.BOT,
                title = safeName(botName) ?: "QQ 官方机器人",
            ),
        )
    }

    fun observePrivateUser(openId: String, name: String?) = synchronized(lock) {
        if (!validOpaqueId(openId) || activeAppId == null) return@synchronized
        put(
            PlatformDirectoryEntry(
                id = openId,
                kind = PlatformDirectoryKind.USER,
                title = observedTitle(
                    PlatformDirectoryKind.USER,
                    openId,
                    null,
                    name,
                    "私聊用户 · ${openId.takeLast(ID_SUFFIX_LENGTH)}",
                ),
            ),
        )
    }

    fun observeGroup(groupOpenId: String, name: String? = null) = synchronized(lock) {
        if (!validOpaqueId(groupOpenId) || activeAppId == null) return@synchronized
        put(
            PlatformDirectoryEntry(
                id = groupOpenId,
                kind = PlatformDirectoryKind.GROUP,
                title = observedTitle(
                    PlatformDirectoryKind.GROUP,
                    groupOpenId,
                    null,
                    name,
                    "群聊 · ${groupOpenId.takeLast(ID_SUFFIX_LENGTH)}",
                ),
            ),
        )
    }

    fun observeGroupMember(groupOpenId: String, memberOpenId: String, name: String?) = synchronized(lock) {
        if (!validOpaqueId(groupOpenId) || !validOpaqueId(memberOpenId) || activeAppId == null) return@synchronized
        if (entries.keys.none { it.kind == PlatformDirectoryKind.GROUP && it.id == groupOpenId }) {
            put(
                PlatformDirectoryEntry(
                    id = groupOpenId,
                    kind = PlatformDirectoryKind.GROUP,
                    title = "群聊 · ${groupOpenId.takeLast(ID_SUFFIX_LENGTH)}",
                ),
            )
        }
        put(
            PlatformDirectoryEntry(
                id = memberOpenId,
                kind = PlatformDirectoryKind.USER,
                parentId = groupOpenId,
                title = observedTitle(
                    PlatformDirectoryKind.USER,
                    memberOpenId,
                    groupOpenId,
                    name,
                    "群成员 · ${memberOpenId.takeLast(ID_SUFFIX_LENGTH)}",
                ),
            ),
        )
    }

    fun snapshot(): List<PlatformDirectoryEntry> = synchronized(lock) {
        entries.values.sortedWith(
            compareBy<PlatformDirectoryEntry> { it.kind.ordinal }
                .thenBy { it.parentId.orEmpty() }
                .thenBy { it.title.lowercase() }
                .thenBy { it.id },
        )
    }

    fun clear() = synchronized(lock) {
        val changed = activeAppId != null || entries.isNotEmpty()
        activeAppId = null
        entries.clear()
        if (changed) bumpVersion()
    }

    private fun put(entry: PlatformDirectoryEntry) {
        val key = DirectoryKey(entry.kind, entry.id, entry.parentId)
        if (entries[key] == entry || (entries.size >= MAX_DIRECTORY_ENTRIES && key !in entries)) return
        entries[key] = entry
        bumpVersion()
    }

    private fun observedTitle(
        kind: PlatformDirectoryKind,
        id: String,
        parentId: String?,
        name: String?,
        fallback: String,
    ): String {
        val key = DirectoryKey(kind, id, parentId)
        return safeName(name) ?: entries[key]?.title ?: fallback
    }

    private fun bumpVersion() {
        mutableVersion.value = if (mutableVersion.value == Long.MAX_VALUE) 1 else mutableVersion.value + 1
    }

    private data class DirectoryKey(
        val kind: PlatformDirectoryKind,
        val id: String,
        val parentId: String?,
    )

    private companion object {
        const val MAX_DIRECTORY_ENTRIES = 1_024
        const val ID_SUFFIX_LENGTH = 6
    }
}

private fun safeName(value: String?): String? = value?.trim()?.takeIf {
    it.isNotEmpty() && it.length <= 128 && it.none(Char::isISOControl)
}
