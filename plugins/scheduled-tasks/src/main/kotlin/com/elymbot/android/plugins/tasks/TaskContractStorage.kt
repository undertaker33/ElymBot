package com.elymbot.android.plugins.tasks

import com.elymbot.core.contract.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/** Encoding for the bounded, host-normalized identities stored with task revisions. */
internal object TaskContractStorage {
    private fun DataOutputStream.optional(value: String?) {
        writeBoolean(value != null)
        if (value != null) writeUTF(value)
    }

    private fun DataInputStream.optional(): String? = if (readBoolean()) readUTF() else null
    private fun DataOutputStream.identity(value: ToolInstallationIdentity) {
        writeUTF(value.pluginId)
        writeUTF(value.instanceId)
    }

    private fun DataInputStream.identity() = ToolInstallationIdentity(readUTF(), readUTF())

    private fun DataOutputStream.route(value: MessageRoute) {
        writeUTF(value.channelId)
        writeUTF(value.conversationId)
        optional(value.accountId)
        optional(value.actorId)
        writeBoolean(value.installationIdentity != null)
        value.installationIdentity?.let { identity(it) }
        writeUTF(value.scene.name)
        optional(value.contentId)
        optional(value.threadId)
    }

    private fun DataInputStream.route() = MessageRoute(
        channelId = readUTF(), conversationId = readUTF(), accountId = optional(), actorId = optional(),
        installationIdentity = if (readBoolean()) identity() else null,
        scene = PlatformMessageScene.valueOf(readUTF()), contentId = optional(), threadId = optional(),
    )

    private fun DataOutputStream.grant(value: ScheduledTaskToolGrant) {
        identity(value.installationIdentity)
        writeUTF(value.toolId)
        optional(value.accountId)
        optional(value.authorizationOrigin?.name)
        writeBoolean(value.authorizationRoute != null)
        value.authorizationRoute?.let { route(it) }
    }

    private fun DataInputStream.grant(version: Int): ScheduledTaskToolGrant {
        val identity = identity()
        val toolId = readUTF()
        val accountId = optional()
        val origin = if (version >= 5) optional()?.let(ScheduledTaskGrantOrigin::valueOf) else null
        val route = if (version >= 5 && readBoolean()) route() else null
        return ScheduledTaskToolGrant(identity, toolId, accountId, origin, route)
    }

    fun writeTarget(output: DataOutputStream, value: ScheduledTaskTarget?) = with(output) {
        writeBoolean(value != null)
        if (value != null) {
            identity(value.installationIdentity)
            route(value.route)
            writeBoolean(value.reference != null)
            value.reference?.let {
                route(it.route)
                writeUTF(it.messageId)
                optional(it.rootMessageId)
                optional(it.parentMessageId)
            }
            optional(value.mentionAccountId)
        }
    }

    fun readTarget(input: DataInputStream): ScheduledTaskTarget? = with(input) {
        if (!readBoolean()) return null
        val identity = identity()
        val route = route()
        val reference = if (readBoolean()) MessageReference(route(), readUTF(), optional(), optional()) else null
        ScheduledTaskTarget(identity, route, reference, optional())
    }

    fun writeMonitor(output: DataOutputStream, value: ScheduledTaskMonitor?) = with(output) {
        writeBoolean(value != null)
        if (value != null) {
            route(value.source)
            grant(value.checkTool)
            grant(value.actionTool)
            writeUTF(value.mode.name)
            writeTarget(this, value.target)
        }
    }

    fun readMonitor(input: DataInputStream, version: Int): ScheduledTaskMonitor? = with(input) {
        if (!readBoolean()) return null
        ScheduledTaskMonitor(route(), grant(version), grant(version), ScheduledTaskMonitorMode.valueOf(readUTF()),
            readTarget(this) ?: throw IOException("Missing monitor target."))
    }

    fun writeGrants(output: DataOutputStream, values: List<ScheduledTaskToolGrant>) = with(output) {
        writeInt(values.size)
        values.forEach { grant(it) }
    }

    fun readGrants(input: DataInputStream, version: Int): List<ScheduledTaskToolGrant> = with(input) {
        val count = readInt()
        if (count !in 0..100) throw IOException("Invalid task grants.")
        List(count) { grant(version) }
    }

    fun writeActions(output: DataOutputStream, values: List<ScheduledTaskActionReceipt>) = with(output) {
        writeInt(values.size)
        values.forEach {
            optional(it.contentId)
            optional(it.actionId)
            writeUTF(it.status.name)
            when (val delivery = it.delivery) {
                null -> writeByte(0)
                is PlatformDeliveryResult.Delivered -> { writeByte(1); optional(delivery.remoteMessageId) }
                is PlatformDeliveryResult.Failed -> { writeByte(2); writeUTF(delivery.reason.name); writeBoolean(delivery.retryable) }
                is PlatformDeliveryResult.Unknown -> { writeByte(3); writeUTF(delivery.reason.name) }
            }
        }
    }

    fun readActions(input: DataInputStream): List<ScheduledTaskActionReceipt> = with(input) {
        val count = readInt()
        if (count !in 0..100) throw IOException("Invalid task action receipts.")
        List(count) {
            val contentId = optional()
            val actionId = optional()
            val status = ScheduledTaskActionStatus.valueOf(readUTF())
            val delivery = when (readByte().toInt()) {
                0 -> null
                1 -> PlatformDeliveryResult.Delivered(optional())
                2 -> PlatformDeliveryResult.Failed(PlatformDeliveryFailure.valueOf(readUTF()), readBoolean())
                3 -> PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.valueOf(readUTF()))
                else -> throw IOException("Invalid task delivery receipt.")
            }
            ScheduledTaskActionReceipt(contentId, status, delivery, actionId)
        }
    }
}
