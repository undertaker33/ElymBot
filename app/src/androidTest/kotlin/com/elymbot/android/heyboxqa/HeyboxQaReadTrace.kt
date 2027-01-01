package com.elymbot.android.heyboxqa

import com.elymbot.android.ui.ChatToolTraceState
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.MessageStatus
import kotlinx.coroutines.flow.first

internal enum class HeyboxQaReadMode(val prompt: String, val tools: List<String>) {
    SEARCH(
        "请用小黑盒搜索星露谷物语，从本轮候选中选一篇有图片的公开帖子，阅读正文、图片和评论，用中文概述并附原帖链接。只读，不要评论、回复他人、发帖或创建任务。",
        listOf("heybox_search", "heybox_read"),
    ),
    SECTION(
        "请用小黑盒先列出当前可见分区，从中选一个分区，再从该分区候选中选一篇有图片的公开帖子，阅读正文、图片和评论，用中文概述并附原帖链接。只读，不要评论、回复他人、发帖或创建任务。",
        listOf("heybox_sections", "heybox_list", "heybox_read"),
    ),
}

/** Observes one local turn. Only fixed tool names may be reported. */
internal suspend fun awaitHeyboxQaReadTrace(
    ui: ElymBotUiService,
    sessionId: String,
    mode: HeyboxQaReadMode,
    reportTools: (String) -> Unit = {},
) {
    val allowedNames = setOf("ToolQuery", "reply", "heybox_sections", "heybox_search", "heybox_list", "heybox_read")
    ui.conversation(sessionId).first { conversation ->
        val messages = conversation.messages
        val users = messages.filter { !it.assistant && !it.localReceipt && it.toolTrace == null }
        check(users.size <= 1 && users.all { it.text == mode.prompt }) { "Unexpected QA input" }
        check(conversation.issue == null && messages.none {
            it.status == MessageStatus.Stopped || it.status == MessageStatus.Interrupted
        }) { "QA turn failed" }
        check(conversation.platformChannelId == null && conversation.externalConversationId == null &&
            conversation.externalConversationKind == null && conversation.detachedDeliveryReceipts.isEmpty() &&
            messages.all { message -> message.deliveryTargets.all { it.kind == "APP_TRANSCRIPT" } } &&
            conversation.pendingDeliveries.all { it.kind == "APP_TRANSCRIPT" }
        ) { "QA delivery left the local transcript" }
        val traces = messages.mapNotNull { it.toolTrace }
        check(traces.size <= 1 && traces.none { it.state == ChatToolTraceState.Failed }) { "QA trace failed" }
        val trace = traces.singleOrNull()
        val answered = messages.any { it.assistant && it.toolTrace == null && it.text.isNotBlank() }
        if (trace == null || conversation.generating || trace.state != ChatToolTraceState.Succeeded || !answered) {
            false
        } else {
            val names = trace.steps.map { it.toolName }
            reportTools(names.take(12).joinToString("_") { if (it in allowedNames) it else "OTHER" })
            check(trace.steps.all { it.state == ChatToolTraceState.Succeeded } && names.firstOrNull() == "ToolQuery" &&
                names.lastOrNull() == "reply" && names.filterNot { it == "ToolQuery" } == mode.tools + "reply"
            ) { "Unexpected QA tool sequence" }
            users.size == 1
        }
    }
}
