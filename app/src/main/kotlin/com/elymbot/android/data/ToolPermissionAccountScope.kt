package com.elymbot.android.data

/** Grants are scoped to an installed package and its authenticated account. */
data class ToolPermissionAccountScope(val pluginId: String, val installationId: String, val accountId: String) {
    init { require(pluginId.isNotBlank() && installationId.isNotBlank() && accountId.isNotBlank()) }
}
