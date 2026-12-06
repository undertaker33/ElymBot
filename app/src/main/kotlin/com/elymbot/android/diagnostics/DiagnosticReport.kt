package com.elymbot.android.diagnostics

internal enum class DiagnosticCheckId {
    NOTIFICATION_PERMISSION,
    BATTERY_OPTIMIZATION,
    PLATFORM_RUNTIME,
    SESSION_RUNTIME,
    CACHE_HEALTH,
}

internal enum class DiagnosticCheckState {
    OK,
    NEEDS_ATTENTION,
    UNKNOWN,
}

internal enum class DiagnosticReleaseChannel {
    STABLE,
    ALPHA,
}

internal data class DiagnosticCheckResult(
    val id: DiagnosticCheckId,
    val state: DiagnosticCheckState,
)

internal data class SessionDiagnosticSummary(
    val idleCount: Int,
    val runningCount: Int,
    val pausedCount: Int,
    val waitingForAnswerCount: Int,
    val failedCount: Int,
    val queuedInputCount: Int,
) {
    init {
        require(listOf(idleCount, runningCount, pausedCount, waitingForAnswerCount, failedCount, queuedInputCount).all { it >= 0 })
    }
}

internal data class PlatformDiagnosticSummary(
    val stoppedCount: Int,
    val connectingCount: Int,
    val connectedCount: Int,
    val retryingCount: Int,
    val failedCount: Int,
) {
    init {
        require(listOf(stoppedCount, connectingCount, connectedCount, retryingCount, failedCount).all { it >= 0 })
    }
}

internal data class CacheDiagnosticSummary(
    val reclaimableBytes: Long,
    val protectedBytes: Long,
    val recentCrashCount: Int,
    val lastCleanupEpochMillis: Long?,
) {
    init {
        require(reclaimableBytes >= 0 && protectedBytes >= 0 && recentCrashCount >= 0)
        require(lastCleanupEpochMillis == null || lastCleanupEpochMillis >= 0)
    }
}

/** Contains only aggregate values and stable status codes; it has no session or message text fields. */
internal data class DiagnosticSnapshot(
    val generatedAtEpochMillis: Long,
    val appVersionName: String,
    val appVersionCode: Long,
    val releaseChannel: DiagnosticReleaseChannel,
    val androidApiLevel: Int,
    val checks: List<DiagnosticCheckResult>,
    val sessions: SessionDiagnosticSummary,
    val platforms: PlatformDiagnosticSummary,
    val cache: CacheDiagnosticSummary,
) {
    init {
        require(generatedAtEpochMillis >= 0 && appVersionCode >= 0 && androidApiLevel >= 0)
        require(checks.map(DiagnosticCheckResult::id).distinct().size == checks.size)
    }
}

internal object DiagnosticReportBuilder {
    private val versionNamePattern = Regex("[A-Za-z0-9.+_-]{1,64}")
    const val MAX_ISSUE_BODY_CHARACTERS = 3_000
    private const val MAX_ISSUE_SYMPTOM_CHARACTERS = 600
    const val MAX_SMART_DIAGNOSIS_SYMPTOM_CHARACTERS = 600
    const val MAX_SMART_DIAGNOSIS_INPUT_CHARACTERS = 4_000
    const val MAX_SMART_DIAGNOSIS_CONCLUSION_CHARACTERS = 600

    fun appVersionSummary(snapshot: DiagnosticSnapshot): String {
        val safeVersion = snapshot.appVersionName.takeIf(versionNamePattern::matches) ?: "未知"
        return when (snapshot.releaseChannel) {
            DiagnosticReleaseChannel.ALPHA -> "$safeVersion (${snapshot.appVersionCode})"
            DiagnosticReleaseChannel.STABLE -> safeVersion.substringBefore('-').substringBefore('+')
        }
    }

    fun smartDiagnosisSystemPrompt(): String = """
        你是 ElymBot 的简短排障助手。只根据紧随其后的本次本地状态与用户自愿填写的现象回答；不得假设未提供的日志、会话、账号、设置或网络事实。
        精简排障知识：状态为未知代表本次没有可用证据；连接中/重试中表示等待平台运行状态更新；暂停或等待回答需要用户在对应会话继续；可回收缓存与受保护缓存必须区分，不能建议清理受保护项；通知权限和静默前台服务是不同状态。
        如果知识库没有明确覆盖该现象，或本次状态不足以确定原因，只回答“目前无法判断”；不要补充通用建议、推测原因或编造处理办法。只有知识库明确包含对应步骤时，才复述其中步骤。不要索要密码、令牌、二维码、聊天正文或模型凭据，不建议自动重发外部操作，不声称已修复。用简短中文回答。
    """.trimIndent()

    fun markdown(
        snapshot: DiagnosticSnapshot,
        recentEvents: List<RuntimeDiagnosticRecord>,
        symptom: String? = null,
    ): String = buildString {
        appendLine("# ElymBot 诊断报告")
        appendLine()
        appendLine("## 运行环境")
        appendLine("- App 版本：${appVersionSummary(snapshot)}")
        appendLine("- Android API：${snapshot.androidApiLevel}")
        appendLine("- 采集时间：${snapshot.generatedAtEpochMillis}")
        appendLine()
        appendLine("## 状态检查")
        if (snapshot.checks.isEmpty()) {
            appendLine("- 暂无状态结果")
        } else {
            snapshot.checks.sortedBy { it.id.name }.forEach { check ->
                appendLine("- ${check.id.reportLabel()}：${check.state.reportLabel()}")
            }
        }
        appendLine()
        appendLine("## 会话状态")
        appendLine("- 空闲 ${snapshot.sessions.idleCount}，运行中 ${snapshot.sessions.runningCount}，暂停 ${snapshot.sessions.pausedCount}，等待回答 ${snapshot.sessions.waitingForAnswerCount}，失败 ${snapshot.sessions.failedCount}")
        appendLine("- 排队输入 ${snapshot.sessions.queuedInputCount}")
        appendLine()
        appendLine("## 平台状态")
        appendLine("- 已连接 ${snapshot.platforms.connectedCount}，连接中 ${snapshot.platforms.connectingCount}，重试中 ${snapshot.platforms.retryingCount}，已停止 ${snapshot.platforms.stoppedCount}，失败 ${snapshot.platforms.failedCount}")
        appendLine()
        appendLine("## 缓存状态")
        appendLine("- 可回收 ${snapshot.cache.reclaimableBytes} bytes，受保护 ${snapshot.cache.protectedBytes} bytes，近期崩溃记录 ${snapshot.cache.recentCrashCount}")
        snapshot.cache.lastCleanupEpochMillis?.let { appendLine("- 上次清理 ${it}") }
        if (!symptom.isNullOrBlank()) {
            appendLine()
            appendLine("## 用户提供的现象")
            appendLine(DiagnosticTextRedactor.redact(symptom))
        }
        appendLine()
        appendLine("## 最近运行事件")
        if (recentEvents.isEmpty()) {
            appendLine("- 暂无记录")
        } else {
            recentEvents.takeLast(RuntimeDiagnosticLogStore.MAX_RECORDS).forEach { event ->
                appendLine("- ${event.timestampEpochMillis} ${event.severity.name} ${event.component.name} ${event.event.name}")
            }
        }
        appendLine()
        appendLine("脱敏范围：报告不包含会话正文、模型提示、工具参数/结果、凭据或登录二维码。")
    }

    /** Produces the bounded dynamic user message; this function never invokes a model. */
    fun smartDiagnosisInput(snapshot: DiagnosticSnapshot, symptom: String?): String = buildString {
        appendLine("本次本地状态快照：")
        appendLine("App 版本：${appVersionSummary(snapshot)}")
        appendLine("Android API：${snapshot.androidApiLevel}")
        appendLine("状态检查：")
        if (snapshot.checks.isEmpty()) {
            appendLine("- 暂无状态结果")
        } else {
            snapshot.checks.sortedBy { it.id.name }.forEach { check ->
                appendLine("- ${check.id.name}: ${check.state.name}")
            }
        }
        appendLine("会话：idle=${snapshot.sessions.idleCount}, running=${snapshot.sessions.runningCount}, paused=${snapshot.sessions.pausedCount}, waiting=${snapshot.sessions.waitingForAnswerCount}, failed=${snapshot.sessions.failedCount}, queued=${snapshot.sessions.queuedInputCount}")
        appendLine("平台：connected=${snapshot.platforms.connectedCount}, connecting=${snapshot.platforms.connectingCount}, retrying=${snapshot.platforms.retryingCount}, stopped=${snapshot.platforms.stoppedCount}, failed=${snapshot.platforms.failedCount}")
        appendLine("缓存：reclaimable=${snapshot.cache.reclaimableBytes} bytes, protected=${snapshot.cache.protectedBytes} bytes, recent crashes=${snapshot.cache.recentCrashCount}")
        if (!symptom.isNullOrBlank()) {
            appendLine("用户自愿提供的现象：")
            appendLine(
                DiagnosticTextRedactor.redact(
                    symptom,
                    MAX_SMART_DIAGNOSIS_SYMPTOM_CHARACTERS,
                ),
            )
        }
    }.take(MAX_SMART_DIAGNOSIS_INPUT_CHARACTERS)

    fun compactIssueBody(snapshot: DiagnosticSnapshot, symptom: String?): String = buildString {
        appendLine("### Environment")
        appendLine("App ${appVersionSummary(snapshot)}, Android API ${snapshot.androidApiLevel}")
        appendLine()
        appendLine("### Local status")
        snapshot.checks.sortedBy { it.id.name }.forEach { check ->
            appendLine("- ${check.id.name}: ${check.state.name}")
        }
        appendLine("- Sessions: idle=${snapshot.sessions.idleCount}, running=${snapshot.sessions.runningCount}, paused=${snapshot.sessions.pausedCount}, waiting=${snapshot.sessions.waitingForAnswerCount}, failed=${snapshot.sessions.failedCount}, queued=${snapshot.sessions.queuedInputCount}")
        appendLine("- Platforms: connected=${snapshot.platforms.connectedCount}, connecting=${snapshot.platforms.connectingCount}, retrying=${snapshot.platforms.retryingCount}, stopped=${snapshot.platforms.stoppedCount}, failed=${snapshot.platforms.failedCount}")
        appendLine("- Cache: reclaimable=${snapshot.cache.reclaimableBytes} bytes, protected=${snapshot.cache.protectedBytes} bytes, recent crashes=${snapshot.cache.recentCrashCount}")
        if (!symptom.isNullOrBlank()) {
            appendLine()
            appendLine("### User reported symptom")
            append(DiagnosticTextRedactor.redact(symptom, MAX_ISSUE_SYMPTOM_CHARACTERS))
        }
    }.take(MAX_ISSUE_BODY_CHARACTERS)

    private fun DiagnosticCheckId.reportLabel(): String = when (this) {
        DiagnosticCheckId.NOTIFICATION_PERMISSION -> "通知权限"
        DiagnosticCheckId.BATTERY_OPTIMIZATION -> "电池优化"
        DiagnosticCheckId.PLATFORM_RUNTIME -> "平台运行"
        DiagnosticCheckId.SESSION_RUNTIME -> "会话运行"
        DiagnosticCheckId.CACHE_HEALTH -> "运行缓存"
    }

    private fun DiagnosticCheckState.reportLabel(): String = when (this) {
        DiagnosticCheckState.OK -> "正常"
        DiagnosticCheckState.NEEDS_ATTENTION -> "需要处理"
        DiagnosticCheckState.UNKNOWN -> "未知"
    }
}
