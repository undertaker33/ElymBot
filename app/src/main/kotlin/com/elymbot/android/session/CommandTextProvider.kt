package com.elymbot.android.session

import android.content.Context
import com.elymbot.android.R
import com.elymbot.android.ui.ChatStatusReceipt
import com.elymbot.core.context.ContextEstimateSource
import com.elymbot.core.context.ContextInspectionAvailability
import com.elymbot.core.context.ContextInspectionResult
import com.elymbot.core.context.ContextInspectionUnavailableReason
import com.elymbot.core.context.ContextCompactionFailureReason
import com.elymbot.core.context.ContextCompactionNoChangeReason
import com.elymbot.core.context.ContextCompactionResult
import com.elymbot.core.context.ContextCompactionUnavailableReason
import com.elymbot.core.contract.CommandNames

interface CommandTextProvider {
    fun help(mainSession: Boolean, names: CommandNames): String
    fun help(mainSession: Boolean, names: CommandNames, qqCommandsAvailable: Boolean): String =
        help(mainSession, names)
    fun currentMarker(): String
    fun personaEntry(number: Int, name: String, current: Boolean): String
    fun personaSwitched(name: String): String
    fun checkpointEntry(number: Int, current: Boolean): String
    fun checkpointMarked(number: Int): String
    fun checkpointRestored(number: Int): String
    fun noCheckpoints(): String
    fun noMarkBoundary(): String
    fun invalidCommand(helpName: String): String
    fun unsupportedCommand(helpName: String): String
}

class AndroidCommandTextProvider(context: Context) : CommandTextProvider {
    private val resources = context.applicationContext.resources

    override fun help(mainSession: Boolean, names: CommandNames): String =
        help(mainSession, names, qqCommandsAvailable = false)

    override fun help(mainSession: Boolean, names: CommandNames, qqCommandsAvailable: Boolean): String {
        val help = resources.getString(
            if (mainSession) R.string.elym_command_help_main else R.string.elym_command_help_session,
            *if (mainSession) {
                arrayOf(names.help, names.persona, names.checkpoint, names.reset, names.mark)
            } else {
                arrayOf(names.help, names.checkpoint, names.reset, names.mark)
            },
        )
        val appHelp = buildString {
            append(help)
            names.status?.takeIf(String::isNotBlank)?.let { statusName ->
                append("\n")
                append(resources.getString(R.string.elym_command_help_status, statusName))
            }
            names.compact?.takeIf(String::isNotBlank)?.let { compactName ->
                append("\n")
                append(resources.getString(R.string.elym_command_help_compact, compactName))
            }
        }
        return if (qqCommandsAvailable) {
            appHelp + "\n\n" + resources.getString(R.string.elym_command_help_qq)
        } else {
            appHelp
        }
    }

    override fun currentMarker(): String = resources.getString(R.string.elym_command_current_marker)

    override fun personaEntry(number: Int, name: String, current: Boolean): String = resources.getString(
        R.string.elym_command_persona_entry,
        number,
        name,
        if (current) currentMarker() else "",
    )

    override fun personaSwitched(name: String): String = resources.getString(R.string.elym_command_persona_switched, name)

    override fun checkpointEntry(number: Int, current: Boolean): String = resources.getString(
        R.string.elym_command_checkpoint_entry,
        number,
        if (current) currentMarker() else "",
    )

    override fun checkpointMarked(number: Int): String = resources.getString(R.string.elym_command_checkpoint_marked, number)

    override fun checkpointRestored(number: Int): String = resources.getString(R.string.elym_command_checkpoint_restored, number)

    override fun noCheckpoints(): String = resources.getString(R.string.elym_command_checkpoint_empty)

    override fun noMarkBoundary(): String = resources.getString(R.string.elym_command_no_mark_boundary)

    override fun invalidCommand(helpName: String): String = resources.getString(R.string.elym_command_invalid, helpName)

    override fun unsupportedCommand(helpName: String): String =
        resources.getString(R.string.elym_command_unsupported, helpName)
}

internal class AndroidCompactCommandTextProvider(context: Context) {
    private val resources = context.applicationContext.resources

    fun result(result: ContextCompactionResult): String = when (result) {
        is ContextCompactionResult.Compacted -> resources.getString(
            R.string.elym_command_compact_committed,
            result.fromTurnInclusive,
            result.toTurnInclusive,
            result.previousEstimatedInputTokens,
            result.estimatedInputTokens,
        )
        is ContextCompactionResult.NoChange -> resources.getString(
            when (result.reason) {
                ContextCompactionNoChangeReason.NO_SAFE_PREFIX -> R.string.elym_command_compact_no_safe_prefix
                ContextCompactionNoChangeReason.NO_STRICT_REDUCTION -> R.string.elym_command_compact_no_reduction
                ContextCompactionNoChangeReason.SNAPSHOT_CHANGED -> R.string.elym_command_compact_snapshot_changed
                ContextCompactionNoChangeReason.STORE_REJECTED -> R.string.elym_command_compact_store_rejected
            },
        )
        is ContextCompactionResult.Unavailable -> resources.getString(
            when (result.reason) {
                ContextCompactionUnavailableReason.MODEL_UNAVAILABLE -> R.string.elym_command_compact_unavailable_model
                ContextCompactionUnavailableReason.BUDGET_UNAVAILABLE -> R.string.elym_command_compact_unavailable_budget
                ContextCompactionUnavailableReason.TOKEN_ESTIMATE_UNAVAILABLE -> R.string.elym_command_compact_unavailable_estimate
                ContextCompactionUnavailableReason.CONTEXT_UNAVAILABLE -> R.string.elym_command_compact_unavailable_context
            },
        )
        is ContextCompactionResult.Failed -> resources.getString(
            when (result.reason) {
                ContextCompactionFailureReason.CONTEXT_READ_FAILED,
                ContextCompactionFailureReason.SUMMARY_STORE_READ_FAILED -> R.string.elym_command_compact_failed_read
                ContextCompactionFailureReason.SUMMARY_REQUEST_FAILED -> R.string.elym_command_compact_failed_summary
                ContextCompactionFailureReason.SUMMARY_STORE_FAILED -> R.string.elym_command_compact_failed_commit
            },
        )
    }

    fun cancelled(): String = resources.getString(R.string.elym_command_compact_cancelled)
}

internal enum class AppStatusPhase {
    IDLE,
    RUNNING,
    PAUSED,
    WAITING_FOR_ANSWER,
    STOPPING,
    FINALIZING,
    RECOVERING,
    COMPACTING,
}

internal data class AppStatusReport(
    val phase: AppStatusPhase,
    val modelName: String?,
    val personaName: String?,
    val contextInspection: ContextInspectionResult?,
    val currentCheckpointNumber: Int?,
)

internal class AndroidStatusCommandTextProvider(context: Context) {
    private val resources = context.applicationContext.resources

    fun render(report: AppStatusReport): ChatStatusReceipt {
        val context = report.contextInspection
        val contextUsage = when (context?.availability) {
            ContextInspectionAvailability.AVAILABLE -> {
                val estimated = context.estimatedInputTokens
                val effectiveInput = context.effectiveInputWindowTokens
                if (estimated == null || effectiveInput == null) {
                    resources.getString(R.string.elym_command_status_context_unavailable, unavailableContextReason())
                } else {
                    resources.getString(
                        R.string.elym_command_status_context_estimate,
                        estimated,
                        effectiveInput,
                        context.estimateSource.label(),
                    )
                }
            }
            ContextInspectionAvailability.UNAVAILABLE, null ->
                resources.getString(
                    R.string.elym_command_status_context_unavailable,
                    context?.unavailableReason.label(),
                )
        }
        val compression = if (context?.availability == ContextInspectionAvailability.AVAILABLE) {
            val trigger = context.compressionTriggerTokens
            val target = context.compactionTargetTokens
            if (trigger == null || target == null) {
                resources.getString(R.string.elym_command_status_compression_unavailable)
            } else {
                resources.getString(
                    R.string.elym_command_status_compression,
                    resources.getString(
                        when (context.compressionRecommended) {
                            true -> R.string.elym_command_status_compression_recommended
                            false -> R.string.elym_command_status_compression_below_trigger
                            null -> R.string.elym_command_status_compression_state_unknown
                        },
                    ),
                    trigger,
                    target,
                )
            }
        } else {
            resources.getString(R.string.elym_command_status_compression_unavailable)
        }
        val summaries = when (context?.availability) {
            ContextInspectionAvailability.AVAILABLE -> context.summaryCoverage
                .takeIf { it.isNotEmpty() }
                ?.joinToString(resources.getString(R.string.elym_command_status_summary_separator)) { coverage ->
                    resources.getString(
                        R.string.elym_command_status_summary_range,
                        coverage.fromTurnInclusive,
                        coverage.toTurnInclusive,
                    )
                }
                ?: resources.getString(R.string.elym_command_status_summary_none)
            ContextInspectionAvailability.UNAVAILABLE, null ->
                resources.getString(R.string.elym_command_status_summary_unavailable)
        }
        val phase = resources.getString(report.phase.label())
        val model = report.modelName ?: resources.getString(R.string.elym_command_status_model_unavailable)
        val persona = report.personaName ?: resources.getString(R.string.elym_command_status_persona_unavailable)
        val checkpoint = report.currentCheckpointNumber?.let { number ->
            resources.getString(R.string.elym_command_status_checkpoint, number)
        } ?: resources.getString(R.string.elym_command_status_checkpoint_unavailable)
        val available = context?.takeIf { it.availability == ContextInspectionAvailability.AVAILABLE }
        return ChatStatusReceipt(
            text = resources.getString(
                R.string.elym_command_status_report,
                phase, model, persona, contextUsage, compression, summaries, checkpoint,
            ),
            phase = phase,
            model = model,
            persona = persona,
            contextUsage = contextUsage,
            compression = compression,
            summaries = summaries,
            checkpoint = checkpoint,
            estimatedInputTokens = available?.estimatedInputTokens,
            effectiveInputWindowTokens = available?.effectiveInputWindowTokens,
        )
    }

    private fun AppStatusPhase.label(): Int = when (this) {
        AppStatusPhase.IDLE -> R.string.elym_command_status_phase_idle
        AppStatusPhase.RUNNING -> R.string.elym_command_status_phase_running
        AppStatusPhase.PAUSED -> R.string.elym_command_status_phase_paused
        AppStatusPhase.WAITING_FOR_ANSWER -> R.string.elym_command_status_phase_waiting
        AppStatusPhase.STOPPING -> R.string.elym_command_status_phase_stopping
        AppStatusPhase.FINALIZING -> R.string.elym_command_status_phase_finalizing
        AppStatusPhase.RECOVERING -> R.string.elym_command_status_phase_recovering
        AppStatusPhase.COMPACTING -> R.string.elym_command_status_phase_compacting
    }

    private fun ContextEstimateSource?.label(): String = when (this) {
        ContextEstimateSource.LOCAL_ESTIMATE -> resources.getString(R.string.elym_command_status_context_source_local)
        null -> resources.getString(R.string.elym_command_status_context_source_unknown)
    }

    private fun ContextInspectionUnavailableReason?.label(): String = when (this) {
        ContextInspectionUnavailableReason.MODEL_UNAVAILABLE -> resources.getString(R.string.elym_command_status_reason_model)
        ContextInspectionUnavailableReason.BUDGET_UNAVAILABLE -> resources.getString(R.string.elym_command_status_reason_budget)
        ContextInspectionUnavailableReason.CONTEXT_UNAVAILABLE -> resources.getString(R.string.elym_command_status_reason_context)
        null -> unavailableContextReason()
    }

    private fun unavailableContextReason(): String =
        resources.getString(R.string.elym_command_status_reason_inspector)
}
