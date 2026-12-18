@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.elymbot.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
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
            QqPlatformPage(model, sessionId, PlatformConnectionState(pluginId, true, PlatformAvailability.Active, live?.runtime),
                true, dismiss, null, accountState = live)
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
internal fun AccountChoice(label: String, selected: Boolean, icon: Int? = null, sub: String? = null, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = if (icon == null) 53.dp else 63.dp)
        .selectable(selected, role = Role.RadioButton, onClick = choose).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Box(Modifier.size(34.dp).background(Soft, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), null, Modifier.size(18.dp), tint = Accent)
        }
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 14.sp, color = if (selected) Accent else Ink, fontWeight = FontWeight.Bold)
            sub?.let { Text(it, fontSize = 12.sp, color = Muted) }
        }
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
            ListRow(stringResource(R.string.pa_tools), R.drawable.elym_lock, { edit(true) }, subtitle = qqToolSummary(model, live))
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
        val first = page == AccountPage.First
        var type by remember { mutableStateOf(settings?.type ?: live.supportedAccountTypes.singleOrNull()
            ?: PlatformAccountType.SHARED.takeIf { it in live.supportedAccountTypes }) }
        var confirm by remember { mutableStateOf<Int?>(null) }
        Section(stringResource(R.string.pa_platform)) {
            ListRow(name, R.drawable.elym_platform, {}, subtitle = live.editingAccountId ?: stringResource(R.string.pa_signed_out), trailing = false)
        }
        Section(stringResource(R.string.pa_type)) {
            live.supportedAccountTypes.sortedBy { it == PlatformAccountType.BOT }.forEachIndexed { i, option ->
                if (i > 0) HorizontalDivider(color = Line)
                AccountChoice(stringResource(option.label), type == option, option.icon,
                    stringResource(if (option == PlatformAccountType.BOT) R.string.pa_bot_sub else R.string.pa_shared_sub)) { type = option }
            }
        }
        val draft = type?.let { target -> if (settings == null) platformAccountDefaults(target)
            else previewPlatformAccountType(live.supportedAccountTypes, settings, target)?.preserved }
        if (draft != null) {
            val bot = draft.type == PlatformAccountType.BOT
            Section(stringResource(if (first) R.string.pa_default_rules else R.string.pa_identity_rules)) {
                AccountLine(R.string.pa_reply, if (first) stringResource(if (bot) R.string.pa_allowed else R.string.pa_by_host) else hostingSummary(draft))
                HorizontalDivider(color = Line)
                if (plugin != QqPluginId) {
                    AccountLine(R.string.pa_after, if (bot) stringResource(R.string.pa_continue)
                        else stringResource(R.string.pa_pause_for, draft.hosting.humanPauseMillis / 60000))
                    HorizontalDivider(color = Line)
                }
                AccountLine(R.string.pa_contact, stringResource(if (bot) R.string.pa_scope else R.string.pa_delegated))
            }
        }
        Action(stringResource(if (first) R.string.pa_next else R.string.elym_save), {
            if (draft != null && first) save(draft, false) else confirm = R.string.elym_save
        }, primary = true, enabled = !busy && draft != null && (first || draft.type != settings?.type))
        if (!first && draft != null && draft.type != settings?.type) Action(stringResource(R.string.pa_defaults), { confirm = R.string.pa_defaults }, enabled = !busy)
        confirm?.let { label ->
            val reset = label == R.string.pa_defaults
            if (draft != null) AccountConfirmation(label, stringResource(if (reset) R.string.pa_reset_warning else R.string.pa_change_warning),
                { confirm = null }) { save(if (reset) platformAccountDefaults(draft.type) else draft, false) }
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
        AccountPage.Owner -> key(live.installation, account) {
            var binding by remember { mutableStateOf<String?>(null) }
            var picking by remember { mutableStateOf(false) }
            val owner = live.ownerActorId
            Section(stringResource(R.string.pa_bot_login)) {
                ListRow(name, R.drawable.elym_plugin, {}, subtitle = live.editingAccountId ?: stringResource(R.string.pa_signed_out), trailing = false)
            }
            Section(stringResource(if (owner != null) R.string.pa_bound else R.string.pa_personal)) {
                ListRow(owner ?: stringResource(R.string.pa_unbound), R.drawable.elym_person, {}, trailing = false)
                FlowRow(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action(stringResource(if (owner == null) R.string.pa_bind_owner else R.string.pa_replace), { picking = true }, true, enabled = !busy && account != null)
                    if (owner != null) Action(stringResource(R.string.pa_unbind), { binding = "" }, enabled = !busy && account != null)
                }
            }
            val candidates = remember(live.installation, account, owner, live.observedPrivateRoutes) {
                live.observedPrivateRoutes.asSequence().filter {
                    account != null && it.scene == PlatformMessageScene.PRIVATE &&
                        it.accountId == account && it.installationIdentity == live.installation
                }.mapNotNull { it.actorId }.filter { it.isNotBlank() && it != owner && it != account }.distinct().toList()
            }
            if (picking) Sheet(stringResource(R.string.pa_bind_owner), { picking = false }, opaque = true) {
                var query by remember { mutableStateOf("") }
                Field(stringResource(R.string.pa_search), query, { query = it })
                val actors = candidates.filter { it.contains(query.trim(), ignoreCase = true) }
                if (actors.isEmpty()) {
                    Text(stringResource(if (query.isBlank()) R.string.pa_no_owner else R.string.pa_owner_no_match), color = Muted)
                }
                actors.forEach { actor ->
                    key(actor) {
                        ListRow(actor, R.drawable.elym_person, { picking = false; binding = actor })
                    }
                }
            }
            binding?.takeIf { it.isBlank() || it in candidates }?.let { actor ->
                val (action, message) = when {
                    actor.isBlank() -> R.string.pa_unbind to stringResource(R.string.pa_unbind_warning)
                    owner != null -> R.string.pa_replace to stringResource(R.string.pa_replace_warning, actor)
                    else -> R.string.pa_bind_owner to stringResource(R.string.pa_bind_warning, actor)
                }
                AccountConfirmation(action, message, { binding = null }) { bind(actor.ifBlank { null }) }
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
private fun AccountConfirmation(label: Int, message: String, dismiss: () -> Unit, apply: () -> Unit) {
    ElymDialog(
        onDismissRequest = dismiss, title = stringResource(label), message = message,
        confirmLabel = stringResource(label), onConfirm = { dismiss(); apply() }, confirmDanger = true,
        dismissLabel = stringResource(R.string.elym_cancel), onDismissAction = dismiss,
    )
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
