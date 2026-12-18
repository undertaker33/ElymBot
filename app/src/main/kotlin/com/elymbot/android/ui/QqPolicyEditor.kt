package com.elymbot.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.R
import com.elymbot.android.session.toPlatformAdmissionRules
import com.elymbot.core.contract.QqDirectoryFailure
import com.elymbot.core.contract.QqDirectoryResult
import com.elymbot.core.contract.QqGroupMember
import com.elymbot.core.contract.QqPlatformRateLimitSettings
import com.elymbot.core.contract.QqPlatformRateLimitStrategy
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsRejection
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.semantics.Role
import com.elymbot.android.session.PlatformAdmissionRules
import com.elymbot.android.session.PlatformRateLimitSettings
import com.elymbot.android.session.PlatformRateLimitStrategy

@Composable
internal fun QqRulesScreen(
    model: ElymBotViewModel,
    sessionId: String?,
    connection: PlatformConnectionState?,
    current: Boolean,
    back: () -> Unit,
    accountState: PlatformAccountUiState?,
    tools: Boolean = false,
) {
    if (tools && accountState != null && sessionId != null) {
        key(sessionId, accountState.installation, accountState.accountId) {
            QqToolsPage(model, sessionId, accountState, current, back)
        }
        return
    }
    val policy = accountState?.policy
    if (accountState == null || policy == null || sessionId == null || connection?.enabled != true ||
        connection.availability != PlatformAvailability.Active
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back)
                Text(stringResource(if (tools) R.string.tp_title else R.string.pa_rules), Modifier.semantics { heading() }, fontWeight = FontWeight.Bold, fontSize = 20.sp, color = Ink)
            }
            EmptyMessage(stringResource(R.string.elym_qq_settings_unavailable), R.drawable.elym_sliders)
        }
        return
    }

    key(sessionId, accountState.installation, accountState.editingAccountId) {
        var original by remember { mutableStateOf(policy.settings.rules.qqSnapshot(policy.revision)) }
        val latest by rememberUpdatedState(accountState)
        var working by remember { mutableStateOf(false) }
        var failure by remember { mutableStateOf<PlatformUiFailure?>(null) }
        var rejection by remember { mutableStateOf<QqPlatformSettingsRejection?>(null) }
        QqPolicyPage(
            original = original,
            commands = policy.settings.rules,
            busy = working,
            failure = failure,
            rejection = rejection,
            back = back,
            directoryUpdates = remember(model.service) { model.service.qqObservedCandidatesVersion },
            directoryAccount = accountState.accountId,
            loadUsers = { model.service.listQqObservedUsers(sessionId) },
            loadFriends = { model.service.listQqFriends(sessionId) },
            loadGroups = { model.service.listQqGroups(sessionId) },
            loadGroupMembers = { groupId -> model.service.listQqGroupMembers(sessionId, groupId) },
        ) { revision, draft, commands ->
            if (current) {
                failure = null
                rejection = null
                working = true
                try {
                    val previous = policy.settings.rules
                    val rules = draft.toPlatformAdmissionRules().copy(
                        commandsTrigger = commands.commandsTrigger,
                        commandsAdminOnly = commands.commandsAdminOnly,
                        replyWhenPermissionDenied = commands.replyWhenPermissionDenied,
                        groupMentionTriggers = previous.groupMentionTriggers,
                        communityUsers = previous.communityUsers,
                    )
                    val saved = model.service.savePlatformAccountSettings(
                        sessionId, accountState.installation, accountState.editingAccountId, revision, policy.settings.copy(rules = rules),
                    )
                    val result = when (saved) {
                        PlatformUiActionResult.Completed -> QqPlatformSettingsUiResult.Saved(QqPlatformSettingsSnapshot(revision + 1, draft))
                        is PlatformUiActionResult.Rejected -> {
                            val live = if (saved.reason == PlatformUiFailure.SettingsConflict) {
                                kotlinx.coroutines.withTimeoutOrNull(1500L) {
                                    snapshotFlow { latest.policy }.first { it != null && it.revision != revision }
                                }
                            } else null
                            if (saved.reason == PlatformUiFailure.SettingsConflict && live != null && live.revision != revision) {
                                QqPlatformSettingsUiResult.Conflict(live.settings.rules.qqSnapshot(live.revision))
                            } else QqPlatformSettingsUiResult.Rejected(saved.reason)
                        }
                    }
                    when (result) {
                        is QqPlatformSettingsUiResult.Saved -> original = result.snapshot
                        is QqPlatformSettingsUiResult.Conflict -> {
                            original = result.current
                            failure = PlatformUiFailure.SettingsConflict
                        }
                        is QqPlatformSettingsUiResult.Rejected -> {
                            failure = result.reason
                            rejection = result.rejection
                        }
                    }
                    result
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failure = PlatformUiFailure.RuntimeFailure
                    QqPlatformSettingsUiResult.Rejected(PlatformUiFailure.RuntimeFailure)
                } finally {
                    working = false
                }
            } else {
                QqPlatformSettingsUiResult.Rejected(PlatformUiFailure.UnauthorizedSession)
            }
        }
    }
}

private fun PlatformAdmissionRules.qqSnapshot(revision: Long) = QqPlatformSettingsSnapshot(
    revision,
    QqPlatformSettings(
        commandAliases = commandAliases,
        privateRateLimit = privateRateLimit?.qqRateLimit(),
        groupRateLimit = groupRateLimit?.qqRateLimit(),
        ignoreAtAllEventEnabled = !groupMentionAllTriggers,
        whitelistEnabled = whitelistEnabled,
        allowedUserIds = users,
        allowedPrivateUserIds = privateUsers,
        allowedGroupIds = groups.mapTo(mutableSetOf()) { it.removePrefix("group:") },
        allowedGroupMembers = groupMembers.mapTo(mutableSetOf()) { QqGroupMember(it.actorId, it.groupId.removePrefix("group:")) },
        adminUserIds = administrators,
        adminPrivateBypassWhitelistEnabled = administratorPrivateBypass,
        adminGroupBypassWhitelistEnabled = administratorGroupBypass,
        publicGroupHistoryGroupIds = publicGroupHistory.mapTo(mutableSetOf()) { it.removePrefix("group:") },
        privateChatRequiresWakeWord = privateWakeRequired,
        wakeWords = wakeWords,
        wakeWordsAdminOnlyEnabled = administratorWakeOnly,
        replyOnAtOnlyEnabled = mentionOnlyTriggers,
        keywordDetectionEnabled = blockedPatterns.isNotEmpty(),
        keywordPatterns = blockedPatterns,
    ),
)

private fun PlatformRateLimitSettings.qqRateLimit() = QqPlatformRateLimitSettings(
    windowMillis, maxMessages,
    when (strategy) {
        PlatformRateLimitStrategy.DROP -> QqPlatformRateLimitStrategy.DROP
        PlatformRateLimitStrategy.STASH -> QqPlatformRateLimitStrategy.STASH
    },
    maxStashedMessages, maxStashAgeMillis,
)

private sealed interface QqPolicySaveCommand {
    data object Changed : QqPolicySaveCommand
    data class Drain(val completion: CompletableDeferred<Boolean>) : QqPolicySaveCommand
}

private enum class QqPolicyTab(val label: Int) {
    Access(R.string.qr_access),
    Wake(R.string.qr_wake),
    History(R.string.qr_history),
    RateLimit(R.string.qr_rate),
}

internal data class QqHelpTopic(
    val titleRes: Int,
    val bodyRes: Int,
    val qqOnly: Boolean,
)

private enum class DirectoryTarget {
    AllowedSenders,
    AllowedPrivate,
    AllowedGroups,
    AllowedGroupMembers,
    Admins,
    PublicHistoryGroups,
}

@Composable
internal fun QqPolicyPage(
    original: QqPlatformSettingsSnapshot,
    busy: Boolean,
    failure: PlatformUiFailure?,
    rejection: QqPlatformSettingsRejection?,
    back: () -> Unit,
    directoryUpdates: StateFlow<Long>?,
    directoryAccount: String?,
    loadUsers: suspend () -> QqDirectoryResult,
    loadFriends: suspend () -> QqDirectoryResult,
    loadGroups: suspend () -> QqDirectoryResult,
    loadGroupMembers: suspend (String) -> QqDirectoryResult,
    commands: PlatformAdmissionRules,
    save: suspend (Long, QqPlatformSettings, PlatformAdmissionRules) -> QqPlatformSettingsUiResult,
) {
    val latestBack by rememberUpdatedState(back)
    val requestExit = remember { mutableStateOf<() -> Unit>({ latestBack() }) }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), { requestExit.value() })
            Text(
                stringResource(R.string.pa_rules),
                Modifier.semantics { heading() },
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                color = Ink,
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .then(LocalPageBodyMotion.current)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 4.dp),
        ) {
            QqPolicyFormContent(
                original = original,
                busy = busy,
                failure = failure,
                rejection = rejection,
                dismiss = back,
                directoryUpdates = directoryUpdates,
                directoryAccount = directoryAccount,
                loadUsers = loadUsers,
                loadFriends = loadFriends,
                loadGroups = loadGroups,
                loadGroupMembers = loadGroupMembers,
                commands = commands,
                save = save,
                requestExit = requestExit,
                onDismissAllowedChanged = {},
            )
        }
    }
}

@Composable
internal fun QqPolicyEditor(
    original: QqPlatformSettingsSnapshot,
    busy: Boolean,
    failure: PlatformUiFailure?,
    dismiss: () -> Unit,
    rejection: QqPlatformSettingsRejection? = null,
    loadFriends: suspend () -> QqDirectoryResult = { QqDirectoryResult.Failed(QqDirectoryFailure.UNSUPPORTED) },
    loadGroups: suspend () -> QqDirectoryResult = { QqDirectoryResult.Failed(QqDirectoryFailure.UNSUPPORTED) },
    loadGroupMembers: suspend (String) -> QqDirectoryResult = { QqDirectoryResult.Failed(QqDirectoryFailure.UNSUPPORTED) },
    save: suspend (Long, QqPlatformSettings) -> QqPlatformSettingsUiResult,
) {
    var canDismiss by remember { mutableStateOf(true) }
    val latestDismiss by rememberUpdatedState(dismiss)
    val requestExit = remember { mutableStateOf<() -> Unit>({ latestDismiss() }) }
    Sheet(
        stringResource(R.string.pa_rules),
        { requestExit.value() },
        maxContentHeightFraction = 0.9f,
        deliberateSwipe = true,
        canDismiss = canDismiss,
    ) {
        QqPolicyFormContent(
            original = original,
            busy = busy,
            failure = failure,
            rejection = rejection,
            dismiss = dismiss,
            directoryUpdates = null,
            directoryAccount = null,
            loadUsers = loadFriends,
            loadFriends = loadFriends,
            loadGroups = loadGroups,
            loadGroupMembers = loadGroupMembers,
            commands = null,
            save = { revision, draft, _ -> save(revision, draft) },
            requestExit = requestExit,
            onDismissAllowedChanged = { canDismiss = it },
        )
    }
}

@Composable
private fun QqPolicyFormContent(
    original: QqPlatformSettingsSnapshot,
    busy: Boolean,
    failure: PlatformUiFailure?,
    rejection: QqPlatformSettingsRejection?,
    dismiss: () -> Unit,
    directoryUpdates: StateFlow<Long>?,
    directoryAccount: String?,
    loadUsers: suspend () -> QqDirectoryResult,
    loadFriends: suspend () -> QqDirectoryResult,
    loadGroups: suspend () -> QqDirectoryResult,
    loadGroupMembers: suspend (String) -> QqDirectoryResult,
    commands: PlatformAdmissionRules?,
    save: suspend (Long, QqPlatformSettings, PlatformAdmissionRules) -> QqPlatformSettingsUiResult,
    requestExit: MutableState<() -> Unit>,
    onDismissAllowedChanged: (Boolean) -> Unit,
) {
    val liveCommands by rememberUpdatedState(commands)
    var savedCommands by remember { mutableStateOf(commands ?: PlatformAdmissionRules()) }
    var commandDraft by remember { mutableStateOf(savedCommands) }
    val initial = remember { original.settings }
    var currentSnapshot by remember { mutableStateOf(original) }
    var draft by remember { mutableStateOf(initial) }
    var invalidFields by remember { mutableStateOf(emptySet<Int>()) }
    var draftVersion by remember { mutableLongStateOf(0L) }
    var completedVersion by remember { mutableLongStateOf(0L) }
    var rejectedVersion by remember { mutableLongStateOf(-1L) }
    var editReloadKey by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var exitPending by remember { mutableStateOf(false) }
    var selectedTab by rememberSaveable { mutableStateOf(QqPolicyTab.Access) }
    var activePicker by remember { mutableStateOf<DirectoryTarget?>(null) }
    var helpTopic by remember { mutableStateOf<QqHelpTopic?>(null) }

    val latestBusy by rememberUpdatedState(busy)
    val latestSave by rememberUpdatedState(save)
    val latestDismiss by rememberUpdatedState(dismiss)
    val latestDismissAllowedChanged by rememberUpdatedState(onDismissAllowedChanged)
    val saveCommands = remember { Channel<QqPolicySaveCommand>(Channel.UNLIMITED) }
    val scope = rememberCoroutineScope()

    fun updateDismissAllowed() {
        latestDismissAllowedChanged(draft == currentSnapshot.settings && commandDraft == savedCommands && !saving)
    }

    fun changeDraft(value: QqPlatformSettings, nextCommands: PlatformAdmissionRules = commandDraft) {
        if (value != draft || commandDraft != nextCommands) {
            commandDraft = nextCommands
            draft = value
            draftVersion += 1
            updateDismissAllowed()
            saveCommands.trySend(QqPolicySaveCommand.Changed)
        }
    }

    val safeExit = remember(saveCommands, scope) {
        {
            if (!exitPending) {
                if (!saving && (invalidFields.isNotEmpty() || rejectedVersion == draftVersion)) {
                    latestDismiss()
                } else {
                    exitPending = true
                    updateDismissAllowed()
                    val completion = CompletableDeferred<Boolean>()
                    if (saveCommands.trySend(QqPolicySaveCommand.Drain(completion)).isFailure) {
                        exitPending = false
                    } else {
                        scope.launch {
                            val saved = completion.await()
                            exitPending = false
                            if (saved) latestDismiss()
                        }
                    }
                }
            }
        }
    }

    SideEffect { requestExit.value = safeExit }
    val canDismiss = draft == currentSnapshot.settings && commandDraft == savedCommands && !saving
    SideEffect { latestDismissAllowedChanged(canDismiss) }
    BackHandler(enabled = !canDismiss, onBack = safeExit)

    LaunchedEffect(saveCommands) {
        suspend fun drain(): Boolean {
            while (true) {
                val version = draftVersion
                val target = draft
                val targetCommands = commandDraft
                val base = currentSnapshot
                if (target == base.settings && targetCommands == savedCommands) {
                    completedVersion = maxOf(completedVersion, version)
                    updateDismissAllowed()
                    return true
                }
                if (invalidFields.isNotEmpty()) return false
                if (version <= completedVersion) return rejectedVersion != version
                snapshotFlow { latestBusy }.first { !it }
                if (draftVersion != version || draft != target || invalidFields.isNotEmpty()) {
                    continue
                }
                saving = true
                updateDismissAllowed()
                val result = try {
                    latestSave(base.revision, target, targetCommands)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    QqPlatformSettingsUiResult.Rejected(PlatformUiFailure.RuntimeFailure)
                } finally {
                    saving = false
                }
                completedVersion = maxOf(completedVersion, version)
                when (result) {
                    is QqPlatformSettingsUiResult.Saved -> {
                        rejectedVersion = -1L
                        savedCommands = targetCommands
                        currentSnapshot = result.snapshot
                        if (draftVersion == version && draft == target) {
                            draft = result.snapshot.settings
                        }
                        updateDismissAllowed()
                        if (draftVersion > completedVersion && (draft != currentSnapshot.settings || commandDraft != savedCommands)) {
                            continue
                        }
                        completedVersion = maxOf(completedVersion, draftVersion)
                        return true
                    }
                    is QqPlatformSettingsUiResult.Conflict -> {
                        savedCommands = liveCommands ?: savedCommands
                        commandDraft = savedCommands
                        currentSnapshot = result.current
                        draft = result.current.settings
                        draftVersion += 1
                        completedVersion = draftVersion
                        rejectedVersion = -1L
                        invalidFields = emptySet()
                        editReloadKey += 1
                        updateDismissAllowed()
                        return false
                    }
                    is QqPlatformSettingsUiResult.Rejected -> {
                        rejectedVersion = version
                        updateDismissAllowed()
                        return false
                    }
                }
            }
        }

        for (command in saveCommands) {
            when (command) {
                QqPolicySaveCommand.Changed -> drain()
                is QqPolicySaveCommand.Drain -> command.completion.complete(drain())
            }
        }
    }

    fun validity(field: Int, valid: Boolean) {
        invalidFields = if (valid) invalidFields - field else invalidFields + field
    }

    RuleTabs(QqPolicyTab.entries, selectedTab, { stringResource(it.label) }) { selectedTab = it }

    when (selectedTab) {
        QqPolicyTab.Access -> {
            Section(
                title = stringResource(R.string.elym_qq_sec_basic_access),
                helpAction = { helpTopic = QqHelpTopic(R.string.elym_qq_sec_basic_access, R.string.qr_access_help, false) },
            ) {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    PolicySwitch(R.string.elym_qq_ignore_self, checked = true, enabled = false) {}
                    HorizontalDivider(color = Line)
                    PolicySwitch(R.string.elym_qq_allow_list, draft.whitelistEnabled) {
                        changeDraft(draft.copy(whitelistEnabled = it))
                    }
                }
            }
            Section(
                title = stringResource(R.string.qr_lists),
            ) {
                ListRow(
                    title = stringResource(R.string.elym_qq_allowed_senders),
                    icon = R.drawable.elym_person,
                    onClick = { activePicker = DirectoryTarget.AllowedSenders },
                    subtitle = stringResource(R.string.elym_qq_dir_selected_count, draft.allowedUserIds.size),
                    helpAction = {
                        helpTopic = QqHelpTopic(R.string.elym_qq_allowed_senders, R.string.elym_help_allowed_senders, false)
                    },
                )
                HorizontalDivider(color = Line)
                ListRow(
                    title = stringResource(R.string.elym_qq_allowed_private),
                    icon = R.drawable.elym_person,
                    onClick = { activePicker = DirectoryTarget.AllowedPrivate },
                    subtitle = stringResource(R.string.elym_qq_dir_selected_count, draft.allowedPrivateUserIds.size),
                    helpAction = {
                        helpTopic = QqHelpTopic(R.string.elym_qq_allowed_private, R.string.elym_help_allowed_private, false)
                    },
                )
                HorizontalDivider(color = Line)
                ListRow(
                    title = stringResource(R.string.elym_qq_allowed_groups),
                    icon = R.drawable.elym_platform,
                    onClick = { activePicker = DirectoryTarget.AllowedGroups },
                    subtitle = stringResource(R.string.elym_qq_dir_selected_count, draft.allowedGroupIds.size),
                )
                HorizontalDivider(color = Line)
                ListRow(
                    title = stringResource(R.string.elym_qq_group_members),
                    icon = R.drawable.elym_person,
                    onClick = { activePicker = DirectoryTarget.AllowedGroupMembers },
                    subtitle = stringResource(R.string.elym_qq_dir_selected_count, draft.allowedGroupMembers.size),
                    helpAction = {
                        helpTopic = QqHelpTopic(R.string.elym_qq_group_members, R.string.elym_help_allowed_group_members, false)
                    },
                )
                HorizontalDivider(color = Line)
                ListRow(
                    title = stringResource(R.string.elym_qq_admins),
                    icon = R.drawable.elym_person,
                    onClick = { activePicker = DirectoryTarget.Admins },
                    subtitle = stringResource(R.string.elym_qq_dir_selected_count, draft.adminUserIds.size),
                )
            }
            if (commands != null) {
                Section(stringResource(R.string.qr_commands)) {
                    Column(Modifier.padding(horizontal = 14.dp)) {
                        PolicySwitch(R.string.qq_commands_enabled, commandDraft.commandsTrigger) {
                            changeDraft(draft, commandDraft.copy(commandsTrigger = it))
                        }
                        HorizontalDivider(color = Line)
                        PolicySwitch(R.string.elym_qq_plugin_commands_admin_only, commandDraft.commandsAdminOnly, commandDraft.commandsTrigger) {
                            changeDraft(draft, commandDraft.copy(commandsAdminOnly = it))
                        }
                        HorizontalDivider(color = Line)
                        PolicySwitch(
                            R.string.elym_qq_reply_permission_denied, commandDraft.replyWhenPermissionDenied,
                            enabled = commandDraft.commandsTrigger,
                            helpAction = { helpTopic = QqHelpTopic(R.string.elym_qq_reply_permission_denied, R.string.elym_help_cmd_deny, false) },
                        ) { changeDraft(draft, commandDraft.copy(replyWhenPermissionDenied = it)) }
                    }
                }
            }
            Section(
                title = stringResource(R.string.elym_qq_command_aliases),
                helpAction = {
                    helpTopic = QqHelpTopic(R.string.elym_qq_command_aliases, R.string.elym_help_command_aliases, false)
                },
            ) {
                CommandAliasEditor(
                    aliases = draft.commandAliases,
                    onChange = { changeDraft(draft.copy(commandAliases = it)) },
                )
            }
            Section(stringResource(R.string.elym_qq_admins)) {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    PolicySwitch(
                        label = R.string.elym_qq_admin_group_bypass,
                        checked = draft.adminGroupBypassWhitelistEnabled,
                        helpAction = {
                            helpTopic = QqHelpTopic(R.string.elym_qq_admin_group_bypass, R.string.elym_help_admin_group_bypass, false)
                        },
                    ) { changeDraft(draft.copy(adminGroupBypassWhitelistEnabled = it)) }
                    HorizontalDivider(color = Line)
                    PolicySwitch(
                        label = R.string.elym_qq_admin_private_bypass,
                        checked = draft.adminPrivateBypassWhitelistEnabled,
                        helpAction = {
                            helpTopic = QqHelpTopic(R.string.elym_qq_admin_private_bypass, R.string.elym_help_admin_private_bypass, false)
                        },
                    ) { changeDraft(draft.copy(adminPrivateBypassWhitelistEnabled = it)) }
                }
            }
            Section(
                title = stringResource(R.string.elym_qq_sec_qq_access),
            ) {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    PolicySwitch(R.string.elym_qq_ignore_at_all, draft.ignoreAtAllEventEnabled) {
                        changeDraft(draft.copy(ignoreAtAllEventEnabled = it))
                    }
                }
            }
        }

        QqPolicyTab.Wake -> {
            Section(
                title = stringResource(R.string.qr_wake_rules),
            ) {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    PolicySwitch(R.string.elym_qq_private_wake, draft.privateChatRequiresWakeWord) {
                        changeDraft(draft.copy(privateChatRequiresWakeWord = it))
                    }
                    HorizontalDivider(color = Line)
                    PolicySwitch(R.string.elym_qq_admin_wake, draft.wakeWordsAdminOnlyEnabled) {
                        changeDraft(draft.copy(wakeWordsAdminOnlyEnabled = it))
                    }
                    HorizontalDivider(color = Line)
                    PolicySwitch(R.string.elym_qq_keyword_detection, draft.keywordDetectionEnabled) {
                        changeDraft(draft.copy(keywordDetectionEnabled = it))
                    }
                    HorizontalDivider(color = Line)
                    PolicySwitch(
                        label = R.string.elym_qq_group_at,
                        checked = draft.replyOnAtOnlyEnabled,
                        helpAction = {
                            helpTopic = QqHelpTopic(R.string.elym_qq_group_at, R.string.elym_help_reply_at_only, true)
                        },
                    ) { changeDraft(draft.copy(replyOnAtOnlyEnabled = it)) }
                }
            }
            Section(
                title = stringResource(R.string.elym_qq_wake_words),
            ) {
                WordChipEditor(
                    words = draft.wakeWords,
                    placeholder = R.string.elym_qq_hint_wake,
                    onChange = { changeDraft(draft.copy(wakeWords = it)) },
                )
            }
            if (draft.keywordDetectionEnabled) Section(
                title = stringResource(R.string.elym_qq_keyword_patterns),
                helpAction = {
                    helpTopic = QqHelpTopic(R.string.elym_qq_keyword_patterns, R.string.elym_help_keyword_patterns, false)
                },
            ) {
                WordChipEditor(
                    words = draft.keywordPatterns,
                    placeholder = R.string.elym_qq_hint_pattern,
                    onChange = { changeDraft(draft.copy(keywordPatterns = it)) },
                )
            }
        }

        QqPolicyTab.History -> {
            Section(
                title = stringResource(R.string.qr_group_history),
                helpAction = {
                    helpTopic = QqHelpTopic(R.string.elym_qq_public_history_groups, R.string.elym_help_public_history, false)
                },
            ) {
                ListRow(
                    title = stringResource(R.string.elym_qq_public_history_groups),
                    icon = R.drawable.elym_chat,
                    onClick = { activePicker = DirectoryTarget.PublicHistoryGroups },
                    subtitle = stringResource(R.string.elym_qq_dir_selected_count, draft.publicGroupHistoryGroupIds.size),
                )
                HorizontalDivider(color = Line)
                AccountLine(R.string.qr_fetch_limit, stringResource(R.string.qr_history_count, QqHistoryFetchLimit))
                HorizontalDivider(color = Line)
                AccountLine(R.string.qr_boundary, stringResource(R.string.qr_latest_own))
            }

        }

        QqPolicyTab.RateLimit -> {
            Section(
                title = stringResource(R.string.elym_qq_private_rate),
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    key("private-rate" to editReloadKey) {
                        QqRateLimitEditor(
                            title = R.string.elym_qq_private_rate,
                            original = draft.privateRateLimit,
                            onHelpStash = {
                                helpTopic = QqHelpTopic(R.string.elym_qq_rate_stash, R.string.elym_help_rate_stash, false)
                            },
                        ) { value, valid ->
                            validity(R.string.elym_qq_private_rate, valid)
                            if (valid) changeDraft(draft.copy(privateRateLimit = value))
                        }
                    }
                }
            }
            Section(
                title = stringResource(R.string.elym_qq_group_rate),
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    key("group-rate" to editReloadKey) {
                        QqRateLimitEditor(
                            title = R.string.elym_qq_group_rate,
                            original = draft.groupRateLimit,
                            onHelpStash = {
                                helpTopic = QqHelpTopic(R.string.elym_qq_rate_stash, R.string.elym_help_rate_stash, false)
                            },
                        ) { value, valid ->
                            validity(R.string.elym_qq_group_rate, valid)
                            if (valid) changeDraft(draft.copy(groupRateLimit = value))
                        }
                    }
                }
            }
        }
    }

    val issue = qqPolicyIssueLabel(invalidFields, failure, rejection)
    if (issue != null) {
        Text(stringResource(issue), color = Danger, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }



    if (activePicker != null) key(directoryAccount, activePicker) {
        val directoryVersion = directoryUpdates?.collectAsStateWithLifecycle()?.value ?: 0L
        when (activePicker) {
            DirectoryTarget.AllowedSenders -> QqDirectoryIdPickerSheet(
                directoryVersion = directoryVersion,
                title = stringResource(R.string.elym_qq_allowed_senders),
                initialSelected = draft.allowedUserIds,
                manualPlaceholder = R.string.elym_qq_dir_search_or_add_user,
                loadCandidates = loadUsers,
                onDismiss = { activePicker = null },
                onConfirm = { changeDraft(draft.copy(allowedUserIds = it)); activePicker = null },
            )
            DirectoryTarget.AllowedPrivate -> QqDirectoryIdPickerSheet(
                directoryVersion = directoryVersion,
                title = stringResource(R.string.elym_qq_allowed_private),
                initialSelected = draft.allowedPrivateUserIds,
                manualPlaceholder = R.string.elym_qq_dir_search_or_add_user,
                loadCandidates = loadFriends,
                onDismiss = { activePicker = null },
                onConfirm = { changeDraft(draft.copy(allowedPrivateUserIds = it)); activePicker = null },
            )
            DirectoryTarget.AllowedGroups -> QqDirectoryIdPickerSheet(
                directoryVersion = directoryVersion,
                title = stringResource(R.string.elym_qq_allowed_groups),
                initialSelected = draft.allowedGroupIds,
                manualPlaceholder = R.string.elym_qq_dir_search_or_add_group,
                loadCandidates = loadGroups,
                onDismiss = { activePicker = null },
                onConfirm = { changeDraft(draft.copy(allowedGroupIds = it)); activePicker = null },
            )
            DirectoryTarget.AllowedGroupMembers -> QqDirectoryGroupMemberPickerSheet(
                directoryVersion = directoryVersion,
                title = stringResource(R.string.elym_qq_group_members),
                initialSelected = draft.allowedGroupMembers,
                loadGroups = loadGroups,
                loadGroupMembers = loadGroupMembers,
                onDismiss = { activePicker = null },
                onConfirm = { changeDraft(draft.copy(allowedGroupMembers = it)); activePicker = null },
            )
            DirectoryTarget.Admins -> QqDirectoryIdPickerSheet(
                directoryVersion = directoryVersion,
                title = stringResource(R.string.elym_qq_admins),
                initialSelected = draft.adminUserIds,
                manualPlaceholder = R.string.elym_qq_dir_search_or_add_user,
                loadCandidates = loadUsers,
                onDismiss = { activePicker = null },
                onConfirm = { changeDraft(draft.copy(adminUserIds = it)); activePicker = null },
            )
            DirectoryTarget.PublicHistoryGroups -> QqDirectoryIdPickerSheet(
                directoryVersion = directoryVersion,
                title = stringResource(R.string.elym_qq_public_history_groups),
                initialSelected = draft.publicGroupHistoryGroupIds,
                manualPlaceholder = R.string.elym_qq_dir_search_or_add_group,
                loadCandidates = loadGroups,
                onDismiss = { activePicker = null },
                onConfirm = { changeDraft(draft.copy(publicGroupHistoryGroupIds = it)); activePicker = null },
            )
            null -> Unit
        }
    }

    helpTopic?.let { topic ->
        ConfigHelpDialog(
            title = stringResource(topic.titleRes),
            qqOnly = topic.qqOnly,
            body = stringResource(topic.bodyRes),
            onDismiss = { helpTopic = null },
        )
    }
}

internal fun qqPolicyIssueLabel(
    invalidFields: Set<Int>,
    failure: PlatformUiFailure?,
    rejection: QqPlatformSettingsRejection?,
): Int? = when {
    invalidFields.isNotEmpty() -> R.string.elym_invalid_input
    rejection != null -> rejection.label
    failure == PlatformUiFailure.InvalidBinding -> R.string.elym_invalid_input
    failure != null -> failure.label
    else -> null
}

internal val QqPlatformSettingsRejection.label: Int
    get() = when (this) {
        QqPlatformSettingsRejection.INVALID_SETTINGS -> R.string.elym_qq_reject_invalid_settings
        QqPlatformSettingsRejection.STORE_UNAVAILABLE -> R.string.elym_qq_reject_store_unavailable
        QqPlatformSettingsRejection.INVALID_KEYWORD_PATTERN -> R.string.elym_qq_reject_invalid_keyword
        QqPlatformSettingsRejection.INVALID_COMMAND_ALIAS -> R.string.elym_qq_reject_invalid_alias
        QqPlatformSettingsRejection.INVALID_RATE_LIMIT -> R.string.elym_qq_reject_invalid_rate_limit
    }

@Composable
internal fun PolicySwitch(
    label: Int,
    checked: Boolean,
    enabled: Boolean = true,
    helpAction: (() -> Unit)? = null,
    onChange: (Boolean) -> Unit,
) {
    val text = stringResource(label)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 55.dp).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text, Modifier.weight(1f, fill = false), color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            if (helpAction != null) HelpIconButton(text, helpAction)
        }
        RightAlignedSwitch(
            checked = checked,
            onCheckedChange = onChange,
            contentDescription = text,
            enabled = enabled,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordChipEditor(
    words: List<String>,
    placeholder: Int,
    onChange: (List<String>) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (words.isEmpty()) {
            Text(stringResource(R.string.elym_qq_empty_words), color = Muted, fontSize = 13.sp)
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                words.forEachIndexed { index, word ->
                    RemovableSelectionChip(label = word) {
                        onChange(words.filterIndexed { i, _ -> i != index })
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Input(
                value = input,
                onChange = { input = it },
                hint = stringResource(placeholder),
                modifier = Modifier.weight(1f),
            )
            Action(
                label = stringResource(R.string.elym_qq_dir_add),
                onClick = {
                    val trimmed = input.trim()
                    if (trimmed.isNotEmpty()) {
                        onChange(words + trimmed)
                        input = ""
                    }
                },
                enabled = input.isNotBlank(),
            )
        }
    }
}

@Composable
private fun CommandAliasEditor(
    aliases: Map<String, String>,
    onChange: (Map<String, String>) -> Unit,
) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    var aliasInput by remember { mutableStateOf("") }
    var commandInput by remember { mutableStateOf("") }
    val alias = aliasInput.trimStart('/').lowercase()
    val command = commandInput.trimStart('/')
    val invalidAlias = aliasInput.isNotEmpty() && (
        alias.isEmpty() || aliasInput.length > 64 || alias in setOf("op", "deop", "wl", "dwl") ||
            aliases.keys.any { it != alias && it.trimStart('/').equals(alias, ignoreCase = true) }
    )
    val invalidCommand = commandInput.isNotEmpty() && (command.isEmpty() || commandInput.length > 64)
    Column(Modifier.fillMaxWidth()) {
        val entries = aliases.entries.toList()
        entries.forEachIndexed { index, (alias, command) ->
            if (index > 0) HorizontalDivider(color = Line)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("$alias=$command", Modifier.weight(1f), color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                RoundAction(R.drawable.elym_close, stringResource(R.string.elym_qq_remove_item), {
                    onChange(aliases - alias)
                })
            }
        }
        if (entries.isNotEmpty()) HorizontalDivider(color = Line)
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Input(
                value = aliasInput,
                onChange = { aliasInput = it.filterNot(Char::isWhitespace) },
                hint = stringResource(R.string.elym_qq_hint_alias),
                modifier = Modifier.weight(1f),
            )
            Input(
                value = commandInput,
                onChange = { commandInput = it.filterNot(Char::isWhitespace) },
                hint = stringResource(R.string.elym_qq_hint_command),
                modifier = Modifier.weight(1f),
            )
            Action(
                label = stringResource(R.string.elym_qq_dir_add),
                onClick = {
                    if (!invalidAlias && !invalidCommand && alias.isNotBlank() && command.isNotBlank()) {
                        focus.clearFocus()
                        onChange(aliases + (alias to command))
                        aliasInput = ""
                        commandInput = ""
                    }
                },
                enabled = !invalidAlias && !invalidCommand && alias.isNotBlank() && command.isNotBlank(),
            )
        }
        if (invalidAlias || invalidCommand) {
            Text(stringResource(R.string.elym_qq_reject_invalid_alias), color = Danger)
        }
    }
}

@Composable
private fun QqRateLimitEditor(
    title: Int,
    original: QqPlatformRateLimitSettings?,
    onHelpStash: () -> Unit,
    onChange: (QqPlatformRateLimitSettings?, Boolean) -> Unit,
) {
    val reduced = LocalReducedMotion.current
    var enabled by remember { mutableStateOf(original != null) }
    var window by remember { mutableStateOf(original?.windowMillis?.toString().orEmpty()) }
    var messages by remember { mutableStateOf(original?.maxMessages?.toString().orEmpty()) }
    var stash by remember { mutableStateOf(original?.strategy == QqPlatformRateLimitStrategy.STASH) }
    var capacity by remember { mutableStateOf(original?.maxStashedMessages?.toString().orEmpty()) }
    var age by remember { mutableStateOf(original?.maxStashAgeMillis?.toString().orEmpty()) }
    val change by rememberUpdatedState(onChange)
    LaunchedEffect(enabled, window, messages, stash, capacity, age) {
        if (!enabled) change(null, true)
        else {
            val duration = window.toLongOrNull()?.takeIf { it > 0 }
            val count = messages.toIntOrNull()?.takeIf { it > 0 }
            val limit = if (stash) capacity.toIntOrNull()?.takeIf { it > 0 } else original?.maxStashedMessages ?: 0
            val maxAge = if (stash) age.toLongOrNull()?.takeIf { it > 0 } else original?.maxStashAgeMillis ?: 1L
            val rule = if (duration != null && count != null && limit != null && maxAge != null) {
                QqPlatformRateLimitSettings(
                    duration,
                    count,
                    if (stash) QqPlatformRateLimitStrategy.STASH else QqPlatformRateLimitStrategy.DROP,
                    limit,
                    maxAge,
                )
            } else null
            val valid = rule != null && runCatching {
                QqPlatformSettings(privateRateLimit = rule).toPlatformAdmissionRules()
            }.isSuccess
            change(rule, valid)
        }
    }
    PolicySwitch(title, enabled) { enabled = it }
    AnimatedVisibility(
        visible = enabled,
        enter = if (reduced) EnterTransition.None else androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
        exit = if (reduced) ExitTransition.None else androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut(),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RateStepper(stringResource(R.string.elym_qq_rate_window), window, 1000L) { window = it }
            formatDurationHint(window.toLongOrNull())?.let { hint ->
                Text(hint, color = Muted, fontSize = 12.sp)
            }
            RateStepper(stringResource(R.string.elym_qq_rate_messages), messages, 1L) { messages = it }
            PolicySwitch(
                label = R.string.elym_qq_rate_stash,
                checked = stash,
                helpAction = onHelpStash,
            ) { stash = it }
            if (stash) {
                RateStepper(stringResource(R.string.elym_qq_rate_capacity), capacity, 1L) { capacity = it }
                RateStepper(stringResource(R.string.elym_qq_rate_max_age), age, 1000L) { age = it }
                formatDurationHint(age.toLongOrNull())?.let { hint ->
                    Text(hint, color = Muted, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun formatDurationHint(millis: Long?): String? {
    if (millis == null || millis <= 0L) return null
    val seconds = millis / 1000.0
    return if (seconds >= 60.0) {
        val minutes = seconds / 60.0
        val formatted = if (minutes % 1.0 == 0.0) minutes.toLong().toString() else String.format("%.1f", minutes)
        stringResource(R.string.elym_duration_minutes, formatted)
    } else {
        val formatted = if (seconds % 1.0 == 0.0) seconds.toLong().toString() else String.format("%.1f", seconds)
        stringResource(R.string.elym_duration_seconds, formatted)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> RuleTabs(items: List<T>, selected: T, label: @Composable (T) -> String, select: (T) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { item ->
            val active = item == selected
            Surface(
                shape = CircleShape,
                color = if (active) Accent else SurfaceColor,
                border = if (active) null else BorderStroke(1.dp, Line),
            ) {
                Text(
                    label(item),
                    Modifier.selectable(active, role = Role.Tab) { select(item) }.padding(horizontal = 15.dp, vertical = 9.dp),
                    color = if (active) AccentInk else Ink,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun RateStepper(label: String, value: String, step: Long, change: (String) -> Unit) {
    val number = value.toLongOrNull() ?: 0L
    HorizontalDivider(color = Line)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 55.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, Modifier.weight(1f), color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        RateButton(R.string.qr_minus, R.string.qr_decrease, label, number > 1) {
            change((number - step).coerceAtLeast(1).toString())
        }
        BasicTextField(
            value = value,
            onValueChange = { change(it.filter(Char::isDigit)) },
            modifier = Modifier.width(80.dp).semanticsLabel(label).padding(vertical = 10.dp),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            textStyle = TextStyle(color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
        )
        RateButton(R.string.qr_plus, R.string.qr_increase, label, number <= Long.MAX_VALUE - step) {
            change((number + step).toString())
        }
    }
}

@Composable
private fun RateButton(symbol: Int, action: Int, label: String, enabled: Boolean, click: () -> Unit) {
    Box(
        Modifier.size(34.dp).clip(CircleShape).background(Soft)
            .semanticsLabel(stringResource(action, label))
            .clickable(enabled = enabled, role = Role.Button, onClick = click),
        contentAlignment = Alignment.Center,
    ) {
        Text(stringResource(symbol), color = if (enabled) Accent else Muted, fontSize = 18.sp)
    }
}

// Fixed QQ history policy. QqOneBotHistoryTest checks the actual OneBot request.
internal const val QqHistoryFetchLimit = 50
