package com.elymbot.core.tool

import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AskUserSubmissionMetadata
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.ReplyRejectionCode
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionContext
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ReplySubmitter
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionError
import com.elymbot.core.contract.ToolExecutionErrorCode
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolEffectCertainty
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolRetryDisposition
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Host tool that queues one clarification through the turn's already-authorized reply boundary. */
internal class AskUserQuestionToolSource(
    private val submitter: ReplySubmitter,
) : ToolSource {
    override val definition = ToolDefinition(
        id = TOOL_ID,
        name = TOOL_NAME,
        description = "Ask one question when clarification is needed. Include at most three recommended options; " +
            "the user may answer with an option or free text. The host waits only after confirming delivery.",
        parametersJsonSchema = PARAMETERS_SCHEMA,
        scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
    )

    override suspend fun execute(
        call: ModelToolCall,
        context: ToolExecutionContext,
        onProgress: suspend (ToolProgress) -> Unit,
    ): ToolExecutionResult {
        val prompt = parsePrompt(call.argumentsJson)
            ?: return rejected(call.callId, "AskUserQuestion requires a question and up to three nonblank options.")
        if (!context.hasValidReplyCoordinates(call.callId)) {
            return rejected(
                call.callId,
                "AskUserQuestion requires a valid active reply context.",
                ToolExecutionErrorCode.PRECONDITION_MISSING,
            )
        }

        val submission = ReplySubmission(
            context = ReplySubmissionContext(
                sessionId = context.sessionId,
                executionId = context.executionId,
                attemptId = context.attemptId,
                turnSequence = context.turnSequence,
                toolStepOrdinal = context.toolStepOrdinal,
                toolCallOrdinal = context.toolCallOrdinal,
                toolCallId = call.callId,
            ),
            messages = listOf(ReplyMessage(text = prompt, suggestedDelayMillis = 0)),
        )
        val result = try {
            submitter.submit(submission)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return outcomeUnknown(call.callId)
        }

        return when (result) {
            is ReplySubmissionResult.Accepted -> {
                val messageId = result.messageIds.singleOrNull()?.takeIf(String::isNotBlank)
                    ?: return invalidSubmissionId(call.callId)
                ToolExecutionResult(
                    callId = call.callId,
                    status = ToolResultStatus.SUCCESS,
                    content = "Question queued for delivery. The host will wait only after delivery is confirmed.",
                ).withAskUserSubmission(
                    AskUserSubmissionMetadata(
                        executionKey = AgentExecutionKey(
                            sessionId = context.sessionId,
                            executionId = context.executionId,
                            attemptId = context.attemptId,
                            turnSequence = context.turnSequence,
                        ),
                        submissionMessageId = messageId,
                    ),
                )
            }

            is ReplySubmissionResult.Rejected -> rejected(
                callId = call.callId,
                content = "Question was not accepted: ${result.code.name}.",
                code = if (result.code == ReplyRejectionCode.INVALID_REQUEST) {
                    ToolExecutionErrorCode.REPLY_INVALID_REQUEST
                } else {
                    ToolExecutionErrorCode.REPLY_REJECTED
                },
            )

            is ReplySubmissionResult.Failed -> outcomeUnknown(call.callId)
        }
    }

    private fun parsePrompt(raw: String): String? {
        if (raw.length > MAX_ARGUMENT_CHARACTERS) return null
        val arguments = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        if (arguments.keys.any { it !in setOf("question", "options") }) return null
        val question = (arguments["question"] as? JsonPrimitive)
            ?.takeIf(JsonPrimitive::isString)
            ?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= MAX_QUESTION_CHARACTERS }
            ?: return null
        val options = when (val value = arguments["options"]) {
            null -> emptyList()
            is JsonArray -> {
                if (value.size > MAX_OPTIONS) return null
                value.map { option ->
                    (option as? JsonPrimitive)
                        ?.takeIf(JsonPrimitive::isString)
                        ?.contentOrNull
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() && it.length <= MAX_OPTION_CHARACTERS }
                        ?: return null
                }
            }
            else -> return null
        }
        val formatted = buildString {
            append(question)
            if (options.isNotEmpty()) {
                append("\n\nSuggested options:\n")
                options.forEachIndexed { index, option ->
                    if (index > 0) append('\n')
                    append(index + 1).append(". ").append(option)
                }
            }
        }
        return formatted.takeIf { it.length <= ReplyToolSource.MAX_MESSAGE_CHARACTERS }
    }

    private fun ToolExecutionContext.hasValidReplyCoordinates(callId: String): Boolean =
        sessionId.isNotBlank() && executionId.isNotBlank() && attemptId.isNotBlank() &&
            turnSequence > 0 && toolStepOrdinal >= 0 && toolCallOrdinal >= 0 && callId.isNotBlank()

    private fun rejected(
        callId: String,
        content: String,
        code: ToolExecutionErrorCode = ToolExecutionErrorCode.INVALID_ARGUMENTS,
    ) = ToolExecutionResult(callId, ToolResultStatus.REJECTED, content).withExecutionError(
        ToolExecutionError(
            code = code,
            retryDisposition = if (code == ToolExecutionErrorCode.INVALID_ARGUMENTS) {
                ToolRetryDisposition.SAFE_TO_RETRY
            } else {
                ToolRetryDisposition.DO_NOT_RETRY
            },
            effectCertainty = ToolEffectCertainty.NO_EFFECT,
        ),
    )

    private fun invalidSubmissionId(callId: String) = ToolExecutionResult(
        callId = callId,
        status = ToolResultStatus.FAILED,
        content = "The question was queued but did not return one stable message ID; the host cannot wait for it.",
    ).withExecutionError(
        ToolExecutionError(
            code = ToolExecutionErrorCode.ASK_USER_SUBMISSION_ID_INVALID,
            retryDisposition = ToolRetryDisposition.VERIFY_BEFORE_RETRY,
            effectCertainty = ToolEffectCertainty.UNKNOWN,
        ),
    )

    private fun outcomeUnknown(callId: String) = ToolExecutionResult(
        callId = callId,
        status = ToolResultStatus.FAILED,
        content = "Question submission outcome is unknown; verify its state before trying again.",
    ).withExecutionError(
        ToolExecutionError(
            code = ToolExecutionErrorCode.REPLY_OUTCOME_UNKNOWN,
            retryDisposition = ToolRetryDisposition.VERIFY_BEFORE_RETRY,
            effectCertainty = ToolEffectCertainty.UNKNOWN,
        ),
    )

    companion object {
        const val TOOL_ID = "core.ask_user_question"
        const val TOOL_NAME = "AskUserQuestion"
        const val MAX_OPTIONS = 3
        private const val MAX_ARGUMENT_CHARACTERS = 32_768
        private const val MAX_QUESTION_CHARACTERS = 20_000
        private const val MAX_OPTION_CHARACTERS = 2_000

        private const val PARAMETERS_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "question": {"type": "string", "minLength": 1, "maxLength": 20000},
                "options": {
                  "type": "array",
                  "maxItems": 3,
                  "items": {"type": "string", "minLength": 1, "maxLength": 2000}
                }
              },
              "required": ["question"],
              "additionalProperties": false
            }
        """
    }
}
