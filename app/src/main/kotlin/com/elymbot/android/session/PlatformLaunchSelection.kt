package com.elymbot.android.session

internal fun resolveSelectedLaunchPlatformIds(
    savedPluginIds: String?,
    availablePluginIds: Set<String>,
): Set<String> {
    val requested = savedPluginIds
        ?.split('\u001f')
        ?.filter(String::isNotBlank)
        ?.toSet()
        ?: availablePluginIds
    return requested intersect availablePluginIds
}
