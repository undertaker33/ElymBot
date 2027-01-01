package com.elymbot.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.elymbot.android.R
import com.elymbot.android.session.PlatformAccountSettings
import com.elymbot.android.session.communityPlatformAccountDefaults
import com.elymbot.android.session.initialCommunityPlatformAccountType
import com.elymbot.android.session.switchPlatformAccountType
import com.elymbot.core.contract.BotSettingsPresenter
import com.elymbot.core.contract.CommunitySettingsPresenter
import com.elymbot.core.contract.PlatformLoginException.Reason
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import com.elymbot.core.contract.BotLabel
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal val LocalCommunityAccounts = compositionLocalOf<Map<String, CommunityAccount>> { emptyMap() }

internal data class CommunityAccount(val name: String, val live: PlatformAccountUiState) {
    val accountId get() = live.accountId ?: live.editingAccountId
    val initialType get() = (live.policy?.settings?.type ?: initialCommunityPlatformAccountType(live.supportedAccountTypes))
        ?.takeIf { it in live.supportedAccountTypes }
    val status get() = when (live.runtime.phase) {
        PlatformRuntimePhase.STOPPED -> if (accountId == null) R.string.pa_signed_out else R.string.elym_stopped
        PlatformRuntimePhase.FAILED -> when (live.runtime.failure?.reason) {
            PlatformRuntimeFailureReason.STARTUP -> R.string.pa_read_limited
            PlatformRuntimeFailureReason.AUTHENTICATION -> R.string.pa_login_failed
            PlatformRuntimeFailureReason.CONNECTION -> R.string.pa_failed
            else -> R.string.elym_failed
        }
        PlatformRuntimePhase.CONNECTED -> when {
            live.accountId == null -> R.string.pa_waiting
            live.runtime.failure?.reason == PlatformRuntimeFailureReason.PROTOCOL -> R.string.community_sync_pending
            else -> R.string.pa_signed_in
        }
        else -> live.runtime.phase.platformLabel
    }
}

internal fun PlatformUiActionResult.Rejected.communityError(): Int = when (loginReason) {
    Reason.RATE_LIMITED, Reason.COOLDOWN -> R.string.pa_login_limited
    Reason.BUSY -> R.string.pa_login_busy
    Reason.STORAGE -> R.string.pa_unavailable
    Reason.NOT_READY, Reason.ACCESS_DENIED, Reason.REJECTED, Reason.UNKNOWN -> R.string.pa_login_failed
    null -> when (reason) {
        PlatformUiFailure.RuntimeFailure -> R.string.elym_failed
        PlatformUiFailure.LoginFailed -> R.string.pa_login_failed
        PlatformUiFailure.SettingsConflict -> R.string.community_settings_changed
        PlatformUiFailure.InvalidBinding -> R.string.community_account_changed
        else -> R.string.pa_unavailable
    }
}

internal data class AccountPages(
    val communities: Map<String, CommunityAccount> = emptyMap(),
    val generic: Set<ToolInstallationIdentity> = emptySet(),
)

internal val LocalGenericAccounts = compositionLocalOf<Set<ToolInstallationIdentity>> { emptySet() }

internal sealed interface AccountPageMetadata {
    data object Generic : AccountPageMetadata
    data class Community(val name: String) : AccountPageMetadata
}

internal fun accountMetadata(presenter: BotSettingsPresenter?, language: String): AccountPageMetadata? =
    if (presenter is CommunitySettingsPresenter) {
        presenter.safeBotText(BotLabel.NAME, language)?.let { AccountPageMetadata.Community(it) }
    } else AccountPageMetadata.Generic

// Pending and failed lookups must not expose the generic hosting editor.
@Composable
internal fun accountPages(
    service: ElymBotUiService,
    session: String?,
    platforms: PlatformConnectionsState?,
): AccountPages {
    if (session == null || platforms?.authorized != true) return AccountPages()
    val generic = mutableSetOf<ToolInstallationIdentity>()
    val language = LocalConfiguration.current.locales[0].language
    val accounts = mutableMapOf<String, CommunityAccount>()
    for (connection in platforms.connections) {
        val id = connection.pluginId
        if (!connection.enabled || connection.availability != PlatformAvailability.Active ||
            id == QqPluginId || id == QrBotPluginId || id == BotPluginId || id == WechatPluginId
        ) continue
        key(service, session, id) {
            val live by remember { service.platformAccountSettings(session, id) }.collectAsStateWithLifecycle(null)
            val state = live
            if (state != null && state.installation.pluginId == id) {
                key(state.installation, language) {
                    val metadata by produceState<AccountPageMetadata?>(null) {
                        value = try {
                            accountMetadata(service.botSettingsPresenter(session, state.installation), language)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    }
                    when (val page = metadata) {
                        is AccountPageMetadata.Community -> accounts[id] = CommunityAccount(page.name, state)
                        AccountPageMetadata.Generic -> generic.add(state.installation)
                        null -> Unit
                    }
                }
            }
        }
    }
    return AccountPages(accounts, generic)
}

internal fun communityDefaults(type: PlatformAccountType): PlatformAccountSettings =
    communityPlatformAccountDefaults(type)

internal class CommunityTypeSave {
    var saving by mutableStateOf(false)
        private set

    suspend fun run(save: suspend () -> PlatformUiActionResult): PlatformUiActionResult {
        check(!saving)
        saving = true
        return try {
            save()
        } finally {
            saving = false
        }
    }
}

internal suspend fun CommunityAccount.saveLoginType(
    choice: PlatformAccountType,
    save: suspend (PlatformAccountSettings) -> PlatformUiActionResult,
): PlatformUiActionResult {
    val settings = live.policy?.settings
    val next = if (settings == null) communityDefaults(choice)
        else switchPlatformAccountType(live.supportedAccountTypes, settings, choice)
            ?: return PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
    return save(next)
}

internal fun PlatformAccountUiState?.canOpenWebLogin(
    installation: ToolInstallationIdentity,
    foreground: Boolean,
): Boolean = foreground && this != null && this.installation == installation && runtime.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN

internal fun PlatformAccountUiState?.matchesLogout(
    installation: ToolInstallationIdentity,
    identity: String,
): Boolean = this != null && this.installation == installation && (accountId ?: editingAccountId) == identity

@Composable
internal fun CommunityPlatformPage(
    service: ElymBotUiService,
    session: String?,
    account: CommunityAccount?,
    current: Boolean,
    openTaskCenter: (Boolean) -> Unit = {},
    back: () -> Unit,
) {
    val model: ElymBotViewModel = viewModel { ElymBotViewModel(service) }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back,
                enabled = current && !model.communityTypeSave.saving)
            Text(
                account?.name ?: stringResource(R.string.pa_settings), Modifier.weight(1f).semantics { heading() },
                color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold,
            )
        }
        if (session == null || account == null) {
            EmptyMessage(stringResource(R.string.pa_unavailable), R.drawable.elym_platform)
        } else key(service, session, account.live.installation, current) {
            CommunityAccountControls(service, session, account, current, model, openTaskCenter)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommunityAccountControls(
    service: ElymBotUiService,
    session: String,
    account: CommunityAccount,
    current: Boolean,
    model: ElymBotViewModel,
    openTaskCenter: (Boolean) -> Unit,
) {
    val live = account.live
    val installation = live.installation
    val id = installation.pluginId
    val phase = live.runtime.phase
    val identity = account.accountId
    val settings = live.policy?.settings
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<Int?>(null) }
    var management by remember(identity) { mutableStateOf(false) }
    var confirming by remember(identity) { mutableStateOf(false) }
    val type = account.initialType
    val enabled = current && !busy && !model.communityTypeSave.saving &&
        !live.runtime.isShowingStartupProgress() && phase != PlatformRuntimePhase.STOPPING

    fun act(saveType: Boolean = false, request: suspend () -> PlatformUiActionResult) {
        if (!enabled || busy || !view.isShown) return
        busy = true
        failure = null
        val operationScope = if (saveType) model.viewModelScope else scope
        val start = if (saveType) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT
        operationScope.launch(start = start) {
            try {
                val result = if (saveType) model.communityTypeSave.run(request) else request()
                if (result is PlatformUiActionResult.Rejected) {
                    failure = result.communityError()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure = R.string.pa_unavailable
            } finally {
                busy = false
            }
        }
    }

    suspend fun save(next: PlatformAccountSettings) = service.savePlatformAccountSettings(
        session, installation, live.editingAccountId, live.policy?.revision, next,
    )

    fun login() {
        val choice = type ?: return
        act {
            if (settings == null) {
                val result = save(communityDefaults(choice))
                if (result != PlatformUiActionResult.Completed) return@act result
            }
            if (phase != PlatformRuntimePhase.WAITING_FOR_LOGIN) {
                val result = if (phase == PlatformRuntimePhase.FAILED) service.reconnectPlatform(session, id)
                    else service.startPlatform(session, id)
                if (result != PlatformUiActionResult.Completed) return@act result
            }
            // Never launch a browser from restoration, a batch start, or an observer.
            val next = withTimeoutOrNull(10_000) {
                service.platformAccountSettings(session, id).first {
                    it == null || it.installation != installation || it.runtime.phase == PlatformRuntimePhase.WAITING_FOR_LOGIN ||
                        it.runtime.phase == PlatformRuntimePhase.CONNECTED || it.runtime.phase == PlatformRuntimePhase.FAILED
                }
            }
            if (next.canOpenWebLogin(installation, view.hasWindowFocus() && view.isShown)) {
                service.refreshPlatformLogin(session, id)
            } else PlatformUiActionResult.Completed
        }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Group {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    stringResource(account.status), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = Accent, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                )
                if (identity != null) Text(identity, color = Ink, fontSize = 16.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        phase == PlatformRuntimePhase.CONNECTED || live.runtime.isShowingStartupProgress() ->
                            Action(stringResource(R.string.pa_stop), { act { service.stopPlatform(session, id) } },
                                enabled = enabled)
                        identity != null && phase == PlatformRuntimePhase.STOPPED ->
                            Action(stringResource(R.string.pa_start), { act { service.startPlatform(session, id) } },
                                primary = true, enabled = enabled)
                        identity != null && phase == PlatformRuntimePhase.FAILED ->
                            Action(stringResource(R.string.pa_reconnect), { act { service.reconnectPlatform(session, id) } },
                                primary = true, enabled = enabled)
                        phase != PlatformRuntimePhase.STOPPING ->
                            Action(stringResource(R.string.pa_web_login), ::login, primary = true, enabled = enabled && type != null)
                    }
                    if (phase == PlatformRuntimePhase.WAITING_FOR_LOGIN) {
                        Action(stringResource(R.string.pa_stop), { act { service.stopPlatform(session, id) } }, enabled = enabled)
                    }
                    if (identity != null) {
                        Action(stringResource(R.string.pa_manage), { management = true }, enabled = enabled)
                    }
                }
            }
        }
        Group {
            ListRow(stringResource(R.string.community_daily), R.drawable.elym_clock,
                { openTaskCenter(true) }, enabled = current && !busy)
            HorizontalDivider(color = Line)
            ListRow(stringResource(R.string.community_tasks), R.drawable.elym_sliders,
                { openTaskCenter(false) }, enabled = current && !busy)
        }
        if (identity == null || settings == null) {
            Section(stringResource(R.string.pa_type)) {
                live.supportedAccountTypes.sortedBy { it == PlatformAccountType.BOT }.forEach { option ->
                    AccountChoice(stringResource(option.label), type == option, option.icon) {
                        if (enabled && settings?.type != option) {
                            act(saveType = true) { account.saveLoginType(option, ::save) }
                        }
                    }
                }
            }
        } else {
            AccountEditor(
                page = AccountPage.Type, live = live, personas = emptyList(), plugin = id, busy = !enabled,
                save = { next, _ -> act(saveType = true) { save(next) } }, pause = null, bind = {},
            )
            key(identity, live.accountId, settings.type, live.ownerActorId) {
                CommunitySettings(service, session, live, settings, enabled) { operation ->
                    act { operation() }
                }
            }
        }
    }

    if (management && identity != null) {
        Sheet(stringResource(R.string.pa_manage), { management = false }, canDismiss = !busy) {
            Group {
                AccountLine(R.string.pa_owner_user_id, identity)
                if (settings != null) {
                    HorizontalDivider(color = Line)
                    AccountLine(R.string.pa_type, stringResource(settings.type.label))
                }
            }
            Action(stringResource(R.string.pa_reconnect), {
                management = false
                act { service.reconnectPlatform(session, id) }
            }, enabled = enabled)
            Action(stringResource(R.string.pa_logout), { confirming = true }, danger = true, enabled = enabled)
        }
        if (confirming) {
            ElymDialog(
                onDismissRequest = { confirming = false },
                message = stringResource(R.string.pa_confirm_logout, identity),
                confirmLabel = stringResource(R.string.pa_logout),
                confirmDanger = true,
                confirmEnabled = enabled,
                dismissLabel = stringResource(R.string.elym_cancel),
                onDismissAction = { confirming = false },
                onConfirm = {
                    confirming = false
                    act {
                        val latest = service.platformAccountSettings(session, id).first()
                        if (!latest.matchesLogout(installation, identity)) {
                            return@act PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
                        }
                        service.logoutPlatform(session, id).also {
                            if (it == PlatformUiActionResult.Completed) management = false
                        }
                    }
                },
            )
        }
    }
    failure?.let { error ->
        ElymDialog(
            onDismissRequest = { failure = null }, message = stringResource(error),
            confirmLabel = stringResource(R.string.elym_close), onConfirm = { failure = null },
        )
    }
}
