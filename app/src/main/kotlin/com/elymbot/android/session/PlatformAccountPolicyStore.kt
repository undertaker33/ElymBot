package com.elymbot.android.session

import androidx.room.withTransaction
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.PlatformAccountPolicyEntity
import com.elymbot.android.data.PlatformHostingStateEntity
import com.elymbot.android.data.platformVisibilityScopeId
import com.elymbot.android.data.platformConversationScopeId
import com.elymbot.core.contract.*
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.serialization.json.*

data class PlatformAccountPolicySnapshot(val revision: Long, val settings: PlatformAccountSettings)

/** The cutoff prevents old automatic work from resuming after a timed pause. */
internal data class PlatformAccountHostingPause(val cutoffAt: Long?, val pausedUntil: Long?) {
    fun blocksAutomatic(receivedAt: Long, now: Long): Boolean =
        (pausedUntil != null && pausedUntil > now) || receivedAt <= maxOf(cutoffAt ?: Long.MIN_VALUE, pausedUntil ?: Long.MIN_VALUE)
}

/** All writes are revision-checked and scoped to the current installation and account. */
internal class PlatformAccountPolicyStore(private val database: ElymBotDatabase) {
    suspend fun read(identity: ToolInstallationIdentity, account: String): PlatformAccountPolicySnapshot? {
        val row = database.platformRouteDao().accountPolicy(identity.pluginId, identity.instanceId, account) ?: return null
        return runCatching {
            val settings = decodeSettings(row.settingsJson)
            PlatformAccountPolicySnapshot(row.revision, if (identity.pluginId == "qq") normalizeQqHosting(settings) else settings)
        }.getOrNull()
    }

    suspend fun save(
        identity: ToolInstallationIdentity, account: String, expectedRevision: Long?, settings: PlatformAccountSettings,
    ): PlatformAccountPolicySnapshot? = database.withTransaction {
        val current = read(identity, account)
        if (current?.revision != expectedRevision) return@withTransaction null
        val normalized = if (identity.pluginId == "qq") normalizeQqHosting(settings) else settings
        val revision = (current?.revision ?: 0L) + 1
        database.platformRouteDao().putAccountPolicy(PlatformAccountPolicyEntity(
            identity.pluginId, identity.instanceId, account, revision, encodeSettings(normalized).toString(),
        ))
        PlatformAccountPolicySnapshot(revision, normalized)
    }

    suspend fun hosting(key: PlatformHostingKey, route: MessageRoute): PlatformHostingState {
        val scope = platformConversationScopeId(key.installation, route, key.actorId == null)
        val row = database.platformRouteDao().hostingState(key.installation.pluginId, key.installation.instanceId, key.accountId, scope)
        return PlatformHostingState(key, row?.firstUnansweredAt, row?.pausedUntil)
    }

    suspend fun saveHosting(state: PlatformHostingState, route: MessageRoute) {
        val key = state.key
        database.platformRouteDao().putHostingState(PlatformHostingStateEntity(
            key.installation.pluginId, key.installation.instanceId, key.accountId,
            platformConversationScopeId(key.installation, route, key.actorId == null), state.firstUnansweredAt, state.pausedUntil,
        ))
    }

    suspend fun accountPause(identity: ToolInstallationIdentity, account: String): PlatformAccountHostingPause {
        val row = database.platformRouteDao().hostingState(identity.pluginId, identity.instanceId, account, ACCOUNT_PAUSE_SCOPE)
        return PlatformAccountHostingPause(row?.firstUnansweredAt, row?.pausedUntil)
    }

    suspend fun saveAccountPause(identity: ToolInstallationIdentity, account: String, pause: PlatformAccountHostingPause) {
        database.platformRouteDao().putHostingState(PlatformHostingStateEntity(
            identity.pluginId, identity.instanceId, account, ACCOUNT_PAUSE_SCOPE, pause.cutoffAt, pause.pausedUntil,
        ))
    }

    private companion object {
        // Conversation scope IDs are SHA-256 hex strings.
        const val ACCOUNT_PAUSE_SCOPE = "account-pause"
    }
}

/** The old manual mode stored the switch in manualEnabled. Keep its last usable mode as Always. */
internal fun normalizeQqHosting(settings: PlatformAccountSettings): PlatformAccountSettings {
    val hosting = settings.hosting
    if (hosting.mode != PlatformHostingMode.MANUAL) return settings
    return settings.copy(hosting = hosting.copy(mode = PlatformHostingMode.ALWAYS, autoReplyEnabled = hosting.manualEnabled))
}

private fun encodeSettings(settings: PlatformAccountSettings): JsonObject = buildJsonObject {
    put("type", settings.type.name)
    put("communityReplyLimit", settings.communityReplyLimit?.let(::JsonPrimitive) ?: JsonNull)
    val r = settings.rules
    fun strings(key: String, values: Collection<String>) = put(key, JsonArray(values.map(::JsonPrimitive)))
    put("whitelist", r.whitelistEnabled); strings("users", r.users); strings("private", r.privateUsers)
    strings("groups", r.groups); strings("community", r.communityUsers); strings("admins", r.administrators)
    strings("publicGroups", r.publicGroupHistory); strings("wake", r.wakeWords); strings("blocked", r.blockedPatterns)
    put("members", buildJsonArray { r.groupMembers.forEach { add(buildJsonArray { add(it.groupId); add(it.actorId) }) } })
    put("adminPrivate", r.administratorPrivateBypass); put("adminGroup", r.administratorGroupBypass)
    put("privateWake", r.privateWakeRequired); put("adminWake", r.administratorWakeOnly)
    put("groupMention", r.groupMentionTriggers); put("mentionOnly", r.mentionOnlyTriggers); put("commands", r.commandsTrigger)
    put("groupMentionAll", r.groupMentionAllTriggers)
    put("commandsAdminOnly", r.commandsAdminOnly)
    put("replyWhenPermissionDenied", r.replyWhenPermissionDenied)
    put("privateMode", r.privateMode?.name?.let(::JsonPrimitive) ?: JsonNull)
    put("readOnlyChannels", JsonArray(r.readOnlyChannels.map(::JsonPrimitive)))
    put("groupRules", buildJsonObject {
        r.groupRules.forEach { (id, group) ->
            put(id, buildJsonObject {
                put("enabled", group.enabled)
                put("members", group.memberIds?.let { JsonArray(it.map(::JsonPrimitive)) } ?: JsonNull)
                put("topics", group.topicIds?.let { JsonArray(it.map(::JsonPrimitive)) } ?: JsonNull)
                put("triggers", JsonArray(group.triggers.map { JsonPrimitive(it.name) }))
            })
        }
    })
    put("commandAliases", buildJsonObject { r.commandAliases.forEach { (alias, command) -> put(alias, command) } })
    fun rate(value: PlatformRateLimitSettings?): JsonElement = value?.let {
        buildJsonObject {
            put("window", it.windowMillis); put("max", it.maxMessages); put("strategy", it.strategy.name)
            put("stash", it.maxStashedMessages); put("age", it.maxStashAgeMillis)
        }
    } ?: JsonNull
    put("privateRate", rate(r.privateRateLimit)); put("groupRate", rate(r.groupRateLimit))
    val h = settings.hosting
    put("hosting", buildJsonObject {
        put("mode", h.mode.name); put("manual", h.manualEnabled); put("autoReply", h.autoReplyEnabled); put("start", h.windowStart.toString())
        put("end", h.windowEnd.toString()); put("zone", h.zone.id); put("delay", h.replyDelayMillis); put("pause", h.humanPauseMillis)
    })
    put("persona", (settings.persona as? PlatformPersonaSelection.Persona)?.id?.let(::JsonPrimitive) ?: JsonNull)
    put("publicContext", (settings.publicContext as? PlatformPublicContext.FullMain)?.confirmedFor?.let { owner ->
        buildJsonObject {
            put("plugin", owner.installation.pluginId); put("installation", owner.installation.instanceId)
            put("account", owner.accountId); put("actor", owner.actorId)
        }
    } ?: JsonNull)
}

private fun decodeSettings(value: String): PlatformAccountSettings {
    val o = Json.parseToJsonElement(value).jsonObject
    fun s(key: String) = o.getValue(key).jsonPrimitive.content
    fun b(key: String) = o.getValue(key).jsonPrimitive.boolean
    fun strings(key: String) = o.getValue(key).jsonArray.map { it.jsonPrimitive.content }
    val h = o.getValue("hosting").jsonObject
    fun hs(key: String) = h.getValue(key).jsonPrimitive.content
    fun rate(key: String): PlatformRateLimitSettings? = (o[key] as? JsonObject)?.let {
        fun field(name: String) = it.getValue(name).jsonPrimitive
        PlatformRateLimitSettings(field("window").long, field("max").int,
            PlatformRateLimitStrategy.valueOf(field("strategy").content), field("stash").int, field("age").long)
    }
    return PlatformAccountSettings(
        PlatformAccountType.valueOf(s("type")),
        PlatformAdmissionRules(
            whitelistEnabled = b("whitelist"), users = strings("users").toSet(), privateUsers = strings("private").toSet(),
            groups = strings("groups").toSet(), groupMembers = o.getValue("members").jsonArray.map {
                PlatformGroupMember(it.jsonArray[0].jsonPrimitive.content, it.jsonArray[1].jsonPrimitive.content)
            }.toSet(), communityUsers = strings("community").toSet(), administrators = strings("admins").toSet(),
            administratorPrivateBypass = b("adminPrivate"), administratorGroupBypass = b("adminGroup"),
            publicGroupHistory = strings("publicGroups").toSet(), privateWakeRequired = b("privateWake"),
            wakeWords = strings("wake"), administratorWakeOnly = b("adminWake"), groupMentionTriggers = b("groupMention"),
            mentionOnlyTriggers = b("mentionOnly"), commandsTrigger = b("commands"), blockedPatterns = strings("blocked"),
            groupMentionAllTriggers = (o["groupMentionAll"] as? JsonPrimitive)?.booleanOrNull ?: false,
            commandsAdminOnly = (o["commandsAdminOnly"] as? JsonPrimitive)?.booleanOrNull ?: true,
            replyWhenPermissionDenied = (o["replyWhenPermissionDenied"] as? JsonPrimitive)?.booleanOrNull ?: false,
            privateMode = o["privateMode"]?.jsonPrimitive?.contentOrNull?.let { PlatformPrivateMode.valueOf(it) },
            readOnlyChannels = (o["readOnlyChannels"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet().orEmpty(),
            groupRules = (o["groupRules"] as? JsonObject)?.mapValues { (_, element) ->
                val group = element.jsonObject
                fun ids(key: String) = (group[key] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet()
                PlatformGroupRules(group.getValue("enabled").jsonPrimitive.boolean, ids("members"), ids("topics"),
                    ids("triggers").orEmpty().mapTo(mutableSetOf()) { PlatformGroupTrigger.valueOf(it) })
            }.orEmpty(),
            commandAliases = (o["commandAliases"] as? JsonObject)?.mapNotNull { (alias, command) ->
                (command as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { alias to it }
            }?.toMap().orEmpty(),
            privateRateLimit = rate("privateRate"), groupRateLimit = rate("groupRate"),
        ),
        PlatformHostingSettings(PlatformHostingMode.valueOf(hs("mode")), h.getValue("manual").jsonPrimitive.boolean,
            LocalTime.parse(hs("start")), LocalTime.parse(hs("end")), ZoneId.of(hs("zone")),
            h.getValue("delay").jsonPrimitive.long, h.getValue("pause").jsonPrimitive.long,
            (h["autoReply"] as? JsonPrimitive)?.booleanOrNull ?: true),
        o["persona"]?.jsonPrimitive?.contentOrNull?.let { PlatformPersonaSelection.Persona(it) } ?: PlatformPersonaSelection.FollowMain,
        (o["publicContext"] as? JsonObject)?.let { full ->
            runCatching {
                fun field(key: String) = full.getValue(key).jsonPrimitive.content.takeIf(String::isNotBlank) ?: error("Invalid scope")
                PlatformPublicContext.FullMain(PlatformOwnerIdentity(ToolInstallationIdentity(field("plugin"), field("installation")),
                    field("account"), field("actor")))
            }.getOrNull()
        } ?: PlatformPublicContext.Restricted,
        (o["communityReplyLimit"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 },
    )
}
