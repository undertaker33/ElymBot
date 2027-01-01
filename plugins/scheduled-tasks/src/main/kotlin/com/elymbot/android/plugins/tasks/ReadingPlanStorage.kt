package com.elymbot.android.plugins.tasks

import com.elymbot.core.contract.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

internal object ReadingPlanStorage {
    fun write(out: DataOutputStream, plan: ScheduledTaskReadingPlan?) {
        out.writeBoolean(plan != null)
        if (plan == null) return
        out.writeUTF(plan.kind.name)
        TaskContractStorage.writeGrants(out, listOf(plan.readGrant))
        when (val source = plan.source) {
            is ScheduledReadingSource.Search -> {
                out.writeUTF("SEARCH"); out.writeUTF(source.theme)
                out.writeBoolean(source.tag != null); source.tag?.let(out::writeUTF)
            }
            is ScheduledReadingSource.Section -> { out.writeUTF("SECTION"); out.writeUTF(source.name) }
            is ScheduledReadingSource.Author -> { out.writeUTF("AUTHOR"); out.writeUTF(source.profileUrl) }
        }
        out.writeInt(plan.postsPerRun)
        when (val delivery = plan.delivery) {
            ScheduledReadingDelivery.None -> out.writeUTF("NONE")
            ScheduledReadingDelivery.AppLink -> out.writeUTF("APP")
            is ScheduledReadingDelivery.PublicMention -> {
                out.writeUTF("MENTION"); out.writeUTF(delivery.accountId)
                TaskContractStorage.writeGrants(out, listOf(delivery.writeGrant))
            }
        }
    }

    fun read(input: DataInputStream): ScheduledTaskReadingPlan? {
        if (!input.readBoolean()) return null
        val kind = ScheduledReadingKind.valueOf(input.readUTF())
        val grant = TaskContractStorage.readGrants(input, 6).single()
        val source = when (input.readUTF()) {
            "SEARCH" -> ScheduledReadingSource.Search(input.readUTF(), if (input.readBoolean()) input.readUTF() else null)
            "SECTION" -> ScheduledReadingSource.Section(input.readUTF())
            "AUTHOR" -> ScheduledReadingSource.Author(input.readUTF())
            else -> throw IOException("Invalid reading source")
        }
        val limit = input.readInt()
        val delivery = when (input.readUTF()) {
            "NONE" -> ScheduledReadingDelivery.None
            "APP" -> ScheduledReadingDelivery.AppLink
            "MENTION" -> ScheduledReadingDelivery.PublicMention(input.readUTF(), TaskContractStorage.readGrants(input, 6).single())
            else -> throw IOException("Invalid reading delivery")
        }
        return ScheduledTaskReadingPlan(kind, grant, source, limit, delivery)
    }

    fun writeIds(out: DataOutputStream, ids: Set<String>) {
        out.writeInt(ids.size)
        ids.sorted().forEach(out::writeUTF)
    }

    fun readIds(input: DataInputStream): Set<String> {
        val count = input.readInt()
        if (count !in 0..100000) throw IOException("Invalid reading history count")
        return List(count) { input.readUTF() }.toSet().also {
            if (it.size != count || it.any { id -> id.isBlank() || id.length > 1024 }) throw IOException("Invalid reading history")
        }
    }
}
