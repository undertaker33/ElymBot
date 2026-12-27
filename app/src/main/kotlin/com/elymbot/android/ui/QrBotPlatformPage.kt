package com.elymbot.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.android.session.*
import com.elymbot.core.contract.*
import java.text.DateFormat
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf

internal const val QrBotPluginId = "qq-official"

private enum class QrBotScreen {
    Home, Persona, Private, Groups, GroupDetail, Hosting,
}

private enum class QrBotOverlay {
    QrLogin, Account, ExitConfirm, OwnerPicker, PrivateAllowlistPicker, GroupMemberPicker,
    TimeWindow, WaitMinutes, PauseMinutes,
}

internal fun showQrBotStartWithoutAccount(
    pluginId: String,
    phase: PlatformRuntimePhase,
    hasPreviousLogin: Boolean,
): Boolean = pluginId == QrBotPluginId && phase == PlatformRuntimePhase.STOPPED && hasPreviousLogin

internal enum class QrBotLoginSheetPhase {
    VerificationCode,
    Connecting,
    QrExpired,
    QrReady,
    StoppedOrFailed,
    WaitingForChallenge,
}

internal fun resolveQrBotLoginSheetPhase(
    runtime: PlatformRuntimeState,
    verificationRequired: Boolean,
    challengeExpired: Boolean,
): QrBotLoginSheetPhase = when {
    verificationRequired -> QrBotLoginSheetPhase.VerificationCode
    runtime.phase == PlatformRuntimePhase.CONNECTING -> QrBotLoginSheetPhase.Connecting
    runtime.loginChallenge != null && challengeExpired -> QrBotLoginSheetPhase.QrExpired
    runtime.loginChallenge != null -> QrBotLoginSheetPhase.QrReady
    runtime.phase == PlatformRuntimePhase.FAILED || runtime.phase == PlatformRuntimePhase.STOPPED ->
        QrBotLoginSheetPhase.StoppedOrFailed
    else -> QrBotLoginSheetPhase.WaitingForChallenge
}

internal fun PlatformAccountSettings.togglePrivateAllowlistUser(userId: String): PlatformAccountSettings {
    val current = rules.privateUsers
    val next = if (userId in current) current - userId else current + userId
    return copy(
        rules = rules.copy(
            privateMode = PlatformPrivateMode.ALLOWLIST,
            privateUsers = next,
        ),
    )
}

internal fun PlatformAccountSettings.toggleGroupMemberAllowlistUser(
    groupId: String,
    memberId: String,
): PlatformAccountSettings {
    val existing = rules.groupRules[groupId] ?: PlatformGroupRules(
        enabled = true,
        memberIds = emptySet(),
        topicIds = null,
        triggers = setOf(PlatformGroupTrigger.MENTION),
    )
    val current = existing.memberIds.orEmpty()
    val next = if (memberId in current) current - memberId else current + memberId
    val updatedRule = existing.copy(
        memberIds = next,
        topicIds = null,
        triggers = setOf(PlatformGroupTrigger.MENTION),
    )
    return copy(
        rules = rules.copy(
            privateMode = rules.privateMode ?: PlatformPrivateMode.OWNER_ONLY,
            groupRules = rules.groupRules + (groupId to updatedRule),
        ),
    )
}

internal fun PlatformAccountSettings.updateQrBotGroupRule(
    groupId: String,
    transform: (PlatformGroupRules) -> PlatformGroupRules,
): PlatformAccountSettings {
    val existing = rules.groupRules[groupId] ?: PlatformGroupRules(
        enabled = false,
        memberIds = null,
        topicIds = null,
        triggers = setOf(PlatformGroupTrigger.MENTION),
    )
    val normalized = transform(existing).copy(
        topicIds = null,
        triggers = setOf(PlatformGroupTrigger.MENTION),
    )
    return copy(
        rules = rules.copy(
            privateMode = rules.privateMode ?: PlatformPrivateMode.OWNER_ONLY,
            groupRules = rules.groupRules + (groupId to normalized),
        ),
    )
}

/**
 * Serializes rapid optimistic edits (e.g. instant allowlist toggles) against revision-checked saves.
 * Every mutation applies atomically to the latest pending or committed snapshot, and any write
 * failure rolls back [pending] to the last committed snapshot.
 */
internal class QrBotSettingsMutationQueue {
    var pending: PlatformAccountSettings? = null
        private set
    var committed: PlatformAccountPolicySnapshot? = null
        private set
    var inFlight: Boolean = false
        private set

    fun effectivePolicy(observed: PlatformAccountPolicySnapshot?): PlatformAccountPolicySnapshot? =
        committed?.takeIf { observed != null && it.revision > observed.revision } ?: observed

    fun currentSettings(observed: PlatformAccountPolicySnapshot?): PlatformAccountSettings? =
        pending ?: effectivePolicy(observed)?.settings

    fun enqueue(
        observed: PlatformAccountPolicySnapshot?,
        transform: (PlatformAccountSettings) -> PlatformAccountSettings,
    ): Boolean {
        val base = effectivePolicy(observed) ?: return false
        val latest = pending ?: base.settings
        val next = transform(latest)
        if (next == latest && !inFlight) return false
        pending = next
        if (inFlight) return false
        inFlight = true
        return true
    }

    suspend fun drain(
        observed: PlatformAccountPolicySnapshot?,
        save: suspend (expectedRevision: Long, settings: PlatformAccountSettings) -> PlatformUiActionResult,
        onStateChanged: () -> Unit = {},
    ): PlatformUiActionResult {
        var currentBase = effectivePolicy(observed) ?: run {
            pending = null
            inFlight = false
            onStateChanged()
            return PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
        }
        try {
            while (true) {
                val target = pending ?: break
                if (target == currentBase.settings) break
                val result = save(currentBase.revision, target)
                if (result is PlatformUiActionResult.Rejected) {
                    return result
                }
                currentBase = PlatformAccountPolicySnapshot(currentBase.revision + 1L, target)
                committed = currentBase
                onStateChanged()
            }
            return PlatformUiActionResult.Completed
        } finally {
            pending = null
            inFlight = false
            onStateChanged()
        }
    }
}

@Composable
internal fun rememberDynamicPluginName(
    service: ElymBotUiService?,
    sessionId: String?,
    pluginId: String,
    active: Boolean,
): String? {
    val account by remember(service, sessionId, pluginId, active) {
        if (service != null && sessionId != null && active) {
            service.platformAccountSettings(sessionId, pluginId)
        } else {
            flowOf(null)
        }
    }.collectAsStateWithLifecycle(null)
    val installation = account?.installation
    val language = LocalConfiguration.current.locales[0].language
    val resolved by produceState<String?>(null, service, sessionId, installation, language) {
        value = if (service != null && sessionId != null && installation != null) {
            try {
                service.botSettingsPresenter(sessionId, installation)
                    ?.safeBotText(BotLabel.NAME, language)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        } else null
    }
    return resolved
}

internal fun BotSettingsPresenter.safeBotText(label: BotLabel, language: String): String? =
    runCatching { text(label, language) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

@Composable
internal fun QrBotPlatformPage(
    model: ElymBotViewModel,
    sessionId: String?,
    connection: PlatformConnectionState?,
    current: Boolean,
    back: () -> Unit,
    onPermissions: () -> Unit,
    pluginId: String = QrBotPluginId,
) {
    val service = model.service
    val active = sessionId != null && connection?.enabled == true &&
        connection.availability == PlatformAvailability.Active
    val liveState by remember(service, sessionId, pluginId, active) {
        if (active && sessionId != null) service.platformAccountSettings(sessionId, pluginId)
        else flowOf(null)
    }.collectAsStateWithLifecycle(null)
    val installation = liveState?.installation
    val presenter by produceState<BotSettingsPresenter?>(null, service, sessionId, installation) {
        value = if (sessionId != null && installation != null) {
            try {
                service.botSettingsPresenter(sessionId, installation)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        } else null
    }

    val live = liveState
    val activeConnection = connection
    if (!active || sessionId == null || live == null || activeConnection == null || installation == null) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back, enabled = current)
                Text(
                    platformDisplayName(pluginId),
                    Modifier.semantics { heading() },
                    color = Ink,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            EmptyMessage(stringResource(R.string.pa_unavailable), R.drawable.elym_platform)
        }
        return
    }

    // Rely strictly on host-confirmed accountId or editingAccountId; never guess from runtime state.
    val accountId = live.accountId ?: live.editingAccountId
    // Account switching isolates all local screen state, drafts, open sheets, and selected group.
    key(sessionId, installation, accountId) {
        QrBotPlatformContent(
            model = model,
            sessionId = sessionId,
            pluginId = pluginId,
            installation = installation,
            live = live,
            accountId = accountId,
            presenter = presenter,
            connection = activeConnection,
            current = current,
            back = back,
            onPermissions = onPermissions,
        )
    }
}

@Composable
private fun QrBotPlatformContent(
    model: ElymBotViewModel,
    sessionId: String,
    pluginId: String,
    installation: ToolInstallationIdentity,
    live: PlatformAccountUiState,
    accountId: String?,
    presenter: BotSettingsPresenter?,
    connection: PlatformConnectionState,
    current: Boolean,
    back: () -> Unit,
    onPermissions: () -> Unit,
) {
    val service = model.service
    val language = LocalConfiguration.current.locales[0].language
    val dynamicTitle = presenter?.safeBotText(BotLabel.NAME, language) ?: platformDisplayName(pluginId)
    val editors = presenter?.editors?.toSet() ?: setOf(BotEditor.OWNER, BotEditor.PRIVATE, BotEditor.GROUPS)

    val entries by remember(service, sessionId, pluginId, accountId) {
        if (accountId != null) service.platformObservedDirectory(sessionId, pluginId)
        else flowOf(emptyList())
    }.collectAsStateWithLifecycle(emptyList())
    val personas by service.personas.collectAsStateWithLifecycle(emptyList())

    val runtime = connection.runtime ?: live.runtime
    val phase = runtime.phase
    val loggedIn = accountId != null
    val online = phase == PlatformRuntimePhase.CONNECTED && live.accountId != null
    val stopped = phase == PlatformRuntimePhase.STOPPED
    val failed = phase == PlatformRuntimePhase.FAILED
    val recovering = phase == PlatformRuntimePhase.PREPARING ||
        phase == PlatformRuntimePhase.STARTING ||
        phase == PlatformRuntimePhase.CONNECTING

    var screen by remember { mutableStateOf(QrBotScreen.Home) }
    var activeGroupId by remember { mutableStateOf("") }
    var overlay by remember { mutableStateOf<QrBotOverlay?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    var sheetErrorRes by remember { mutableStateOf<Int?>(null) }
    var toastText by remember { mutableStateOf<String?>(null) }
    var toastSeq by remember { mutableIntStateOf(0) }

    val mutationQueue = remember { QrBotSettingsMutationQueue() }
    var mutationTick by remember { mutableIntStateOf(0) }
    val observedPolicy = live.policy
    val latestObservedPolicy by rememberUpdatedState(observedPolicy)
    val settings = remember(observedPolicy, mutationTick) { mutationQueue.currentSettings(observedPolicy) }
    val busy = actionBusy || mutationQueue.inFlight

    val interactive = current && !busy
    val canMutateOnline = interactive && online && live.accountId != null

    val botEntry = entries.firstOrNull { it.kind == PlatformDirectoryKind.BOT && (accountId == null || it.id == accountId) }
        ?: entries.firstOrNull { it.kind == PlatformDirectoryKind.BOT }
    val botTitle = botEntry?.title?.trim()?.takeIf { it.isNotEmpty() } ?: accountId ?: dynamicTitle

    // USER.parentId == null -> direct chat senders; USER.parentId == groupId -> members of that group; GROUP -> groups.
    val privateUsers = remember(entries) {
        entries.filter { it.kind == PlatformDirectoryKind.USER && it.parentId == null }
    }
    val groupMap = remember(entries) {
        entries.filter { it.kind == PlatformDirectoryKind.GROUP }.associate { it.id to it.title }
    }
    val activeGroupMembers = remember(entries, activeGroupId) {
        if (activeGroupId.isEmpty()) emptyList()
        else entries.filter { it.kind == PlatformDirectoryKind.USER && it.parentId == activeGroupId }
    }

    LaunchedEffect(phase, loggedIn) {
        if (overlay == QrBotOverlay.QrLogin && loggedIn && (phase == PlatformRuntimePhase.CONNECTING || phase == PlatformRuntimePhase.CONNECTED)) {
            overlay = null
            sheetErrorRes = null
        }
    }

    LaunchedEffect(loggedIn) {
        if (!loggedIn && screen != QrBotScreen.Home) {
            screen = QrBotScreen.Home
        }
        if (!loggedIn && overlay != null && overlay != QrBotOverlay.QrLogin) {
            overlay = null
            sheetErrorRes = null
        }
    }

    LaunchedEffect(toastSeq, toastText) {
        if (toastText != null) {
            delay(1650L)
            toastText = null
        }
    }

    // Stopped-state pause deadline comes directly from host projection for confirmed editingAccountId.
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val pausedUntil = live.hostingPausedUntil.takeIf { accountId != null }
    LaunchedEffect(pausedUntil) {
        nowMillis = System.currentTimeMillis()
        while (pausedUntil != null && pausedUntil > nowMillis) {
            delay((pausedUntil - nowMillis).coerceAtMost(30_000L))
            nowMillis = System.currentTimeMillis()
        }
    }
    val activePausedUntil = pausedUntil?.takeIf { it > nowMillis }

    fun showToast(message: String) {
        toastText = message
        toastSeq += 1
    }

    fun dismissOverlay(next: QrBotOverlay? = null) {
        overlay = next
        sheetErrorRes = null
    }

    fun runAction(
        onSuccess: (() -> Unit)? = null,
        request: suspend ElymBotUiService.() -> PlatformUiActionResult,
    ) {
        if (!current || busy) return
        actionBusy = true
        errorRes = null
        sheetErrorRes = null
        model.perform {
            try {
                when (val result = service.request()) {
                    PlatformUiActionResult.Completed -> onSuccess?.invoke()
                    is PlatformUiActionResult.Rejected -> {
                        val err = result.reason.qrBotErrorRes()
                        errorRes = err
                        if (overlay != null) sheetErrorRes = err
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                errorRes = R.string.elym_failed
                if (overlay != null) sheetErrorRes = R.string.elym_failed
            } finally {
                actionBusy = false
            }
        }
    }

    fun updateSettings(
        transform: (PlatformAccountSettings) -> PlatformAccountSettings,
        onCommitted: (() -> Unit)? = null,
    ) {
        val targetAccount = accountId ?: return
        if (!current || actionBusy) return
        val policySnapshot = latestObservedPolicy
        val shouldDrain = mutationQueue.enqueue(policySnapshot, transform)
        mutationTick += 1
        errorRes = null
        sheetErrorRes = null
        if (!shouldDrain) {
            if (!mutationQueue.inFlight) onCommitted?.invoke()
            return
        }
        model.perform {
            try {
                val result = mutationQueue.drain(
                    observed = latestObservedPolicy,
                    save = { expectedRevision, target ->
                        service.savePlatformAccountSettings(
                            sessionId = sessionId,
                            installation = installation,
                            accountId = targetAccount,
                            expectedRevision = expectedRevision,
                            settings = target,
                        )
                    },
                    onStateChanged = { mutationTick += 1 },
                )
                when (result) {
                    PlatformUiActionResult.Completed -> onCommitted?.invoke()
                    is PlatformUiActionResult.Rejected -> {
                        val err = result.reason.qrBotErrorRes()
                        errorRes = err
                        if (overlay != null) sheetErrorRes = err
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                errorRes = R.string.elym_failed
                if (overlay != null) sheetErrorRes = R.string.elym_failed
            } finally {
                mutationTick += 1
            }
        }
    }

    fun openQrLogin(refresh: Boolean = false) {
        sheetErrorRes = null
        overlay = QrBotOverlay.QrLogin
        if (!refresh && phase == PlatformRuntimePhase.WAITING_FOR_LOGIN) return
        runAction {
            if (refresh && phase != PlatformRuntimePhase.STOPPED) {
                refreshPlatformLogin(sessionId, pluginId)
            } else {
                startPlatform(sessionId, pluginId)
            }
        }
    }

    fun closeQrLogin() {
        dismissOverlay()
        if (phase == PlatformRuntimePhase.WAITING_FOR_LOGIN ||
            phase == PlatformRuntimePhase.PREPARING ||
            phase == PlatformRuntimePhase.STARTING
        ) {
            runAction { stopPlatform(sessionId, pluginId) }
        }
    }

    val parentScreen = when (screen) {
        QrBotScreen.GroupDetail -> QrBotScreen.Groups
        else -> QrBotScreen.Home
    }
    val goBack: () -> Unit = {
        if (overlay != null) {
            if (overlay == QrBotOverlay.QrLogin) closeQrLogin() else dismissOverlay()
        } else if (screen != QrBotScreen.Home) {
            errorRes = null
            screen = parentScreen
        } else {
            back()
        }
    }

    BackHandler(current && (overlay != null || screen != QrBotScreen.Home)) {
        if (interactive || overlay != null) goBack()
    }

    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val background = pageBackgroundBrush()
    val navigation = updateTransition(screen, label = "QR bot settings navigation")
    val moving = navigation.currentState != navigation.targetState || navigation.isRunning
    val gesture = rememberPageBackGesture(
        enabled = current && overlay == null && (screen != QrBotScreen.Home || moving),
        reducedMotion = reduced,
    ) {
        if (screen != QrBotScreen.Home) screen = parentScreen
    }

    val ownerBoundMsg = stringResource(R.string.qr_bot_owner_bound)
    val ownerReplacedMsg = stringResource(R.string.qr_bot_owner_replaced)
    val ownerAlreadyMsg = stringResource(R.string.qr_bot_owner_already_bound)
    val ownerUnboundMsg = stringResource(R.string.qr_bot_owner_unbound)
    val personaUpdatedMsg = stringResource(R.string.qr_bot_persona_updated)
    val pauseResumedMsg = stringResource(R.string.qr_bot_pause_resumed)

    Box(Modifier.fillMaxSize()) {
        navigation.AnimatedContent(
            modifier = gesture.pageModifier(reduced),
            transitionSpec = {
                val kind = when {
                    targetState == QrBotScreen.Home -> NavTransitionKind.Back
                    initialState == QrBotScreen.GroupDetail && targetState == QrBotScreen.Groups -> NavTransitionKind.Back
                    else -> NavTransitionKind.Forward
                }
                pageTransition(kind, reduced, density)
            },
        ) { target ->
            val pageInteractive = current && target == screen
            val inactive = if (pageInteractive) Modifier else Modifier.clearAndSetSemantics {}.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
            }
            val title = when (target) {
                QrBotScreen.Home -> dynamicTitle
                QrBotScreen.Persona -> stringResource(R.string.pa_persona_page)
                QrBotScreen.Private -> stringResource(R.string.qr_bot_private)
                QrBotScreen.Groups -> stringResource(R.string.qr_bot_groups)
                QrBotScreen.GroupDetail -> groupMap[activeGroupId]?.takeIf { it.isNotBlank() } ?: activeGroupId
                QrBotScreen.Hosting -> stringResource(R.string.pa_host_page)
            }

            Column(Modifier.fillMaxSize().background(background).then(inactive)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 65.dp)
                        .padding(start = 5.dp, end = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundAction(
                        R.drawable.elym_back,
                        stringResource(R.string.elym_back),
                        { if (target == QrBotScreen.Home) back() else screen = parentScreen },
                        enabled = pageInteractive && (target != QrBotScreen.Home || !moving),
                    )
                    Text(
                        text = title,
                        modifier = Modifier.weight(1f).semantics { heading() },
                        color = Ink,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (busy || runtime.isShowingStartupProgress()) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = Line)
                }

                errorRes?.let { res ->
                    Text(
                        text = stringResource(res),
                        color = Danger,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
                    )
                }

                Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .then(LocalPageBodyMotion.current)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp)
                        .padding(bottom = 26.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val enabled = pageInteractive && !busy
                    when (target) {
                        QrBotScreen.Home -> {
                            if (!loggedIn) {
                                val showStart = showQrBotStartWithoutAccount(pluginId, phase, live.hasPreviousLogin)
                                Group {
                                    Column(
                                        Modifier.fillMaxWidth().padding(18.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        QrBotHeroIcon()
                                        Text(
                                            text = stringResource(
                                                if (showStart) R.string.elym_stopped else R.string.pa_signed_out,
                                            ),
                                            color = Ink,
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        QrBotFullWidthAction(
                                            label = stringResource(
                                                if (showStart) R.string.pa_start else R.string.qr_bot_scan_login,
                                            ),
                                            primary = true,
                                            enabled = enabled,
                                            onClick = {
                                                if (showStart) {
                                                    runAction { startPlatform(sessionId, pluginId) }
                                                } else {
                                                    openQrLogin()
                                                }
                                            },
                                        )
                                    }
                                }
                            } else {
                                val statusBadge = when {
                                    online -> stringResource(R.string.qr_bot_online)
                                    recovering -> stringResource(R.string.qr_bot_recovering)
                                    phase == PlatformRuntimePhase.WAITING_FOR_LOGIN -> stringResource(R.string.qr_bot_waiting_scan)
                                    phase == PlatformRuntimePhase.STOPPING -> stringResource(R.string.elym_platform_stopping)
                                    failed -> stringResource(R.string.pa_failed)
                                    else -> stringResource(R.string.elym_stopped)
                                }
                                Group {
                                    Column(
                                        Modifier.fillMaxWidth().padding(15.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            QrBotHeroIcon()
                                            Column(
                                                Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Text(
                                                    text = botTitle,
                                                    color = Ink,
                                                    fontSize = 17.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = stringResource(R.string.pa_bot),
                                                    color = Muted,
                                                    fontSize = 12.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Badge(statusBadge, online)
                                        }
                                        runtime.failure?.let { fail ->
                                            Text(
                                                text = stringResource(
                                                    if (fail.reason == PlatformRuntimeFailureReason.AUTHENTICATION) R.string.qr_bot_login_failed
                                                    else R.string.pa_failed,
                                                ),
                                                color = Danger,
                                                fontSize = 12.sp,
                                            )
                                        }
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            val primaryLabel = when {
                                                stopped -> stringResource(R.string.pa_start)
                                                failed -> stringResource(R.string.pa_reconnect)
                                                online -> stringResource(R.string.pa_stop)
                                                else -> stringResource(R.string.elym_cancel)
                                            }
                                            QrBotFullWidthAction(
                                                label = primaryLabel,
                                                primary = stopped || failed,
                                                enabled = enabled && phase != PlatformRuntimePhase.STOPPING,
                                                modifier = Modifier.weight(1f),
                                                onClick = {
                                                    when {
                                                        stopped -> runAction { startPlatform(sessionId, pluginId) }
                                                        failed -> runAction { reconnectPlatform(sessionId, pluginId) }
                                                        else -> runAction { stopPlatform(sessionId, pluginId) }
                                                    }
                                                },
                                            )
                                            QrBotFullWidthAction(
                                                label = stringResource(R.string.qr_bot_account_management),
                                                primary = false,
                                                enabled = enabled,
                                                modifier = Modifier.weight(1f),
                                                onClick = { dismissOverlay(QrBotOverlay.Account) },
                                            )
                                        }
                                    }
                                }

                                if (settings != null) {
                                    val ownerId = live.ownerActorId
                                    val ownerName = ownerId?.let { id ->
                                        privateUsers.firstOrNull { it.id == id }?.title?.takeIf { it.isNotBlank() } ?: id
                                    }
                                    val personaSelection = settings.persona as? PlatformPersonaSelection.Persona
                                    val personaLabel = personaSelection?.let { sel ->
                                        personas.firstOrNull { it.id == sel.id }?.name ?: sel.id
                                    } ?: stringResource(R.string.pa_follow)

                                    Section(stringResource(R.string.qr_bot_identity)) {
                                        if (BotEditor.OWNER in editors) {
                                            ListRow(
                                                title = stringResource(R.string.qr_bot_owner),
                                                icon = R.drawable.elym_person,
                                                onClick = { dismissOverlay(QrBotOverlay.OwnerPicker) },
                                                subtitle = if (ownerName != null) {
                                                    stringResource(R.string.qr_bot_owner_main_summary, ownerName)
                                                } else {
                                                    stringResource(R.string.pa_unbound)
                                                },
                                                enabled = canMutateOnline,
                                            )
                                            HorizontalDivider(color = Line)
                                        }
                                        ListRow(
                                            title = stringResource(R.string.pa_persona_page),
                                            icon = R.drawable.elym_chat,
                                            onClick = { screen = QrBotScreen.Persona },
                                            subtitle = personaLabel,
                                            enabled = enabled,
                                        )
                                    }

                                    val rules = settings.rules
                                    val enabledGroupCount = rules.groupRules.values.count { it.enabled }
                                    val hostingText = when {
                                        activePausedUntil != null -> stringResource(
                                            R.string.pa_paused_until,
                                            formatQrBotDateTime(activePausedUntil),
                                        )
                                        !settings.hosting.autoReplyEnabled -> stringResource(R.string.qr_bot_disabled_state)
                                        else -> qrBotHostingSummary(settings.hosting)
                                    }

                                    Section(stringResource(R.string.qr_bot_messages)) {
                                        if (BotEditor.PRIVATE in editors) {
                                            ListRow(
                                                title = stringResource(R.string.qr_bot_private),
                                                icon = R.drawable.elym_chat,
                                                onClick = { screen = QrBotScreen.Private },
                                                subtitle = stringResource(
                                                    (rules.privateMode ?: PlatformPrivateMode.OWNER_ONLY).qrBotLabelRes(),
                                                ),
                                                enabled = enabled,
                                            )
                                            HorizontalDivider(color = Line)
                                        }
                                        if (BotEditor.GROUPS in editors) {
                                            ListRow(
                                                title = stringResource(R.string.qr_bot_groups),
                                                icon = R.drawable.elym_platform,
                                                onClick = { screen = QrBotScreen.Groups },
                                                subtitle = pluralStringResource(
                                                    R.plurals.qr_bot_groups_summary,
                                                    enabledGroupCount,
                                                    enabledGroupCount,
                                                ),
                                                enabled = enabled,
                                            )
                                            HorizontalDivider(color = Line)
                                        }
                                        ListRow(
                                            title = stringResource(R.string.pa_host_page),
                                            icon = R.drawable.elym_clock,
                                            onClick = { screen = QrBotScreen.Hosting },
                                            subtitle = hostingText,
                                            enabled = enabled,
                                        )
                                    }
                                }

                                Group {
                                    ListRow(
                                        title = stringResource(R.string.tp_title),
                                        icon = R.drawable.elym_lock,
                                        onClick = onPermissions,
                                        enabled = enabled,
                                    )
                                }
                            }
                        }

                        QrBotScreen.Persona -> if (settings != null) {
                            Section(stringResource(R.string.pa_new)) {
                                AccountChoice(
                                    label = stringResource(R.string.pa_follow),
                                    selected = settings.persona == PlatformPersonaSelection.FollowMain,
                                ) {
                                    if (enabled) {
                                        updateSettings({ it.copy(persona = PlatformPersonaSelection.FollowMain) }) {
                                            screen = QrBotScreen.Home
                                            showToast(personaUpdatedMsg)
                                        }
                                    }
                                }
                                personas.filter { it.id.isNotBlank() }.forEach { card ->
                                    HorizontalDivider(color = Line)
                                    val choice = PlatformPersonaSelection.Persona(card.id)
                                    AccountChoice(
                                        label = card.name,
                                        selected = settings.persona == choice,
                                    ) {
                                        if (enabled) {
                                            updateSettings({ it.copy(persona = choice) }) {
                                                screen = QrBotScreen.Home
                                                showToast(personaUpdatedMsg)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        QrBotScreen.Private -> if (settings != null) {
                            val rules = settings.rules
                            val mode = rules.privateMode ?: PlatformPrivateMode.OWNER_ONLY
                            Section(stringResource(R.string.qr_bot_private_access)) {
                                PlatformPrivateMode.entries.forEachIndexed { index, option ->
                                    if (index > 0) HorizontalDivider(color = Line)
                                    AccountChoice(
                                        label = stringResource(option.qrBotLabelRes()),
                                        selected = mode == option,
                                    ) {
                                        if (pageInteractive && !actionBusy && mode != option) {
                                            updateSettings({ cur -> cur.copy(rules = cur.rules.copy(privateMode = option)) })
                                        }
                                    }
                                }
                            }
                            if (mode == PlatformPrivateMode.ALLOWLIST) {
                                QrBotAllowlistSummaryRow(
                                    count = rules.privateUsers.size,
                                    enabled = pageInteractive && !actionBusy,
                                    onClick = { dismissOverlay(QrBotOverlay.PrivateAllowlistPicker) },
                                )
                            }
                            Section(stringResource(R.string.qr_bot_session_section)) {
                                AccountLine(
                                    R.string.qr_bot_owner,
                                    stringResource(if (live.ownerActorId != null) R.string.qr_bot_main_session else R.string.pa_unbound),
                                )
                                HorizontalDivider(color = Line)
                                AccountLine(R.string.qr_bot_others, stringResource(R.string.qr_bot_isolated_by_user))
                                HorizontalDivider(color = Line)
                                AccountLine(R.string.qr_bot_reply_location, stringResource(R.string.qr_bot_origin_private))
                            }
                        }

                        QrBotScreen.Groups -> if (settings != null) {
                            val groupRules = settings.rules.groupRules
                            val allGroupIds = remember(groupMap, groupRules) {
                                linkedSetOf<String>().apply {
                                    addAll(groupMap.keys)
                                    addAll(groupRules.keys)
                                }.toList()
                            }
                            if (allGroupIds.isEmpty()) {
                                EmptyMessage(stringResource(R.string.qr_bot_no_groups), R.drawable.elym_chat)
                            } else {
                                for (isEnabledGroup in listOf(true, false)) {
                                    val filteredGroups = allGroupIds.filter { (groupRules[it]?.enabled == true) == isEnabledGroup }
                                    if (filteredGroups.isNotEmpty()) {
                                        Section(
                                            stringResource(
                                                if (isEnabledGroup) R.string.qr_bot_enabled else R.string.qr_bot_discovered,
                                            ),
                                        ) {
                                            filteredGroups.forEachIndexed { index, id ->
                                                if (index > 0) HorizontalDivider(color = Line)
                                                ListRow(
                                                    title = groupMap[id]?.takeIf { it.isNotBlank() } ?: id,
                                                    icon = R.drawable.elym_platform,
                                                    onClick = {
                                                        activeGroupId = id
                                                        screen = QrBotScreen.GroupDetail
                                                    },
                                                    subtitle = id,
                                                    enabled = enabled,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        QrBotScreen.GroupDetail -> if (settings != null && activeGroupId.isNotEmpty()) {
                            val groupRule = settings.rules.groupRules[activeGroupId] ?: PlatformGroupRules(
                                enabled = false,
                                memberIds = null,
                                topicIds = null,
                                triggers = setOf(PlatformGroupTrigger.MENTION),
                            )

                            Section(activeGroupId) {
                                QrBotSwitchRow(
                                    label = stringResource(R.string.qr_bot_enable_group),
                                    checked = groupRule.enabled,
                                    enabled = pageInteractive && !actionBusy,
                                ) { checked ->
                                    updateSettings({ cur -> cur.updateQrBotGroupRule(activeGroupId) { it.copy(enabled = checked) } })
                                }
                            }

                            if (groupRule.enabled) {
                                Section(stringResource(R.string.qr_bot_group_reply)) {
                                    AccountLine(R.string.qr_bot_trigger_condition, stringResource(R.string.qr_bot_mention_only))
                                    HorizontalDivider(color = Line)
                                    AccountLine(R.string.qr_bot_session_section, stringResource(R.string.qr_bot_isolated_by_speaker))
                                    HorizontalDivider(color = Line)
                                    AccountLine(R.string.qr_bot_reply_location, stringResource(R.string.qr_bot_origin_group))
                                }

                                val limitedMembers = groupRule.memberIds != null
                                Section(stringResource(R.string.qr_bot_group_member_access)) {
                                    QrBotSwitchRow(
                                        label = stringResource(R.string.qr_bot_group_member_allowlist),
                                        checked = limitedMembers,
                                        enabled = pageInteractive && !actionBusy,
                                    ) { limit ->
                                        // null memberIds means all members; non-null Set enables allowlist.
                                        updateSettings({ cur ->
                                            cur.updateQrBotGroupRule(activeGroupId) { rule ->
                                                rule.copy(memberIds = if (limit) rule.memberIds.orEmpty() else null)
                                            }
                                        })
                                    }
                                }

                                if (limitedMembers) {
                                    QrBotAllowlistSummaryRow(
                                        count = groupRule.memberIds.orEmpty().size,
                                        enabled = pageInteractive && !actionBusy,
                                        onClick = { dismissOverlay(QrBotOverlay.GroupMemberPicker) },
                                    )
                                }
                            }
                        }

                        QrBotScreen.Hosting -> if (settings != null) {
                            val hosting = settings.hosting
                            val effectiveMode = if (hosting.mode == PlatformHostingMode.MANUAL) {
                                PlatformHostingMode.ALWAYS
                            } else {
                                hosting.mode
                            }
                            Section(stringResource(R.string.pa_strategy)) {
                                QrBotSwitchRow(
                                    label = stringResource(R.string.pa_auto),
                                    checked = hosting.autoReplyEnabled,
                                    enabled = pageInteractive && !actionBusy,
                                ) { auto ->
                                    updateSettings({ cur ->
                                        val mode = if (cur.hosting.mode == PlatformHostingMode.MANUAL) PlatformHostingMode.ALWAYS else cur.hosting.mode
                                        cur.copy(hosting = cur.hosting.copy(mode = mode, autoReplyEnabled = auto))
                                    })
                                }
                                if (hosting.autoReplyEnabled) {
                                    val modes = listOf(
                                        PlatformHostingMode.ALWAYS to R.string.pa_always,
                                        PlatformHostingMode.TIME_WINDOW to R.string.pa_window,
                                        PlatformHostingMode.AFTER_TIMEOUT to R.string.pa_timeout,
                                    )
                                    for ((modeOption, labelRes) in modes) {
                                        HorizontalDivider(color = Line)
                                        AccountChoice(
                                            label = stringResource(labelRes),
                                            selected = effectiveMode == modeOption,
                                        ) {
                                            if (pageInteractive && !actionBusy && effectiveMode != modeOption) {
                                                updateSettings({ cur -> cur.copy(hosting = cur.hosting.copy(mode = modeOption)) })
                                            }
                                        }
                                    }
                                    if (effectiveMode == PlatformHostingMode.TIME_WINDOW) {
                                        HorizontalDivider(color = Line)
                                        ListRow(
                                            title = stringResource(R.string.qr_bot_reply_window),
                                            icon = R.drawable.elym_clock,
                                            onClick = { dismissOverlay(QrBotOverlay.TimeWindow) },
                                            subtitle = formatQrBotWindow(hosting.windowStart, hosting.windowEnd),
                                            enabled = enabled,
                                        )
                                    } else if (effectiveMode == PlatformHostingMode.AFTER_TIMEOUT) {
                                        val waitMinutes = (hosting.replyDelayMillis / 60_000L).coerceAtLeast(1L).toInt()
                                        HorizontalDivider(color = Line)
                                        ListRow(
                                            title = stringResource(R.string.qr_bot_wait_time),
                                            icon = R.drawable.elym_clock,
                                            onClick = { dismissOverlay(QrBotOverlay.WaitMinutes) },
                                            subtitle = pluralStringResource(R.plurals.pa_preset_minutes, waitMinutes, waitMinutes),
                                            enabled = enabled,
                                        )
                                    }
                                }
                            }

                            Section(stringResource(R.string.pa_temporary_pause)) {
                                Column(
                                    Modifier.fillMaxWidth().padding(15.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    if (activePausedUntil != null) {
                                        Text(
                                            text = stringResource(
                                                R.string.pa_paused_until,
                                                formatQrBotDateTime(activePausedUntil),
                                            ),
                                            color = Ink,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        QrBotFullWidthAction(
                                            label = stringResource(R.string.pa_resume_now),
                                            primary = false,
                                            enabled = canMutateOnline,
                                            onClick = {
                                                val liveAcc = live.accountId ?: return@QrBotFullWidthAction
                                                runAction(onSuccess = { showToast(pauseResumedMsg) }) {
                                                    setPlatformAccountHostingPause(sessionId, installation, liveAcc, null)
                                                }
                                            },
                                        )
                                    } else {
                                        QrBotFullWidthAction(
                                            label = stringResource(R.string.pa_pause_hosting),
                                            primary = false,
                                            enabled = canMutateOnline,
                                            onClick = { dismissOverlay(QrBotOverlay.PauseMinutes) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        PageBackIndicator(gesture, reduced)

        AnimatedVisibility(
            visible = current && toastText != null,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 18.dp, vertical = 28.dp),
            enter = if (reduced) EnterTransition.None else fadeIn(tween(180)),
            exit = if (reduced) ExitTransition.None else fadeOut(tween(180)),
        ) {
            toastText?.let { msg ->
                Surface(
                    shape = CircleShape,
                    color = Ink,
                    shadowElevation = 4.dp,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Text(
                        text = msg,
                        color = SurfaceColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 11.dp),
                    )
                }
            }
        }
    }

    // Overlays (all warm rounded bottom sheets, zero native AlertDialogs).
    when (overlay) {
        QrBotOverlay.QrLogin -> {
            QrBotLoginSheet(
                runtime = runtime,
                verificationRequired = connection.verificationRequired,
                busy = busy,
                errorRes = sheetErrorRes ?: errorRes,
                onDismiss = ::closeQrLogin,
                onRefresh = { openQrLogin(refresh = true) },
                onSubmitCode = { code ->
                    runAction { submitPlatformVerificationCode(sessionId, pluginId, code) }
                },
            )
        }

        QrBotOverlay.Account -> if (accountId != null) {
            Sheet(
                title = stringResource(R.string.qr_bot_account_management),
                onDismiss = ::dismissOverlay,
                opaque = true,
            ) {
                Group {
                    AccountLine(R.string.pa_type, stringResource(R.string.pa_bot))
                    HorizontalDivider(color = Line)
                    AccountLine(R.string.qr_bot_robot, botTitle)
                    HorizontalDivider(color = Line)
                    AccountLine(R.string.qr_bot_account_id, accountId)
                }
                if (online || failed) {
                    QrBotFullWidthAction(
                        label = stringResource(R.string.pa_reconnect),
                        primary = false,
                        enabled = interactive,
                        onClick = {
                            dismissOverlay()
                            runAction { reconnectPlatform(sessionId, pluginId) }
                        },
                    )
                }
                if (failed && runtime.failure?.reason == PlatformRuntimeFailureReason.AUTHENTICATION) {
                    QrBotFullWidthAction(
                        label = stringResource(R.string.qr_bot_rescan),
                        primary = true,
                        enabled = interactive,
                        onClick = { openQrLogin(refresh = true) },
                    )
                }
                QrBotFullWidthAction(
                    label = stringResource(R.string.pa_logout),
                    primary = false,
                    danger = true,
                    enabled = interactive,
                    onClick = { dismissOverlay(QrBotOverlay.ExitConfirm) },
                )
            }
        }

        QrBotOverlay.ExitConfirm -> {
            Sheet(
                title = stringResource(R.string.qr_bot_exit_confirm_title, botTitle),
                onDismiss = { dismissOverlay(QrBotOverlay.Account) },
                opaque = true,
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    QrBotFullWidthAction(
                        label = stringResource(R.string.elym_cancel),
                        primary = false,
                        enabled = interactive,
                        modifier = Modifier.weight(1f),
                        onClick = { dismissOverlay(QrBotOverlay.Account) },
                    )
                    QrBotFullWidthAction(
                        label = stringResource(R.string.pa_logout),
                        primary = false,
                        danger = true,
                        enabled = interactive,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            dismissOverlay()
                            runAction(onSuccess = { screen = QrBotScreen.Home }) {
                                logoutPlatform(sessionId, pluginId)
                            }
                        },
                    )
                }
            }
        }

        QrBotOverlay.OwnerPicker -> {
            val currentOwner = live.ownerActorId
            val ownerSelected = setOfNotNull(currentOwner)
            val candidates = remember(privateUsers, ownerSelected) {
                buildQrBotPickerCandidates(privateUsers, ownerSelected)
            }
            QrBotUserPickerSheet(
                title = stringResource(R.string.qr_bot_owner),
                candidates = candidates,
                selectedIds = ownerSelected,
                singleSelect = true,
                isGroupMember = false,
                enabled = canMutateOnline,
                errorMessage = sheetErrorRes?.let { stringResource(it) },
                onDismiss = ::dismissOverlay,
                onSelectSingle = { chosen ->
                    val liveAcc = live.accountId ?: return@QrBotUserPickerSheet
                    if (chosen == currentOwner) {
                        showToast(ownerAlreadyMsg)
                    } else {
                        val toast = if (currentOwner != null) ownerReplacedMsg else ownerBoundMsg
                        runAction(onSuccess = { showToast(toast) }) {
                            bindPlatformOwner(sessionId, installation, liveAcc, chosen)
                        }
                    }
                },
                onUnbindSingle = {
                    val liveAcc = live.accountId ?: return@QrBotUserPickerSheet
                    runAction(onSuccess = { showToast(ownerUnboundMsg) }) {
                        bindPlatformOwner(sessionId, installation, liveAcc, null)
                    }
                },
            )
        }

        QrBotOverlay.PrivateAllowlistPicker -> if (settings != null) {
            val selected = settings.rules.privateUsers
            val candidates = remember(privateUsers, selected) {
                buildQrBotPickerCandidates(privateUsers, selected)
            }
            QrBotUserPickerSheet(
                title = stringResource(R.string.qr_bot_allowlist),
                candidates = candidates,
                selectedIds = selected,
                singleSelect = false,
                isGroupMember = false,
                enabled = current && !actionBusy,
                errorMessage = sheetErrorRes?.let { stringResource(it) },
                onDismiss = ::dismissOverlay,
                onToggleMulti = { toggledId ->
                    updateSettings({ cur -> cur.togglePrivateAllowlistUser(toggledId) })
                },
            )
        }

        QrBotOverlay.GroupMemberPicker -> if (settings != null && activeGroupId.isNotEmpty()) {
            val groupRule = settings.rules.groupRules[activeGroupId]
            val selected = groupRule?.memberIds.orEmpty()
            val candidates = remember(activeGroupMembers, selected) {
                buildQrBotPickerCandidates(activeGroupMembers, selected)
            }
            QrBotUserPickerSheet(
                title = stringResource(R.string.qr_bot_allowlist),
                candidates = candidates,
                selectedIds = selected,
                singleSelect = false,
                isGroupMember = true,
                enabled = current && !actionBusy,
                errorMessage = sheetErrorRes?.let { stringResource(it) },
                onDismiss = ::dismissOverlay,
                onToggleMulti = { toggledId ->
                    updateSettings({ cur -> cur.toggleGroupMemberAllowlistUser(activeGroupId, toggledId) })
                },
            )
        }

        QrBotOverlay.TimeWindow -> if (settings != null) {
            QrBotTimeWindowSheet(
                initialStart = settings.hosting.windowStart,
                initialEnd = settings.hosting.windowEnd,
                enabled = interactive,
                onDismiss = ::dismissOverlay,
                onConfirm = { start, end ->
                    dismissOverlay()
                    updateSettings({ cur ->
                        cur.copy(
                            hosting = cur.hosting.copy(
                                mode = PlatformHostingMode.TIME_WINDOW,
                                windowStart = start,
                                windowEnd = end,
                            ),
                        )
                    })
                },
            )
        }

        QrBotOverlay.WaitMinutes -> if (settings != null) {
            val initialMinutes = (settings.hosting.replyDelayMillis / 60_000L).coerceAtLeast(1L).toInt()
            QrBotMinutesSheet(
                title = stringResource(R.string.qr_bot_wait_time),
                confirmLabel = stringResource(R.string.elym_done),
                initialMinutes = initialMinutes,
                enabled = interactive,
                onDismiss = ::dismissOverlay,
                onConfirm = { minutes ->
                    dismissOverlay()
                    updateSettings({ cur ->
                        cur.copy(
                            hosting = cur.hosting.copy(
                                mode = PlatformHostingMode.AFTER_TIMEOUT,
                                replyDelayMillis = minutes * 60_000L,
                            ),
                        )
                    })
                },
            )
        }

        QrBotOverlay.PauseMinutes -> {
            QrBotMinutesSheet(
                title = stringResource(R.string.pa_pause_all),
                confirmLabel = stringResource(R.string.pa_confirm_pause),
                initialMinutes = 30,
                enabled = canMutateOnline,
                onDismiss = ::dismissOverlay,
                onConfirm = { minutes ->
                    val liveAcc = live.accountId ?: return@QrBotMinutesSheet
                    dismissOverlay()
                    runAction {
                        setPlatformAccountHostingPause(sessionId, installation, liveAcc, minutes)
                    }
                },
            )
        }

        null -> Unit
    }
}

@Composable
private fun QrBotLoginSheet(
    runtime: PlatformRuntimeState,
    verificationRequired: Boolean,
    busy: Boolean,
    errorRes: Int?,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onSubmitCode: (String) -> Unit,
) {
    val challenge = runtime.loginChallenge
    val expiresAt = challenge?.expiresAtEpochMillis
    var expired by remember(challenge) {
        mutableStateOf(expiresAt != null && expiresAt <= System.currentTimeMillis())
    }
    LaunchedEffect(challenge) {
        if (expiresAt != null && !expired) {
            delay((expiresAt - System.currentTimeMillis()).coerceAtLeast(0L))
            expired = true
        }
    }

    val sheetPhase = resolveQrBotLoginSheetPhase(runtime, verificationRequired, expired)
    val sheetTitle = when (sheetPhase) {
        QrBotLoginSheetPhase.QrExpired -> stringResource(R.string.qr_bot_qr_expired)
        else -> stringResource(R.string.qr_bot_scan_login)
    }

    Sheet(
        title = sheetTitle,
        onDismiss = onDismiss,
        canDismiss = !busy,
        opaque = true,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (busy || runtime.isShowingStartupProgress()) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = Line)
            }

            (errorRes ?: runtime.failure?.let {
                if (it.reason == PlatformRuntimeFailureReason.AUTHENTICATION) R.string.qr_bot_login_failed
                else R.string.pa_failed
            })?.let { res ->
                Text(stringResource(res), color = Danger, fontSize = 13.sp)
            }

            when (sheetPhase) {
                QrBotLoginSheetPhase.VerificationCode -> {
                    var code by remember { mutableStateOf("") }
                    Field(
                        label = stringResource(R.string.qr_bot_verification_code),
                        value = code,
                        onChange = { if (!busy && it.length <= 16 && it.all { c -> c in '0'..'9' }) code = it },
                        password = true,
                    )
                    QrBotFullWidthAction(
                        label = stringResource(R.string.qr_bot_submit_code),
                        primary = true,
                        enabled = !busy && code.isNotEmpty(),
                        onClick = {
                            val value = code
                            code = ""
                            onSubmitCode(value)
                        },
                    )
                }

                QrBotLoginSheetPhase.Connecting -> {
                    Text(
                        text = stringResource(R.string.pa_connecting),
                        color = Ink,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }

                QrBotLoginSheetPhase.QrExpired -> {
                    QrBotFullWidthAction(
                        label = stringResource(R.string.qr_bot_refresh_qr),
                        primary = true,
                        enabled = !busy,
                        onClick = onRefresh,
                    )
                }

                QrBotLoginSheetPhase.QrReady -> if (challenge != null) {
                    QrBotMatrixCanvas(
                        matrix = challenge.qrMatrix,
                        contentDescription = stringResource(R.string.qr_bot_login_qr_desc),
                    )
                    Text(
                        text = stringResource(R.string.qr_bot_waiting_scan),
                        color = Ink,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    QrBotFullWidthAction(
                        label = stringResource(R.string.qr_bot_refresh_qr),
                        primary = false,
                        enabled = !busy,
                        onClick = onRefresh,
                    )
                }

                QrBotLoginSheetPhase.StoppedOrFailed -> {
                    QrBotFullWidthAction(
                        label = stringResource(R.string.qr_bot_refresh_qr),
                        primary = true,
                        enabled = !busy,
                        onClick = onRefresh,
                    )
                }

                QrBotLoginSheetPhase.WaitingForChallenge -> {
                    // Never infer "scanned" from WAITING_FOR_LOGIN + empty challenge; always allow refetch.
                    Text(
                        text = stringResource(R.string.qr_bot_fetching_qr),
                        color = Muted,
                        fontSize = 14.sp,
                    )
                    QrBotFullWidthAction(
                        label = stringResource(R.string.qr_bot_refresh_qr),
                        primary = false,
                        enabled = !busy,
                        onClick = onRefresh,
                    )
                }
            }
        }
    }
}

@Composable
private fun QrBotMatrixCanvas(
    matrix: PlatformQrMatrix,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val quietZone = 4
    Canvas(
        modifier
            .padding(vertical = 8.dp)
            .widthIn(max = 216.dp)
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(14.dp))
            .semanticsLabel(contentDescription),
    ) {
        drawRect(Color.White)
        val cells = matrix.dimension + quietZone * 2
        val modulePx = (minOf(size.width, size.height) / cells).toInt()
        if (modulePx <= 0) return@Canvas
        val offsetX = ((size.width - cells * modulePx) / 2).toInt() + quietZone * modulePx
        val offsetY = ((size.height - cells * modulePx) / 2).toInt() + quietZone * modulePx
        val moduleSize = Size(modulePx.toFloat(), modulePx.toFloat())
        matrix.darkModules.forEachIndexed { index, dark ->
            if (dark) {
                drawRect(
                    color = Color.Black,
                    topLeft = Offset(
                        (offsetX + index % matrix.dimension * modulePx).toFloat(),
                        (offsetY + index / matrix.dimension * modulePx).toFloat(),
                    ),
                    size = moduleSize,
                )
            }
        }
    }
}

@Composable
private fun QrBotTimeWindowSheet(
    initialStart: LocalTime,
    initialEnd: LocalTime,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (LocalTime, LocalTime) -> Unit,
) {
    val fmt = remember { DateTimeFormatter.ofPattern("HH:mm") }
    var startText by remember(initialStart) { mutableStateOf(initialStart.format(fmt)) }
    var endText by remember(initialEnd) { mutableStateOf(initialEnd.format(fmt)) }
    var validationError by remember { mutableStateOf(false) }

    Sheet(
        title = stringResource(R.string.qr_bot_reply_window),
        onDismiss = onDismiss,
        opaque = true,
    ) {
        Field(
            label = stringResource(R.string.qr_bot_window_start),
            value = startText,
            onChange = {
                startText = it
                validationError = false
            },
            hint = stringResource(R.string.elym_task_time_format),
        )
        Field(
            label = stringResource(R.string.qr_bot_window_end),
            value = endText,
            onChange = {
                endText = it
                validationError = false
            },
            hint = stringResource(R.string.elym_task_time_format),
        )
        if (validationError) {
            Text(stringResource(R.string.qr_bot_invalid_window), color = Danger, fontSize = 12.sp)
        }
        QrBotFullWidthAction(
            label = stringResource(R.string.elym_done),
            primary = true,
            enabled = enabled,
            onClick = {
                val parsedStart = parseQrBotTime(startText)
                val parsedEnd = parseQrBotTime(endText)
                if (parsedStart == null || parsedEnd == null || parsedStart == parsedEnd) {
                    validationError = true
                } else {
                    onConfirm(parsedStart, parsedEnd)
                }
            },
        )
    }
}

@Composable
private fun QrBotMinutesSheet(
    title: String,
    confirmLabel: String,
    initialMinutes: Int,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit,
) {
    val presets = remember { listOf(5, 15, 30, 60) }
    var selectedPreset by remember(initialMinutes) {
        mutableStateOf(initialMinutes.takeIf { it in presets })
    }
    var customInput by remember(initialMinutes) {
        mutableStateOf(if (initialMinutes in presets) "" else initialMinutes.toString())
    }
    var invalid by remember { mutableStateOf(false) }

    Sheet(
        title = title,
        onDismiss = onDismiss,
        opaque = true,
    ) {
        Group {
            presets.forEachIndexed { index, value ->
                if (index > 0) HorizontalDivider(color = Line)
                val label = if (value == 60) stringResource(R.string.pa_one_hour)
                else pluralStringResource(R.plurals.pa_preset_minutes, value, value)
                AccountChoice(label, selectedPreset == value) {
                    selectedPreset = value
                    customInput = ""
                    invalid = false
                }
            }
            HorizontalDivider(color = Line)
            val hint = stringResource(R.string.qr_bot_custom_minutes_hint)
            val shape = RoundedCornerShape(14.dp)
            Box(Modifier.fillMaxWidth().padding(12.dp)) {
                BasicTextField(
                    value = customInput,
                    onValueChange = { raw ->
                        customInput = raw
                        if (raw.isNotEmpty()) selectedPreset = null
                        invalid = false
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    textStyle = TextStyle(color = Ink, fontSize = 15.sp),
                    cursorBrush = SolidColor(Accent),
                    modifier = Modifier.fillMaxWidth().semanticsLabel(hint),
                    decorationBox = { inner ->
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 46.dp)
                                .background(PaperTop, shape)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (customInput.isEmpty()) Text(hint, color = Muted, fontSize = 15.sp)
                            inner()
                        }
                    },
                )
            }
        }
        if (invalid) {
            Text(stringResource(R.string.qr_bot_invalid_minutes), color = Danger, fontSize = 12.sp)
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            QrBotFullWidthAction(
                label = stringResource(R.string.elym_cancel),
                primary = false,
                enabled = true,
                modifier = Modifier.weight(1f),
                onClick = onDismiss,
            )
            QrBotFullWidthAction(
                label = confirmLabel,
                primary = true,
                enabled = enabled,
                modifier = Modifier.weight(1f),
                onClick = {
                    val value = selectedPreset?.toLong()
                        ?: customInput.trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toLongOrNull()
                    if (value == null || value !in 1L..999_999L) {
                        invalid = true
                    } else {
                        onConfirm(value)
                    }
                },
            )
        }
    }
}

@Composable
private fun QrBotHeroIcon() {
    Box(
        Modifier
            .size(53.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(Brush.linearGradient(listOf(Accent.copy(alpha = 0.85f), Accent))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.elym_platform),
            contentDescription = null,
            modifier = Modifier.size(30.dp),
            tint = AccentInk,
        )
    }
}

@Composable
private fun QrBotAllowlistSummaryRow(
    count: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Group {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 63.dp)
                .clickable(
                    enabled = enabled,
                    indication = ripple(bounded = true),
                    interactionSource = remember { MutableInteractionSource() },
                    role = Role.Button,
                    onClick = onClick,
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(34.dp).background(Soft, RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.elym_person), null, Modifier.size(18.dp), tint = Accent)
            }
            Text(
                text = stringResource(R.string.qr_bot_allowlist),
                modifier = Modifier.weight(1f),
                color = Ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = pluralStringResource(R.plurals.qr_bot_selected_count, count, count),
                color = Muted,
                fontSize = 13.sp,
                maxLines = 1,
                textAlign = TextAlign.End,
            )
            Icon(painterResource(R.drawable.elym_chevron), null, Modifier.size(15.dp), tint = Muted)
        }
    }
}

@Composable
private fun QrBotSwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .padding(horizontal = 14.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            color = Ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
        RightAlignedSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            contentDescription = label,
            enabled = enabled,
        )
    }
}

@Composable
private fun QrBotFullWidthAction(
    label: String,
    primary: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    val bg = when {
        danger -> Danger
        primary -> Accent
        else -> Soft
    }
    val fg = when {
        danger -> ElymColors.onDanger
        primary -> AccentInk
        else -> Accent
    }
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(bg.copy(alpha = if (enabled) 1f else 0.55f))
            .clickable(
                enabled = enabled,
                indication = ripple(bounded = true),
                interactionSource = remember { MutableInteractionSource() },
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = fg, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun PlatformPrivateMode.qrBotLabelRes(): Int = when (this) {
    PlatformPrivateMode.OWNER_ONLY -> R.string.qr_bot_owner_only
    PlatformPrivateMode.ALLOWLIST -> R.string.qr_bot_allowlist
    PlatformPrivateMode.ALL -> R.string.qr_bot_everyone
    PlatformPrivateMode.DISABLED -> R.string.qr_bot_closed
}

private fun PlatformUiFailure.qrBotErrorRes(): Int = when (this) {
    PlatformUiFailure.UnauthorizedSession, PlatformUiFailure.PluginUnavailable -> R.string.pa_unavailable
    PlatformUiFailure.RuntimeFailure -> R.string.pa_failed
    PlatformUiFailure.LoginFailed -> R.string.qr_bot_login_failed
    PlatformUiFailure.InvalidBinding -> R.string.pa_owner_operation_failed
    PlatformUiFailure.SettingsUnavailable -> R.string.pa_unavailable
    PlatformUiFailure.SettingsConflict -> R.string.elym_failed
}

@Composable
private fun qrBotHostingSummary(hosting: PlatformHostingSettings): String = when (hosting.mode) {
    PlatformHostingMode.TIME_WINDOW -> formatQrBotWindow(hosting.windowStart, hosting.windowEnd)
    PlatformHostingMode.AFTER_TIMEOUT -> {
        val minutes = (hosting.replyDelayMillis / 60_000L).coerceAtLeast(1L).toInt()
        stringResource(R.string.qr_bot_wait_summary, minutes)
    }
    PlatformHostingMode.MANUAL, PlatformHostingMode.ALWAYS -> stringResource(R.string.pa_always)
}

@Composable
private fun formatQrBotWindow(start: LocalTime, end: LocalTime): String {
    val fmt = remember { DateTimeFormatter.ofPattern("HH:mm") }
    val from = start.format(fmt)
    val to = if (end < start) stringResource(R.string.pa_tomorrow, end.format(fmt)) else end.format(fmt)
    return stringResource(R.string.pa_range, from, to)
}

private fun formatQrBotDateTime(epochMillis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(epochMillis))

internal fun parseQrBotTime(raw: String): LocalTime? {
    val trimmed = raw.trim()
    val parts = trimmed.split(':')
    if (parts.size != 2) return null
    val hour = parts[0].takeIf { it.length in 1..2 && it.all(Char::isDigit) }?.toIntOrNull() ?: return null
    val minute = parts[1].takeIf { it.length == 2 && it.all(Char::isDigit) }?.toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return LocalTime.of(hour, minute)
}
