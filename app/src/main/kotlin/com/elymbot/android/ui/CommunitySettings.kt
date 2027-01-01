package com.elymbot.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.android.session.PlatformAccountSettings
import com.elymbot.android.session.PlatformHostingMode
import com.elymbot.android.session.PlatformPersonaSelection
import com.elymbot.android.session.PlatformPublicContext
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformDirectoryEntry
import com.elymbot.core.contract.PlatformDirectoryKind
import com.elymbot.core.contract.PlatformRuntimePhase
import kotlinx.coroutines.flow.first

private enum class CommunityEditor { Owner, Context, Replies, Persona }

private val communityUserId = Regex("[A-Za-z0-9_-]{1,80}")

internal fun communityOwnerTarget(
    input: String,
    accountId: String,
    owner: String?,
    directory: List<PlatformDirectoryEntry>,
): String? = input.trim().takeIf { id ->
    id != accountId && id != owner && communityUserId.matches(id) &&
        directory.none { it.id == id && (it.kind != PlatformDirectoryKind.USER || it.parentId != null) }
}

internal fun communityCandidates(entries: List<PlatformDirectoryEntry>, accountId: String): List<PlatformDirectoryEntry> {
    val excluded = entries.filter { it.kind != PlatformDirectoryKind.USER || it.parentId != null }.mapTo(mutableSetOf()) { it.id }
    return entries.filter { it.id != accountId && it.id !in excluded && communityUserId.matches(it.id) }.distinctBy { it.id }
}

internal data class CommunityReplyDraft(
    val automatic: Boolean,
    val timed: Boolean,
    val start: String,
    val end: String,
    val whitelist: Boolean,
    val users: Set<String>,
    val limit: String,
) {
    constructor(settings: PlatformAccountSettings) : this(
        settings.hosting.autoReplyEnabled,
        settings.hosting.mode == PlatformHostingMode.TIME_WINDOW,
        settings.hosting.windowStart.toString(), settings.hosting.windowEnd.toString(),
        settings.rules.whitelistEnabled, settings.rules.communityUsers, settings.communityReplyLimit?.toString().orEmpty(),
    )

    val error: Int? get() = when {
        automatic && timed && (parseQrBotTime(start) == null || parseQrBotTime(end) == null) ->
            R.string.community_invalid_time
        !whitelist && (automatic || limit.isNotBlank()) && (limit.toIntOrNull() ?: 0) <= 0 ->
            R.string.community_limit_required
        else -> null
    }

    fun applyTo(settings: PlatformAccountSettings): PlatformAccountSettings {
        require(error == null)
        return settings.copy(
            hosting = settings.hosting.copy(
                autoReplyEnabled = automatic, manualEnabled = false,
                mode = if (timed) PlatformHostingMode.TIME_WINDOW else PlatformHostingMode.ALWAYS,
                windowStart = parseQrBotTime(start) ?: settings.hosting.windowStart,
                windowEnd = parseQrBotTime(end) ?: settings.hosting.windowEnd,
            ),
            rules = settings.rules.copy(whitelistEnabled = whitelist, communityUsers = users),
            communityReplyLimit = if (whitelist) settings.communityReplyLimit else limit.toIntOrNull(),
        )
    }
}

@Composable
internal fun CommunitySettings(
    service: ElymBotUiService,
    session: String,
    live: PlatformAccountUiState,
    settings: PlatformAccountSettings,
    enabled: Boolean,
    perform: (suspend () -> PlatformUiActionResult) -> Unit,
) {
    val installation = live.installation
    val plugin = installation.pluginId
    val account = live.accountId?.takeIf { live.runtime.phase == PlatformRuntimePhase.CONNECTED }
    val personas by service.personas.collectAsStateWithLifecycle(emptyList())
    val selected = settings.persona
    var editor by remember { mutableStateOf<CommunityEditor?>(null) }
    var enableOnOpen by remember { mutableStateOf(false) }
    val dismiss = { editor = null }
    fun save(next: PlatformAccountSettings, full: Boolean = false) {
        perform {
            service.savePlatformAccountSettings(
                session, installation, live.editingAccountId, live.policy?.revision, next, full,
            ).also { if (it == PlatformUiActionResult.Completed) dismiss() }
        }
    }

    Group {
        ListRow(stringResource(R.string.pa_persona_page), R.drawable.elym_chat, { editor = CommunityEditor.Persona },
            subtitle = if (selected is PlatformPersonaSelection.Persona) {
                personas.find { it.id == selected.id }?.name ?: selected.id
            } else stringResource(R.string.pa_follow), enabled = enabled)
        if (settings.type == PlatformAccountType.BOT) {
            HorizontalDivider(color = Line)
            ListRow(stringResource(R.string.community_owner), R.drawable.elym_person, { editor = CommunityEditor.Owner },
                subtitle = live.ownerActorId ?: stringResource(if (account == null) R.string.elym_stopped else R.string.pa_unbound),
                enabled = enabled && account != null)
            if (account != null && live.ownerActorId != null) {
                HorizontalDivider(color = Line)
                ListRow(stringResource(R.string.community_context), R.drawable.elym_lock, { editor = CommunityEditor.Context },
                    subtitle = stringResource(if (settings.publicContext is PlatformPublicContext.FullMain) R.string.pa_full else R.string.pa_restricted),
                    enabled = enabled)
            }
        }
    }
    Group {
        Column(Modifier.padding(horizontal = 14.dp)) {
            PolicySwitch(R.string.community_auto, settings.hosting.autoReplyEnabled, enabled) { on ->
                val draft = CommunityReplyDraft(settings).copy(automatic = on)
                if (draft.error != null) {
                    enableOnOpen = on
                    editor = CommunityEditor.Replies
                } else save(draft.applyTo(settings))
            }
        }
        HorizontalDivider(color = Line)
        ListRow(stringResource(R.string.community_rules), R.drawable.elym_sliders, {
            enableOnOpen = false
            editor = CommunityEditor.Replies
        }, subtitle = stringResource(if (settings.rules.whitelistEnabled) R.string.community_whitelist else R.string.community_open),
            enabled = enabled)
    }
    val page = editor ?: return
    val entries = if (account != null && (page == CommunityEditor.Owner || page == CommunityEditor.Replies)) {
        val directory by remember(service, session, installation, account) {
            service.platformObservedDirectory(session, plugin)
        }.collectAsStateWithLifecycle(emptyList())
        directory
    } else emptyList()
    when (page) {
        CommunityEditor.Owner -> if (account != null) {
            CommunityOwnerSheet(entries, account, live.ownerActorId, enabled, dismiss) { actor ->
                perform {
                    val latest = service.platformAccountSettings(session, plugin).first()
                    if (latest?.installation != installation || latest.accountId != account ||
                        latest.ownerActorId != live.ownerActorId || latest.policy != live.policy
                    ) PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsConflict)
                    else service.bindPlatformOwner(session, installation, account, actor).also {
                        if (it == PlatformUiActionResult.Completed) dismiss()
                    }
                }
            }
        }
        CommunityEditor.Context, CommunityEditor.Persona -> {
            val context = page == CommunityEditor.Context
            Sheet(stringResource(if (context) R.string.community_context else R.string.pa_persona_page), dismiss, canDismiss = enabled) {
                AccountEditor(if (context) AccountPage.Public else AccountPage.Persona, live, personas, plugin,
                    !enabled, ::save, null, {})
            }
        }
        CommunityEditor.Replies -> Sheet(stringResource(R.string.community_rules), dismiss, canDismiss = enabled) {
            CommunityReplyEditor(settings, communityCandidates(entries, live.editingAccountId.orEmpty()), enabled, enableOnOpen, dismiss) { save(it) }
        }
    }
}

@Composable
private fun CommunityOwnerSheet(
    directory: List<PlatformDirectoryEntry>,
    accountId: String,
    owner: String?,
    enabled: Boolean,
    dismiss: () -> Unit,
    bind: (String?) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val target = communityOwnerTarget(query, accountId, owner, directory)
    val candidates = remember(directory, accountId) { communityCandidates(directory, accountId) }
    var unbind by remember { mutableStateOf(false) }
    val filtered = candidates.filter { query.matchesPageSearch(it.title, it.id, it.username.orEmpty()) }
    Sheet(stringResource(R.string.community_owner), dismiss, canDismiss = enabled) {
        if (owner != null) {
            AccountLine(R.string.community_owner, owner)
            Action(stringResource(R.string.pa_unbind), { unbind = true }, danger = true, enabled = enabled)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                Field(stringResource(R.string.community_owner_input), query, { if (enabled) query = it })
            }
            Action(stringResource(if (owner == null) R.string.community_bind else R.string.community_replace),
                { target?.let(bind) }, primary = true, enabled = enabled && target != null)
        }
        if (filtered.isEmpty() && target == null && query.isNotBlank()) {
            Text(stringResource(R.string.community_invalid_owner), color = Danger)
        }
        if (filtered.isNotEmpty()) Group {
            filtered.forEach { entry ->
                ListRow(entry.title.ifBlank { entry.id }, R.drawable.elym_person, { bind(entry.id) },
                    subtitle = entry.id, selected = owner == entry.id, enabled = enabled && owner != entry.id)
            }
        }
    }
    if (unbind && owner != null) {
        val cancel = { unbind = false }
        ElymDialog(
            onDismissRequest = cancel,
            message = stringResource(R.string.community_unbind_confirm, owner),
            confirmLabel = stringResource(R.string.pa_unbind),
            confirmDanger = true, confirmEnabled = enabled,
            dismissLabel = stringResource(R.string.elym_cancel), onDismissAction = cancel,
            onConfirm = { cancel(); bind(null) },
        )
    }
}

@Composable
private fun CommunityReplyEditor(
    settings: PlatformAccountSettings,
    users: List<PlatformDirectoryEntry>,
    enabled: Boolean,
    enableOnOpen: Boolean,
    dismiss: () -> Unit,
    save: (PlatformAccountSettings) -> Unit,
) {
    val original = remember { settings }
    var draft by remember { mutableStateOf(CommunityReplyDraft(settings).copy(automatic = enableOnOpen || settings.hosting.autoReplyEnabled)) }
    var input by remember { mutableStateOf("") }
    val changed = original != settings
    val error = if (changed) R.string.community_settings_changed else draft.error
    val editable = enabled && !changed
    Group {
        Column(Modifier.padding(horizontal = 14.dp)) {
            PolicySwitch(R.string.community_auto, draft.automatic, editable) { draft = draft.copy(automatic = it) }
        }
        if (draft.automatic) {
            AccountChoice(stringResource(R.string.community_always), !draft.timed) {
                if (editable) draft = draft.copy(timed = false)
            }
            AccountChoice(stringResource(R.string.community_window), draft.timed) {
                if (editable) draft = draft.copy(timed = true)
            }
            if (draft.timed) {
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) {
                        Field(stringResource(R.string.pa_from), draft.start, { if (editable) draft = draft.copy(start = it) })
                    }
                    Box(Modifier.weight(1f)) {
                        Field(stringResource(R.string.pa_until), draft.end, { if (editable) draft = draft.copy(end = it) })
                    }
                }
                val start = parseQrBotTime(draft.start)
                val end = parseQrBotTime(draft.end)
                if (start != null && end != null && end <= start) {
                    Text(stringResource(if (end == start) R.string.community_all_day else R.string.community_next_day),
                        Modifier.padding(12.dp), color = Accent)
                }
            }
        }
    }
    Group {
        AccountChoice(stringResource(R.string.community_whitelist), draft.whitelist) {
            if (editable) draft = draft.copy(whitelist = true)
        }
        AccountChoice(stringResource(R.string.community_open), !draft.whitelist) {
            if (editable) draft = draft.copy(whitelist = false)
        }
    }
    if (draft.whitelist) {
        val id = input.trim()
        val valid = id.isNotEmpty() && id.none { it.isWhitespace() || it.isISOControl() } && id !in draft.users
        Field(stringResource(R.string.pa_owner_user_id), input, { if (editable) input = it })
        Action(stringResource(R.string.community_add), {
            draft = draft.copy(users = draft.users + id)
            input = ""
        }, enabled = editable && valid)
        val entries = users.associateBy { it.id }
        val visible = (draft.users + entries.keys).filter { id.matchesPageSearch(it, entries[it]?.title.orEmpty()) }
        if (visible.isNotEmpty()) Group {
            visible.forEach { user ->
                val selected = user in draft.users
                ListRow(entries[user]?.title?.takeIf { it.isNotBlank() } ?: user, R.drawable.elym_person, {
                    draft = draft.copy(users = if (selected) draft.users - user else draft.users + user)
                    input = ""
                }, subtitle = user.takeIf { !entries[user]?.title.isNullOrBlank() },
                    badge = stringResource(if (selected) R.string.community_remove else R.string.community_add),
                    selected = selected, enabled = editable, trailing = false)
            }
        }
    } else {
        Field(stringResource(R.string.community_limit), draft.limit, { if (editable) draft = draft.copy(limit = it) })
    }
    if (error != null) Text(stringResource(error), color = Danger)
    if (draft.whitelist && input.isNotBlank()) Text(stringResource(R.string.community_pending_id), color = Muted)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Action(stringResource(R.string.elym_cancel), dismiss, enabled = enabled)
        Action(stringResource(R.string.elym_save), { save(draft.applyTo(original)) },
            primary = true, enabled = editable && error == null && (!draft.whitelist || input.isBlank()))
    }
}
