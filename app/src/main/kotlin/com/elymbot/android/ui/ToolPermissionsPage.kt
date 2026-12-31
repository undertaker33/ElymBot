package com.elymbot.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.foundation.Canvas
import androidx.compose.material3.IconButton
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.android.data.AppToolPermissionMatrix as Matrix
import com.elymbot.android.data.ToolPermissionCatalogItem
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.android.data.ToolPermissionSourceSnapshot
import com.elymbot.android.data.isCurrentAccountPermissionRequest
import com.elymbot.android.data.requiresAccountPermission
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolAvailability
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch

private fun ToolPermissionCatalogItem.options(key: ToolPermissionKey) =
    if (Matrix.scope(key.source) in scopes) Matrix.levels(key, access, requiresAccount) else emptyList()

internal enum class PermissionTarget(val label: Int, val source: ToolPermissionSource, val platform: String? = null) {
    Main(R.string.tp_main, ToolPermissionSource.APP_MAIN),
    Persona(R.string.tp_persona, ToolPermissionSource.APP_PERSONA),
    Qq(R.string.pa_qq, ToolPermissionSource.PLATFORM_OWNER, QqPluginId),
    Bot(R.string.pa_settings, ToolPermissionSource.PLATFORM_OWNER, BotPluginId),
    QrBot(R.string.pa_settings, ToolPermissionSource.PLATFORM_OWNER, QrBotPluginId),
    Wechat(R.string.tp_wechat, ToolPermissionSource.PLATFORM_OWNER, WechatPluginId),
    Scheduled(R.string.tp_scheduled, ToolPermissionSource.SCHEDULED),
}

private val ToolPermissionCatalogItem.selectionId
    get() = arrayListOf(toolId, accountScope?.pluginId, accountScope?.installationId, accountScope?.accountId, access?.name, requiresAccount.toString())

private val PermissionTarget.icon get() = when (this) {
    PermissionTarget.Main, PermissionTarget.Wechat -> R.drawable.elym_chat
    PermissionTarget.Persona -> R.drawable.elym_person
    PermissionTarget.Bot, PermissionTarget.QrBot, PermissionTarget.Qq -> R.drawable.elym_platform
    PermissionTarget.Scheduled -> R.drawable.elym_clock
}

private val ToolPermissionCatalogItem.icon get() = when (toolId) {
    "core.tool_result_read",
    "core.material_list", "core.material_read", "core.material_create",
    "core.material_modify", "core.material_move", "core.material_delete" -> R.drawable.elym_box
    "core.material_search", "web_search", "web_fetch", "web_extract" -> R.drawable.elym_search
    "core.history-read", "core.ask_user_question" -> R.drawable.elym_chat
    "elymbot.current-time", "elymbot.scheduled-tasks" -> R.drawable.elym_clock
    else -> if (accountScope != null) R.drawable.elym_platform else R.drawable.elym_plugin
}

@Composable
private fun ToolPermissionCatalogItem.displayName(): String {
    val label = when (toolId) {
        "core.history-read" -> R.string.tp_history
        "core.tool_result_read" -> R.string.tp_result
        "core.material_list" -> R.string.ms_tool_list
        "core.material_search" -> R.string.ms_tool_search
        "core.material_read" -> R.string.ms_tool_read
        "core.material_create" -> R.string.ms_tool_create
        "core.material_modify" -> R.string.ms_tool_modify
        "core.material_move" -> R.string.ms_tool_move
        "core.material_delete" -> R.string.ms_tool_delete
        "core.ask_user_question" -> R.string.tp_ask
        "elymbot.current-time" -> R.string.tp_time
        "official_plugin_catalog" -> R.string.tp_catalog
        "elymbot.scheduled-tasks" -> R.string.tp_manage
        "web_fetch" -> R.string.tp_fetch
        "web_search" -> R.string.elym_plugin_web_search
        "web_extract" -> R.string.tp_extract
        else -> qqToolLabels[toolId]
    }
    return label?.let { stringResource(it) }
        ?: accountScope?.let { stringResource(R.string.tp_account_tool, name, it.accountId) } ?: name
}

private val ToolPermissionCatalogItem.groupTitle get() = when {
    toolId in webTools -> R.string.elym_plugin_web_search
    toolId == "elymbot.scheduled-tasks" -> R.string.elym_scheduled_tasks
    accountScope?.pluginId == QqPluginId -> R.string.tp_qq_tools
    availability == null -> R.string.tp_builtin
    else -> R.string.tp_plugins
}

private val PluginToolAvailability.labelRes get() = when (this) {
    PluginToolAvailability.AVAILABLE -> R.string.tp_available
    PluginToolAvailability.DISABLED -> R.string.tp_disabled
    PluginToolAvailability.UNINSTALLED -> R.string.tp_uninstalled
    PluginToolAvailability.DENIED -> R.string.tp_denied
    PluginToolAvailability.INSTALLATION_UNAVAILABLE -> R.string.tp_unavailable
    PluginToolAvailability.PRECONDITION_MISSING -> R.string.tp_missing
}

private val webTools = setOf("web_search", "web_extract", "web_fetch")

private val ToolPermissionCatalogItem.statusRes: Int?
    get() = if (availability == PluginToolAvailability.PRECONDITION_MISSING &&
        toolId in setOf("web_search", "web_extract")
    ) R.string.pc_missing_key else availability?.labelRes

private val ToolPermissionSource.labelRes get() = when (this) {
    ToolPermissionSource.APP_MAIN -> R.string.tp_main
    ToolPermissionSource.APP_PERSONA -> R.string.tp_persona
    ToolPermissionSource.PLATFORM_OWNER -> R.string.tp_owner
    ToolPermissionSource.PLATFORM_OTHER -> R.string.tp_other
    ToolPermissionSource.SCHEDULED -> R.string.tp_scheduled
}

/** One writer per permission. Keep the latest choice visible until the stored value reaches Compose. */
@Composable
private fun <K : Any, V : Any> rememberPermissionChanges(
    saved: Map<K, V>?,
    saving: MutableState<Boolean>,
    save: suspend (K, V) -> Unit,
): PermissionChanges<K, V> {
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(saved)
    val write by rememberUpdatedState(save)
    val pending = remember { mutableStateMapOf<K, V>() }
    val failed = remember { mutableStateMapOf<K, Boolean>() }
    return PermissionChanges(pending, failed.keys) { key, level ->
        failed.remove(key)
        if (pending.put(key, level) == null) {
            saving.value = true
            scope.launch {
                try {
                    while (true) {
                        val target = pending[key] ?: break
                        try {
                            write(key, target)
                            if (pending[key] == target) {
                                val confirmed = withTimeoutOrNull(3000L) {
                                    snapshotFlow { pending[key] != target || latest?.get(key) == target }.first { it }
                                }
                                if (confirmed == null && pending[key] == target) failed[key] = true
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            if (pending[key] == target) failed[key] = true
                        }
                        if (pending[key] == target) break
                    }
                } finally {
                    pending.remove(key)
                    saving.value = pending.isNotEmpty()
                }
            }
        }
    }
}

private class PermissionChanges<K, V>(
    val pending: Map<K, V>,
    val failed: Set<K>,
    val change: (K, V) -> Unit,
)

internal fun ToolPermissionCatalogItem.permissionKey(
    origin: ToolPermissionSource,
    platform: String? = null,
): ToolPermissionKey = ToolPermissionKey(
    toolId, origin, accountScope.takeIf { requiresAccountPermission(access, requiresAccount) }, platform,
)

internal fun ToolPermissionKey.currentAccountSnapshot(
    sources: Map<String, ToolPermissionSourceSnapshot>,
): ToolPermissionSourceSnapshot? {
    val snapshot = sources[accountScope?.pluginId ?: return null] ?: return null
    return snapshot.takeIf { isCurrentAccountPermissionRequest(this, it, snapshot) }
}

private data class PermissionEdit(
    val key: ToolPermissionKey,
    val source: ToolPermissionSourceSnapshot?,
    val accountRead: Boolean = false,
)

@Composable
internal fun ToolPermissionsPage(
    catalogFlow: Flow<List<ToolPermissionCatalogItem>>,
    settingsFlow: Flow<Map<ToolPermissionKey, ToolPermissionLevel>>,
    save: suspend (ToolPermissionKey, ToolPermissionLevel) -> Unit,
    back: () -> Unit,
    installed: Set<String>? = emptySet(),
    initial: PermissionTarget? = null,
    account: PlatformAccountUiState? = null,
    model: ElymBotViewModel? = null,
    sessionId: String? = null,
    current: Boolean = true,
    qqActive: Boolean = false,
    qqOnline: Boolean = qqActive,
    wechatActive: Boolean = false,
    wechatOnline: Boolean = false,
    botOnline: Boolean = false,
    qrBotOnline: Boolean = false,
) {
    val catalog by catalogFlow.collectAsStateWithLifecycle(null)
    val settings by settingsFlow.collectAsStateWithLifecycle(null)
    val saved = settings
    val items = catalog
    var target by rememberSaveable { mutableStateOf(initial) }
    var other by rememberSaveable { mutableStateOf(false) }
    var switches by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<ArrayList<String?>?>(null) }
    var selectedSource by remember { mutableStateOf<ToolPermissionSourceSnapshot?>(null) }
    val savingState = remember { mutableStateOf(false) }
    val saving by savingState
    val sourceFlow = remember(model) { model?.service?.toolPermissionSourceSnapshots ?: kotlinx.coroutines.flow.flowOf(emptyMap()) }
    val sources by sourceFlow.collectAsStateWithLifecycle(emptyMap())
    val accountReads = remember(items) {
        items.orEmpty().filter { it.access == PluginToolAccess.PUBLIC_READ && it.requiresAccount }
            .mapTo(mutableSetOf()) { it.toolId to it.accountScope }
    }
    fun edit(key: ToolPermissionKey): PermissionEdit {
        val accountRead = key.platformId == null && (key.toolId to key.accountScope) in accountReads
        val snapshot = if (accountRead) key.currentAccountSnapshot(sources) else key.platformId?.let(sources::get)
        return PermissionEdit(key, snapshot, accountRead)
    }
    fun PermissionEdit.ready() = !accountRead || (model != null && source != null)
    val editSaved = saved?.mapKeys { (key, _) -> edit(key) }
    val changes = rememberPermissionChanges(editSaved, savingState) { request: PermissionEdit, level: ToolPermissionLevel ->
        if (request.accountRead) {
            check(request == edit(request.key))
            requireNotNull(model).service.setPlatformToolPermission(request.key, level, requireNotNull(request.source))
        } else if (request.key.platformId != null && model != null) {
            model.service.setPlatformToolPermission(request.key, level, requireNotNull(request.source))
        } else save(request.key, level)
    }
    val targets = PermissionTarget.entries.filter {
        when (it) {
            PermissionTarget.Scheduled -> installed?.contains("scheduled-tasks") == true
            else -> it.platform == null || installed?.contains(it.platform) == true
        }
    }
    val page = target?.takeIf { it in targets }
    val qq = page == PermissionTarget.Qq
    val bound = account?.accountId != null && !account.ownerActorId.isNullOrBlank()
    val bot = page == PermissionTarget.Bot
    val qrBot = page == PermissionTarget.QrBot
    val source = if ((qq || bot || qrBot) && other) ToolPermissionSource.PLATFORM_OTHER else page?.source
    val platformSource = page?.platform?.let(sources::get)
    val sourceReady = model == null || page?.platform == null || platformSource != null &&
        (source != ToolPermissionSource.PLATFORM_OWNER || platformSource.ownerActorId != null)
    val accessible = when (page) {
        PermissionTarget.Qq -> qqActive && qqOnline && sourceReady && (other || bound)
        PermissionTarget.Bot -> botOnline && sourceReady
        PermissionTarget.QrBot -> qrBotOnline && sourceReady
        PermissionTarget.Wechat -> wechatActive && wechatOnline && sourceReady
        else -> true
    }
    val accountTools = account?.let { items?.accountTools(it) }.orEmpty()
    fun toolsFor(target: PermissionTarget, origin: ToolPermissionSource) = items.orEmpty().filter { item ->
        if (item.accountScope?.pluginId == QqPluginId && !qqActive) return@filter false
        if ((target == PermissionTarget.Wechat || target == PermissionTarget.Bot || target == PermissionTarget.QrBot) && item.toolId in qqToolLabels) return@filter false
        if (item.toolId in webTools) {
            if ("web-search" !in installed.orEmpty() || item.availability == PluginToolAvailability.UNINSTALLED) {
                return@filter false
            }
            if (!item.available && item.access == null) return@filter Matrix.scope(origin) in item.scopes
        }
        (item.accountScope == null || target.platform == null || item.accountScope.pluginId == target.platform) &&
            (item.accountScope?.pluginId != QqPluginId || item in accountTools) &&
            item.options(item.permissionKey(origin, target.platform)).isNotEmpty()
    }
    val visible = if (page == null || source == null || !accessible) emptyList() else toolsFor(page, source)
    val tool = visible.firstOrNull { it.selectionId == selected }
    LaunchedEffect(installed, page, target) {
        if (installed != null && page == null) {
            target = null
            switches = false
            selected = null
        }
    }
    LaunchedEffect(tool, items, installed, accessible, selected) {
        if (items != null && installed != null && tool == null) selected = null
    }
    LaunchedEffect(platformSource, selectedSource) {
        if (model != null && page?.platform != null && selectedSource != platformSource) selected = null
    }
    if (qq && switches && model != null && sessionId != null && account?.accountId != null && qqActive) {
        key(sessionId, account.installation, account.accountId) {
            QqToolsPage(model, sessionId, account, current) { switches = false }
        }
        return
    }
    val goBack: () -> Unit = {
        if (!saving && current) {
            when {
                selected != null -> selected = null
                page != null && page != initial -> target = null
                else -> back()
            }
        }
    }
    BackHandler(enabled = current && (page != null || saving), onBack = goBack)
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PermissionBackButton(enabled = !saving, onClick = goBack)
            Text(
                when {
                    bot -> platformDisplayName(BotPluginId)
                    qrBot -> platformDisplayName(QrBotPluginId)
                    else -> stringResource(page?.label ?: R.string.tp_title)
                },
                color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold,
            )
        }
        if (tool != null && saved != null) {
            val permission = tool.permissionKey(requireNotNull(source), page?.platform)
            val request = PermissionEdit(permission, selectedSource)
            FileScopeSheet(tool, permission, changes.pending[request] ?: Matrix.effective(permission, saved, tool.access, tool.requiresAccount),
                dismiss = { selected = null },
                change = {
                    if (current) changes.change(request, it)
                    selected = null
                })
        }
        key(page) {
            Column(
                Modifier.fillMaxWidth().then(LocalPageBodyMotion.current)
                    .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) body@{
                if (items.isNullOrEmpty() || saved == null || installed == null) {
                    EmptyMessage(stringResource(if (items?.isEmpty() == true) R.string.tp_empty else R.string.tp_loading),
                        R.drawable.elym_lock)
                    return@body
                }
                if (page == null) {
                    targets.groupBy {
                        when {
                            it.platform != null -> R.string.tp_platforms
                            it == PermissionTarget.Scheduled -> R.string.elym_scheduled_tasks
                            else -> R.string.tp_sessions
                        }
                    }.forEach { (title, entries) ->
                        Section(stringResource(title)) {
                            entries.forEach { entry ->
                                @Composable
                                fun count(origin: ToolPermissionSource, format: Int): String {
                                    val tools = toolsFor(entry, origin)
                                    val allowed = tools.count { item ->
                                        val key = item.permissionKey(origin, entry.platform)
                                        item.available && item.accountEnabled && edit(key).ready() && Matrix.effective(
                                            key, saved, item.access, item.requiresAccount,
                                        ) != ToolPermissionLevel.DENY
                                    }
                                    return stringResource(format, allowed, tools.size)
                                }
                                val connected = when (entry) {
                                    PermissionTarget.Qq -> qqOnline && qqActive
                                    PermissionTarget.Bot -> botOnline
                                    PermissionTarget.QrBot -> qrBotOnline
                                    PermissionTarget.Wechat -> wechatOnline && wechatActive
                                    else -> null
                                }
                                val hasOwner = when (entry) {
                                    PermissionTarget.Bot -> sources[BotPluginId]?.ownerActorId != null
                                    PermissionTarget.QrBot -> sources[QrBotPluginId]?.ownerActorId != null
                                    else -> bound
                                }
                                val summary = when (entry) {
                                    PermissionTarget.Bot, PermissionTarget.QrBot, PermissionTarget.Qq -> stringResource(R.string.tp_summary,
                                        if (hasOwner) count(entry.source, R.string.tp_owner_count) else stringResource(R.string.pa_unbound),
                                        count(ToolPermissionSource.PLATFORM_OTHER, R.string.tp_other_count))
                                    PermissionTarget.Wechat -> count(entry.source, R.string.qr_granted)
                                    PermissionTarget.Scheduled -> count(entry.source, R.string.tp_task_count)
                                    else -> count(entry.source, R.string.qr_granted)
                                }
                                val entryTitle = when (entry) {
                                    PermissionTarget.Bot -> platformDisplayName(BotPluginId)
                                    PermissionTarget.QrBot -> platformDisplayName(QrBotPluginId)
                                    else -> stringResource(entry.label)
                                }
                                ListRow(entryTitle, entry.icon, {
                                    other = false
                                    switches = false
                                    target = entry
                                }, subtitle = summary, selected = connected == true,
                                    badge = connected?.let { stringResource(if (it) R.string.elym_qq_connected else R.string.wx_offline) })
                            }
                        }
                    }
                    return@body
                }
                if (qq && qqActive && qqOnline) {
                    if (account?.accountId != null && model != null && sessionId != null) {
                        Section(account.accountId) {
                            ListRow(stringResource(R.string.tp_platform_switch), R.drawable.elym_platform, { switches = true },
                                subtitle = stringResource(R.string.qr_granted, accountTools.count { it.accountEnabled }, accountTools.size))
                        }
                    }
                    RuleTabs(listOf(false, true), other, {
                        stringResource(if (it) R.string.tp_other else R.string.tp_owner)
                    }) { other = it }
                }
                if ((bot && botOnline) || (qrBot && qrBotOnline)) {
                    RuleTabs(listOf(false, true), other, {
                        stringResource(if (it) R.string.tp_other else R.string.tp_owner)
                    }) { other = it }
                }
                if (!accessible) {
                    EmptyMessage(stringResource(if (qq && qqActive && qqOnline && !bound && !other) R.string.pa_unbound else R.string.tp_unavailable),
                        R.drawable.elym_lock)
                    return@body
                }
                if (page == PermissionTarget.Wechat) Group {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(painterResource(page.icon), null, tint = Accent)
                        Text(stringResource(page.label), Modifier.weight(1f), color = Ink, fontWeight = FontWeight.Bold)
                        Badge(stringResource(if (wechatOnline) R.string.elym_qq_connected else R.string.wx_offline), wechatOnline)
                    }
                }
                if (visible.isEmpty()) EmptyMessage(stringResource(R.string.tp_empty), R.drawable.elym_lock)
                val groups = visible.groupBy { it.groupTitle }
                for (title in listOf(R.string.tp_builtin, R.string.elym_scheduled_tasks, R.string.elym_plugin_web_search,
                    R.string.tp_qq_tools, R.string.tp_plugins)) {
                    val tools = groups[title] ?: continue
                    Section(stringResource(title)) {
                        tools.forEachIndexed { index, item ->
                            if (index > 0) HorizontalDivider(color = Line)
                            val permission = item.permissionKey(requireNotNull(source), page?.platform)
                            val request = edit(permission)
                            val ready = request.ready()
                            val level = if (!ready) ToolPermissionLevel.DENY else changes.pending[request]
                                ?: Matrix.effective(permission, saved, item.access, item.requiresAccount)
                            val options = item.options(permission)
                            val failed = request in changes.failed
                            if (options.size == 3) {
                                val askMode = ToolPermissionLevel.ASK in options
                                ListRow(item.displayName(), item.icon, {
                                    selectedSource = request.source
                                    selected = item.selectionId
                                },
                                    subtitle = stringResource(when {
                                        failed -> R.string.tp_error
                                        level == ToolPermissionLevel.ASK -> R.string.ms_perm_ask
                                        level == ToolPermissionLevel.ALLOW -> if (askMode) R.string.ms_perm_allow else R.string.tp_allow
                                        level == ToolPermissionLevel.SESSION_ONLY -> R.string.tp_session
                                        else -> R.string.tp_deny
                                    }),
                                    badge = stringResource(when (level) {
                                        ToolPermissionLevel.DENY -> R.string.tp_blocked
                                        ToolPermissionLevel.ASK -> R.string.ms_perm_badge_ask
                                        else -> R.string.tp_allowed
                                    }),
                                    selected = level != ToolPermissionLevel.DENY)
                            } else {
                                val grant = options.firstOrNull { it != ToolPermissionLevel.DENY }
                                ToolSwitchRow(item, item.displayName(), item.available && level == grant,
                                    current && ready && item.available && grant != null, failed,
                                    subtitle = when {
                                        !ready -> R.string.tp_unavailable
                                        !item.accountEnabled -> R.string.tp_platform_off
                                        grant != ToolPermissionLevel.SESSION_ONLY -> null
                                        source == ToolPermissionSource.SCHEDULED -> R.string.tp_main_results
                                        else -> R.string.tp_results
                                    }) { on ->
                                    if (ready && grant != null) changes.change(request, if (on) grant else ToolPermissionLevel.DENY)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionBackButton(enabled: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.elym_back)
    val tint = if (enabled) Accent else Accent.copy(alpha = 0.45f)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp).semantics { contentDescription = label },
    ) {
        // Match elym_back's 24-unit viewport without relying on vector tint.
        Canvas(Modifier.size(22.dp)) {
            val unit = size.minDimension / 24f
            val tip = Offset(8 * unit, 12 * unit)
            drawLine(tint, Offset(14 * unit, 6 * unit), tip, 1.75f * unit, StrokeCap.Round)
            drawLine(tint, tip, Offset(14 * unit, 18 * unit), 1.75f * unit, StrokeCap.Round)
        }
    }
}

private val ToolPermissionCatalogItem.available: Boolean
    get() = availability == null || availability == PluginToolAvailability.AVAILABLE

@Composable
private fun FileScopeSheet(
    tool: ToolPermissionCatalogItem,
    key: ToolPermissionKey,
    current: ToolPermissionLevel,
    dismiss: () -> Unit,
    change: (ToolPermissionLevel) -> Unit,
) {
    Sheet(tool.displayName(), dismiss) {
        val options = tool.options(key)
        val askMode = ToolPermissionLevel.ASK in options
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            options.forEach { level ->
                val label = stringResource(when (level) {
                    ToolPermissionLevel.ASK -> R.string.ms_perm_ask
                    ToolPermissionLevel.ALLOW -> if (askMode) R.string.ms_perm_allow else R.string.tp_allow
                    ToolPermissionLevel.SESSION_ONLY -> R.string.tp_session
                    ToolPermissionLevel.DENY -> R.string.tp_deny
                })
                val description = stringResource(R.string.tp_choice, stringResource(key.source.labelRes), label)
                Row(Modifier.fillMaxWidth().heightIn(min = 54.dp)
                    .selectable(level == current, role = Role.RadioButton) {
                        if (level != current) change(level) else dismiss()
                    }.semantics { contentDescription = description }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RadioButton(level == current, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = Accent))
                    Text(label, color = Ink)
                }
            }
        }
    }
}

private fun List<ToolPermissionCatalogItem>.accountTools(account: PlatformAccountUiState) =
    filter { item ->
        val scope = item.accountScope
        scope != null && scope.pluginId == QqPluginId && scope.pluginId == account.installation.pluginId &&
            scope.installationId == account.installation.instanceId && scope.accountId == account.accountId
    }.distinctBy { it.toolId }

@Composable
private fun QqToolsPage(model: ElymBotViewModel, sessionId: String, account: PlatformAccountUiState, current: Boolean, back: () -> Unit) {
    val catalog by remember(model.service) { model.service.toolPermissionCatalog }.collectAsStateWithLifecycle(null)
    val saving = remember { mutableStateOf(false) }
    BackHandler(enabled = saving.value) {}
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), { if (!saving.value) back() })
            Text(stringResource(R.string.tp_platform_switch), Modifier.semantics { heading() }, fontWeight = FontWeight.Bold, fontSize = 20.sp, color = Ink)
        }
        Column(Modifier.fillMaxWidth().then(LocalPageBodyMotion.current).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
            val tools = catalog?.accountTools(account)
            val switches = tools?.associate { (requireNotNull(it.accountScope) to it.toolId) to it.accountEnabled }
            val changes = rememberPermissionChanges(switches, saving) { (scope, id), enabled ->
                check(tools?.any { it.toolId == id && it.accountScope == scope && it.available } == true)
                check(model.service.setPlatformToolEnabled(sessionId, scope, id, enabled) == PlatformUiActionResult.Completed)
            }
            if (tools.isNullOrEmpty()) {
                EmptyMessage(stringResource(if (tools == null) R.string.tp_loading else R.string.tp_empty), R.drawable.elym_lock)
            } else Section(stringResource(R.string.pa_qq)) {
                tools.forEachIndexed { index, item ->
                    if (index > 0) HorizontalDivider(color = Line)
                    val id = item.toolId
                    val switch = requireNotNull(item.accountScope) to id
                    key(switch) {
                        ToolSwitchRow(
                            item = item,
                            display = qqToolLabels[id]?.let { stringResource(it) } ?: item.name,
                            checked = changes.pending[switch] ?: item.accountEnabled,
                            enabled = current && item.available,
                            failed = switch in changes.failed,
                        ) { enabled -> changes.change(switch, enabled) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolSwitchRow(
    item: ToolPermissionCatalogItem,
    display: String,
    checked: Boolean,
    enabled: Boolean,
    failed: Boolean,
    subtitle: Int? = null,
    change: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 63.dp)
            .toggleable(checked, enabled, Role.Switch, onValueChange = change).padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(34.dp).background(Soft, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
            Icon(painterResource(item.icon), null, Modifier.size(18.dp), tint = Accent)
        }
        Column(Modifier.weight(1f)) {
            Text(display, color = Ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            subtitle?.let { Text(stringResource(it), color = Muted, fontSize = 12.sp) }

            if (failed) Text(stringResource(R.string.tp_error), color = Danger, fontSize = 12.sp)
        }
        if (item.available) {
            RightAlignedSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
        } else {
            Badge(stringResource(item.statusRes ?: R.string.tp_unavailable), false)
        }
    }
}
