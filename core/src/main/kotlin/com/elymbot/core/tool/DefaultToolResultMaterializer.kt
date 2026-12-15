package com.elymbot.core.tool

import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolResultMaterialization
import com.elymbot.core.contract.ToolResultMaterializer
import com.elymbot.core.contract.ToolResultPersistenceStatus
import com.elymbot.core.contract.ToolResultPolicy
import com.elymbot.core.contract.ToolResultReferences
import com.elymbot.core.contract.ToolResultStore
import com.elymbot.core.contract.ToolResultStoreErrorCode
import com.elymbot.core.contract.ToolResultStoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.MessageDigest

class DefaultToolResultMaterializer(
    private val store: ToolResultStore? = null,
    private val policy: ToolResultPolicy = ToolResultPolicy(),
) : ToolResultMaterializer {
    override suspend fun materialize(
        context: ToolExecutionContext,
        result: ToolExecutionResult,
    ): ToolResultMaterialization {
        currentCoroutineContext().ensureActive()
        val sizeBytes = try {
            ToolResultUtf8.byteLength(result.content)
        } catch (error: ToolResultStoreException) {
            return failed(result, ToolResultStoreErrorCode.INVALID_CONTENT, "The tool result contains invalid text.")
        }

        if (sizeBytes <= policy.inlineThresholdBytes) {
            return ToolResultMaterialization(result, ToolResultPersistenceStatus.INLINE)
        }

        val preview = try {
            ToolResultUtf8.prefix(result.content, policy.previewLimitBytes)
        } catch (_: ToolResultStoreException) {
            return failed(result, ToolResultStoreErrorCode.INVALID_CONTENT, "The tool result contains invalid text.")
        }
        if (sizeBytes > policy.singleResultHardCapBytes) {
            return failed(
                result,
                ToolResultStoreErrorCode.RESULT_TOO_LARGE,
                "The tool result exceeded the storage limit. The action may have taken effect; check its state before repeating it. Preview: $preview",
            )
        }
        val resultStore = store ?: return failed(
            result,
            ToolResultStoreErrorCode.STORAGE_UNAVAILABLE,
            "The tool result could not be stored. The action may have taken effect; check its state before repeating it. Preview: $preview",
        )

        val expectedDigest = sha256(result.content)
        val reference = try {
            resultStore.persist(context.sessionId, context.turnSequence, result.content)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ToolResultStoreException) {
            return failed(result, failure.code, persistenceFailureMessage(failure.code, preview))
        } catch (_: Exception) {
            return failed(
                result,
                ToolResultStoreErrorCode.STORAGE_UNAVAILABLE,
                persistenceFailureMessage(ToolResultStoreErrorCode.STORAGE_UNAVAILABLE, preview),
            )
        }
        currentCoroutineContext().ensureActive()

        val invalidReference = when {
            !ToolResultReferences.isValid(reference.ref) -> true
            reference.sessionId != context.sessionId -> true
            reference.sizeBytes != sizeBytes -> true
            !reference.sha256.matches(SHA256_PATTERN) -> true
            !reference.sha256.equals(expectedDigest, ignoreCase = true) -> true
            else -> false
        }
        if (invalidReference) {
            return failed(
                result,
                ToolResultStoreErrorCode.INTEGRITY_FAILURE,
                persistenceFailureMessage(ToolResultStoreErrorCode.INTEGRITY_FAILURE, preview),
            )
        }

        val metadata = """
            {
              "result_ref": "${reference.ref}",
              "size_bytes": ${reference.sizeBytes},
              "sha256": "${reference.sha256}",
              "preview": ${JsonText.encode(preview)},
              "next": "Use ToolResultRead with result_ref and byte offsets to read the complete result."
            }
        """.trimIndent()
        return ToolResultMaterialization(
            modelResult = result.copy(content = metadata),
            persistenceStatus = ToolResultPersistenceStatus.EXTERNALIZED,
            reference = reference,
        )
    }

    private fun failed(
        result: ToolExecutionResult,
        code: ToolResultStoreErrorCode,
        message: String,
    ) = ToolResultMaterialization(
        modelResult = result.copy(content = message),
        persistenceStatus = ToolResultPersistenceStatus.FAILED,
        failureCode = code,
    )

    private fun persistenceFailureMessage(code: ToolResultStoreErrorCode, preview: String): String =
        "The tool result could not be stored ($code). The action may have taken effect; check its state before repeating it. Preview: $preview"

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(ToolResultUtf8.encode(value))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private object JsonText {
        fun encode(value: String): String = kotlinx.serialization.json.JsonPrimitive(value).toString()
    }

    companion object {
        private val SHA256_PATTERN = Regex("[0-9a-f]{64}")
    }
}
