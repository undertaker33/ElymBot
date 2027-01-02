package com.elymbot.android.data

import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ScheduledTaskActionReceipt
import com.elymbot.core.contract.ScheduledTaskActionStatus
import com.elymbot.core.contract.ScheduledTaskMonitor
import com.elymbot.core.contract.ScheduledTaskMonitorMode
import com.elymbot.core.contract.ScheduledTaskRunOrigin
import com.elymbot.core.contract.ScheduledTaskRunRequest
import com.elymbot.core.contract.ScheduledTaskTarget
import com.elymbot.core.contract.ScheduledTaskToolGrant
import com.elymbot.core.contract.ScheduledTaskGrantOrigin
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.MessageReference
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Durable host-normalized run data. Invalid payloads fail closed at the caller. */
internal object ScheduledTaskRunCodec {
    fun encodePayload(request: ScheduledTaskRunRequest): String = buildJsonObject {
        put("version", 3)
        put("target", request.target?.let(::target) ?: JsonNull)
        put("monitor", request.monitor?.let(::monitor) ?: JsonNull)
        put("grants", buildJsonArray { request.grants.forEach { add(grant(it)) } })
        put("contentId", request.contentId)
        put("retryActionIds", request.retryActionIds?.let { ids ->
            require(ids.size in 1..100 && ids.none(String::isBlank))
            buildJsonArray { ids.sorted().forEach { add(JsonPrimitive(it)) } }
        } ?: JsonNull)
    }.toString()

    fun decodeRequest(entity: ScheduledTaskRunInboxEntity): ScheduledTaskRunRequest? = try {
        val base = ScheduledTaskRunRequest(
            taskId = entity.taskId, runId = entity.runId, occurrenceId = entity.occurrenceId,
            scheduleRevision = entity.scheduleRevision,
            plannedAt = entity.plannedAtEpochMillis?.let(Instant::ofEpochMilli),
            triggeredAt = Instant.ofEpochMilli(entity.triggeredAtEpochMillis), title = entity.title,
            prompt = entity.prompt, timeZoneId = entity.timeZoneId, origin = ScheduledTaskRunOrigin.valueOf(entity.origin),
            installationIdentity = ToolInstallationIdentity(entity.installationPluginId, entity.installationInstanceId),
        )
        val payload = entity.taskPayloadJson
        if (payload == null) base else {
            val obj = parse(payload)
            val version = obj.text("version")
            require(version in setOf("1", "2", "3"))
            val retryIds = if (version == "1" || obj.getValue("retryActionIds") == JsonNull) null else {
                val array = obj.array("retryActionIds")
                require(array.size in 1..100)
                val ids = array.map { (it as JsonPrimitive).content.also { id -> require(id.isNotBlank()) } }.toSet()
                require(ids.size == array.size)
                ids
            }
            base.copy(
                target = obj.nullableObject("target")?.let(::readTarget),
                monitor = obj.nullableObject("monitor")?.let { readMonitor(it, version) },
                grants = obj.array("grants").also { require(it.size <= 100) }.map { readGrant(it as JsonObject, version) },
                contentId = obj.nullableText("contentId"),
                retryActionIds = retryIds,
            )
        }
    } catch (_: Exception) { null }

    fun encodeActions(actions: List<ScheduledTaskActionReceipt>): String = buildJsonArray {
        require(actions.size <= 100)
        actions.forEach { action ->
            add(buildJsonObject {
                put("contentId", action.contentId)
                put("actionId", action.actionId)
                put("status", action.status.name)
                put("delivery", when (val delivery = action.delivery) {
                    null -> JsonNull
                    is PlatformDeliveryResult.Delivered -> buildJsonObject {
                        put("kind", "DELIVERED"); put("remoteMessageId", delivery.remoteMessageId)
                    }
                    is PlatformDeliveryResult.Failed -> buildJsonObject {
                        put("kind", "FAILED"); put("reason", delivery.reason.name); put("retryable", delivery.retryable)
                    }
                    is PlatformDeliveryResult.Unknown -> buildJsonObject {
                        put("kind", "UNKNOWN"); put("reason", delivery.reason.name)
                    }
                })
            })
        }
    }.toString()

    fun decodeActions(payload: String?): List<ScheduledTaskActionReceipt>? = try {
        if (payload == null) emptyList() else {
            require(payload.length <= MAX_LENGTH)
            val array = Json.parseToJsonElement(payload) as JsonArray
            require(array.size <= 100)
            array.map { element ->
                val obj = element as JsonObject
                val delivery = obj.nullableObject("delivery")?.let {
                    when (it.text("kind")) {
                        "DELIVERED" -> PlatformDeliveryResult.Delivered(it.nullableText("remoteMessageId"))
                        "FAILED" -> PlatformDeliveryResult.Failed(PlatformDeliveryFailure.valueOf(it.text("reason")),
                            (it.getValue("retryable") as JsonPrimitive).boolean)
                        "UNKNOWN" -> PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.valueOf(it.text("reason")))
                        else -> error("Invalid delivery kind")
                    }
                }
                ScheduledTaskActionReceipt(obj.nullableText("contentId"), ScheduledTaskActionStatus.valueOf(obj.text("status")),
                    delivery, obj.nullableText("actionId"))
            }
        }
    } catch (_: Exception) { null }

    private fun identity(value: ToolInstallationIdentity) = buildJsonObject {
        put("pluginId", value.pluginId)
        put("instanceId", value.instanceId)
    }

    private fun readIdentity(value: JsonObject) = ToolInstallationIdentity(value.text("pluginId"), value.text("instanceId"))

    private fun route(value: MessageRoute) = buildJsonObject {
        put("channelId", value.channelId); put("conversationId", value.conversationId)
        put("accountId", value.accountId); put("actorId", value.actorId)
        put("identity", value.installationIdentity?.let(::identity) ?: JsonNull)
        put("scene", value.scene.name); put("contentId", value.contentId); put("threadId", value.threadId)
    }

    private fun readRoute(value: JsonObject) = MessageRoute(
        value.text("channelId"), value.text("conversationId"), value.nullableText("accountId"), value.nullableText("actorId"),
        value.nullableObject("identity")?.let(::readIdentity), PlatformMessageScene.valueOf(value.text("scene")),
        value.nullableText("contentId"), value.nullableText("threadId"),
    )

    private fun target(value: ScheduledTaskTarget) = buildJsonObject {
        put("identity", identity(value.installationIdentity)); put("route", route(value.route))
        put("mentionAccountId", value.mentionAccountId)
        put("reference", value.reference?.let { ref -> buildJsonObject {
            put("route", route(ref.route)); put("messageId", ref.messageId)
            put("rootMessageId", ref.rootMessageId); put("parentMessageId", ref.parentMessageId)
        } } ?: JsonNull)
    }

    private fun readTarget(value: JsonObject): ScheduledTaskTarget {
        val reference = value.nullableObject("reference")?.let {
            MessageReference(readRoute(it.obj("route")), it.text("messageId"), it.nullableText("rootMessageId"), it.nullableText("parentMessageId"))
        }
        val identity = readIdentity(value.obj("identity"))
        val route = readRoute(value.obj("route"))
        require(route.installationIdentity == identity)
        return ScheduledTaskTarget(identity, route, reference, value.nullableText("mentionAccountId"))
    }

    private fun grant(value: ScheduledTaskToolGrant) = buildJsonObject {
        put("identity", identity(value.installationIdentity)); put("toolId", value.toolId); put("accountId", value.accountId)
        put("authorizationOrigin", value.authorizationOrigin?.name)
        put("authorizationRoute", value.authorizationRoute?.let(::route) ?: JsonNull)
    }

    private fun readGrant(value: JsonObject, version: String) = ScheduledTaskToolGrant(
        readIdentity(value.obj("identity")), value.text("toolId"), value.nullableText("accountId"),
        if (version == "3") value.nullableText("authorizationOrigin")?.let(ScheduledTaskGrantOrigin::valueOf) else null,
        if (version == "3") value.nullableObject("authorizationRoute")?.let(::readRoute) else null,
    )

    private fun monitor(value: ScheduledTaskMonitor) = buildJsonObject {
        put("source", route(value.source)); put("checkTool", grant(value.checkTool)); put("actionTool", grant(value.actionTool))
        put("mode", value.mode.name); put("target", target(value.target))
    }

    private fun readMonitor(value: JsonObject, version: String) = ScheduledTaskMonitor(
        readRoute(value.obj("source")), readGrant(value.obj("checkTool"), version), readGrant(value.obj("actionTool"), version),
        ScheduledTaskMonitorMode.valueOf(value.text("mode")), readTarget(value.obj("target")),
    )

    private fun parse(value: String): JsonObject {
        require(value.length <= MAX_LENGTH)
        return Json.parseToJsonElement(value) as JsonObject
    }

    private fun JsonObject.obj(key: String) = getValue(key) as JsonObject
    private fun JsonObject.array(key: String) = getValue(key) as JsonArray
    private fun JsonObject.text(key: String) = (getValue(key) as JsonPrimitive).content
    private fun JsonObject.nullableText(key: String) = (getValue(key) as JsonPrimitive).contentOrNull
    private fun JsonObject.nullableObject(key: String): JsonObject? = when (val value: JsonElement = getValue(key)) {
        JsonNull -> null
        else -> value as JsonObject
    }

    private const val MAX_LENGTH = 256 * 1024
}
