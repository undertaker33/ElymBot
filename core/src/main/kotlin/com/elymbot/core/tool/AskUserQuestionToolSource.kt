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
        description = "Ask one concise, direct question only when missing information blocks a useful answer or action. " +
            "Keep setup and explanation in a separate reply sent before this tool call; put up to three choices in options. " +
            "The host combines the question and choices into one ordinary message, preserving a matching option list already " +
            "present in question and adding a simple numbered list only when it is absent. " +
            "The user may answer with a choice or free text; the host waits only after confirming delivery.",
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
        val prompt = when {
            options.isEmpty() || hasEmbeddedOptions(question, options) -> question
            else -> "$question\n\n${formatOptions(options)}"
        }
        return prompt.takeIf { it.length <= ReplyToolSource.MAX_MESSAGE_CHARACTERS }
    }

    private fun hasEmbeddedOptions(question: String, options: List<String>): Boolean {
        if (options.isEmpty()) return false
        val lines = question.lines()
        if (lines.size < options.size) return false

        for (start in 0..lines.size - options.size) {
            val choices = lines.subList(start, start + options.size).map(::parseChoiceLine)
            if (choices.any { it == null }) continue
            val parsedChoices = choices.filterNotNull()
            val labels = parsedChoices.map(EmbeddedChoice::label)
            if (!isSequentialChoiceLabels(labels)) continue
            if (!options.indices.all { index -> matchesOption(parsedChoices[index], options[index]) }) continue
            return true
        }
        return false
    }

    private fun parseChoiceLine(value: String): EmbeddedChoice? {
        val match = CHOICE_LINE.matchEntire(value.trim()) ?: return null
        return EmbeddedChoice(
            label = match.groupValues[1].uppercase(),
            text = match.groupValues[2].trim(),
        )
    }

    private fun isSequentialChoiceLabels(labels: List<String>): Boolean =
        labels == LETTERED_OPTION_LABELS.take(labels.size) || labels == NUMBERED_OPTION_LABELS.take(labels.size)

    private fun matchesOption(embedded: EmbeddedChoice, rawOption: String): Boolean {
        val structuredChoice = parseChoiceLine(rawOption)
        if (structuredChoice != null && structuredChoice.label != embedded.label) return false
        val existingText = canonicalOptionText(embedded.text)
        val providedText = canonicalOptionText(structuredChoice?.text ?: rawOption)
        if (existingText.isEmpty() || providedText.isEmpty()) return false
        if (existingText.contains(providedText) || providedText.contains(existingText)) return true

        val commonPrefix = existingText.zip(providedText).takeWhile { (left, right) -> left == right }.size
        val shorterLength = minOf(existingText.length, providedText.length)
        return commonPrefix >= minOf(MIN_SHARED_OPTION_PREFIX, shorterLength) && commonPrefix * 2 >= shorterLength
    }

    private fun canonicalOptionText(value: String): String = value
        .lowercase()
        .filter(Char::isLetterOrDigit)

    private fun formatOptions(options: List<String>): String = buildString {
        options.forEachIndexed { index, option ->
            if (index > 0) append('\n')
            val structuredChoice = parseChoiceLine(option)
            val text = structuredChoice?.text ?: option
            append(index + 1).append(". ").append(text)
        }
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
        private const val MIN_SHARED_OPTION_PREFIX = 4
        private val LETTERED_OPTION_LABELS = listOf("A", "B", "C")
        private val NUMBERED_OPTION_LABELS = listOf("1", "2", "3")
        private val CHOICE_LINE = Regex("""^([A-C]|[1-3])(?:\s*[.．)、:：]\s*|\s+)(.+)$""", RegexOption.IGNORE_CASE)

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

    private data class EmbeddedChoice(val label: String, val text: String)

}
