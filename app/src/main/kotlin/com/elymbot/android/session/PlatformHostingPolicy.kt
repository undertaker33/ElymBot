package com.elymbot.android.session

import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

internal const val QQ_OFFICIAL_PLUGIN_ID = "qq-official"

/** Account settings belong to the host and are scoped to a verified installation and account. */
sealed interface PlatformPersonaSelection {
    data object FollowMain : PlatformPersonaSelection
    data class Persona(val id: String) : PlatformPersonaSelection {
        init { require(id.isNotBlank()) }
    }
}

enum class PlatformHostingMode { MANUAL, ALWAYS, TIME_WINDOW, AFTER_TIMEOUT }

data class PlatformHostingSettings(
    val mode: PlatformHostingMode,
    val manualEnabled: Boolean = false,
    val windowStart: LocalTime = LocalTime.of(9, 0),
    val windowEnd: LocalTime = LocalTime.of(18, 0),
    val zone: ZoneId = ZoneId.systemDefault(),
    val replyDelayMillis: Long = 10 * 60_000L,
    val humanPauseMillis: Long = 30 * 60_000L,
    /** Master switch. Mode and its parameters remain stored while it is off. */
    val autoReplyEnabled: Boolean = true,
) {
    init {
        require(replyDelayMillis > 0)
        require(humanPauseMillis > 0)
    }
}

data class PlatformAccountSettings(
    val type: PlatformAccountType,
    val rules: PlatformAdmissionRules,
    val hosting: PlatformHostingSettings,
    val persona: PlatformPersonaSelection = PlatformPersonaSelection.FollowMain,
    val publicContext: PlatformPublicContext = PlatformPublicContext.Restricted,
    /** Open community replies require an explicitly configured per-thread limit. */
    val communityReplyLimit: Int? = null,
) {
    init { require(communityReplyLimit == null || communityReplyLimit > 0) }
}

/** Full context requires a recorded confirmation for the current verified owner and installation. */
sealed interface PlatformPublicContext {
    data object Restricted : PlatformPublicContext
    data class FullMain(val confirmedFor: PlatformOwnerIdentity) : PlatformPublicContext
}

/** Call after showing the public-reply privacy warning and receiving an explicit choice. */
internal fun confirmFullPublicContext(
    settings: PlatformAccountSettings,
    scope: PlatformOwnerIdentity,
    explicitlyConfirmed: Boolean,
): PlatformAccountSettings {
    if (!explicitlyConfirmed || scope.accountId.isBlank() || scope.actorId.isBlank()) return settings
    return settings.copy(publicContext = PlatformPublicContext.FullMain(scope))
}

/** Recheck the live owner and actual public source whenever context is compiled or restored. */
internal fun allowsFullPublicContext(
    settings: PlatformAccountSettings,
    route: MessageRoute,
    verifiedOwner: PlatformOwnerIdentity?,
): Boolean {
    val confirmation = settings.publicContext as? PlatformPublicContext.FullMain ?: return false
    val owner = verifiedOwner ?: return false
    return confirmation.confirmedFor == owner && owner.accountId.isNotBlank() && owner.actorId.isNotBlank() &&
        route.installationIdentity == owner.installation && route.accountId == owner.accountId &&
        route.actorId == owner.actorId &&
        (route.scene == PlatformMessageScene.COMMENT || route.scene == PlatformMessageScene.DISCUSSION) &&
        !route.contentId.isNullOrBlank() && !route.threadId.isNullOrBlank()
}

/** Community accounts support only continuous or scheduled automatic replies. */
internal fun communityAutomaticEnabled(settings: PlatformAccountSettings, now: Long): Boolean {
    val hosting = settings.hosting
    if (!hosting.autoReplyEnabled) return false
    val time = Instant.ofEpochMilli(now).atZone(hosting.zone).toLocalTime()
    val within = when (hosting.mode) {
        PlatformHostingMode.ALWAYS -> true
        PlatformHostingMode.TIME_WINDOW -> when {
            hosting.windowStart == hosting.windowEnd -> true
            hosting.windowStart < hosting.windowEnd -> time >= hosting.windowStart && time < hosting.windowEnd
            else -> time >= hosting.windowStart || time < hosting.windowEnd
        }
        PlatformHostingMode.MANUAL, PlatformHostingMode.AFTER_TIMEOUT -> false
    }
    return within && (settings.rules.whitelistEnabled || settings.communityReplyLimit != null)
}

internal fun communityReplyAvailable(settings: PlatformAccountSettings, now: Long, replies: Int): Boolean =
    communityAutomaticEnabled(settings, now) &&
        (settings.rules.whitelistEnabled || settings.communityReplyLimit?.let { replies < it } == true)

/** Persist a restriction on identity changes to prevent a later revival. */
internal fun restrictPublicContextForIdentity(
    settings: PlatformAccountSettings,
    verifiedOwner: PlatformOwnerIdentity?,
): PlatformAccountSettings {
    val full = settings.publicContext as? PlatformPublicContext.FullMain ?: return settings
    return if (full.confirmedFor == verifiedOwner) settings else settings.copy(publicContext = PlatformPublicContext.Restricted)
}

/** Offline edits may retain an existing scoped confirmation until the owner is verified again. */
internal fun resolvePlatformPublicContext(
    settings: PlatformAccountSettings,
    previous: PlatformAccountSettings?,
    installation: ToolInstallationIdentity,
    accountId: String?,
    verifiedOwner: PlatformOwnerIdentity?,
    stoppedEdit: Boolean,
    confirmPublicFull: Boolean,
): PlatformAccountSettings {
    val restricted = settings.copy(publicContext = PlatformPublicContext.Restricted)
    if (!stoppedEdit && confirmPublicFull && verifiedOwner != null) {
        return confirmFullPublicContext(restricted, verifiedOwner, true)
    }
    if (previous?.publicContext != settings.publicContext) return restricted
    if (stoppedEdit) {
        val full = settings.publicContext as? PlatformPublicContext.FullMain ?: return restricted
        return if (accountId != null && full.confirmedFor.installation == installation &&
            full.confirmedFor.accountId == accountId
        ) settings else restricted
    }
    return restrictPublicContextForIdentity(settings, verifiedOwner)
}

internal fun platformAccountDefaults(type: PlatformAccountType, qq: Boolean = false) = PlatformAccountSettings(
    type = type,
    rules = PlatformAdmissionRules(),
    hosting = PlatformHostingSettings(
        mode = if (!qq && type == PlatformAccountType.SHARED) PlatformHostingMode.MANUAL else PlatformHostingMode.ALWAYS,
        autoReplyEnabled = !qq || type != PlatformAccountType.SHARED,
    ),
)

internal fun telegramAccountDefaults(): PlatformAccountSettings = platformAccountDefaults(PlatformAccountType.BOT).let {
    it.copy(rules = it.rules.copy(privateMode = PlatformPrivateMode.OWNER_ONLY),
        hosting = it.hosting.copy(autoReplyEnabled = false))
}

/** QQ Official Bot accounts start closed to private senders until a host owner is selected. */
internal fun qqOfficialAccountDefaults(): PlatformAccountSettings =
    platformAccountDefaults(PlatformAccountType.BOT).copy(
        rules = PlatformAdmissionRules(
            privateMode = PlatformPrivateMode.OWNER_ONLY,
            administratorPrivateBypass = false,
            administratorGroupBypass = false,
        ),
    )

/** Account changes must not copy policy between independently identified platform integrations. */
internal fun platformAccountDefaultsForPlugin(
    pluginId: String,
    type: PlatformAccountType,
): PlatformAccountSettings = when (pluginId) {
    "qq" -> platformAccountDefaults(type, qq = true)
    "telegram" -> if (type == PlatformAccountType.BOT) telegramAccountDefaults() else platformAccountDefaults(type)
    QQ_OFFICIAL_PLUGIN_ID -> if (type == PlatformAccountType.BOT) qqOfficialAccountDefaults() else platformAccountDefaults(type)
    else -> platformAccountDefaults(type)
}

/** Preserve account rules and hosting preferences when changing account type. */
internal fun switchPlatformAccountType(
    supported: Set<PlatformAccountType>,
    current: PlatformAccountSettings,
    target: PlatformAccountType,
): PlatformAccountSettings? {
    if (target !in supported || current.type !in supported) return null
    return if (target == current.type) current else {
        current.copy(type = target, publicContext = PlatformPublicContext.Restricted)
    }
}

/** Persist this key and state per conversation. Never transfer them to another login or installation. */
internal data class PlatformHostingKey(
    val installation: ToolInstallationIdentity,
    val accountId: String,
    val conversationId: String,
    val contentId: String? = null,
    val threadId: String? = null,
    val actorId: String? = null,
) {
    init {
        require(accountId.isNotBlank() && conversationId.isNotBlank())
    }
}

internal data class PlatformHostingState(
    val key: PlatformHostingKey,
    val firstUnansweredAt: Long? = null,
    val pausedUntil: Long? = null,
)

internal enum class PlatformHostingAction { RECORD, WAIT, RESPOND }

internal data class PlatformHostingDecision(
    val state: PlatformHostingState,
    val action: PlatformHostingAction,
    val dueAt: Long? = null,
    /** Cancel queued and unsent automatic replies for this key only. */
    val cancelUnsent: Boolean = false,
)

/**
 * The caller persists each returned state and schedules dueAt without resetting the first timestamp.
 * Call [onDue] again at execution and [onHuman] before sending any segment.
 */
internal class PlatformHostingPolicy(private val clock: Clock = Clock.systemUTC()) {
    fun onTrigger(
        state: PlatformHostingState,
        settings: PlatformHostingSettings,
        source: com.elymbot.core.contract.PlatformInboundSource,
    ): PlatformHostingDecision {
        val now = clock.millis()
        val live = expirePause(state, now)
        if (source != com.elymbot.core.contract.PlatformInboundSource.REAL_TIME) {
            return PlatformHostingDecision(live, PlatformHostingAction.RECORD)
        }
        if (live.pausedUntil != null || !enabledAt(settings, now)) {
            return PlatformHostingDecision(
                live.copy(firstUnansweredAt = null), PlatformHostingAction.RECORD,
                cancelUnsent = live.firstUnansweredAt != null,
            )
        }
        val pending = live.copy(firstUnansweredAt = live.firstUnansweredAt ?: now)
        return evaluate(pending, settings, now)
    }

    /** A timer firing never creates a trigger or revives messages received during a pause. */
    fun onDue(state: PlatformHostingState, settings: PlatformHostingSettings): PlatformHostingDecision {
        val now = clock.millis()
        val live = expirePause(state, now)
        if (live.firstUnansweredAt == null || live.pausedUntil != null || !enabledAt(settings, now)) {
            return PlatformHostingDecision(
                live.copy(firstUnansweredAt = null), PlatformHostingAction.RECORD,
                cancelUnsent = live.firstUnansweredAt != null,
            )
        }
        return evaluate(live, settings, now)
    }

    /** App manual takeover always pauses; observed human speech pauses only shared accounts. */
    fun onHuman(
        state: PlatformHostingState,
        settings: PlatformHostingSettings,
        type: PlatformAccountType,
        manualTakeover: Boolean,
    ): PlatformHostingDecision {
        if (type == PlatformAccountType.BOT && !manualTakeover) {
            return PlatformHostingDecision(state, PlatformHostingAction.RECORD)
        }
        val until = addBounded(clock.millis(), settings.humanPauseMillis)
        return PlatformHostingDecision(
            state.copy(firstUnansweredAt = null, pausedUntil = until),
            PlatformHostingAction.RECORD,
            cancelUnsent = true,
        )
    }

    /** Confirmed delivery clears only the pending batch, preserving any concurrent pause. */
    fun onDelivered(state: PlatformHostingState): PlatformHostingState = state.copy(firstUnansweredAt = null)

    fun resume(state: PlatformHostingState): PlatformHostingState =
        state.copy(firstUnansweredAt = null, pausedUntil = null)

    private fun evaluate(
        state: PlatformHostingState,
        settings: PlatformHostingSettings,
        now: Long,
    ): PlatformHostingDecision {
        val first = state.firstUnansweredAt ?: return PlatformHostingDecision(state, PlatformHostingAction.RECORD)
        val due = if (settings.mode == PlatformHostingMode.AFTER_TIMEOUT) {
            addBounded(first, settings.replyDelayMillis)
        } else first
        return if (now >= due) PlatformHostingDecision(state, PlatformHostingAction.RESPOND)
        else PlatformHostingDecision(state, PlatformHostingAction.WAIT, dueAt = due)
    }

    private fun enabledAt(settings: PlatformHostingSettings, now: Long): Boolean = settings.autoReplyEnabled && when (settings.mode) {
        PlatformHostingMode.MANUAL -> settings.manualEnabled
        PlatformHostingMode.ALWAYS, PlatformHostingMode.AFTER_TIMEOUT -> true
        PlatformHostingMode.TIME_WINDOW -> {
            val time = Instant.ofEpochMilli(now).atZone(settings.zone).toLocalTime()
            val start = settings.windowStart
            val end = settings.windowEnd
            when {
                start == end -> true
                start < end -> time >= start && time < end
                else -> time >= start || time < end
            }
        }
    }

    private fun expirePause(state: PlatformHostingState, now: Long): PlatformHostingState =
        if (state.pausedUntil != null && now >= state.pausedUntil) {
            state.copy(pausedUntil = null, firstUnansweredAt = null)
        } else state

    private fun addBounded(value: Long, duration: Long): Long =
        if (value > Long.MAX_VALUE - duration) Long.MAX_VALUE else value + duration
}
