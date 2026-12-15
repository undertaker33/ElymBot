package com.elymbot.android.diagnostics

import android.content.Intent
import android.net.Uri
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelMessage
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelRequestException
import com.elymbot.core.contract.ModelRole
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Narrow App-owned source for the currently selected, configured text model. */
internal fun interface DiagnosticTextModelProvider {
    suspend fun currentTextModel(): ModelReference?
}

/** Android export actions are delegated unchanged; none of these methods invoke a model. */
internal interface DiagnosticExportOperations {
    suspend fun registerCacheOwner()
    suspend fun collectLocalSnapshot(): DiagnosticSnapshot
    suspend fun createExport(symptom: String? = null): DiagnosticExportHandle
    suspend fun createShareIntent(handle: DiagnosticExportHandle): Intent
    suspend fun previewExportFile(handle: DiagnosticExportHandle, entryName: String): String
    suspend fun saveZipTo(handle: DiagnosticExportHandle, destination: Uri): Long
    fun createIssueUri(issueCreationPage: Uri, title: String, handle: DiagnosticExportHandle): Uri
}

internal enum class SmartDiagnosticPhase {
    IDLE,
    RUNNING,
    COMPLETED,
    UNAVAILABLE,
    FAILED,
    CANCELLED,
}

internal enum class SmartDiagnosticFailureCode {
    LOCAL_STATUS_UNAVAILABLE,
    MODEL_CONFIGURATION,
    NETWORK,
    AUTHENTICATION,
    MODEL_REJECTED,
    INVALID_RESPONSE,
    EMPTY_RESPONSE,
    UNKNOWN,
}

internal data class SmartDiagnosticState(
    val phase: SmartDiagnosticPhase = SmartDiagnosticPhase.IDLE,
    val conclusion: String? = null,
    val failureCode: SmartDiagnosticFailureCode? = null,
) {
    init {
        require((phase == SmartDiagnosticPhase.COMPLETED) == (conclusion != null))
        require((phase == SmartDiagnosticPhase.FAILED) == (failureCode != null))
    }
}

internal data class AndroidDiagnosticServiceState(
    val snapshot: DiagnosticSnapshot? = null,
    val smartDiagnosis: SmartDiagnosticState = SmartDiagnosticState(),
)

/**
 * Local refresh/export delegates to the existing export pipeline. A model call is possible only
 * through the explicit smart-diagnosis method and always uses a fresh, tool-free request.
 */
internal class AndroidDiagnosticService(
    private val exports: DiagnosticExportOperations,
    private val textModelProvider: DiagnosticTextModelProvider,
    private val modelGateway: ModelGateway,
    private val localConclusion: (DiagnosticSnapshot, Boolean) -> String = { _, _ -> "" },
    private val diagnosisLanguage: () -> String = { "zh" },
) {
    private val mutableState = MutableStateFlow(AndroidDiagnosticServiceState())
    private val smartRunMutex = Mutex()
    private val cacheRegistrationMutex = Mutex()
    @Volatile private var cacheOwnersRegistered = false

    val state: StateFlow<AndroidDiagnosticServiceState> = mutableState.asStateFlow()

    /** Registers the real export/log/container owners once before diagnostics read or export them. */
    suspend fun registerCacheOwner() = ensureCacheOwnersRegistered()

    /** Reads a local snapshot only. */
    suspend fun refreshLocalSnapshot(): DiagnosticSnapshot {
        ensureCacheOwnersRegistered()
        val snapshot = exports.collectLocalSnapshot()
        mutableState.update { current -> current.copy(snapshot = snapshot) }
        return snapshot
    }

    /** Reads configuration only; it does not probe the network or call the model. */
    suspend fun hasConfiguredTextModel(): Boolean = try {
        textModelProvider.currentTextModel()?.isUsableForDiagnostics() == true
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        false
    }

    /**
     * Runs one independent text completion only when explicitly called. Cancellation is recorded
     * as safe state and rethrown so the caller's lifecycle/cancel action remains authoritative.
     */
    suspend fun runSmartDiagnostics(symptom: String? = null): SmartDiagnosticState {
        if (!smartRunMutex.tryLock()) return mutableState.value.smartDiagnosis
        try {
            mutableState.update { current -> current.copy(smartDiagnosis = SmartDiagnosticState(SmartDiagnosticPhase.RUNNING)) }

            var stage = SmartDiagnosticStage.LOCAL_SNAPSHOT
            try {
                ensureCacheOwnersRegistered()
                val snapshot = exports.collectLocalSnapshot()
                mutableState.update { current -> current.copy(snapshot = snapshot) }

                stage = SmartDiagnosticStage.MODEL_CONFIGURATION
                val model = textModelProvider.currentTextModel()
                    ?.takeIf { it.isUsableForDiagnostics() }
                    ?: return publish(SmartDiagnosticState(SmartDiagnosticPhase.UNAVAILABLE))

                stage = SmartDiagnosticStage.MODEL_REQUEST
                val response = modelGateway.complete(
                    ModelRequest(
                        model = model,
                        messages = listOf(
                            ModelMessage(
                                role = ModelRole.SYSTEM,
                                content = listOf(ModelContentPart.Text(DiagnosticReportBuilder.smartDiagnosisSystemPrompt())),
                            ),
                            ModelMessage(
                                role = ModelRole.USER,
                                content = listOf(
                                    ModelContentPart.Text(
                                        DiagnosticReportBuilder.smartDiagnosisInput(snapshot, symptom, diagnosisLanguage()),
                                    ),
                                ),
                            ),
                        ),
                        tools = emptyList(),
                        maxOutputTokens = MAX_OUTPUT_TOKENS,
                    ),
                )
                if (response.finishReason != ModelFinishReason.STOP || response.toolCalls.isNotEmpty()) {
                    return publish(SmartDiagnosticState(SmartDiagnosticPhase.FAILED, failureCode = SmartDiagnosticFailureCode.INVALID_RESPONSE))
                }

                val modelConclusion = DiagnosticTextRedactor.redact(
                    response.text,
                    DiagnosticReportBuilder.MAX_SMART_DIAGNOSIS_CONCLUSION_CHARACTERS,
                )
                if (modelConclusion.isBlank()) {
                    return publish(SmartDiagnosticState(SmartDiagnosticPhase.FAILED, failureCode = SmartDiagnosticFailureCode.EMPTY_RESPONSE))
                }
                val conclusion = if (isUninformativeDiagnosis(response.text)) {
                    localConclusion(snapshot, !symptom.isNullOrBlank())
                } else {
                    modelConclusion
                }
                if (conclusion.isBlank()) {
                    return publish(SmartDiagnosticState(SmartDiagnosticPhase.FAILED, failureCode = SmartDiagnosticFailureCode.EMPTY_RESPONSE))
                }
                return publish(SmartDiagnosticState(SmartDiagnosticPhase.COMPLETED, conclusion = conclusion))
            } catch (cancellation: CancellationException) {
                publish(SmartDiagnosticState(SmartDiagnosticPhase.CANCELLED))
                throw cancellation
            } catch (failure: Exception) {
                val code = when (stage) {
                    SmartDiagnosticStage.LOCAL_SNAPSHOT -> SmartDiagnosticFailureCode.LOCAL_STATUS_UNAVAILABLE
                    SmartDiagnosticStage.MODEL_CONFIGURATION -> SmartDiagnosticFailureCode.MODEL_CONFIGURATION
                    SmartDiagnosticStage.MODEL_REQUEST -> failure.toSmartDiagnosticFailureCode()
                }
                return publish(SmartDiagnosticState(SmartDiagnosticPhase.FAILED, failureCode = code))
            }
        } finally {
            smartRunMutex.unlock()
        }
    }

    /** Local export and sharing operations never invoke the model gateway. */
    suspend fun createExport(symptom: String? = null): DiagnosticExportHandle {
        ensureCacheOwnersRegistered()
        return exports.createExport(symptom)
    }

    suspend fun createShareIntent(handle: DiagnosticExportHandle): Intent {
        ensureCacheOwnersRegistered()
        return exports.createShareIntent(handle)
    }

    suspend fun previewExportFile(handle: DiagnosticExportHandle, entryName: String): String {
        ensureCacheOwnersRegistered()
        return exports.previewExportFile(handle, entryName)
    }

    suspend fun saveZipTo(handle: DiagnosticExportHandle, destination: Uri) = exports.saveZipTo(handle, destination)

    fun createIssueUri(issueCreationPage: Uri, title: String, handle: DiagnosticExportHandle): Uri =
        exports.createIssueUri(issueCreationPage, title, handle)

    suspend fun releaseExport(handle: DiagnosticExportHandle) = handle.release()

    private fun publish(value: SmartDiagnosticState): SmartDiagnosticState {
        mutableState.update { current -> current.copy(smartDiagnosis = value) }
        return value
    }

    private suspend fun ensureCacheOwnersRegistered() {
        if (cacheOwnersRegistered) return
        cacheRegistrationMutex.withLock {
            if (!cacheOwnersRegistered) {
                exports.registerCacheOwner()
                cacheOwnersRegistered = true
            }
        }
    }

    private fun Exception.toSmartDiagnosticFailureCode(): SmartDiagnosticFailureCode = when (this) {
        is ModelRequestException.Network,
        is ModelRequestException.TimedOut -> SmartDiagnosticFailureCode.NETWORK
        is ModelRequestException.HttpStatus -> {
            if (statusCode == 401 || statusCode == 403) SmartDiagnosticFailureCode.AUTHENTICATION
            else SmartDiagnosticFailureCode.MODEL_REJECTED
        }
        is ModelRequestException.ApiRejected -> when {
            httpStatusCode == 401 || httpStatusCode == 403 -> SmartDiagnosticFailureCode.AUTHENTICATION
            code.orEmpty().lowercase(Locale.ROOT) in AUTHENTICATION_ERROR_CODES -> SmartDiagnosticFailureCode.AUTHENTICATION
            code?.equals(SERVICE_NOT_CONFIGURED_CODE, ignoreCase = true) == true -> SmartDiagnosticFailureCode.MODEL_CONFIGURATION
            else -> SmartDiagnosticFailureCode.MODEL_REJECTED
        }
        is ModelRequestException.ContextLimit,
        is ModelRequestException.Protocol -> SmartDiagnosticFailureCode.INVALID_RESPONSE
        else -> SmartDiagnosticFailureCode.UNKNOWN
    }

    private enum class SmartDiagnosticStage {
        LOCAL_SNAPSHOT,
        MODEL_CONFIGURATION,
        MODEL_REQUEST,
    }

    private fun ModelReference.isUsableForDiagnostics(): Boolean =
        serviceId.isNotBlank() && modelId.isNotBlank()

    private companion object {
        const val MAX_OUTPUT_TOKENS = 512
        const val SERVICE_NOT_CONFIGURED_CODE = "service_not_configured"
        val AUTHENTICATION_ERROR_CODES = setOf(
            "authentication_error",
            "invalid_api_key",
            "permission_denied",
            "permission_error",
            "unauthorized",
            "forbidden",
        )
    }
}

/** Match the entire response so explanations following an uncertain conclusion are preserved. */
internal fun isUninformativeDiagnosis(text: String): Boolean {
    if (text.length > 200) return false
    val normalized = text.trim().trim { it.isWhitespace() || it in "。.!！?？，,：:;`*_>#-\"'“”‘’" }
        .lowercase(Locale.ROOT)
        .replace(Regex("\\s+"), " ")
    return normalized in setOf(
        "目前无法判断",
        "目前无法从本次状态判断",
        "目前无法根据本次状态判断",
        "目前无法判断具体原因",
        "无法判断具体原因",
        "目前无法确定原因",
        "目前无法确定具体原因",
        "无法确定原因",
        "根据本次状态无法判断具体原因",
        "根据本次状态，无法判断具体原因",
        "目前无法根据本次状态判断具体原因",
        "目前无法从本次状态判断具体原因",
        "无法判断",
        "cannot determine",
        "unable to determine",
        "currently unable to determine",
        "cannot determine from the current status",
        "cannot determine the cause",
        "unable to determine the cause",
        "currently unable to determine the cause",
        "the cause is unclear",
        "i cannot determine the cause",
        "i cannot determine the cause from the current status",
        "cannot determine the cause from the current status",
        "unable to determine the cause from the current status",
        "cannot determine the specific cause",
        "i cannot determine the specific cause",
    )
}
