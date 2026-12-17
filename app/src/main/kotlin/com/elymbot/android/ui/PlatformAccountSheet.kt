package com.elymbot.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.android.session.*
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformRuntimePhase
import java.time.LocalTime

@Composable
internal fun PlatformAccountSheet(
    model: ElymBotViewModel,
    sessionId: String,
    pluginId: String,
    title: String,
    status: String,
    connectionControls: Boolean,
    dismiss: () -> Unit,
) {
    val service = model.service
    val state by remember(sessionId, pluginId) {
        service.platformAccountSettings(sessionId, pluginId)
    }.collectAsStateWithLifecycle(null)
    val personas by service.personas.collectAsStateWithLifecycle(emptyList())
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<Int?>(null) }
    fun submit(call: suspend () -> PlatformUiActionResult) {
        if (busy) return
        busy = true
        failure = null
        model.perform {
            try {
                failure = (call() as? PlatformUiActionResult.Rejected)?.reason?.label
            } finally {
                busy = false
            }
        }
    }
    Sheet(title, dismiss, maxContentHeightFraction = 0.88f, deliberateSwipe = true, canDismiss = !busy) {
        Text(status, color = Ink)
        failure?.let { Text(stringResource(it), color = Danger) }
        val live = state
        if (live == null || live.supportedAccountTypes.isEmpty()) {
            Text(stringResource(R.string.pa_unavailable), color = Muted)
        } else {
            val account = live.accountId
            account?.let { Text(it, color = Ink) }
            key(live.installation, account, live.policy, live.ownerActorId) {
                val policy = live.policy?.settings
                val supported = live.supportedAccountTypes
                var draft by remember { mutableStateOf(policy ?: supported.singleOrNull()?.let(::platformAccountDefaults)) }
                var confirmFull by remember { mutableStateOf(false) }
                var confirmDefaults by remember { mutableStateOf(false) }
                var confirmLogout by remember { mutableStateOf(false) }
                var binding by remember { mutableStateOf<String?>(null) }
                fun save(settings: PlatformAccountSettings, full: Boolean = false) {
                    submit {
                        service.savePlatformAccountSettings(sessionId, live.installation, account, live.policy?.revision, settings, full).also {
                                if (pluginId == QqPluginId && it == PlatformUiActionResult.Completed) dismiss()
                            }
                    }
                }
                Text(stringResource(R.string.pa_type), color = Ink)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    supported.forEach { type ->
                        val name = stringResource(if (type == PlatformAccountType.BOT) R.string.pa_bot else R.string.pa_shared)
                        if (supported.size == 1) Text(name, color = Muted)
                        else TagChip(name, draft?.type == type) {
                            if (!busy) draft = draft?.let { previewPlatformAccountType(supported, it, type)?.preserved }
                                ?: platformAccountDefaults(type)
                        }
                    }
                }
                if (connectionControls) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (live.runtime.phase) {
                            PlatformRuntimePhase.STOPPED, PlatformRuntimePhase.FAILED ->
                                Action(stringResource(R.string.pa_start), { submit { service.startPlatform(sessionId, pluginId) } },
                                    enabled = !busy && policy != null && policy.type == draft?.type)
                            PlatformRuntimePhase.WAITING_FOR_LOGIN ->
                                Action(stringResource(R.string.pa_login), { submit { service.refreshPlatformLogin(sessionId, pluginId) } },
                                    enabled = !busy && policy != null && policy.type == draft?.type)
                            PlatformRuntimePhase.CONNECTED ->
                                Action(stringResource(R.string.pa_logout), { confirmLogout = true }, enabled = !busy)
                            else -> Unit
                        }
                        if (live.runtime.phase !in setOf(PlatformRuntimePhase.STOPPED, PlatformRuntimePhase.STOPPING)) {
                            Action(stringResource(R.string.pa_stop), { submit { service.stopPlatform(sessionId, pluginId) } }, enabled = !busy)
                        }
                    }
                }
                val settings = draft
                if (settings != null) {
                    if (policy != null && settings.type != policy.type) {
                        Action(stringResource(R.string.pa_defaults), { confirmDefaults = true }, enabled = !busy)
                    }
                    if (account != null && policy?.type == PlatformAccountType.BOT && settings.type == policy.type) {
                        Text(stringResource(R.string.pa_owner), color = Ink)
                        live.ownerActorId?.let { owner ->
                            Text(owner, color = Ink)
                            Action(stringResource(R.string.pa_unbind), { binding = "" }, enabled = !busy)
                        }
                        val actors = live.observedPrivateRoutes.filter {
                            it.scene == PlatformMessageScene.PRIVATE && it.accountId == account && it.installationIdentity == live.installation
                        }.mapNotNull { it.actorId }.distinct().filter { it != live.ownerActorId && it.isNotBlank() }
                        if (actors.isEmpty() && live.ownerActorId == null) Text(stringResource(R.string.pa_no_owner), color = Muted)
                        actors.forEach { actor ->
                            Action(stringResource(R.string.pa_bind, actor), { binding = actor }, enabled = !busy)
                        }
                    }
                    Text(stringResource(R.string.pa_persona), color = Ink)
                    TagStrip(androidx.compose.foundation.rememberScrollState()) {
                        TagChip(stringResource(R.string.pa_follow), settings.persona == PlatformPersonaSelection.FollowMain) {
                            draft = settings.copy(persona = PlatformPersonaSelection.FollowMain)
                        }
                        personas.filter { it.id.isNotBlank() }.forEach { card ->
                            val selection = PlatformPersonaSelection.Persona(card.id)
                            TagChip(card.name, settings.persona == selection) { draft = settings.copy(persona = selection) }
                        }
                    }
                    if (live.capabilities.scenes.any { (scene, capability) ->
                            scene in setOf(PlatformMessageScene.COMMENT, PlatformMessageScene.DISCUSSION) && capability.send
                        }) {
                        Text(stringResource(R.string.pa_public), color = Ink)
                        val full = settings.publicContext is PlatformPublicContext.FullMain
                        TagChip(stringResource(R.string.pa_restricted), !full) {
                            draft = settings.copy(publicContext = PlatformPublicContext.Restricted)
                        }
                        if (live.ownerActorId != null && settings == policy && account != null) {
                            TagChip(stringResource(R.string.pa_full), full) {
                                if (!busy && !full && policy == settings) confirmFull = true
                            }
                        }
                    }
                    key(settings.rules, settings.hosting) { PlatformRulesEditor(settings, busy, pluginId == QqPluginId) { save(it) } }
                    if (confirmFull) AccountConfirmation(R.string.pa_full, stringResource(R.string.pa_full_warning), { confirmFull = false }) {
                        save(settings, true)
                    }
                    if (confirmDefaults) AccountConfirmation(R.string.pa_defaults, stringResource(R.string.pa_reset_warning), { confirmDefaults = false }) {
                        draft = platformAccountDefaults(settings.type)
                    }
                    if (confirmLogout) AccountConfirmation(R.string.pa_logout, account.orEmpty(), { confirmLogout = false }) {
                        submit { service.logoutPlatform(sessionId, pluginId) }
                    }
                    binding?.let { actor ->
                        if (account != null) AccountConfirmation(
                            if (actor.isBlank()) R.string.pa_unbind else R.string.pa_bind_owner,
                            stringResource(R.string.pa_bind_warning, actor.ifBlank { live.ownerActorId.orEmpty() }),
                            { binding = null },
                        ) { submit { service.bindPlatformOwner(sessionId, live.installation, account, actor.ifBlank { null }) } }
                    }
                }
            }
        }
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
private fun PlatformRulesEditor(settings: PlatformAccountSettings, busy: Boolean, qq: Boolean, save: (PlatformAccountSettings) -> Unit) {
    val hosting = settings.hosting
    val rules = settings.rules
    var mode by remember { mutableStateOf(hosting.mode) }
    var manual by remember { mutableStateOf(hosting.manualEnabled) }
    var start by remember { mutableStateOf(hosting.windowStart.toString()) }
    var end by remember { mutableStateOf(hosting.windowEnd.toString()) }
    var delay by remember { mutableStateOf((hosting.replyDelayMillis / 60000).toString()) }
    var pause by remember { mutableStateOf((hosting.humanPauseMillis / 60000).toString()) }
    var whitelist by remember { mutableStateOf(rules.whitelistEnabled) }
    var users by remember { mutableStateOf(rules.users.joinToString("\n")) }
    var privateUsers by remember { mutableStateOf(rules.privateUsers.joinToString("\n")) }
    var groups by remember { mutableStateOf(rules.groups.joinToString("\n")) }
    var members by remember { mutableStateOf(rules.groupMembers.joinToString("\n") { "${it.groupId} / ${it.actorId}" }) }
    var community by remember { mutableStateOf(rules.communityUsers.joinToString("\n")) }
    var invalid by remember { mutableStateOf(false) }
    Text(stringResource(R.string.pa_hosting), color = Ink)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PlatformHostingMode.entries.forEach { option ->
            val label = when (option) {
                PlatformHostingMode.MANUAL -> R.string.pa_manual
                PlatformHostingMode.ALWAYS -> R.string.pa_always
                PlatformHostingMode.TIME_WINDOW -> R.string.pa_window
                PlatformHostingMode.AFTER_TIMEOUT -> R.string.pa_timeout
            }
            TagChip(stringResource(label), option == mode) { mode = option }
        }
    }
    when (mode) {
        PlatformHostingMode.MANUAL -> TagChip(stringResource(R.string.pa_enabled), manual) { manual = !manual }
        PlatformHostingMode.TIME_WINDOW -> {
            Text(hosting.zone.id, color = Muted)
            Field(stringResource(R.string.pa_from), start, { start = it })
            Field(stringResource(R.string.pa_until), end, { end = it })
        }
        PlatformHostingMode.AFTER_TIMEOUT -> Field(stringResource(R.string.pa_delay), delay, { delay = it })
        PlatformHostingMode.ALWAYS -> Unit
    }
    if (settings.type == PlatformAccountType.SHARED) {
        Field(stringResource(R.string.pa_pause), pause, { pause = it })
    }
    if (!qq) TagChip(stringResource(R.string.pa_whitelist), whitelist) { whitelist = !whitelist }
    if (!qq && whitelist) {
        Field(stringResource(R.string.pa_users), users, { users = it }, multiline = true)
        Field(stringResource(R.string.pa_private), privateUsers, { privateUsers = it }, multiline = true)
        Field(stringResource(R.string.pa_groups), groups, { groups = it }, multiline = true)
        Field(stringResource(R.string.pa_members), members, { members = it }, multiline = true)
        Field(stringResource(R.string.pa_community), community, { community = it }, multiline = true)
    }
    if (invalid) Text(stringResource(R.string.elym_invalid_input), color = Danger)
    Action(stringResource(R.string.elym_save), {
        fun String.ids() = lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        fun String.duration(original: Long): Long =
            if (this == (original / 60000).toString()) original else Math.multiplyExact(trim().toLong(), 60000L)
        val updated = runCatching {
            val nextHosting = hosting.copy(
                mode = mode, manualEnabled = manual,
                windowStart = if (mode == PlatformHostingMode.TIME_WINDOW) LocalTime.parse(start.trim()) else hosting.windowStart,
                windowEnd = if (mode == PlatformHostingMode.TIME_WINDOW) LocalTime.parse(end.trim()) else hosting.windowEnd,
                replyDelayMillis = if (mode == PlatformHostingMode.AFTER_TIMEOUT) delay.duration(hosting.replyDelayMillis) else hosting.replyDelayMillis,
                humanPauseMillis = if (settings.type == PlatformAccountType.SHARED) pause.duration(hosting.humanPauseMillis) else hosting.humanPauseMillis,
            )
            require(mode != PlatformHostingMode.TIME_WINDOW || nextHosting.windowStart != nextHosting.windowEnd)
            val nextRules = if (qq) rules else if (!whitelist) rules.copy(whitelistEnabled = false) else rules.copy(
                whitelistEnabled = true, users = users.ids(), privateUsers = privateUsers.ids(),
                groups = groups.ids(), communityUsers = community.ids(),
                groupMembers = members.ids().mapTo(mutableSetOf()) { row ->
                    val parts = row.split(" / ")
                    require(parts.size == 2 && parts.none { it.isBlank() })
                    PlatformGroupMember(parts[0].trim(), parts[1].trim())
                },
            )
            settings.copy(hosting = nextHosting, rules = nextRules)
        }.getOrNull()
        invalid = updated == null
        if (updated != null) save(updated)
    }, primary = true, enabled = !busy)
}
