package com.elymbot.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.pluralStringResource
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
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
    if (!host.autoReplyEnabled) return stringResource(R.string.pa_idle)
    return when (host.mode) {
        PlatformHostingMode.MANUAL -> stringResource(if (host.manualEnabled) R.string.pa_active else R.string.pa_idle)
        PlatformHostingMode.ALWAYS -> stringResource(if (bot) R.string.pa_active else R.string.pa_always)
        PlatformHostingMode.TIME_WINDOW -> stringResource(R.string.pa_range, host.windowStart, host.windowEnd)
        PlatformHostingMode.AFTER_TIMEOUT -> stringResource(R.string.pa_timeout_in, host.replyDelayMillis / 60000)
    }
}

@Composable
internal fun HostingEditor(name: String, account: String?, settings: PlatformAccountSettings, qq: Boolean,
    busy: Boolean, save: (PlatformAccountSettings) -> Unit) {
    var draft by remember(settings.hosting) { mutableStateOf(settings.hosting) }
    val host = if (qq) settings.hosting else draft
    fun update(next: PlatformHostingSettings) {
        if (qq) save(settings.copy(hosting = next)) else draft = next
    }
    val bot = settings.type == PlatformAccountType.BOT
    var help by remember { mutableStateOf<Int?>(null) }
    Section(name) {
        ListRow(account ?: name, settings.type.icon, {}, badge = stringResource(settings.type.label), trailing = false)
    }
    val changed = !qq && host != settings.hosting
    Section(
        stringResource(R.string.pa_strategy),
        scopeBadge = if (changed) ({ Text(stringResource(R.string.pa_unsaved), color = Accent, fontSize = 13.sp) }) else null,
        helpAction = { help = if (host.mode == PlatformHostingMode.AFTER_TIMEOUT) R.string.pa_delay_help else R.string.pa_host_help },
    ) {
        if (qq) {
            val mode = if (host.mode == PlatformHostingMode.MANUAL) PlatformHostingMode.ALWAYS else host.mode
            val enabled = if (host.mode == PlatformHostingMode.MANUAL) host.manualEnabled else host.autoReplyEnabled
            Column(Modifier.padding(horizontal = 14.dp)) {
                PolicySwitch(R.string.pa_auto, enabled, !busy) {
                    update(host.copy(mode = mode, autoReplyEnabled = it))
                }
            }
            if (enabled) {
                Column(Modifier.padding(start = 16.dp)) {
                    for (option in listOf(PlatformHostingMode.ALWAYS, PlatformHostingMode.TIME_WINDOW, PlatformHostingMode.AFTER_TIMEOUT)) {
                        HorizontalDivider(color = Line)
                        AccountChoice(stringResource(option.label), mode == option) {
                            if (!busy && mode != option) update(host.copy(mode = option))
                        }
                        if (mode == option) ReplyModeControls(host, busy, ::update)
                    }
                }
            }
        } else if (bot && host.mode in setOf(PlatformHostingMode.MANUAL, PlatformHostingMode.ALWAYS)) {
            Column(Modifier.padding(horizontal = 14.dp)) {
                PolicySwitch(R.string.pa_auto, host.mode == PlatformHostingMode.ALWAYS || host.manualEnabled, !busy) {
                    draft = host.copy(mode = if (it) PlatformHostingMode.ALWAYS else PlatformHostingMode.MANUAL, manualEnabled = it)
                }
            }
        } else PlatformHostingMode.entries.forEachIndexed { index, mode ->
            if (index > 0) HorizontalDivider(color = Line)
            AccountChoice(stringResource(mode.label), host.mode == mode) { if (!busy) draft = host.copy(mode = mode) }
            if (host.mode == mode) ReplyModeControls(host, busy) { draft = it }
        }
    }
    if (!qq) {
        val helpText = if (bot) R.string.pa_bot_takeover_help else R.string.pa_pause_help
        Section(stringResource(R.string.pa_takeover), helpAction = { help = helpText }) {
            if (bot) AccountLine(R.string.pa_after, stringResource(R.string.pa_continue))
            else MinutesRow(R.string.pa_suspend, host.humanPauseMillis, !busy) { draft = host.copy(humanPauseMillis = it) }
        }
    }
    if (changed) Action(stringResource(R.string.elym_save), { save(settings.copy(hosting = host)) },
        primary = true, enabled = !busy && (host.mode != PlatformHostingMode.TIME_WINDOW || host.windowStart != host.windowEnd))
    help?.let { ConfigHelpDialog(stringResource(R.string.pa_host_page), false, stringResource(it)) { help = null } }
}

@Composable
internal fun QqAccountPause(until: Long?, change: ((Long?) -> Unit)?) {
    val enabled = change != null
    var choosing by remember(until, enabled) { mutableStateOf(false) }
    var now by remember(until) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(until) {
        while (until != null && until > now) {
            delay((until - now).coerceAtMost(60_000L))
            now = System.currentTimeMillis()
        }
    }
    Section(stringResource(R.string.pa_temporary_pause)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (until != null && until > now) {
                val end = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(until))
                Text(stringResource(R.string.pa_paused_until, end), color = Ink)
                Action(stringResource(R.string.pa_resume_now), { change?.invoke(null) }, enabled = enabled)
            } else {
                Action(stringResource(R.string.pa_pause_hosting), { choosing = true }, enabled = enabled)
            }
        }
    }
    if (choosing && change != null) {
        Sheet(stringResource(R.string.pa_pause_all), { choosing = false }, opaque = true) {
            var preset by remember { mutableStateOf<Int?>(30) }
            var input by remember { mutableStateOf("") }
            for (minutes in listOf(15, 30, 60)) {
                val label = if (minutes == 60) stringResource(R.string.pa_one_hour)
                    else pluralStringResource(R.plurals.pa_preset_minutes, minutes, minutes)
                AccountChoice(label, preset == minutes) { preset = minutes }
            }
            AccountChoice(stringResource(R.string.pa_custom), preset == null) { preset = null }
            val minutes = preset?.toLong() ?: input.takeIf { it.all(Char::isDigit) }?.toLongOrNull()
            val valid = minutes != null && minutes in 1L..(Long.MAX_VALUE - System.currentTimeMillis()) / 60_000L
            if (preset == null) {
                val label = stringResource(R.string.pa_custom_minutes)
                Row(Modifier.fillMaxWidth().background(Soft, CircleShape).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(label, color = Ink, fontSize = 14.sp)
                    BasicTextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier.weight(1f).semanticsLabel(label).padding(vertical = 14.dp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        textStyle = TextStyle(color = Ink, fontSize = 16.sp, textAlign = TextAlign.End),
                    )
                }
                if (input.isNotEmpty() && !valid) Text(stringResource(R.string.elym_invalid_input), color = Danger)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                Action(stringResource(R.string.elym_cancel), { choosing = false })
                Action(stringResource(R.string.pa_confirm_pause), {
                    if (valid) {
                        choosing = false
                        change(minutes)
                    }
                }, primary = true, enabled = valid)
            }
        }
    }
}

@Composable
private fun ReplyModeControls(host: PlatformHostingSettings, busy: Boolean, update: (PlatformHostingSettings) -> Unit) {
    val inset = Modifier.fillMaxWidth().background(Soft.copy(alpha = 0.45f)).padding(start = 10.dp)
    when (host.mode) {
        PlatformHostingMode.MANUAL -> Column(inset.padding(horizontal = 14.dp)) {
            PolicySwitch(if (host.manualEnabled) R.string.pa_active else R.string.pa_idle, host.manualEnabled, !busy) {
                update(host.copy(manualEnabled = it))
            }
        }
        PlatformHostingMode.TIME_WINDOW -> {
            var start by remember { mutableStateOf<Boolean?>(null) }
            Column(inset.padding(vertical = 6.dp)) {
                Text(stringResource(R.string.pa_period, host.zone.id), Modifier.padding(start = 14.dp), color = Muted, fontSize = 13.sp)
                AccountLine(R.string.pa_from, host.windowStart.toString()) { if (!busy) start = true }
                HorizontalDivider(color = Line)
                AccountLine(R.string.pa_until, if (host.windowEnd < host.windowStart)
                    stringResource(R.string.pa_tomorrow, host.windowEnd) else host.windowEnd.toString()) { if (!busy) start = false }
                if (host.windowStart == host.windowEnd) Text(stringResource(R.string.elym_invalid_input), Modifier.padding(14.dp), color = Danger)
            }
            start?.let { from ->
                val label = stringResource(if (from) R.string.pa_from else R.string.pa_until)
                Sheet(label, { start = null }) {
                    var value by remember { mutableStateOf((if (from) host.windowStart else host.windowEnd).toString()) }
                    val time = runCatching { LocalTime.parse(value.trim()) }.getOrNull()
                        ?.takeUnless { it == (if (from) host.windowEnd else host.windowStart) }
                    Field(label, value, { value = it })
                    Action(stringResource(R.string.elym_done), {
                        if (time != null) update(if (from) host.copy(windowStart = time) else host.copy(windowEnd = time))
                        start = null
                    }, primary = true, enabled = time != null)
                }
            }
        }
        PlatformHostingMode.AFTER_TIMEOUT -> Column(inset) {
            MinutesRow(R.string.pa_unanswered, host.replyDelayMillis, !busy) {
                update(host.copy(replyDelayMillis = it))
            }
        }
        PlatformHostingMode.ALWAYS -> Unit
    }
}

@Composable
private fun MinutesRow(label: Int, duration: Long, enabled: Boolean, update: (Long) -> Unit) {
    val minutes = duration / 60000
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f), color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        MinuteButton(R.string.pa_dec, R.string.pa_minus, enabled && minutes > 1) { update((minutes - 1) * 60000) }
        Text(stringResource(R.string.pa_minutes, minutes), color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        MinuteButton(R.string.pa_inc, R.string.pa_plus, enabled && minutes < Long.MAX_VALUE / 60000) { update((minutes + 1) * 60000) }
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
