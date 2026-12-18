package com.elymbot.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.R
import com.elymbot.android.session.*
import com.elymbot.core.contract.PlatformAccountType
import java.time.LocalTime

private val PlatformHostingMode.label get() = when (this) {
    PlatformHostingMode.MANUAL -> R.string.pa_manual
    PlatformHostingMode.ALWAYS -> R.string.pa_always
    PlatformHostingMode.TIME_WINDOW -> R.string.pa_window
    PlatformHostingMode.AFTER_TIMEOUT -> R.string.pa_timeout
}

@Composable
internal fun hostingSummary(settings: PlatformAccountSettings): String {
    val host = settings.hosting
    val bot = settings.type == PlatformAccountType.BOT
    return when (host.mode) {
        PlatformHostingMode.MANUAL -> stringResource(if (bot) {
            if (host.manualEnabled) R.string.pa_auto else R.string.pa_paused
        } else if (host.manualEnabled) R.string.pa_active else R.string.pa_idle)
        PlatformHostingMode.ALWAYS -> stringResource(if (bot) R.string.pa_auto else R.string.pa_always)
        PlatformHostingMode.TIME_WINDOW -> stringResource(R.string.pa_range, host.windowStart, host.windowEnd)
        PlatformHostingMode.AFTER_TIMEOUT -> stringResource(R.string.pa_timeout_in, host.replyDelayMillis / 60000)
    }
}

@Composable
internal fun HostingEditor(name: String, account: String?, settings: PlatformAccountSettings, limited: Boolean,
    busy: Boolean, save: (PlatformAccountSettings) -> Unit) {
    var host by remember { mutableStateOf(settings.hosting) }
    val bot = settings.type == PlatformAccountType.BOT
    var help by remember { mutableStateOf<Int?>(null) }
    Section(name) {
        ListRow(account ?: name, settings.type.icon, {}, badge = stringResource(settings.type.label), trailing = false)
    }
    Section(stringResource(R.string.pa_strategy), helpAction = { help = R.string.pa_host_help }) {
        if (bot && host.mode in setOf(PlatformHostingMode.MANUAL, PlatformHostingMode.ALWAYS)) {
            Column(Modifier.padding(horizontal = 14.dp)) {
                PolicySwitch(R.string.pa_auto, host.mode == PlatformHostingMode.ALWAYS || host.manualEnabled, !busy) {
                    host = host.copy(mode = if (it) PlatformHostingMode.ALWAYS else PlatformHostingMode.MANUAL, manualEnabled = it)
                }
            }
        } else PlatformHostingMode.entries.forEachIndexed { index, mode ->
            if (index > 0) HorizontalDivider(color = Line)
            AccountChoice(stringResource(mode.label), host.mode == mode) { if (!busy) host = host.copy(mode = mode) }
        }
    }
    when (host.mode) {
        PlatformHostingMode.MANUAL -> if (!bot) Section(stringResource(R.string.pa_status)) {
            Column(Modifier.padding(horizontal = 14.dp)) {
                PolicySwitch(R.string.pa_enabled, host.manualEnabled, !busy) { host = host.copy(manualEnabled = it) }
            }
        }
        PlatformHostingMode.TIME_WINDOW -> {
            var start by remember { mutableStateOf<Boolean?>(null) }
            Section(stringResource(R.string.pa_period, host.zone.id)) {
                AccountLine(R.string.pa_from, host.windowStart.toString()) { start = true }
                HorizontalDivider(color = Line)
                AccountLine(R.string.pa_until, if (host.windowEnd < host.windowStart)
                    stringResource(R.string.pa_tomorrow, host.windowEnd) else host.windowEnd.toString()) { start = false }
                if (host.windowStart == host.windowEnd) Text(stringResource(R.string.elym_invalid_input), Modifier.padding(14.dp), color = Danger)
            }
            start?.let { from ->
                val label = stringResource(if (from) R.string.pa_from else R.string.pa_until)
                Sheet(label, { start = null }) {
                    var value by remember { mutableStateOf((if (from) host.windowStart else host.windowEnd).toString()) }
                    val time = runCatching { LocalTime.parse(value.trim()) }.getOrNull()
                    Field(label, value, { value = it })
                    Action(stringResource(R.string.elym_done), {
                        if (time != null) host = if (from) host.copy(windowStart = time) else host.copy(windowEnd = time)
                        start = null
                    }, primary = true, enabled = time != null)
                }
            }
        }
        PlatformHostingMode.AFTER_TIMEOUT -> Section(stringResource(R.string.pa_wait), helpAction = { help = R.string.pa_delay_help }) {
            MinutesRow(R.string.pa_unanswered, host.replyDelayMillis) { host = host.copy(replyDelayMillis = it) }
        }
        PlatformHostingMode.ALWAYS -> Unit
    }
    val takeoverHelp = when {
        bot && limited -> R.string.pa_bot_qq_help
        bot -> R.string.pa_bot_takeover_help
        limited -> R.string.pa_qq_pause_help
        else -> R.string.pa_pause_help
    }
    Section(stringResource(R.string.pa_takeover), helpAction = { help = takeoverHelp }) {
        if (bot) AccountLine(R.string.pa_after, stringResource(R.string.pa_continue))
        else MinutesRow(R.string.pa_suspend, host.humanPauseMillis) { host = host.copy(humanPauseMillis = it) }
        if (!bot && limited) Text(stringResource(R.string.qq_manual_only), Modifier.padding(14.dp), color = Muted, fontSize = 13.sp)
    }
    if (host != settings.hosting) Action(stringResource(R.string.elym_save), { save(settings.copy(hosting = host)) },
        primary = true, enabled = !busy && (host.mode != PlatformHostingMode.TIME_WINDOW || host.windowStart != host.windowEnd))
    help?.let { ConfigHelpDialog(stringResource(R.string.pa_host_page), false, stringResource(it)) { help = null } }
}

@Composable
private fun MinutesRow(label: Int, duration: Long, update: (Long) -> Unit) {
    val minutes = duration / 60000
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f), color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        MinuteButton(R.string.pa_dec, R.string.pa_minus, minutes > 1) { update((minutes - 1) * 60000) }
        Text(stringResource(R.string.pa_minutes, minutes), color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        MinuteButton(R.string.pa_inc, R.string.pa_plus, minutes < Long.MAX_VALUE / 60000) { update((minutes + 1) * 60000) }
    }
}

@Composable
private fun MinuteButton(label: Int, symbol: Int, enabled: Boolean, click: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, onClick = click)
        .semanticsLabel(stringResource(label)), contentAlignment = Alignment.Center) {
        Box(Modifier.size(34.dp).background(Soft, CircleShape), contentAlignment = Alignment.Center) {
            Text(stringResource(symbol), color = Accent, fontSize = 18.sp)
        }
    }
}
