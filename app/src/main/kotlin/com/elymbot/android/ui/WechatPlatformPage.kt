package com.elymbot.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.core.contract.PlatformRuntimePhase
import kotlinx.coroutines.flow.flowOf

internal const val WechatPluginId = "wechat"

@Composable
internal fun WechatPlatformPage(
    model: ElymBotViewModel,
    sessionId: String?,
    connection: PlatformConnectionState?,
    current: Boolean,
    back: () -> Unit,
    onPermissions: () -> Unit,
) {
    val account by remember(model, sessionId) {
        sessionId?.let { model.service.platformAccountSettings(it, WechatPluginId) }
            ?: flowOf<PlatformAccountUiState?>(null)
    }.collectAsStateWithLifecycle(null)
    val runtime = connection?.runtime
    val phase = runtime?.phase
    val linked = account?.automaticOwner == true && account?.editingAccountId != null
    val waiting = phase == PlatformRuntimePhase.WAITING_FOR_LOGIN
    val stopped = phase == null || phase == PlatformRuntimePhase.STOPPED
    val active = current && sessionId != null && connection?.enabled == true &&
        connection.availability == PlatformAvailability.Active
    var busy by remember(sessionId) { mutableStateOf(false) }
    var failure by remember(sessionId, phase) { mutableStateOf<Int?>(null) }
    var removing by remember(sessionId, account?.installation, account?.editingAccountId) { mutableStateOf(false) }
    val enabled = active && !busy && phase != PlatformRuntimePhase.STOPPING
    fun act(action: suspend ElymBotUiService.(String, String) -> PlatformUiActionResult) {
        if (!enabled || busy || sessionId == null) return
        busy = true
        failure = null
        model.perform {
            try {
                val result = model.service.action(sessionId, WechatPluginId)
                failure = when ((result as? PlatformUiActionResult.Rejected)?.reason) {
                    null -> null
                    PlatformUiFailure.LoginFailed -> R.string.wx_rejected
                    PlatformUiFailure.RuntimeFailure -> R.string.wx_failed
                    else -> R.string.wx_unavailable
                }
            } finally {
                busy = false
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.heightIn(min = 65.dp).padding(start = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back, enabled = current)
            Text(stringResource(R.string.wx_name), color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.fillMaxWidth().then(LocalPageBodyMotion.current).verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Section(stringResource(if (waiting) R.string.wx_scan else R.string.wx_connection)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.wx_name), Modifier.weight(1f), color = Ink, fontWeight = FontWeight.Bold)
                        val status = when {
                            connection == null -> R.string.wx_unavailable
                            active && stopped && !linked -> R.string.wx_offline
                            else -> connection.statusLabel
                        }
                        Badge(stringResource(status), phase == PlatformRuntimePhase.CONNECTED)
                    }
                    if (busy || runtime?.isShowingStartupProgress() == true) LinearProgressIndicator(Modifier.fillMaxWidth())
                    (failure ?: runtime?.failure?.let { R.string.wx_failed })?.let { Text(stringResource(it), color = Danger) }
                    if (waiting) {
                        if (connection?.verificationRequired == true) {
                            var code by remember { mutableStateOf("") }
                            Field(stringResource(R.string.wx_pin), code, {
                                if (!busy && it.length <= 16 && it.all { digit -> digit in '0'..'9' }) code = it
                            }, password = true)
                            Action(stringResource(R.string.wx_submit), {
                                val value = code
                                code = ""
                                act { id, plugin -> submitPlatformVerificationCode(id, plugin, value) }
                            }, primary = true, enabled = enabled && code.isNotEmpty())
                        } else {
                            val challenge = runtime?.loginChallenge
                            if (challenge != null) QqLoginQr(challenge, label = R.string.wx_qr)
                            else {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text(stringResource(R.string.wx_pending), color = Muted)
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        if (stopped || phase == PlatformRuntimePhase.FAILED) {
                            Action(stringResource(if (linked) R.string.wx_resume else R.string.wx_scan), {
                                act { id, plugin -> startPlatform(id, plugin) }
                            }, primary = true, enabled = enabled)
                        } else {
                            Action(stringResource(R.string.pa_stop), {
                                act { id, plugin -> stopPlatform(id, plugin) }
                            }, enabled = enabled)
                        }
                        if (waiting || phase == PlatformRuntimePhase.CONNECTED || (stopped && linked)) {
                            Action(stringResource(if (waiting) R.string.wx_refresh else R.string.wx_again), {
                                act { id, plugin ->
                                    if (stopped) {
                                        val start = startPlatform(id, plugin)
                                        if (start is PlatformUiActionResult.Rejected) return@act start
                                    }
                                    refreshPlatformLogin(id, plugin)
                                }
                            }, enabled = enabled)
                        }
                    }
                }
            }
            if (!waiting) {
                Section(stringResource(R.string.pa_identity)) {
                    AccountLine(R.string.pa_type, stringResource(R.string.wx_bot))
                    AccountLine(R.string.wx_peer, stringResource(if (linked) R.string.wx_self else R.string.wx_offline))
                    AccountLine(R.string.wx_chat, stringResource(R.string.wx_main))
                    AccountLine(R.string.pa_persona_page, stringResource(R.string.wx_follow))
                }
                Group {
                    ListRow(stringResource(R.string.pa_tools), R.drawable.elym_lock, onPermissions)
                }
                if (linked) Action(stringResource(R.string.wx_remove), { removing = true }, enabled = enabled, danger = true)
            }
        }
    }
    if (removing && linked && active) ElymDialog(
        onDismissRequest = { removing = false },
        title = stringResource(R.string.wx_remove),
        message = stringResource(R.string.wx_confirm),
        confirmLabel = stringResource(R.string.wx_remove),
        onConfirm = {
            removing = false
            act { id, plugin -> logoutPlatform(id, plugin) }
        },
        confirmDanger = true,
        dismissLabel = stringResource(R.string.elym_cancel),
        onDismissAction = { removing = false },
    )
}
