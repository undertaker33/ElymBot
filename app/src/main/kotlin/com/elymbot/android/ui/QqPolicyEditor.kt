package com.elymbot.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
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
import com.elymbot.core.contract.QqDirectoryFailure
import com.elymbot.core.contract.QqDirectoryResult
import com.elymbot.core.contract.QqGroupMember
import com.elymbot.core.contract.QqPlatformRateLimitSettings
import com.elymbot.core.contract.QqPlatformRateLimitStrategy
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsRejection
import com.elymbot.core.contract.QqPlatformSettingsSnapshot

private enum class QqPolicyTab(val label: Int) {
    Access(R.string.elym_qq_access),
    Wake(R.string.elym_qq_wake),
    History(R.string.elym_qq_tab_history),
    RateLimit(R.string.elym_qq_tab_rate),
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
    loadFriends: suspend () -> QqDirectoryResult,
    loadGroups: suspend () -> QqDirectoryResult,
    loadGroupMembers: suspend (String) -> QqDirectoryResult,
    save: (Long, QqPlatformSettings) -> Unit,
) {
    Column(Modifier.fillMaxSize().imePadding()) {
        Surface(color = ElymColors.glassSurface) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), { if (!busy) back() })
                Text(
                    stringResource(R.string.elym_qq_rules),
                    Modifier.semantics { heading() },
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp,
                    color = Ink,
                )
            }
        }
        HorizontalDivider(color = Line.copy(alpha = 0.7f))
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .then(LocalPageBodyMotion.current)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            QqPolicyFormContent(
                original = original,
                busy = busy,
                failure = failure,
                rejection = rejection,
                dismiss = back,
                loadFriends = loadFriends,
                loadGroups = loadGroups,
                loadGroupMembers = loadGroupMembers,
                save = save,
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
    save: (Long, QqPlatformSettings) -> Unit,
) {
    Sheet(
        stringResource(R.string.elym_qq_rules),
        { if (!busy) dismiss() },
        maxContentHeightFraction = 0.9f,
        deliberateSwipe = true,
    ) {
        QqPolicyFormContent(
            original = original,
            busy = busy,
            failure = failure,
            rejection = rejection,
            dismiss = dismiss,
            loadFriends = loadFriends,
            loadGroups = loadGroups,
            loadGroupMembers = loadGroupMembers,
            save = save,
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
    loadFriends: suspend () -> QqDirectoryResult,
    loadGroups: suspend () -> QqDirectoryResult,
    loadGroupMembers: suspend (String) -> QqDirectoryResult,
    save: (Long, QqPlatformSettings) -> Unit,
) {
    val initial = original.settings
    var draft by remember(original) { mutableStateOf(initial) }
    var invalidFields by remember(original) { mutableStateOf(emptySet<Int>()) }
    var selectedTab by rememberSaveable(original.revision) { mutableStateOf(QqPolicyTab.Access) }
    var activePicker by remember { mutableStateOf<DirectoryTarget?>(null) }
    var helpTopic by remember { mutableStateOf<QqHelpTopic?>(null) }

    fun validity(field: Int, valid: Boolean) {
        invalidFields = if (valid) invalidFields - field else invalidFields + field
    }

    AnimatedSegmentBar(
        items = QqPolicyTab.entries,
        selected = selectedTab,
        labelOf = { stringResource(it.label) },
        onSelect = { selectedTab = it },
    )

    when (selectedTab) {
        QqPolicyTab.Access -> {
            Section(
                title = stringResource(R.string.elym_qq_sec_basic_access),
                scopeBadge = { RuleScopeBadge(qqOnly = false) },
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                    PolicySwitch(R.string.elym_qq_ignore_self, draft.ignoreSelfMessageEnabled) {
                        draft = draft.copy(ignoreSelfMessageEnabled = it)
                    }
                    HorizontalDivider(color = Line)
                    PolicySwitch(R.string.elym_qq_allow_list, draft.whitelistEnabled) {
                        draft = draft.copy(whitelistEnabled = it)
                    }
                }
            }
            Section(
                title = stringResource(R.string.elym_qq_sec_lists),
                scopeBadge = { RuleScopeBadge(qqOnly = false) },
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
                    icon = R.drawable.elym_chat,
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
                    icon = R.drawable.elym_sliders,
                    onClick = { activePicker = DirectoryTarget.Admins },
                    subtitle = stringResource(R.string.elym_qq_dir_selected_count, draft.adminUserIds.size),
                )
                HorizontalDivider(color = Line)
                Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                    PolicySwitch(
                        label = R.string.elym_qq_admin_group_bypass,
                        checked = draft.adminGroupBypassWhitelistEnabled,
                        helpAction = {
                            helpTopic = QqHelpTopic(R.string.elym_qq_admin_group_bypass, R.string.elym_help_admin_group_bypass, false)
                        },
                    ) { draft = draft.copy(adminGroupBypassWhitelistEnabled = it) }
                    HorizontalDivider(color = Line)
                    PolicySwitch(
                        label = R.string.elym_qq_admin_private_bypass,
                        checked = draft.adminPrivateBypassWhitelistEnabled,
                        helpAction = {
                            helpTopic = QqHelpTopic(R.string.elym_qq_admin_private_bypass, R.string.elym_help_admin_private_bypass, false)
                        },
                    ) { draft = draft.copy(adminPrivateBypassWhitelistEnabled = it) }
                }
            }
            Section(
                title = stringResource(R.string.elym_qq_sec_qq_access),
                scopeBadge = { RuleScopeBadge(qqOnly = true) },
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                    PolicySwitch(R.string.elym_qq_ignore_at_all, draft.ignoreAtAllEventEnabled) {
                        draft = draft.copy(ignoreAtAllEventEnabled = it)
                    }
                }
            }
        }

        QqPolicyTab.Wake -> {
            Section(
                title = stringResource(R.string.elym_qq_sec_general_wake),
                scopeBadge = { RuleScopeBadge(qqOnly = false) },
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                    PolicySwitch(R.string.elym_qq_private_wake, draft.privateChatRequiresWakeWord) {
                        draft = draft.copy(privateChatRequiresWakeWord = it)
                    }
                    HorizontalDivider(color = Line)
                    PolicySwitch(R.string.elym_qq_admin_wake, draft.wakeWordsAdminOnlyEnabled) {
                        draft = draft.copy(wakeWordsAdminOnlyEnabled = it)
                    }
                    HorizontalDivider(color = Line)
                    PolicySwitch(R.string.elym_qq_keyword_detection, draft.keywordDetectionEnabled) {
                        draft = draft.copy(keywordDetectionEnabled = it)
                    }
                }
            }
            Section(
                title = stringResource(R.string.elym_qq_sec_qq_wake),
                scopeBadge = { RuleScopeBadge(qqOnly = true) },
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                    PolicySwitch(
                        label = R.string.elym_qq_group_at,
                        checked = draft.replyOnAtOnlyEnabled,
                        helpAction = {
                            helpTopic = QqHelpTopic(R.string.elym_qq_group_at, R.string.elym_help_reply_at_only, true)
                        },
                    ) { draft = draft.copy(replyOnAtOnlyEnabled = it) }
                }
            }
            Section(
                title = stringResource(R.string.elym_qq_wake_words),
                scopeBadge = { RuleScopeBadge(qqOnly = false) },
            ) {
                WordChipEditor(
                    words = draft.wakeWords,
                    placeholder = R.string.elym_qq_hint_wake,
                    onChange = { draft = draft.copy(wakeWords = it) },
                )
            }
            Section(
                title = stringResource(R.string.elym_qq_triggers),
                scopeBadge = { RuleScopeBadge(qqOnly = false) },
                helpAction = {
                    helpTopic = QqHelpTopic(R.string.elym_qq_triggers, R.string.elym_help_trigger_words, false)
                },
            ) {
                WordChipEditor(
                    words = draft.triggerWords,
                    placeholder = R.string.elym_qq_hint_trigger,
                    onChange = { draft = draft.copy(triggerWords = it) },
                )
            }
            Section(
                title = stringResource(R.string.elym_qq_keyword_patterns),
                scopeBadge = { RuleScopeBadge(qqOnly = false) },
                helpAction = {
                    helpTopic = QqHelpTopic(R.string.elym_qq_keyword_patterns, R.string.elym_help_keyword_patterns, false)
                },
            ) {
                WordChipEditor(
                    words = draft.keywordPatterns,
                    placeholder = R.string.elym_qq_hint_pattern,
                    onChange = { draft = draft.copy(keywordPatterns = it) },
                )
            }
        }

        QqPolicyTab.History -> {
            Section(
                title = stringResource(R.string.elym_qq_public_history_groups),
                scopeBadge = { RuleScopeBadge(qqOnly = false) },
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
            }
            Section(
                title = stringResource(R.string.elym_qq_command_aliases),
                scopeBadge = { RuleScopeBadge(qqOnly = false) },
                helpAction = {
                    helpTopic = QqHelpTopic(R.string.elym_qq_command_aliases, R.string.elym_help_command_aliases, false)
                },
            ) {
                CommandAliasEditor(
                    aliases = draft.commandAliases,
                    onChange = { draft = draft.copy(commandAliases = it) },
                )
            }
        }

        QqPolicyTab.RateLimit -> {
            Section(
                title = stringResource(R.string.elym_qq_private_rate),
                scopeBadge = { RuleScopeBadge(qqOnly = false) },
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    QqRateLimitEditor(
                        title = R.string.elym_qq_private_rate,
                        original = draft.privateRateLimit,
                        onHelpStash = {
                            helpTopic = QqHelpTopic(R.string.elym_qq_rate_stash, R.string.elym_help_rate_stash, false)
                        },
                    ) { value, valid ->
                        validity(R.string.elym_qq_private_rate, valid)
                        if (valid) draft = draft.copy(privateRateLimit = value)
                    }
                }
            }
            Section(
                title = stringResource(R.string.elym_qq_group_rate),
                scopeBadge = { RuleScopeBadge(qqOnly = false) },
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    QqRateLimitEditor(
                        title = R.string.elym_qq_group_rate,
                        original = draft.groupRateLimit,
                        onHelpStash = {
                            helpTopic = QqHelpTopic(R.string.elym_qq_rate_stash, R.string.elym_help_rate_stash, false)
                        },
                    ) { value, valid ->
                        validity(R.string.elym_qq_group_rate, valid)
                        if (valid) draft = draft.copy(groupRateLimit = value)
                    }
                }
            }
        }
    }

    val issue = qqPolicyIssueLabel(invalidFields, failure, rejection)
    if (issue != null) {
        Text(stringResource(issue), color = Danger, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Action(
            stringResource(R.string.elym_save),
            { save(original.revision, draft) },
            primary = true,
            enabled = !busy && invalidFields.isEmpty() && failure != PlatformUiFailure.SettingsConflict,
        )
        Action(stringResource(R.string.elym_back), { if (!busy) dismiss() }, enabled = !busy)
    }

    when (activePicker) {
        DirectoryTarget.AllowedSenders -> QqDirectoryIdPickerSheet(
            title = stringResource(R.string.elym_qq_allowed_senders),
            initialSelected = draft.allowedUserIds,
            manualPlaceholder = R.string.elym_qq_dir_search_or_add_user,
            loadCandidates = loadFriends,
            onDismiss = { activePicker = null },
            onConfirm = { draft = draft.copy(allowedUserIds = it); activePicker = null },
        )
        DirectoryTarget.AllowedPrivate -> QqDirectoryIdPickerSheet(
            title = stringResource(R.string.elym_qq_allowed_private),
            initialSelected = draft.allowedPrivateUserIds,
            manualPlaceholder = R.string.elym_qq_dir_search_or_add_user,
            loadCandidates = loadFriends,
            onDismiss = { activePicker = null },
            onConfirm = { draft = draft.copy(allowedPrivateUserIds = it); activePicker = null },
        )
        DirectoryTarget.AllowedGroups -> QqDirectoryIdPickerSheet(
            title = stringResource(R.string.elym_qq_allowed_groups),
            initialSelected = draft.allowedGroupIds,
            manualPlaceholder = R.string.elym_qq_dir_search_or_add_group,
            loadCandidates = loadGroups,
            onDismiss = { activePicker = null },
            onConfirm = { draft = draft.copy(allowedGroupIds = it); activePicker = null },
        )
        DirectoryTarget.AllowedGroupMembers -> QqDirectoryGroupMemberPickerSheet(
            title = stringResource(R.string.elym_qq_group_members),
            initialSelected = draft.allowedGroupMembers,
            loadGroups = loadGroups,
            loadGroupMembers = loadGroupMembers,
            onDismiss = { activePicker = null },
            onConfirm = { draft = draft.copy(allowedGroupMembers = it); activePicker = null },
        )
        DirectoryTarget.Admins -> QqDirectoryIdPickerSheet(
            title = stringResource(R.string.elym_qq_admins),
            initialSelected = draft.adminUserIds,
            manualPlaceholder = R.string.elym_qq_dir_search_or_add_user,
            loadCandidates = loadFriends,
            onDismiss = { activePicker = null },
            onConfirm = { draft = draft.copy(adminUserIds = it); activePicker = null },
        )
        DirectoryTarget.PublicHistoryGroups -> QqDirectoryIdPickerSheet(
            title = stringResource(R.string.elym_qq_public_history_groups),
            initialSelected = draft.publicGroupHistoryGroupIds,
            manualPlaceholder = R.string.elym_qq_dir_search_or_add_group,
            loadCandidates = loadGroups,
            onDismiss = { activePicker = null },
            onConfirm = { draft = draft.copy(publicGroupHistoryGroupIds = it); activePicker = null },
        )
        null -> Unit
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
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text, Modifier.weight(1f, fill = false), color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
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
    var aliasInput by remember { mutableStateOf("") }
    var commandInput by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth()) {
        val entries = aliases.entries.toList()
        entries.forEachIndexed { index, (alias, command) ->
            if (index > 0) HorizontalDivider(color = Line)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("$alias=$command", Modifier.weight(1f), color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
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
                    val a = aliasInput.trim()
                    val c = commandInput.trim()
                    if (a.isNotEmpty() && c.isNotEmpty()) {
                        onChange(aliases + (a to c))
                        aliasInput = ""
                        commandInput = ""
                    }
                },
                enabled = aliasInput.isNotBlank() && commandInput.isNotBlank(),
            )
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
            change(rule, rule != null)
        }
    }
    PolicySwitch(title, enabled) { enabled = it }
    AnimatedVisibility(
        visible = enabled,
        enter = if (reduced) EnterTransition.None else androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
        exit = if (reduced) ExitTransition.None else androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut(),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(stringResource(R.string.elym_qq_rate_window), window, { window = it.filter(Char::isDigit) })
            formatDurationHint(window.toLongOrNull())?.let { hint ->
                Text(hint, color = Muted, fontSize = 12.sp)
            }
            Field(stringResource(R.string.elym_qq_rate_messages), messages, { messages = it.filter(Char::isDigit) })
            PolicySwitch(
                label = R.string.elym_qq_rate_stash,
                checked = stash,
                helpAction = onHelpStash,
            ) { stash = it }
            if (stash) {
                Field(stringResource(R.string.elym_qq_rate_capacity), capacity, { capacity = it.filter(Char::isDigit) })
                Field(stringResource(R.string.elym_qq_rate_max_age), age, { age = it.filter(Char::isDigit) })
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
