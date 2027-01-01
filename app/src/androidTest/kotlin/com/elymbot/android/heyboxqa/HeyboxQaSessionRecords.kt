package com.elymbot.android.heyboxqa

import com.elymbot.android.ElymBotApplication
import com.elymbot.android.data.ConversationEntity
import com.elymbot.android.data.ElymBotDataRepository
import java.util.UUID

/** Read the existing host repository. No second database is opened by the test. */
internal fun ElymBotApplication.heyboxQaRepository(): ElymBotDataRepository {
    val graphField = javaClass.getDeclaredField("appGraph\$delegate").apply { isAccessible = true }
    val graph = (graphField.get(this) as? Lazy<*>)?.value ?: error("QA repository unavailable")
    val repositoryField = graph.javaClass.getDeclaredField("repository").apply { isAccessible = true }
    return repositoryField.get(graph) as? ElymBotDataRepository ?: error("QA repository unavailable")
}

internal fun ConversationEntity.isLocalQaDedicated(persona: String): Boolean =
    kind == "DEDICATED" && personaId == persona && mainKey == null &&
        runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

internal suspend fun ElymBotDataRepository.localQaRecord(id: String, persona: String): ConversationEntity? =
    database.conversationDao().get(id)?.takeIf { record ->
        record.isLocalQaDedicated(persona) && database.platformRouteDao().getForSession(id) == null
    }
