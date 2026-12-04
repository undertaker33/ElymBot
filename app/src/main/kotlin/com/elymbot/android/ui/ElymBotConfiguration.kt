package com.elymbot.android.ui

import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R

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
) {
    val modelScroll = rememberScrollState()
    var savingTimeAwareness by remember(model) { mutableStateOf(false) }
    PrimaryPage(
        title = R.string.elym_config,
        current = current,
        footerClearance = footerClearance,
        section = category,
        onBack = onBack,
        canScrollBackward = { category == ConfigurationCategory.Models && modelScroll.canScrollBackward },
        isScrollInProgress = { category == ConfigurationCategory.Models && modelScroll.isScrollInProgress },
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
                if (query.matchesPageSearch(stringResource(category.label), label)) {
                    val enabled by model.service.timeAwarenessEnabled.collectAsStateWithLifecycle(initialValue = null)
                    Box(Modifier.padding(horizontal = 18.dp, vertical = 7.dp)) {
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
                } else {
                    EmptyMessage(emptyLabel, R.drawable.elym_search)
                }
            }
            ConfigurationCategory.Tools -> Box(Modifier.padding(clearance)) {
                EmptyMessage(emptyLabel, R.drawable.elym_box)
            }
        }
    }
}
