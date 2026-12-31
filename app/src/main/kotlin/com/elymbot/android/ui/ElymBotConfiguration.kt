package com.elymbot.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.core.context.ContextBudget

internal enum class ConfigurationCategory(val label: Int) {
    Models(R.string.elym_config_models),
    Context(R.string.elym_config_context),
    Tools(R.string.elym_config_tools),
}

@Composable
internal fun ConfigurationPage(
    model: ElymBotViewModel,
    config: ModelConfiguration,
    current: Boolean,
    footerClearance: Dp,
    category: ConfigurationCategory,
    onCategoryChange: (ConfigurationCategory) -> Unit,
    onBack: (() -> Unit)? = null,
    sessionId: String? = null,
    installed: List<InstalledPluginSummary> = emptyList(),
    platformConnections: List<PlatformConnectionState> = emptyList(),
    onConfigure: (InstalledPluginSummary) -> Unit = {},
    onPlatformTools: () -> Unit = {},
) {
    val toolScroll = rememberScrollState()
    val modelScroll = rememberScrollState()
    val contextScroll = rememberScrollState()
    val pageScroll = when (category) {
        ConfigurationCategory.Models -> modelScroll
        ConfigurationCategory.Context -> contextScroll
        ConfigurationCategory.Tools -> toolScroll
    }
    var savingTimeAwareness by remember(model) { mutableStateOf(false) }
    PrimaryPage(
        title = R.string.elym_config,
        current = current,
        footerClearance = footerClearance,
        section = category,
        onBack = onBack,
        canScrollBackward = { pageScroll?.canScrollBackward == true },
        isScrollInProgress = { pageScroll?.isScrollInProgress == true },
        tags = {
            ConfigurationCategory.entries.forEach { item ->
                TagChip(stringResource(item.label), item == category) { onCategoryChange(item) }
            }
        },
    ) { query, clearance ->
        val emptyLabel = stringResource(if (query.isNullOrEmpty()) R.string.elym_config_empty else R.string.elym_no_search_results)
        when (category) {
            ConfigurationCategory.Models -> {
                val scroll = if (query == null) modelScroll else key(query) { rememberScrollState() }
                ModelConfigurationContent(model, config, scroll, current, query, clearance)
            }
            ConfigurationCategory.Context -> Box(Modifier.padding(clearance)) {
                val label = stringResource(R.string.elym_time_awareness)
                val categoryLabel = stringResource(category.label)
                val showTime = query.matchesPageSearch(categoryLabel, label)
                val showBudget = query.matchesPageSearch(
                    categoryLabel,
                    stringResource(R.string.budget_title),
                    stringResource(R.string.budget_input),
                    stringResource(R.string.budget_window),
                    stringResource(R.string.budget_reserve),
                    stringResource(R.string.budget_trigger),
                    stringResource(R.string.budget_target),
                )
                if (!showTime && !showBudget) {
                    EmptyMessage(emptyLabel, R.drawable.elym_search)
                } else {
                    val scroll = if (query == null) contextScroll else key(query) { rememberScrollState() }
                    Column(Modifier.verticalScroll(scroll).padding(horizontal = 18.dp, vertical = 7.dp)) {
                        if (showTime) {
                            val enabled by model.service.timeAwarenessEnabled.collectAsStateWithLifecycle(initialValue = null)
                            Group {
                                Box(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                                    PolicySwitch(
                                        label = R.string.elym_time_awareness,
                                        checked = enabled ?: true,
                                        enabled = current && enabled != null && !savingTimeAwareness,
                                    ) { checked ->
                                        if (current && !savingTimeAwareness) {
                                            savingTimeAwareness = true
                                            model.perform {
                                                try {
                                                    model.service.setTimeAwarenessEnabled(checked)
                                                } finally {
                                                    savingTimeAwareness = false
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (showBudget) ContextBudgetSection(config.contextBudget)
                    }
                }
            }
            ConfigurationCategory.Tools -> Column(
                Modifier.fillMaxWidth().verticalScroll(toolScroll).padding(horizontal = 18.dp)
                    .padding(top = clearance.calculateTopPadding(), bottom = clearance.calculateBottomPadding() + 12.dp),
            ) {
                val communities = LocalCommunityAccounts.current
                val configs = installed.mapNotNull { plugin ->
                    if (!plugin.enabled || plugin.cleanupPending || plugin.availability != PluginRuntimeAvailability.Active) return@mapNotNull null
                    communities[plugin.pluginId]?.let { account ->
                        val status = stringResource(account.status)
                        return@mapNotNull if (query.matchesPageSearch(account.name, status, plugin.pluginId)) {
                            Triple(plugin, account.name, status)
                        } else null
                    }
                    val config = key(plugin.pluginId) { pluginConfigurationState(model, sessionId, plugin.pluginId) }
                        ?: return@mapNotNull null
                    val title = config.configurationTitle()
                    val subtitle = config.configurationSummary()
                    if (query.matchesPageSearch(title, subtitle, plugin.pluginId)) Triple(plugin, title, subtitle) else null
                }
                val platformTitle = stringResource(R.string.pc_platform_tools)
                val qqName = stringResource(R.string.pa_qq)
                val qq = platformConnections.firstOrNull { it.pluginId == QqPluginId && it.availability != PlatformAvailability.NotInstalled }
                    ?.takeIf { query.matchesPageSearch(platformTitle, qqName) }
                if (configs.isNotEmpty()) Section(stringResource(R.string.elym_config_tools)) {
                    configs.forEachIndexed { index, (plugin, title, subtitle) ->
                        if (index > 0) HorizontalDivider(color = Line)
                        ListRow(title, R.drawable.elym_plugin, { onConfigure(plugin) }, subtitle = subtitle, enabled = current)
                    }
                }
                if (qq != null) Section(platformTitle) {
                    ListRow(
                        qqName, R.drawable.elym_lock, onPlatformTools,
                        enabled = current && qq.enabled && qq.availability == PlatformAvailability.Active,
                        badge = if (!qq.enabled) stringResource(R.string.tp_disabled) else null,
                    )
                }
                if (configs.isEmpty() && qq == null) EmptyMessage(emptyLabel, R.drawable.elym_box)
            }
        }
    }
}

@Composable
internal fun ContextBudgetSection(budget: ContextBudget?) {
    Box(Modifier.padding(top = 16.dp)) {
        Section(stringResource(R.string.budget_title)) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                if (budget == null) {
                    Text(stringResource(R.string.budget_unavailable), color = Muted, fontSize = 14.sp)
                } else {
                    BudgetRow(R.string.budget_input, budget.inputLimitTokens)
                    BudgetRow(R.string.budget_window, budget.contextWindowTokens)
                    BudgetRow(R.string.budget_reserve, budget.outputReserveTokens)
                    BudgetRow(R.string.budget_trigger, budget.compressionTriggerTokens)
                    BudgetRow(R.string.budget_target, budget.effectiveCompactionTargetTokens)
                }
            }
        }
    }
}

@Composable
private fun BudgetRow(label: Int, tokens: Int) {
    Row(Modifier.semantics(mergeDescendants = true) {}.padding(vertical = 6.dp)) {
        Text(stringResource(label), Modifier.weight(1f).padding(end = 8.dp), color = Ink, fontSize = 14.sp)
        Text(stringResource(R.string.budget_tokens, tokens), color = Ink, fontSize = 14.sp)
    }
}
