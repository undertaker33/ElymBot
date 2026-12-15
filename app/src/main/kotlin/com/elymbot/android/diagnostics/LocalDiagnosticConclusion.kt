package com.elymbot.android.diagnostics

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import com.elymbot.android.AppLanguageMode
import com.elymbot.android.R
import com.elymbot.android.currentAppLanguageMode
import com.elymbot.android.runtime.background.BackgroundSettingsAction
import java.util.Locale

/** Formats only facts available in the current snapshot. */
internal class LocalDiagnosticConclusion(
    private val resolve: (Int, Array<out Any>) -> String,
    private val currentLanguage: () -> String,
) {
    constructor(context: Context) : this(
        resolve = { id, args -> diagnosticResourcesContext(context).getString(id, *args) },
        currentLanguage = { if (diagnosticResourcesContext(context).resources.configuration.locales[0].language == "en") "en" else "zh" },
    )

    fun language(): String = currentLanguage()

    private fun text(id: Int, vararg args: Any): String = resolve(id, args)

    fun build(snapshot: DiagnosticSnapshot, hasSymptom: Boolean): String {
        val lines = mutableListOf(text(R.string.elym_diag_local_source))
        val attention = snapshot.checks.filter { it.state == DiagnosticCheckState.NEEDS_ATTENTION }
        attention.take(3).forEach { check ->
            val label = when (check.id) {
                DiagnosticCheckId.NOTIFICATION_PERMISSION -> R.string.elym_diag_check_notif_attention
                DiagnosticCheckId.BATTERY_OPTIMIZATION -> R.string.elym_diag_check_battery_attention
                DiagnosticCheckId.APP_BACKGROUND_RESTRICTION -> R.string.elym_diag_check_bg_restriction_attention
                DiagnosticCheckId.VENDOR_AUTO_START -> R.string.elym_diag_check_vendor_autostart_attention
                DiagnosticCheckId.GUEST_PROCESS_LIMIT -> R.string.elym_diag_check_guest_process_attention
                DiagnosticCheckId.PLATFORM_RUNTIME -> if ((snapshot.platforms.failedCount ?: 0) > 0) {
                    R.string.elym_diag_check_platform_failed
                } else {
                    R.string.elym_diag_check_platform_attention
                }
                DiagnosticCheckId.SESSION_RUNTIME -> R.string.elym_diag_check_session_attention
                DiagnosticCheckId.CACHE_HEALTH -> R.string.elym_diag_check_cache_attention
            }
            val action = when (val target = check.repairTarget) {
                is DiagnosticRepairTarget.BackgroundSettings -> when (target.action) {
                    BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION,
                    BackgroundSettingsAction.OPEN_APP_NOTIFICATIONS -> R.string.elym_diag_local_notification
                    BackgroundSettingsAction.OPEN_APP_BATTERY -> R.string.elym_diag_local_battery
                    BackgroundSettingsAction.OPEN_APP_DETAILS -> R.string.elym_diag_local_background
                    else -> null
                }
                DiagnosticRepairTarget.OpenPlatforms -> R.string.elym_diag_local_platform
                is DiagnosticRepairTarget.OpenSession -> R.string.elym_diag_local_session
                null -> null
            }
            lines += listOfNotNull(text(label), action?.let { text(it) }).joinToString(" · ")
        }
        if (attention.isEmpty()) {
            val known = snapshot.checks.count { it.state == DiagnosticCheckState.OK }
            val unknown = snapshot.checks.count { it.state == DiagnosticCheckState.UNKNOWN }
            lines += text(R.string.elym_diag_local_summary, known, unknown)
        }
        snapshot.sessions.waitingForAnswerCount?.takeIf { it > 0 }?.let {
            lines += text(R.string.elym_diag_session_waiting, it) + " · " +
                text(R.string.elym_diag_local_waiting)
        }
        snapshot.sessions.pausedCount?.takeIf { it > 0 }?.let {
            lines += text(R.string.elym_diag_session_paused, it)
        }
        snapshot.platforms.connectingCount?.takeIf { it > 0 }?.let {
            lines += text(R.string.elym_diag_platform_connecting, it) + " · " +
                text(R.string.elym_diag_local_connecting)
        }
        val hasFinding = attention.isNotEmpty() || (snapshot.sessions.waitingForAnswerCount ?: 0) > 0 ||
            (snapshot.sessions.pausedCount ?: 0) > 0 || (snapshot.platforms.connectingCount ?: 0) > 0
        val ending = text(
            when {
                hasSymptom && hasFinding -> R.string.elym_diag_local_followup
                hasSymptom -> R.string.elym_diag_local_uncertain
                !hasFinding && snapshot.checks.none { it.state == DiagnosticCheckState.OK } ->
                    R.string.elym_diag_local_no_evidence
                else -> R.string.elym_diag_local_ask
            },
        )
        val bounded = mutableListOf<String>()
        for (line in lines) {
            if ((bounded + line + ending).joinToString("\n").length <=
                DiagnosticReportBuilder.MAX_SMART_DIAGNOSIS_CONCLUSION_CHARACTERS
            ) bounded += line
        }
        return (bounded + ending).joinToString("\n")
    }
}

/** AppCompat may apply per-app locales only to the Activity on older Android versions. */
private fun diagnosticResourcesContext(context: Context): Context {
    val systemLocale = Resources.getSystem().configuration.locales[0] ?: Locale.getDefault()
    val locale = when (currentAppLanguageMode()) {
        AppLanguageMode.SYSTEM -> systemLocale
        AppLanguageMode.SIMPLIFIED_CHINESE -> Locale.SIMPLIFIED_CHINESE
        AppLanguageMode.ENGLISH -> Locale.ENGLISH
    }
    val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
    return context.createConfigurationContext(configuration)
}
