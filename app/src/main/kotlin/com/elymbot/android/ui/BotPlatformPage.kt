package com.elymbot.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.android.session.*
import com.elymbot.core.contract.*
import com.elymbot.core.contract.BotLabel.*
import kotlinx.coroutines.CancellationException

internal const val BotPluginId = "telegram"

private enum class Screen(val title: BotLabel) {
    Home(NAME), Account(MANAGEMENT), Replace(CHANGE), Exit(EXIT), Owner(OWNER), Persona(PERSONA),
    Private(PRIVATE), Groups(GROUPS), Group(GROUPS), Channels(CHANNELS)
}

@Composable
internal fun BotPlatformPage(
    model: ElymBotViewModel,
    sessionId: String?,
    connection: PlatformConnectionState?,
    current: Boolean,
    back: () -> Unit,
    onPermissions: () -> Unit,
) {
    val service = model.service
    if (sessionId != null && connection?.enabled == true && connection.availability == PlatformAvailability.Active) {
        val config by remember(service, sessionId) {
            service.pluginConfiguration(sessionId, BotPluginId)
        }.collectAsStateWithLifecycle(null)
        val installation = config?.installation
        if (installation != null) {
            val presenter by produceState<BotSettingsPresenter?>(null, sessionId, installation) {
                value = service.botSettingsPresenter(sessionId, installation)
            }
            val ui = presenter
            val field = config?.fields?.firstOrNull { it.key == ui?.credentialKey && it.secret }
            if (ui != null && field != null) {
                key(sessionId, installation) {
                    BotForm(model, sessionId, installation, ui, field.configured, connection, current, back, onPermissions)
                }
                return
            }
        }
    }
    Column {
        RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back, enabled = current)
        EmptyMessage(stringResource(R.string.tp_unavailable), R.drawable.elym_platform)
    }
}

@Composable
private fun BotForm(
    model: ElymBotViewModel, session: String, installation: ToolInstallationIdentity,
    ui: BotSettingsPresenter, configured: Boolean, connection: PlatformConnectionState,
    current: Boolean, back: () -> Unit, permissions: () -> Unit,
) {
    val service = model.service
    val state by remember { service.platformAccountSettings(session, BotPluginId) }.collectAsStateWithLifecycle(null)
    val live = state?.takeIf { it.installation == installation }
    val id = live?.accountId ?: live?.editingAccountId
    val entries by key(id) {
        remember { service.platformObservedDirectory(session, BotPluginId) }.collectAsStateWithLifecycle(emptyList())
    }
    val personas by service.personas.collectAsStateWithLifecycle(emptyList())
    val language = LocalConfiguration.current.locales[0].language
    fun label(key: BotLabel) = ui.text(key, language)
    val policy = live?.policy
    val settings = policy?.settings
    val phase = connection.runtime?.phase
    val stopped = phase == null || phase == PlatformRuntimePhase.STOPPED || phase == PlatformRuntimePhase.FAILED
    val online = phase == PlatformRuntimePhase.CONNECTED
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<BotLabel?>(null) }
    val enabled = current && !busy
    key(id, configured) {
        var screen by remember { mutableStateOf(Screen.Home) }
        var groupId by remember { mutableStateOf("") }
        var draft by remember { mutableStateOf(policy) }
        var owner by remember { mutableStateOf(live?.ownerActorId) }
        var token by remember { mutableStateOf("") }
        fun open(next: Screen) {
            token = ""
            failure = null
            screen = next
            draft = policy
            owner = live?.ownerActorId
        }
        val parent = when (screen) {
            Screen.Replace, Screen.Exit -> Screen.Account
            Screen.Group -> Screen.Groups
            else -> Screen.Home
        }
        val goBack = { if (enabled) { if (screen == Screen.Home) back() else open(parent) } }
        BackHandler(current && (screen != Screen.Home || busy), goBack)
        fun act(destination: Screen = Screen.Home, request: suspend ElymBotUiService.() -> PlatformUiActionResult) {
            if (!enabled || busy) return
            busy = true
            failure = null
            model.perform {
                try {
                    if (service.request() == PlatformUiActionResult.Completed) open(destination) else failure = FAILED
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failure = FAILED
                } finally {
                    busy = false
                }
            }
        }
        fun save(next: PlatformAccountSettings, target: Screen = Screen.Home) {
            if (id != null) act(target) {
                savePlatformAccountSettings(session, installation, id, draft?.revision, next)
            }
        }
        val groups = entries.filter { it.kind == PlatformDirectoryKind.GROUP }.associate { it.id to it.title }
        val privateUsers = entries.filter { it.kind == PlatformDirectoryKind.USER && it.parentId == null }
        val bot = entries.firstOrNull { it.kind == PlatformDirectoryKind.BOT && it.id == id }
        val title = if (screen == Screen.Group) groups[groupId] ?: groupId else label(screen.title)
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.heightIn(min = 65.dp).padding(start = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), goBack, enabled = enabled)
                Text(title, Modifier.weight(1f), color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            if (busy || connection.runtime?.isShowingStartupProgress() == true) LinearProgressIndicator(Modifier.fillMaxWidth())
            failure?.let { Text(label(it), Modifier.padding(horizontal = 18.dp), color = Danger) }
            key(screen) {
                Column(
                    Modifier.fillMaxWidth().then(LocalPageBodyMotion.current).verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp).padding(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when {
                        !configured || screen == Screen.Replace -> Group {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(label(if (configured) REPLACE_NOTICE else UNCONFIGURED), color = Muted)
                                Field(label(TOKEN), token, { if (enabled) token = it }, password = true)
                                Action(label(CONNECT), {
                                    val secret = token.trim()
                                    token = ""
                                    act {
                                        val result = updatePluginConfiguration(session, installation, ui.credentialKey, secret)
                                        if (result is PlatformUiActionResult.Rejected) result else startPlatform(session, BotPluginId)
                                    }
                                }, primary = true, enabled = enabled && token.isNotBlank())
                            }
                        }
                        screen == Screen.Account -> Section(label(TYPE)) {
                            ListRow(label(CHANGE), R.drawable.elym_lock, { open(Screen.Replace) }, enabled = enabled)
                            ListRow(label(EXIT), R.drawable.elym_platform, { open(Screen.Exit) }, enabled = enabled)
                        }
                        screen == Screen.Exit -> {
                            Text(label(REMOVE_NOTICE), color = Ink)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Action(stringResource(R.string.elym_cancel), goBack, enabled = enabled)
                                Action(label(EXIT), { act { logoutPlatform(session, BotPluginId) } }, danger = true, enabled = enabled)
                            }
                        }
                        screen == Screen.Home -> {
                            Group {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(bot?.title ?: id ?: label(TYPE), fontWeight = FontWeight.Bold, color = Ink)
                                            bot?.username?.let { Text("@" + it.removePrefix("@"), color = Muted) }
                                        }
                                        Badge(if (phase == PlatformRuntimePhase.FAILED) label(FAILED)
                                            else stringResource(connection.statusLabel), online)
                                    }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                        Action(label(if (stopped) START else STOP), {
                                            act {
                                                if (stopped) startPlatform(session, BotPluginId)
                                                else stopPlatform(session, BotPluginId)
                                            }
                                        }, primary = stopped, enabled = enabled && phase != PlatformRuntimePhase.STOPPING)
                                        Action(label(MANAGEMENT), { open(Screen.Account) }, enabled = enabled)
                                    }
                                }
                            }
                            if (settings != null && id != null && live != null && policy != null) {
                                val rules = settings.rules
                                Section(label(IDENTITY)) {
                                    if (BotEditor.OWNER in ui.editors) ListRow(label(OWNER), R.drawable.elym_person,
                                        { open(Screen.Owner) }, subtitle = privateUsers.find { it.id == live.ownerActorId }?.title
                                            ?: live.ownerActorId ?: label(UNBOUND), enabled = enabled)
                                    val persona = settings.persona as? PlatformPersonaSelection.Persona
                                    if (BotEditor.PERSONA in ui.editors) ListRow(label(PERSONA), R.drawable.elym_chat,
                                        { open(Screen.Persona) }, subtitle = personas.find { it.id == persona?.id }?.name
                                            ?: persona?.id ?: label(FOLLOW), enabled = enabled)
                                    if (BotEditor.AUTO_REPLY in ui.editors) BotSwitch(label(AUTO_REPLY),
                                        settings.hosting.autoReplyEnabled, enabled) { value ->
                                        if (value && live.ownerActorId == null) {
                                            open(Screen.Owner)
                                            failure = OWNER_REQUIRED
                                        } else {
                                            val next = settings.copy(hosting = settings.hosting.copy(autoReplyEnabled = value))
                                            act { savePlatformAccountSettings(session, installation, id, policy.revision, next) }
                                        }
                                    }
                                }
                                Section(label(SCOPE)) {
                                    if (BotEditor.PRIVATE in ui.editors) ListRow(label(PRIVATE), R.drawable.elym_person,
                                        { open(Screen.Private) }, subtitle = label((rules.privateMode ?: PlatformPrivateMode.OWNER_ONLY).caption()),
                                        enabled = enabled)
                                    if (BotEditor.GROUPS in ui.editors) ListRow(label(GROUPS), R.drawable.elym_chat,
                                        { open(Screen.Groups) }, subtitle = label(ENABLED) + " · " + rules.groupRules.values.count { it.enabled },
                                        enabled = enabled)
                                    if (BotEditor.CHANNELS in ui.editors) ListRow(label(CHANNELS), R.drawable.elym_platform,
                                        { open(Screen.Channels) }, subtitle = label(READ_ONLY) + " · " + rules.readOnlyChannels.size,
                                        enabled = enabled)
                                }
                            }
                            Group { ListRow(label(PERMISSIONS), R.drawable.elym_lock, permissions, enabled = enabled) }
                        }
                        screen == Screen.Owner && id != null -> {
                            BotUsers(ui, ::label, privateUsers, setOfNotNull(owner), true) { owner = it.firstOrNull() }
                            Action(label(SAVE), { act { bindPlatformOwner(session, installation, id, owner) } },
                                primary = true, enabled = enabled && owner != null)
                        }
                        screen == Screen.Groups && settings != null -> {
                            val rules = settings.rules.groupRules
                            val ids = groups.keys + rules.keys
                            if (ids.isEmpty()) EmptyMessage(label(EMPTY), R.drawable.elym_chat)
                            for (active in listOf(true, false)) {
                                val shown = ids.filter { (rules[it]?.enabled == true) == active }
                                if (shown.isNotEmpty()) Section(label(if (active) ENABLED else DISCOVERED)) {
                                    shown.forEach { key ->
                                        ListRow(groups[key] ?: key, R.drawable.elym_chat, {
                                            groupId = key
                                            open(Screen.Group)
                                        }, subtitle = key, enabled = enabled)
                                    }
                                }
                            }
                        }
                        else -> draft?.settings?.let { initial ->
                            val rules = initial.rules
                            var valid = true
                            var next = initial
                            when (screen) {
                                Screen.Persona -> {
                                    var selection by remember { mutableStateOf(initial.persona) }
                                    Group {
                                        val follow = PlatformPersonaSelection.FollowMain
                                        AccountChoice(label(FOLLOW), selection == follow) { selection = follow }
                                        personas.forEach { card ->
                                            val item = PlatformPersonaSelection.Persona(card.id)
                                            AccountChoice(card.name, selection == item) { selection = item }
                                        }
                                    }
                                    next = initial.copy(persona = selection)
                                }
                                Screen.Private -> {
                                    var mode by remember { mutableStateOf(rules.privateMode ?: PlatformPrivateMode.OWNER_ONLY) }
                                    var users by remember { mutableStateOf(rules.privateUsers) }
                                    Group {
                                        PlatformPrivateMode.entries.forEach { option ->
                                            AccountChoice(label(option.caption()), mode == option) { mode = option }
                                        }
                                    }
                                    if (mode == PlatformPrivateMode.ALLOWLIST) {
                                        BotUsers(ui, ::label, privateUsers, users, false) { users = it }
                                        valid = users.isNotEmpty()
                                    }
                                    next = initial.copy(rules = rules.copy(privateMode = mode, privateUsers = users))
                                }
                                Screen.Channels -> {
                                    var channels by remember { mutableStateOf(rules.readOnlyChannels) }
                                    val names = entries.filter { it.kind == PlatformDirectoryKind.CHANNEL }.associate { it.id to it.title }
                                    Section(label(READ_ONLY)) {
                                        if (names.isEmpty() && channels.isEmpty()) EmptyMessage(label(EMPTY), R.drawable.elym_platform)
                                        (names.keys + channels).forEach { key ->
                                            BotCheck(names[key]?.let { "$it · $key" } ?: key, key in channels) {
                                                channels = channels.toggled(key)
                                            }
                                        }
                                    }
                                    next = initial.copy(rules = rules.copy(readOnlyChannels = channels))
                                }
                                Screen.Group -> {
                                    var group by remember {
                                        mutableStateOf(rules.groupRules[groupId] ?: PlatformGroupRules(enabled = false))
                                    }
                                    Group { BotSwitch(label(ENABLE_GROUP), group.enabled, enabled) { group = group.copy(enabled = it) } }
                                    if (group.enabled) BotGroup(ui, ::label, groupId, entries, group) { group = it }
                                    valid = !group.enabled || (group.triggers.isNotEmpty() &&
                                        group.topicIds?.isEmpty() != true && group.memberIds?.isEmpty() != true)
                                    next = initial.copy(rules = rules.copy(groupRules = rules.groupRules + (groupId to group)))
                                }
                                else -> Unit
                            }
                            Action(label(SAVE), { save(next, parent) }, primary = true, enabled = enabled && valid)
                        }
                    }
                }
            }
        }
    }
}

private fun PlatformPrivateMode.caption() = when (this) {
    PlatformPrivateMode.OWNER_ONLY -> OWNER_ONLY
    PlatformPrivateMode.ALLOWLIST -> ALLOWLIST
    PlatformPrivateMode.ALL -> ALL_PRIVATE
    PlatformPrivateMode.DISABLED -> DISABLED
}

private fun <T> Set<T>.toggled(value: T) = if (value in this) this - value else this + value

internal fun Set<PlatformGroupTrigger>.selectTrigger(trigger: PlatformGroupTrigger): Set<PlatformGroupTrigger> =
    if (trigger == PlatformGroupTrigger.ALL) setOf(trigger)
    else (this - PlatformGroupTrigger.ALL).toggled(trigger)

@Composable
private fun BotGroup(
    ui: BotSettingsPresenter, label: (BotLabel) -> String, groupId: String, directory: List<PlatformDirectoryEntry>,
    group: PlatformGroupRules, change: (PlatformGroupRules) -> Unit,
) {
    val members = group.memberIds
    Section(label(MEMBERS)) {
        AccountChoice(label(ALL_MEMBERS), members == null) { change(group.copy(memberIds = null)) }
        AccountChoice(label(SELECT_MEMBERS), members != null) { change(group.copy(memberIds = members.orEmpty())) }
    }
    if (members != null) {
        BotUsers(ui, label, directory.filter { it.kind == PlatformDirectoryKind.USER && it.parentId == groupId },
            members, false) { change(group.copy(memberIds = it)) }
    }
    Section(label(TRIGGERS)) {
        PlatformGroupTrigger.entries.forEach { trigger ->
            val name = when (trigger) {
                PlatformGroupTrigger.MENTION -> MENTION
                PlatformGroupTrigger.REPLY -> REPLY
                PlatformGroupTrigger.COMMAND -> COMMAND
                PlatformGroupTrigger.ALL -> ALL_MESSAGES
            }
            BotCheck(label(name), trigger in group.triggers) { change(group.copy(triggers = group.triggers.selectTrigger(trigger))) }
        }
    }
    val topics = group.topicIds
    if (topics != null || ui.supportsTopics(groupId, directory)) {
        Section(label(TOPICS)) {
            AccountChoice(label(ALL_TOPICS), topics == null) { change(group.copy(topicIds = null)) }
            AccountChoice(label(SELECT_TOPICS), topics != null) { change(group.copy(topicIds = topics.orEmpty())) }
            if (topics != null) {
                val names = directory.filter { it.kind == PlatformDirectoryKind.TOPIC && it.parentId == groupId }
                    .associate { it.id to it.title }
                (names.keys + topics).forEach { key ->
                    BotCheck(names[key] ?: key, key in topics) { change(group.copy(topicIds = topics.toggled(key))) }
                }
            }
        }
    }
}

@Composable
private fun BotUsers(
    ui: BotSettingsPresenter, label: (BotLabel) -> String, users: List<PlatformDirectoryEntry>,
    selected: Set<String>, single: Boolean, update: (Set<String>) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    val names = users.associate { it.id to it.title }
    val valid = ui.acceptsUserId(input)
    Group {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                Input(input, { input = it.trim() }, label(USER_ID), Modifier.fillMaxWidth(), label = label(USER_ID))
            }
            Action(label(ADD), {
                update(if (single) setOf(input) else selected + input)
                input = ""
            }, enabled = valid)
        }
        if (!valid && input.isNotEmpty()) Text(label(INVALID), Modifier.padding(12.dp), color = Danger)
        (names.keys + selected).forEach { id ->
            val title = names[id]?.let { "$it · $id" } ?: id
            if (single) AccountChoice(title, id in selected) { update(setOf(id)) }
            else BotCheck(title, id in selected) { update(selected.toggled(id)) }
        }
    }
}

@Composable
private fun BotSwitch(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 55.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = Ink, fontWeight = FontWeight.Bold)
        RightAlignedSwitch(checked, change, label, enabled)
    }
}

@Composable
private fun BotCheck(label: String, selected: Boolean, change: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 53.dp)
        .toggleable(selected, role = Role.Checkbox, onValueChange = { change() })
        .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = Ink)
        Checkbox(selected, null, colors = CheckboxDefaults.colors(checkedColor = Accent, uncheckedColor = Muted))
    }
}
