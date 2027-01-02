package com.elymbot.android.data

import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.PluginToolAccess

/** Host-classified turn origins. A missing or unverified origin has no permission entry. */
enum class ToolPermissionSource {
    APP_MAIN,
    APP_PERSONA,
    PLATFORM_OWNER,
    PLATFORM_OTHER,
    SCHEDULED,
}

enum class ToolPermissionLevel {
    ALLOW,
    ASK,
    SESSION_ONLY,
    DENY,
}

/** Tool IDs are stable registration IDs, never display names or installation instance IDs. */
data class ToolPermissionKey(
    val toolId: String,
    val source: ToolPermissionSource,
    val accountScope: ToolPermissionAccountScope? = null,
    val platformId: String? = null,
)

/** Host-issued identity of the platform authority displayed when a permission is edited. */
data class ToolPermissionSourceSnapshot(
    val platformId: String,
    val installationId: String,
    val accountId: String,
    val ownerActorId: String?,
    val revision: Long,
)

internal fun isCurrentPlatformPermissionRequest(
    key: ToolPermissionKey, requested: ToolPermissionSourceSnapshot, current: ToolPermissionSourceSnapshot?,
): Boolean = key.source in setOf(ToolPermissionSource.PLATFORM_OWNER, ToolPermissionSource.PLATFORM_OTHER) &&
    key.platformId == requested.platformId && requested == current &&
    (key.source != ToolPermissionSource.PLATFORM_OWNER || requested.ownerActorId != null)

data class ToolPermissionCatalogItem(
    val toolId: String,
    val name: String,
    val scopes: Set<ToolScope>,
    val availability: com.elymbot.core.contract.PluginToolAvailability? = null,
    val access: PluginToolAccess? = null,
    val accountScope: ToolPermissionAccountScope? = null,
    val accountEnabled: Boolean = true,
)

/** User settings can only narrow this host-owned baseline. Runtime lifecycle checks still apply. */
object AppToolPermissionMatrix {
    private val commonTools = setOf("core.tool_result_read", "core.history-read", "elymbot.current-time")
    private const val ASK_USER = "core.ask_user_question"
    private const val SCHEDULED_TASKS = "elymbot.scheduled-tasks"
    private val materialReadTools = setOf("core.material_list", "core.material_search", "core.material_read", "core.material_create")
    private val materialWriteTools = setOf("core.material_modify", "core.material_move", "core.material_delete")
    private val materialOwners = setOf(ToolPermissionSource.APP_MAIN, ToolPermissionSource.APP_PERSONA, ToolPermissionSource.PLATFORM_OWNER)

    /** Host tool registrations whose permissions are configurable. Control tools are excluded. */
    fun builtInCatalog(): List<ToolPermissionCatalogItem> {
        val both = ToolScope.entries.toSet()
        return listOf(
            ToolPermissionCatalogItem("core.tool_result_read", "ToolResultRead", both),
            ToolPermissionCatalogItem("core.history-read", "HistoryRead", both),
            ToolPermissionCatalogItem("core.material_list", "MaterialList", both),
            ToolPermissionCatalogItem("core.material_search", "MaterialSearch", both),
            ToolPermissionCatalogItem("core.material_read", "MaterialRead", both),
            ToolPermissionCatalogItem("core.material_create", "MaterialCreate", both),
            ToolPermissionCatalogItem("core.material_modify", "MaterialModify", both),
            ToolPermissionCatalogItem("core.material_move", "MaterialMove", both),
            ToolPermissionCatalogItem("core.material_delete", "MaterialDelete", both),
            ToolPermissionCatalogItem("core.ask_user_question", "AskUserQuestion", both),
            ToolPermissionCatalogItem("elymbot.current-time", "CurrentTime", both),
            ToolPermissionCatalogItem("official_plugin_catalog", "official_plugin_catalog", setOf(ToolScope.MAIN_SESSION)),
        )
    }

    fun scope(source: ToolPermissionSource): ToolScope = when (source) {
        ToolPermissionSource.APP_PERSONA, ToolPermissionSource.PLATFORM_OTHER -> ToolScope.PERSONA_SESSION
        ToolPermissionSource.APP_MAIN, ToolPermissionSource.PLATFORM_OWNER,
        ToolPermissionSource.SCHEDULED -> ToolScope.MAIN_SESSION
    }

    fun levels(key: ToolPermissionKey, access: PluginToolAccess? = null): List<ToolPermissionLevel> = when {
        key.toolId in materialReadTools -> if (key.source in materialOwners)
            listOf(ToolPermissionLevel.ALLOW, ToolPermissionLevel.DENY) else emptyList()
        key.toolId in materialWriteTools -> if (key.source in materialOwners)
            listOf(ToolPermissionLevel.ASK, ToolPermissionLevel.ALLOW, ToolPermissionLevel.DENY) else emptyList()
        key.toolId in commonTools || key.toolId == ASK_USER && key.source != ToolPermissionSource.SCHEDULED ->
            listOf(ToolPermissionLevel.ALLOW, ToolPermissionLevel.DENY)
        key.toolId == SCHEDULED_TASKS && key.source in setOf(
            ToolPermissionSource.APP_MAIN, ToolPermissionSource.PLATFORM_OWNER,
        ) -> listOf(ToolPermissionLevel.ALLOW, ToolPermissionLevel.DENY)
        key.toolId == "official_plugin_catalog" && scope(key.source) == ToolScope.MAIN_SESSION ->
            listOf(ToolPermissionLevel.ALLOW, ToolPermissionLevel.DENY)
        access == PluginToolAccess.PUBLIC_READ -> listOf(ToolPermissionLevel.ALLOW, ToolPermissionLevel.DENY)
        access == PluginToolAccess.ACCOUNT_READ || access == PluginToolAccess.PLATFORM_ACTION ->
            if ((key.source in setOf(ToolPermissionSource.APP_MAIN, ToolPermissionSource.PLATFORM_OWNER) ||
                    access == PluginToolAccess.PLATFORM_ACTION && key.source == ToolPermissionSource.PLATFORM_OTHER) &&
                key.accountScope != null
            ) listOf(ToolPermissionLevel.DENY, ToolPermissionLevel.ALLOW) else emptyList()
        access == PluginToolAccess.TASK_MANAGEMENT && key.source in setOf(
            ToolPermissionSource.APP_MAIN, ToolPermissionSource.PLATFORM_OWNER,
        ) -> listOf(ToolPermissionLevel.ALLOW, ToolPermissionLevel.DENY)
        else -> emptyList()
    }

    fun effective(
        key: ToolPermissionKey,
        settings: Map<ToolPermissionKey, ToolPermissionLevel>,
        access: PluginToolAccess? = null,
    ): ToolPermissionLevel {
        val allowed = levels(key, access)
        val legacy = if (key.platformId != null) settings[key.copy(platformId = null)] else null
        val selected = settings[key] ?: legacy?.takeIf {
            it == ToolPermissionLevel.DENY || it == ToolPermissionLevel.SESSION_ONLY || key.platformId == "qq"
        }
            ?: allowed.firstOrNull() ?: return ToolPermissionLevel.DENY
        return selected.takeIf { it in allowed } ?: ToolPermissionLevel.DENY
    }
}
