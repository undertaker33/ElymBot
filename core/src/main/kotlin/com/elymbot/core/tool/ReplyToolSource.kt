package com.elymbot.core.tool

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReplyMessage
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Host tool that durably queues all user-visible assistant replies through the App boundary. */
class ReplyToolSource(
    private val submitter: ReplySubmitter,
) : ToolSource {
    private val submissionMutex = Mutex()
    private val acceptedTextSequences = mutableSetOf<List<String>>()
    private val uncertainTextSequences = mutableSetOf<List<String>>()

    @Volatile
    internal var acceptedBatchCount: Int = 0
        private set

    override val definition = ToolDefinition(
        id = "core.reply",
        name = TOOL_NAME,
        description = "Submit all user-visible reply text through this tool; never emit ordinary assistant text as a reply. " +
            "Queue messages without ending the turn. After all work and replies are complete, finish with STOP and no tool calls. " +
            "After a text batch is accepted, do not submit the same ordered text batch again in this turn, even with different delay suggestions. " +
            "Prefer one complete message for a simple answer; use separate messages only for distinct semantic beats, " +
            "not just to split at every newline or paragraph. " +
            "When a clarification needs context, send that context here before AskUserQuestion; keep the question direct. " +
            "Ordinary continuations should stay together or use no or a brief suggested pause; suggest a longer pause only for emphasis or a topic change. " +
            "The host adds a bounded text-length-based typing interval to later messages. " +
            "The first message should normally request no delay.",
        parametersJsonSchema = PARAMETERS_SCHEMA,
        scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
    )

    override suspend fun execute(
        call: ModelToolCall,
        context: ToolExecutionContext,
        onProgress: suspend (ToolProgress) -> Unit,
    ): ToolExecutionResult {
        val parsed = parseMessages(call.argumentsJson)
        val messages = parsed.messages ?: return rejected(
            call.callId,
            parsed.error ?: "Reply request is invalid.",
            ToolExecutionErrorCode.INVALID_ARGUMENTS,
        )
        val textSequence = messages.map(ReplyMessage::text)

        return submissionMutex.withLock {
            if (messages.all { it.text.isBlank() }) {
                return@withLock if (acceptedTextSequences.isNotEmpty()) {
                    ToolExecutionResult(
                        call.callId,
                        ToolResultStatus.SUCCESS,
                        "Reply batch contained no deliverable text; no additional messages were submitted.",
                    )
                } else {
                    rejected(call.callId, "messages[0].text must not be blank.", ToolExecutionErrorCode.INVALID_ARGUMENTS)
                }
            }
            if (messages.any { it.text.isBlank() }) {
                return@withLock rejected(
                    call.callId,
                    "messages contain a blank text item.",
                    ToolExecutionErrorCode.INVALID_ARGUMENTS,
                )
            }
            if (textSequence in acceptedTextSequences) {
                return@withLock ToolExecutionResult(
                    call.callId,
                    ToolResultStatus.SUCCESS,
                    "Reply text batch was already accepted in this turn; no messages were submitted again.",
                )
            }
            if (textSequence in uncertainTextSequences) {
                return@withLock failed(
                    call.callId,
                    "Reply text batch had an earlier uncertain submission result; it was not submitted again.",
                )
            }

            val result = try {
                submitter.submit(
                    ReplySubmission(
                        context = ReplySubmissionContext(
                            sessionId = context.sessionId,
                            executionId = context.executionId,
                            attemptId = context.attemptId,
                            turnSequence = context.turnSequence,
                            toolStepOrdinal = context.toolStepOrdinal,
                            toolCallOrdinal = context.toolCallOrdinal,
                            toolCallId = call.callId,
                        ),
                        messages = messages,
                    ),
                )
            } catch (cancelled: CancellationException) {
                uncertainTextSequences += textSequence
                throw cancelled
            } catch (_: Exception) {
                uncertainTextSequences += textSequence
                return@withLock failed(call.callId, "Reply submission failed.")
            }
            when (result) {
                is ReplySubmissionResult.Accepted -> {
                    acceptedTextSequences += textSequence
                    acceptedBatchCount += 1
                    ToolExecutionResult(
                        call.callId,
                        ToolResultStatus.SUCCESS,
                        "Reply accepted for durable delivery (${messages.size} message${if (messages.size == 1) "" else "s"}).",
                    )
                }

                is ReplySubmissionResult.Rejected -> rejected(
                    callId = call.callId,
                    content = "Reply was not accepted: ${result.code.name}.",
                    code = if (result.code == com.elymbot.core.contract.ReplyRejectionCode.INVALID_REQUEST) {
                        ToolExecutionErrorCode.REPLY_INVALID_REQUEST
                    } else {
                        ToolExecutionErrorCode.REPLY_REJECTED
                    },
                )

                is ReplySubmissionResult.Failed -> {
                    uncertainTextSequences += textSequence
                    failed(call.callId, "Reply submission failed: ${result.code.name}.")
                }
            }
        }
    }

    private fun parseMessages(raw: String): ParsedMessages {
        if (raw.length > MAX_ARGUMENT_CHARACTERS) return invalid("Reply arguments exceed the size limit.")
        val arguments = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return invalid("arguments must be a JSON object.")
        if ("messages" !in arguments) return invalid("arguments.messages is required.")
        if (arguments.keys != setOf("messages")) return invalid("arguments contains an unsupported field.")
        val rawMessages = arguments["messages"] as? JsonArray
            ?: return invalid("arguments.messages must be an array.")
        if (rawMessages.isEmpty()) return invalid("arguments.messages must contain at least one item.")
        if (rawMessages.size > MAX_MESSAGES_PER_CALL) return invalid("arguments.messages contains too many items.")

        val messages = mutableListOf<ReplyMessage>()
        var totalCharacters = 0
        for ((index, element) in rawMessages.withIndex()) {
            val path = "arguments.messages[$index]"
            val message = element as? JsonObject ?: return invalid("$path must be an object.")
            if (message.keys.any { it !in setOf("text", "delayMillis") }) {
                return invalid("$path contains an unsupported field.")
            }
            val rawText = message["text"] as? JsonPrimitive
                ?: return invalid("$path.text is required and must be a string.")
            val text = rawText.takeIf(JsonPrimitive::isString)?.contentOrNull
                ?: return invalid("$path.text must be a string.")
            if (text.length > MAX_MESSAGE_CHARACTERS) return invalid("$path.text exceeds the character limit.")
            val delayMillis = when (val value = message["delayMillis"]) {
                null -> 0L
                is JsonPrimitive -> if (!value.isString) value.longOrNull else null
                else -> null
            } ?: return invalid("$path.delayMillis must be an integer.")
            if (delayMillis !in 0L..MAX_SUGGESTED_DELAY_MILLIS.toLong()) {
                return invalid("$path.delayMillis must be between 0 and $MAX_SUGGESTED_DELAY_MILLIS.")
            }
            totalCharacters += text.length
            if (totalCharacters > MAX_TOTAL_CHARACTERS_PER_CALL) {
                return invalid("$path.text exceeds the total character limit.")
            }
            messages += ReplyMessage(text = text, suggestedDelayMillis = delayMillis)
        }
        return ParsedMessages(messages = messages, error = null)
    }

    private fun invalid(message: String) = ParsedMessages(messages = null, error = message)

    private fun rejected(callId: String, content: String, code: ToolExecutionErrorCode) =
        ToolExecutionResult(callId, ToolResultStatus.REJECTED, content).withExecutionError(
            ToolExecutionError(
                code = code,
                retryDisposition = if (code == ToolExecutionErrorCode.INVALID_ARGUMENTS ||
                    code == ToolExecutionErrorCode.REPLY_INVALID_REQUEST
                ) {
                    ToolRetryDisposition.SAFE_TO_RETRY
                } else {
                    ToolRetryDisposition.DO_NOT_RETRY
                },
                effectCertainty = ToolEffectCertainty.NO_EFFECT,
            ),
        )

    private fun failed(callId: String, content: String) =
        ToolExecutionResult(callId, ToolResultStatus.FAILED, content).withExecutionError(
            ToolExecutionError(
                code = ToolExecutionErrorCode.REPLY_OUTCOME_UNKNOWN,
                retryDisposition = ToolRetryDisposition.VERIFY_BEFORE_RETRY,
                effectCertainty = ToolEffectCertainty.UNKNOWN,
            ),
        )

    private data class ParsedMessages(
        val messages: List<ReplyMessage>?,
        val error: String?,
    )

    companion object {
        const val TOOL_NAME = "reply"
        const val MAX_MESSAGES_PER_CALL = 8
        const val MAX_MESSAGE_CHARACTERS = 32_000
        const val MAX_TOTAL_CHARACTERS_PER_CALL = 64_000
        const val MAX_SUGGESTED_DELAY_MILLIS = 30_000
        const val MAX_ARGUMENT_CHARACTERS = 131_072

        private const val PARAMETERS_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "messages": {
                  "type": "array",
                  "minItems": 1,
                  "maxItems": 8,
                  "items": {
                    "type": "object",
                    "properties": {
                      "text": {"type": "string", "maxLength": 32000},
                      "delayMillis": {
                        "type": "integer",
                        "minimum": 0,
                        "maximum": 30000,
                        "description": "Optional. Defaults to 0. Additional pause after the host's length-based typing interval. Use a longer pause only for emphasis or a topic change."
                      }
                    },
                    "required": ["text"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["messages"],
              "additionalProperties": false
            }
        """
    }
}
