package com.elymbot.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.elymbot.android.R
import com.elymbot.core.contract.PluginUsageError
import com.elymbot.core.contract.PluginUsageResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Composable
internal fun PluginUsageActions(
    enabled: Boolean,
    supportsUsage: Boolean = true,
    configured: Boolean = true,
    webTools: List<String> = emptyList(),
    configure: () -> Unit = {},
    query: suspend () -> PluginUsageResult,
) {
    var busy by remember { mutableStateOf(false) }
    var quota by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<PluginUsageResult?>(null) }
    fun request(showQuota: Boolean) {
        if (!enabled || busy) return
        if (!configured) return configure()
        quota = showQuota
        result = null
        busy = true
    }
    if (busy && enabled) LaunchedEffect(Unit) {
        result = try {
            query().also { currentCoroutineContext().ensureActive() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PluginUsageResult.Failure(PluginUsageError.NETWORK)
        } finally {
            busy = false
        }
    }
    LaunchedEffect(enabled) {
        if (!enabled) {
            busy = false
            quota = false
            result = null
        }
    }
    if (supportsUsage) Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        Action(stringResource(R.string.su_probe), { request(false) }, enabled = enabled && !busy)
        Action(stringResource(R.string.su_quota), { request(true) }, enabled = enabled && !busy)
    }
    if (quota) {
        Sheet(stringResource(R.string.su_quota), {
            busy = false
            quota = false
        }, maxContentHeightFraction = 0.85f) {
            UsageFeedback(result, true)
            Action(stringResource(R.string.su_refresh), { request(true) }, enabled = enabled && !busy)
        }
    } else if (busy || result != null) UsageFeedback(result, false)
    if (webTools.isNotEmpty()) Section(stringResource(R.string.su_web)) {
        val response = result
        val status = when {
            !configured -> R.string.pc_missing_key
            response is PluginUsageResult.Success -> R.string.su_valid
            response is PluginUsageResult.Failure -> response.reason.label
            supportsUsage -> R.string.su_idle
            else -> R.string.pc_set
        }
        if ("web_fetch" in webTools) AccountLine(R.string.su_fetch, stringResource(R.string.su_available))
        if ("web_search" in webTools) AccountLine(R.string.elym_plugin_web_search, stringResource(status))
        if ("web_extract" in webTools) AccountLine(R.string.su_extract, stringResource(status))
    }
}

@Composable
private fun UsageFeedback(result: PluginUsageResult?, quota: Boolean) {
    when (result) {
        null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        is PluginUsageResult.Failure -> Text(stringResource(result.reason.label), color = Danger)
        is PluginUsageResult.Success -> {
            if (result.estimatedBasicSearches == 0L) Text(stringResource(R.string.su_limit), color = Danger)
            else if (!quota) Text(stringResource(R.string.su_ok), color = Accent)
            if (quota) {
                result.estimatedBasicSearches?.let { Text(stringResource(R.string.su_search, it), color = Ink) }
                Section(stringResource(R.string.su_plan)) {
                    result.planName?.let { Text(it, Modifier.padding(14.dp), color = Ink) }
                    UsageAmounts(result.planLimit, result.planUsage, result.planRemaining)
                }
                Section(stringResource(R.string.pc_api_key)) {
                    UsageAmounts(result.keyLimit, result.keyUsage, result.keyRemaining, keyLimit = true)
                }
                if (result.paygoLimit != null || result.paygoUsage != null) Section(stringResource(R.string.su_paygo)) {
                    UsageAmounts(result.paygoLimit, result.paygoUsage, null)
                }
            }
        }
    }
}

@Composable
private fun UsageAmounts(limit: Long?, used: Long?, remaining: Long?, keyLimit: Boolean = false) {
    val unknown = stringResource(R.string.su_unknown)
    AccountLine(R.string.su_used, used?.toString() ?: unknown)
    AccountLine(R.string.su_total, limit?.toString() ?: if (keyLimit) stringResource(R.string.su_none) else unknown)
    remaining?.let { AccountLine(R.string.su_remaining, it.toString()) }
}

private val PluginUsageError.label: Int get() = when (this) {
    PluginUsageError.UNAVAILABLE -> R.string.su_unavailable
    PluginUsageError.MISSING_KEY -> R.string.pc_missing_key
    PluginUsageError.INVALID_KEY -> R.string.su_invalid
    PluginUsageError.QUOTA_EXHAUSTED -> R.string.su_limit
    PluginUsageError.RATE_LIMITED -> R.string.su_rate
    PluginUsageError.NETWORK -> R.string.su_network
    PluginUsageError.INVALID_RESPONSE -> R.string.su_bad
}
