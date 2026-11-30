package com.elymbot.android.runtime.pluginpackage

import com.elymbot.android.ui.InstalledPluginSummary
import com.elymbot.android.ui.PluginReleaseOption
import com.elymbot.android.ui.PluginReleaseReference

internal fun findAvailablePluginUpdates(
    installed: List<InstalledPluginSummary>,
    releases: List<PluginReleaseOption>,
    trustConfigurationReady: Boolean,
): List<InstalledPluginSummary> = installed.map { plugin ->
    plugin.copy(
        availableUpdate = if (trustConfigurationReady) {
            findAvailableUpdate(plugin, releases)
        } else {
            null
        },
    )
}

private fun findAvailableUpdate(
    installed: InstalledPluginSummary,
    releases: List<PluginReleaseOption>,
): PluginReleaseReference? {
    var newest: PluginReleaseOption? = null
    for (release in releases) {
        val reference = release.reference
        if (!release.compatible || reference.pluginId != installed.pluginId ||
            reference.publisherId != installed.publisherId ||
            !isPluginVersionNewer(installed.version, reference.version)
        ) {
            continue
        }
        val previous = newest
        if (previous == null || comparePluginVersionPrecedence(
                previous.reference.version,
                reference.version,
            )?.let { it < 0 } == true
        ) {
            newest = release
        }
    }
    return newest?.reference
}
