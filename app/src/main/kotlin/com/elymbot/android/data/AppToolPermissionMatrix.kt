package com.elymbot.android.data

import com.elymbot.core.contract.ToolScope

/** Host-classified turn origins. A missing or unverified origin has no permission entry. */
enum class ToolPermissionSource {
    APP_MAIN,
    APP_PERSONA,
    QQ_OWNER,
    QQ_OTHER,
    SCHEDULED,
}

enum class ToolPermissionLevel {
    ALLOW,
    SESSION_ONLY,
    DENY,
}

/** Tool IDs are stable registration IDs, never display names or installation instance IDs. */
data class ToolPermissionKey(val toolId: String, val source: ToolPermissionSource)

data class ToolPermissionCatalogItem(
    val toolId: String,
    val name: String,
    val scopes: Set<ToolScope>,
    val availability: com.elymbot.core.contract.PluginToolAvailability? = null,
)

/** User settings can only narrow this host-owned baseline. Runtime lifecycle checks still apply. */
object AppToolPermissionMatrix {
    private val fileTools = setOf("core.read_file", "core.glob", "core.grep")
    private val commonTools = setOf("core.tool_result_read", "core.history-read", "elymbot.current-time")
    private const val ASK_USER = "core.ask_user_question"
    private const val SCHEDULED_TASKS = "elymbot.scheduled-tasks"

    /** Host tool registrations whose permissions are configurable. Control tools are excluded. */
    fun builtInCatalog(): List<ToolPermissionCatalogItem> {
        val both = ToolScope.entries.toSet()
        return listOf(
            ToolPermissionCatalogItem("core.read_file", "ReadFile", both),
            ToolPermissionCatalogItem("core.glob", "Glob", both),
            ToolPermissionCatalogItem("core.grep", "Grep", both),
            ToolPermissionCatalogItem("core.tool_result_read", "ToolResultRead", both),
            ToolPermissionCatalogItem("core.history-read", "HistoryRead", both),
            ToolPermissionCatalogItem("core.ask_user_question", "AskUserQuestion", both),
            ToolPermissionCatalogItem("elymbot.current-time", "CurrentTime", both),
            ToolPermissionCatalogItem("official_plugin_catalog", "official_plugin_catalog", setOf(ToolScope.MAIN_SESSION)),
        )
    }

    fun scope(source: ToolPermissionSource): ToolScope = when (source) {
        ToolPermissionSource.APP_PERSONA, ToolPermissionSource.QQ_OTHER -> ToolScope.PERSONA_SESSION
        ToolPermissionSource.APP_MAIN, ToolPermissionSource.QQ_OWNER,
        ToolPermissionSource.SCHEDULED -> ToolScope.MAIN_SESSION
    }

    fun levels(key: ToolPermissionKey): List<ToolPermissionLevel> = when {
        key.toolId in fileTools -> when (key.source) {
            ToolPermissionSource.APP_MAIN, ToolPermissionSource.QQ_OWNER ->
                listOf(ToolPermissionLevel.ALLOW, ToolPermissionLevel.SESSION_ONLY, ToolPermissionLevel.DENY)
            else -> listOf(ToolPermissionLevel.SESSION_ONLY, ToolPermissionLevel.DENY)
        }
        key.toolId in commonTools || key.toolId == ASK_USER && key.source != ToolPermissionSource.SCHEDULED ->
            listOf(ToolPermissionLevel.ALLOW, ToolPermissionLevel.DENY)
        key.toolId == SCHEDULED_TASKS && key.source in setOf(
            ToolPermissionSource.APP_MAIN, ToolPermissionSource.QQ_OWNER,
        ) -> listOf(ToolPermissionLevel.ALLOW, ToolPermissionLevel.DENY)
        key.toolId == "official_plugin_catalog" && scope(key.source) == ToolScope.MAIN_SESSION ->
            listOf(ToolPermissionLevel.ALLOW, ToolPermissionLevel.DENY)
        else -> emptyList()
    }

    fun isFileTool(toolId: String): Boolean = toolId in fileTools

    fun effective(key: ToolPermissionKey, settings: Map<ToolPermissionKey, ToolPermissionLevel>): ToolPermissionLevel {
        val allowed = levels(key)
        val selected = settings[key] ?: allowed.firstOrNull() ?: return ToolPermissionLevel.DENY
        return selected.takeIf { it in allowed } ?: ToolPermissionLevel.DENY
    }
}
