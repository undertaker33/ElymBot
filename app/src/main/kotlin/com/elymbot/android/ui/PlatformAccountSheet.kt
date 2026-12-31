@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.elymbot.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.android.session.*
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformMessageScene

@Composable
internal fun PlatformAccountSheet(model: ElymBotViewModel, sessionId: String, pluginId: String, dismiss: () -> Unit) {
    val live by remember(sessionId, pluginId) {
        model.service.platformAccountSettings(sessionId, pluginId)
    }.collectAsStateWithLifecycle(null)
    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Paper)) {
            val state = live
            if (state == null || state.installation !in LocalGenericAccounts.current) {
                EmptyMessage(stringResource(R.string.pa_unavailable), R.drawable.elym_platform) {
                    Action(stringResource(R.string.elym_back), dismiss)
                }
            } else {
                QqPlatformPage(model, sessionId, PlatformConnectionState(pluginId, true, PlatformAvailability.Active, state.runtime),
                    true, dismiss, null, accountState = state)
            }
        }
    }
}

internal enum class AccountPage(val title: Int) {
    Detail(R.string.elym_platform), First(R.string.pa_first), Type(R.string.pa_type), Login(R.string.pa_auth),
    Owner(R.string.pa_owner), Persona(R.string.pa_persona_page), Hosting(R.string.pa_host_page),
    Public(R.string.pa_public), Rules(R.string.pa_rules)
}

internal val PlatformAccountType.label get() = if (this == PlatformAccountType.BOT) R.string.pa_bot else R.string.pa_shared
internal val PlatformAccountType.icon get() = if (this == PlatformAccountType.BOT) R.drawable.elym_plugin else R.drawable.elym_person

@Composable
internal fun AccountLine(label: Int, value: String, click: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).then(if (click != null) Modifier.clickable(onClick = click) else Modifier)
        .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(label), Modifier.weight(1f), color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(value, Modifier.weight(1.25f), textAlign = androidx.compose.ui.text.style.TextAlign.End, color = Accent, fontSize = 13.sp)
        if (click != null) Icon(painterResource(R.drawable.elym_chevron), null, Modifier.size(15.dp), tint = Muted)
    }
}

@Composable
internal fun AccountChoice(label: String, selected: Boolean, icon: Int? = null, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = if (icon == null) 53.dp else 63.dp)
        .selectable(selected, role = Role.RadioButton, onClick = choose).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Box(Modifier.size(34.dp).background(Soft, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), null, Modifier.size(18.dp), tint = Accent)
        }
        Text(label, Modifier.weight(1f), fontSize = 14.sp, color = if (selected) Accent else Ink, fontWeight = FontWeight.Bold)
        RadioButton(selected, null, colors = RadioButtonDefaults.colors(selectedColor = Accent, unselectedColor = Muted))
    }
}

internal val qqToolLabels = mapOf(
    "qq_friends" to R.string.pa_friends,
    "qq_group_members" to R.string.pa_group_members,
    "qq_send" to R.string.pa_send,
    "qq_share" to R.string.pa_share,
    "qq_resource_read" to R.string.pa_resource,
)

@Composable
internal fun PlatformCapabilitiesGroup(live: PlatformAccountUiState, model: ElymBotViewModel) {
    val catalog by remember(model) { model.service.toolPermissionCatalog }.collectAsStateWithLifecycle(emptyList())
    val tools = if (live.installation.pluginId == QqPluginId) {
        val names = mutableListOf<String>()
        for ((id, label) in qqToolLabels) {
            if (catalog.any { it.toolId == id }) names.add(stringResource(label))
        }
        names
    } else catalog.filter { it.accountScope?.pluginId == live.installation.pluginId ||
        it.toolId.startsWith(live.installation.pluginId + ".") }.map { it.name }
    val scenes = live.capabilities.scenes.filterValues { it.send || it.receive }.keys
    val labels = mutableListOf<String>()
    if (PlatformMessageScene.PRIVATE in scenes) labels.add(stringResource(R.string.pa_private_scene))
    if (PlatformMessageScene.GROUP in scenes) labels.add(stringResource(R.string.pa_group))
    if (scenes.any { it == PlatformMessageScene.COMMENT || it == PlatformMessageScene.DISCUSSION }) labels.add(stringResource(R.string.pa_public))
    if (labels.isNotEmpty() || tools.isNotEmpty()) Section(stringResource(R.string.pa_capabilities)) {
        if (labels.isNotEmpty()) ListRow(stringResource(R.string.pa_scenes), R.drawable.elym_chat, {}, subtitle = labels.joinToString(" · "), trailing = false)
        if (tools.isNotEmpty()) {
            if (labels.isNotEmpty()) HorizontalDivider(color = Line)
            ListRow(stringResource(R.string.pa_special), R.drawable.elym_plugin, {}, subtitle = tools.take(3).joinToString(" · "), trailing = false)
        }
    }
}

@Composable
internal fun AccountLinks(live: PlatformAccountUiState, settings: PlatformAccountSettings, personas: List<PersonaCard>,
    edit: ((Boolean) -> Unit)?, model: ElymBotViewModel, open: (AccountPage) -> Unit) {
    val shared = settings.type == PlatformAccountType.SHARED
    val offline = live.accountId == null && live.editingAccountId != null
    var help by remember { mutableStateOf(false) }
    Section(stringResource(R.string.pa_identity)) {
        ListRow(stringResource(R.string.pa_owner), R.drawable.elym_person, { if (!shared) open(AccountPage.Owner) },
            subtitle = if (offline) stringResource(R.string.elym_qq_stopped) else if (shared) stringResource(R.string.pa_current) else live.ownerActorId ?: stringResource(R.string.pa_unbound),
            helpAction = { help = true }, trailing = !shared && !offline, enabled = !shared && !offline)
        HorizontalDivider(color = Line)
        val persona = settings.persona
        ListRow(stringResource(R.string.pa_persona_page), R.drawable.elym_chat, { open(AccountPage.Persona) },
            subtitle = if (persona is PlatformPersonaSelection.Persona) personas.find { it.id == persona.id }?.name ?: persona.id else stringResource(R.string.pa_follow))
    }
    if (help) ConfigHelpDialog(stringResource(R.string.pa_owner), qqOnly = false,
        body = stringResource(if (shared) R.string.pa_shared_help else R.string.pa_owner_help), onDismiss = { help = false })
    Section(stringResource(R.string.pa_messages)) {
        ListRow(stringResource(R.string.pa_rules), R.drawable.elym_sliders, { edit?.invoke(false) ?: open(AccountPage.Rules) },
            subtitle = stringResource(if (settings.rules.whitelistEnabled) R.string.pa_on else R.string.pa_off))
        HorizontalDivider(color = Line)
        ListRow(stringResource(R.string.pa_host_page), R.drawable.elym_clock, { open(AccountPage.Hosting) }, subtitle = hostingSummary(settings))
        if (live.capabilities.scenes.any { (scene, capability) ->
                scene in setOf(PlatformMessageScene.COMMENT, PlatformMessageScene.DISCUSSION) && capability.send
            }) {
            HorizontalDivider(color = Line)
            ListRow(stringResource(R.string.pa_public), R.drawable.elym_platform, { open(AccountPage.Public) },
                subtitle = stringResource(if (settings.publicContext is PlatformPublicContext.FullMain) R.string.pa_full else R.string.pa_restricted))
        }
        if (edit != null && !offline) {
            HorizontalDivider(color = Line)
            ListRow(stringResource(R.string.pa_tools), R.drawable.elym_lock, { edit(true) })
        }
    }
}

@Composable
internal fun AccountEditor(page: AccountPage, live: PlatformAccountUiState, personas: List<PersonaCard>, plugin: String,
    busy: Boolean, save: (PlatformAccountSettings, Boolean) -> Unit, pause: ((Long?) -> Unit)?, bind: (String?) -> Unit) {
    val settings = live.policy?.settings
    val name = platformDisplayName(plugin)
    val account = live.accountId
    if (page == AccountPage.First || page == AccountPage.Type) {
        var pending by remember(live.policy) { mutableStateOf<PlatformAccountType?>(null) }
        Section(if (settings == null) stringResource(R.string.pa_type) else name) {
            live.supportedAccountTypes.sortedBy { it == PlatformAccountType.BOT }.forEachIndexed { i, option ->
                if (i > 0) HorizontalDivider(color = Line)
                AccountChoice(stringResource(option.label), settings?.type == option, option.icon) {
                    if (!busy && settings?.type != option) {
                        if (settings == null) save(platformAccountDefaults(option, qq = plugin == QqPluginId), false)
                        else pending = option
                    }
                }
            }
        }
        pending?.let { target ->
            if (settings != null) AccountConfirmation(
                R.string.pa_switch_type, stringResource(
                    if (settings.publicContext is PlatformPublicContext.FullMain) R.string.pa_switch_public_warning
                    else R.string.pa_change_warning,
                    stringResource(target.label),
                ),
                { pending = null }, confirmLabel = R.string.pa_confirm_switch,
            ) {
                switchPlatformAccountType(live.supportedAccountTypes, settings, target)?.let { save(it, false) }
            }
        }
        return
    }
    if (settings == null) return
    when (page) {
        AccountPage.Persona -> Section(stringResource(R.string.pa_new)) {
            AccountChoice(stringResource(R.string.pa_follow), settings.persona == PlatformPersonaSelection.FollowMain, R.drawable.elym_chat) {
                if (!busy) save(settings.copy(persona = PlatformPersonaSelection.FollowMain), false)
            }
            personas.filter { it.id.isNotBlank() }.forEach { card ->
                HorizontalDivider(color = Line)
                val selection = PlatformPersonaSelection.Persona(card.id)
                AccountChoice(card.name, selection == settings.persona, R.drawable.elym_person) {
                    if (!busy) save(settings.copy(persona = selection), false)
                }
            }
        }
        AccountPage.Hosting -> {
            HostingEditor(name, live.editingAccountId, settings, plugin == QqPluginId, busy) { save(it, false) }
            if (plugin == QqPluginId) key(live.installation, account) {
                QqAccountPause(live.hostingPausedUntil, pause)
            }
        }
        AccountPage.Owner -> if (settings.type == PlatformAccountType.BOT) key(live.installation, account) {
            val owner = live.ownerActorId
            val qq = plugin == QqPluginId
            var input by remember(owner) { mutableStateOf("") }
            var confirmUnbind by remember(owner) { mutableStateOf(false) }
            val trimmed = input.trim()
            val normalized = normalizePlatformOwnerId(plugin, account, input)
            val canSubmit = !busy && account != null && normalized != null && normalized != owner
            val invalid = trimmed.isNotEmpty() && normalized == null
            val fieldLabel = stringResource(if (qq) R.string.pa_owner_qq_id else R.string.pa_owner_user_id)
            Section(stringResource(R.string.pa_bot_login)) {
                ListRow(name, R.drawable.elym_plugin, {}, subtitle = live.editingAccountId ?: stringResource(R.string.pa_signed_out), trailing = false)
            }
            Section(stringResource(if (owner != null) R.string.pa_bound else R.string.pa_personal)) {
                ListRow(owner ?: stringResource(R.string.pa_unbound), R.drawable.elym_person, {}, trailing = false)
                HorizontalDivider(color = Line)
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OwnerIdField(
                        label = fieldLabel,
                        value = input,
                        onChange = { input = it },
                        numeric = qq,
                        enabled = !busy && account != null,
                        onDone = { if (canSubmit) bind(normalized) },
                    )
                    if (invalid) Text(stringResource(R.string.elym_invalid_input), color = Danger, fontSize = 12.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action(
                            stringResource(if (owner == null) R.string.pa_bind_owner else R.string.pa_replace),
                            { if (canSubmit) bind(normalized) },
                            primary = true,
                            enabled = canSubmit,
                        )
                        if (owner != null) {
                            Action(
                                stringResource(R.string.pa_unbind),
                                { confirmUnbind = true },
                                enabled = !busy && account != null,
                            )
                        }
                    }
                }
            }
            if (confirmUnbind && owner != null && account != null) {
                AccountConfirmation(R.string.pa_unbind, stringResource(R.string.pa_unbind_warning), { confirmUnbind = false }) {
                    bind(null)
                }
            }
        }
        AccountPage.Public -> {
            var confirm by remember { mutableStateOf(false) }
            val full = settings.publicContext is PlatformPublicContext.FullMain
            Group {
                AccountChoice(stringResource(R.string.pa_restricted), !full) { if (!busy) save(settings.copy(publicContext = PlatformPublicContext.Restricted), false) }
                if (account != null && live.ownerActorId != null) AccountChoice(stringResource(R.string.pa_full), full) { if (!busy && !full) confirm = true }
            }
            if (confirm) AccountConfirmation(R.string.pa_full, stringResource(R.string.pa_full_warning), { confirm = false }) { save(settings, true) }
        }
        AccountPage.Rules -> GenericRules(settings, busy) { save(it, false) }
        else -> Unit
    }
}

@Composable
private fun AccountConfirmation(
    label: Int, message: String, dismiss: () -> Unit, confirmLabel: Int = label, apply: () -> Unit,
) {
    ElymDialog(
        onDismissRequest = dismiss, title = stringResource(label), message = message,
        confirmLabel = stringResource(confirmLabel), onConfirm = { dismiss(); apply() }, confirmDanger = true,
        dismissLabel = stringResource(R.string.elym_cancel), onDismissAction = dismiss,
    )
}

@Composable
private fun OwnerIdField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    numeric: Boolean,
    enabled: Boolean,
    onDone: () -> Unit,
) {
    val shape = RoundedCornerShape(11.dp)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            enabled = enabled,
            singleLine = true,
            textStyle = TextStyle(color = if (enabled) Ink else Muted, fontSize = 16.sp, lineHeight = 21.sp),
            cursorBrush = SolidColor(Accent),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            modifier = Modifier.fillMaxWidth().semanticsLabel(label),
            decorationBox = { field ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .background(PaperTop, shape).border(1.dp, Line, shape).padding(11.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    field()
                }
            },
        )
    }
}

@Composable
private fun GenericRules(settings: PlatformAccountSettings, busy: Boolean, save: (PlatformAccountSettings) -> Unit) {
    val rules = settings.rules
    var whitelist by remember { mutableStateOf(rules.whitelistEnabled) }
    var users by remember { mutableStateOf(rules.users.joinToString("\n")) }
    var privateUsers by remember { mutableStateOf(rules.privateUsers.joinToString("\n")) }
    var groups by remember { mutableStateOf(rules.groups.joinToString("\n")) }
    var members by remember { mutableStateOf(rules.groupMembers.joinToString("\n") { "${it.groupId} / ${it.actorId}" }) }
    var community by remember { mutableStateOf(rules.communityUsers.joinToString("\n")) }
    var invalid by remember { mutableStateOf(false) }
    TagChip(stringResource(R.string.pa_whitelist), whitelist) { whitelist = !whitelist }
    if (whitelist) {
        Field(stringResource(R.string.pa_users), users, { users = it }, multiline = true)
        Field(stringResource(R.string.pa_private), privateUsers, { privateUsers = it }, multiline = true)
        Field(stringResource(R.string.pa_groups), groups, { groups = it }, multiline = true)
        Field(stringResource(R.string.pa_members), members, { members = it }, multiline = true)
        Field(stringResource(R.string.pa_community), community, { community = it }, multiline = true)
    }
    if (invalid) Text(stringResource(R.string.elym_invalid_input), color = Danger)
    Action(stringResource(R.string.elym_save), {
        fun String.ids() = lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val updated = runCatching {
            val nextRules = if (!whitelist) rules.copy(whitelistEnabled = false) else rules.copy(
                whitelistEnabled = true, users = users.ids(), privateUsers = privateUsers.ids(),
                groups = groups.ids(), communityUsers = community.ids(),
                groupMembers = members.ids().mapTo(mutableSetOf()) { row ->
                    val parts = row.split(" / ")
                    require(parts.size == 2 && parts.none { it.isBlank() })
                    PlatformGroupMember(parts[0].trim(), parts[1].trim())
                },
            )
            settings.copy(rules = nextRules)
        }.getOrNull()
        invalid = updated == null
        if (updated != null) save(updated)
    }, primary = true, enabled = !busy)
}

@Composable
internal fun AccountHeader(name: String, type: PlatformAccountType?, account: String?, status: Int, online: Boolean, first: Boolean) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
        Box(Modifier.size(50.dp).background(Soft, RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
            Icon(painterResource(type?.icon ?: R.drawable.elym_person), null, Modifier.size(26.dp), tint = Accent)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, fontWeight = FontWeight.Bold, color = Ink, fontSize = 16.sp)
            val subtitle = account ?: if (first) stringResource(R.string.pa_first) else null
            if (subtitle != null) Text(subtitle, color = Muted, fontSize = 12.sp)
        }
        if (first) Text(stringResource(status), Modifier.background(ElymColors.warningBackground, RoundedCornerShape(40.dp))
            .padding(horizontal = 7.dp, vertical = 4.dp), color = ElymColors.warning, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        else Badge(stringResource(status), online)
    }
}
