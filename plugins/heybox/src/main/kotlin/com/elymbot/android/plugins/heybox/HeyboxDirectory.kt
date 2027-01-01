package com.elymbot.android.plugins.heybox

import com.elymbot.core.contract.PlatformDirectoryEntry
import com.elymbot.core.contract.PlatformDirectoryKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Transient candidates from verified page links, scoped to this installation and login. */
internal class HeyboxDirectory {
    private val entries = linkedMapOf<String, PlatformDirectoryEntry>()
    private val changes = MutableStateFlow(0L)
    private var account: String? = null
    val version = changes.asStateFlow()

    @Synchronized fun activate(id: String?) {
        if (account == id) return
        account = id
        entries.clear()
        changed()
    }

    @Synchronized fun observe(id: String, posts: List<HeyboxPost>) {
        if (account != id) return
        var updated = false
        fun add(url: String?, name: String?) {
            val profile = HeyboxSite.profile(url) ?: return
            val user = profile.substringAfterLast('/')
            if (user == id) return
            val title = name?.trim()?.takeIf { it.isNotEmpty() && it.length <= 80 && it.none(Char::isISOControl) } ?: user
            val entry = PlatformDirectoryEntry(user, PlatformDirectoryKind.USER, title)
            if (entries[user] != entry) {
                entries.remove(user)
                entries[user] = entry
                updated = true
            }
        }
        posts.forEach { post ->
            add(post.authorUrl, post.authorName)
            post.comments.forEach { add(it.authorUrl, it.authorName) }
        }
        while (entries.size > 512) { entries.remove(entries.keys.first()); updated = true }
        if (updated) changed()
    }

    @Synchronized fun snapshot(id: String?): List<PlatformDirectoryEntry> =
        if (id == null || account != id) emptyList() else entries.values.toList()

    private fun changed() { changes.value = if (changes.value == Long.MAX_VALUE) 1L else changes.value + 1L }
}
