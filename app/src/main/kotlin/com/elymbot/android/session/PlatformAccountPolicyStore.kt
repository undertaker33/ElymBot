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

/** All writes are revision-checked and scoped to the current installation and account. */
internal class PlatformAccountPolicyStore(private val database: ElymBotDatabase) {
    suspend fun read(identity: ToolInstallationIdentity, account: String): PlatformAccountPolicySnapshot? {
        val row = database.platformRouteDao().accountPolicy(identity.pluginId, identity.instanceId, account) ?: return null
        return runCatching { PlatformAccountPolicySnapshot(row.revision, decodeSettings(row.settingsJson)) }.getOrNull()
    }

    suspend fun save(
        identity: ToolInstallationIdentity, account: String, expectedRevision: Long?, settings: PlatformAccountSettings,
    ): PlatformAccountPolicySnapshot? = database.withTransaction {
        val current = read(identity, account)
        if (current?.revision != expectedRevision) return@withTransaction null
        val revision = (current?.revision ?: 0L) + 1
        database.platformRouteDao().putAccountPolicy(PlatformAccountPolicyEntity(
            identity.pluginId, identity.instanceId, account, revision, encodeSettings(settings).toString(),
        ))
        PlatformAccountPolicySnapshot(revision, settings)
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
}

private fun encodeSettings(settings: PlatformAccountSettings): JsonObject = buildJsonObject {
    put("type", settings.type.name)
    val r = settings.rules
    fun strings(key: String, values: Collection<String>) = put(key, JsonArray(values.map(::JsonPrimitive)))
    put("whitelist", r.whitelistEnabled); strings("users", r.users); strings("private", r.privateUsers)
    strings("groups", r.groups); strings("community", r.communityUsers); strings("admins", r.administrators)
    strings("publicGroups", r.publicGroupHistory); strings("wake", r.wakeWords); strings("blocked", r.blockedPatterns)
    put("members", buildJsonArray { r.groupMembers.forEach { add(buildJsonArray { add(it.groupId); add(it.actorId) }) } })
    put("adminPrivate", r.administratorPrivateBypass); put("adminGroup", r.administratorGroupBypass)
    put("privateWake", r.privateWakeRequired); put("adminWake", r.administratorWakeOnly)
    put("groupMention", r.groupMentionTriggers); put("mentionOnly", r.mentionOnlyTriggers); put("commands", r.commandsTrigger)
    val h = settings.hosting
    put("hosting", buildJsonObject {
        put("mode", h.mode.name); put("manual", h.manualEnabled); put("start", h.windowStart.toString())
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
        ),
        PlatformHostingSettings(PlatformHostingMode.valueOf(hs("mode")), h.getValue("manual").jsonPrimitive.boolean,
            LocalTime.parse(hs("start")), LocalTime.parse(hs("end")), ZoneId.of(hs("zone")),
            h.getValue("delay").jsonPrimitive.long, h.getValue("pause").jsonPrimitive.long),
        o["persona"]?.jsonPrimitive?.contentOrNull?.let { PlatformPersonaSelection.Persona(it) } ?: PlatformPersonaSelection.FollowMain,
        (o["publicContext"] as? JsonObject)?.let { full ->
            runCatching {
                fun field(key: String) = full.getValue(key).jsonPrimitive.content.takeIf(String::isNotBlank) ?: error("Invalid scope")
                PlatformPublicContext.FullMain(PlatformOwnerIdentity(ToolInstallationIdentity(field("plugin"), field("installation")),
                    field("account"), field("actor")))
            }.getOrNull()
        } ?: PlatformPublicContext.Restricted,
    )
}
