package com.elymbot.android.session

import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Installation-bound browser grants. A ticket never becomes valid again after revocation. */
internal class PlatformWebAuthority(
    private val active: (ToolInstallationIdentity) -> Boolean,
    private val foreground: () -> Boolean,
) {
    private val epochs = mutableMapOf<String, Long>()
    private val authorized = mutableMapOf<ToolInstallationIdentity, Long>()
    private val clearing = mutableSetOf<String>()

    data class Update(val epoch: Long, val previous: ToolInstallationIdentity?)

    @Synchronized
    fun bind(installation: ToolInstallationIdentity): Boolean {
        if (installation.pluginId in clearing || !active(installation)) return false
        authorized[installation] = epochs[installation.pluginId] ?: 0L
        return true
    }

    @Synchronized
    fun reauthorize(installation: ToolInstallationIdentity): Boolean =
        foreground() && bind(installation)

    @Synchronized
    fun ticket(installation: ToolInstallationIdentity): Long? =
        authorized[installation]?.takeIf { valid(installation, it) }

    @Synchronized
    fun valid(installation: ToolInstallationIdentity, epoch: Long): Boolean =
        installation.pluginId !in clearing && authorized[installation] == epoch &&
            (epochs[installation.pluginId] ?: 0L) == epoch && active(installation)

    @Synchronized
    fun revoke(pluginId: String): Long {
        val epoch = (epochs[pluginId] ?: 0L) + 1L
        epochs[pluginId] = epoch
        authorized.keys.removeAll { it.pluginId == pluginId }
        return epoch
    }

    @Synchronized
    fun beginUpdate(pluginId: String, previous: ToolInstallationIdentity?): Update? {
        if (pluginId in clearing) return null
        val restore = previous?.takeIf { it.pluginId == pluginId && ticket(it) != null }
        clearing.add(pluginId)
        return Update(revoke(pluginId), restore)
    }

    @Synchronized
    fun epoch(pluginId: String): Long = epochs[pluginId] ?: 0L

    @Synchronized
    fun bindAtEpoch(installation: ToolInstallationIdentity, epoch: Long): Boolean =
        this.epoch(installation.pluginId) == epoch && bind(installation)

    @Synchronized
    fun beginClear(pluginId: String): Boolean = clearing.add(pluginId)

    @Synchronized
    fun endClear(pluginId: String) { clearing.remove(pluginId) }
}

/** Leave the installation in place unless its own browser data was cleared successfully. */
internal suspend fun clearWebBeforeCommit(
    current: () -> Boolean,
    clear: suspend () -> Boolean,
    commit: suspend () -> Unit,
): Boolean {
    if (!current() || !clear() || !current()) return false
    commit()
    return true
}

/** Cancel existing browser work before the package manager waits for the plugin handle. */
internal suspend fun <T : Any> runPlatformWebUpdate(
    begin: () -> PlatformWebAuthority.Update?,
    cancel: suspend () -> Unit,
    update: suspend () -> T,
    finish: suspend (PlatformWebAuthority.Update) -> Unit,
): T? {
    val grant = begin() ?: return null
    try {
        withContext(NonCancellable) { cancel() }
        return update()
    } finally {
        withContext(NonCancellable) { finish(grant) }
    }
}
