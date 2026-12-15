package com.elymbot.android.session

import androidx.room.withTransaction
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.PlatformInboundInboxEntity

/** A null instance means the installation is confirmed absent. */
internal data class InstalledContextMediaIdentity(val instanceId: String?)

/** Only detach context media whose authenticated route has been replaced or removed. */
internal suspend fun cleanInvalidContextMedia(
    repository: ElymBotDataRepository,
    pluginId: String,
    currentScope: () -> Pair<String, String?>?,
    hasActiveExecution: () -> Boolean,
    installedIdentity: () -> InstalledContextMediaIdentity? = { null },
    deniedByCurrentPolicy: (PlatformInboundInboxEntity) -> Boolean = { false },
) {
    val routes = repository.database.platformRouteDao()
    val paths = repository.database.withTransaction {
        // Group context is shared across member sessions. A continuation may also
        // read it after the originating turn has left the live execution map.
        if (hasActiveExecution() || routes.hasWorkProtectingContextMedia()) {
            return@withTransaction emptyList()
        }
        val scope = currentScope()
        val installed = installedIdentity()
        val invalid = routes.invalidContextMediaInboxes(
            pluginId, scope?.first, scope?.second, installed != null, installed?.instanceId,
        ).toSet()
        val policyCandidates = if (scope != null) {
            routes.contextMediaInboxes(pluginId, scope.first).associateBy { it.id }
        } else emptyMap()
        if (scope != currentScope() || installed != installedIdentity()) return@withTransaction emptyList()
        buildList {
            val candidates = invalid + policyCandidates.values.filter(deniedByCurrentPolicy).map { it.id }
            for (inboxId in candidates) {
                if (inboxId !in invalid && policyCandidates[inboxId]?.let(deniedByCurrentPolicy) != true) continue
                addAll(routes.inboundSegments(inboxId).mapNotNull { it.privatePath })
                routes.clearInboundMediaPaths(inboxId)
            }
        }
    }
    // The repository checks all remaining Room, history, cover and lease references.
    repository.cleanupUnreferencedAssets(paths)
}
