package com.elymbot.android.ui

import androidx.compose.material3.Text
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import com.elymbot.android.R
import com.elymbot.android.session.PlatformConcurrencyLimits
import com.elymbot.android.session.PlatformDeviceTier
import com.elymbot.android.session.platformSelectionWeight
import com.elymbot.android.session.suggestPlatformSelection
import kotlinx.coroutines.launch

@Composable
internal fun PlatformPerformanceSheet(service: ElymBotUiService, sessionId: String, installed: Set<String>, selected: Set<String>, dismiss: () -> Unit) {
    val live by remember(service, sessionId) {
        service.platformDeviceRecommendation(sessionId)
    }.collectAsStateWithLifecycle(null)
    val state = live ?: return
    val capacity = state.capacity
    val recommendation = state.recommendation
    val initial = state.effective
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun persist(limits: PlatformConcurrencyLimits?) {
        if (!saving) {
            saving = true
            scope.launch {
                try {
                    val result = service.setPlatformConcurrencyLimits(sessionId, limits)
                    if (result == PlatformUiActionResult.Completed) dismiss() else failed = true
                } catch (_: IllegalStateException) {
                    failed = true
                } finally {
                    saving = false
                }
            }
        }
    }
    Sheet(stringResource(R.string.pa_performance), dismiss, maxContentHeightFraction = 0.88f, canDismiss = !saving) {
        val tier = when (recommendation.tier) {
            PlatformDeviceTier.LOW -> R.string.pa_low
            PlatformDeviceTier.MIDDLE -> R.string.pa_middle
            PlatformDeviceTier.HIGH -> R.string.pa_high
        }
        Text(stringResource(R.string.pa_estimate, stringResource(tier), capacity.cpuCores,
            capacity.availableMemoryBytes / 1048576L), color = Ink)
        if (installed.isNotEmpty()) {
            val suggestion = suggestPlatformSelection(installed, recommendation.limits)
            val label = when {
                suggestion.size == installed.size -> R.string.pa_all
                suggestion.size == 1 -> R.string.pa_one
                else -> R.string.pa_many
            }
            Text(stringResource(label, suggestion.size), color = Ink)
            Text(suggestion.map { platformDisplayName(it) }.joinToString(" · "), color = Muted)
        }
        val defaults = recommendation.limits
        Text(stringResource(R.string.pa_budgets, defaults.onlineWeight, defaults.sessions, defaults.modelRequests), color = Muted)
        val chosen = installed.intersect(selected)
        Text(stringResource(R.string.pa_selected, chosen.size, platformSelectionWeight(chosen)), color = Ink)
        initial.let { limits ->
            var weight by rememberSaveable { mutableStateOf(limits.onlineWeight.toString()) }
            var sessions by rememberSaveable { mutableStateOf(limits.sessions.toString()) }
            var requests by rememberSaveable { mutableStateOf(limits.modelRequests.toString()) }
            Field(stringResource(R.string.pa_weight), weight, { weight = it })
            Field(stringResource(R.string.pa_sessions), sessions, { sessions = it })
            Field(stringResource(R.string.pa_requests), requests, { requests = it })
            val valid = listOf(weight, sessions, requests).all { (it.toIntOrNull() ?: 0) > 0 }
            if (!valid) Text(stringResource(R.string.elym_invalid_input), color = Danger)
            if (failed) Text(stringResource(R.string.pa_write_failed), color = Danger)
            Action(stringResource(R.string.elym_save), {
                persist(PlatformConcurrencyLimits(weight.toInt(), sessions.toInt(), requests.toInt()))
            }, primary = true, enabled = valid && !saving)
            Action(stringResource(R.string.pa_reset_estimate), { persist(null) }, enabled = !saving)
        }
    }
}
