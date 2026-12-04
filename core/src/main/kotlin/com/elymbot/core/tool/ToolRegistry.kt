package com.elymbot.core.tool

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.BuiltInOnlyToolAccessPolicy
import com.elymbot.core.contract.ToolAccessContext
import com.elymbot.core.contract.ToolAccessDecision
import com.elymbot.core.contract.ToolAccessDenial
import com.elymbot.core.contract.ToolAccessPolicy
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolResultMaterialization
import com.elymbot.core.contract.ToolResultMaterializer
import com.elymbot.core.contract.ToolResultPersistenceStatus
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolResultStoreErrorCode
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

class ToolRegistry(
    sources: List<ToolSource>,
    private val executionTimeoutMillis: Long = DEFAULT_TOOL_TIMEOUT_MILLIS,
    registrations: List<ToolRegistration> = emptyList(),
    private val accessPolicy: ToolAccessPolicy = BuiltInOnlyToolAccessPolicy,
    private val resultMaterializer: ToolResultMaterializer = DefaultToolResultMaterializer(),
) {
    private val registrationsByName: Map<String, ToolRegistration>

    init {
        require(executionTimeoutMillis > 0)
        val allRegistrations = sources.map { ToolRegistration(it) } + registrations
        val duplicateIds = allRegistrations.groupBy { it.source.definition.id }.filterValues { it.size > 1 }.keys
        require(duplicateIds.isEmpty()) { "Tool source IDs must be unique." }
        val duplicateNames = allRegistrations.groupBy { it.source.definition.name }.filterValues { it.size > 1 }.keys
        require(duplicateNames.isEmpty()) { "Tool names must be unique." }
        require(allRegistrations.all { it.source.definition.id.isNotBlank() && it.source.definition.name.isNotBlank() }) {
            "Tool source IDs and names must not be blank."
        }
        require(allRegistrations.all { registration -> parseSchema(registration.source.definition.parametersJsonSchema) != null }) {
            "Tool parameter schemas must be JSON objects."
        }
        registrationsByName = allRegistrations.associateBy { it.source.definition.name }
    }

    /** Scope-only compatibility path; callers with request metadata should use the context overload. */
    fun definitionsFor(scope: ToolScope): List<ToolDefinition> = definitionsFor(ToolAccessContext(scope))

    /** Full request context is required when advertising route- or instance-bound plugin tools. */
    fun definitionsFor(context: ToolAccessContext): List<ToolDefinition> = registrationsByName.values
        .filter { registration ->
            context.scope in registration.source.definition.scopes &&
                canAdvertise(registration, context.withInstallation(registration.installationIdentity()))
        }
        .map { it.source.definition }

    /** Reads the trusted registered source marker; unmarked or throwing sources fail closed. */
    fun isReadOnly(call: ModelToolCall): Boolean {
        val source = registrationsByName[call.name]?.source as? ReadOnlyToolSource ?: return false
        return try {
            source.isReadOnly(call)
        } catch (_: Exception) {
            false
        }
    }

    suspend fun execute(
        call: ModelToolCall,
        context: ToolExecutionContext,
        onExecutionState: suspend (Boolean) -> Unit = {},
    ): ToolExecutionResult {
        return executeMaterialized(call, context, onExecutionState).modelResult
    }

    /** Executes a tool and returns only its bounded model-facing result and storage metadata. */
    suspend fun executeMaterialized(
        call: ModelToolCall,
        context: ToolExecutionContext,
        onExecutionState: suspend (Boolean) -> Unit = {},
    ): ToolResultMaterialization {
        if (call.callId.isBlank()) return inlineMaterialization(rejected(call.callId, "Missing tool call ID."))
        val registration = registrationsByName[call.name]
            ?: return inlineMaterialization(rejected(call.callId, "Unknown tool."))
        val definition = registration.source.definition
        if (context.scope !in definition.scopes) {
            return inlineMaterialization(rejected(call.callId, "Tool is not available in this session."))
        }
        val validationError = validateArguments(definition, call.argumentsJson)
        if (validationError != null) return inlineMaterialization(rejected(call.callId, validationError))

        val registeredContext = context.copy(installationIdentity = registration.installationIdentity())
        val callerJob = currentCoroutineContext()[Job]
        var started = false
        val executionResult = try {
            onExecutionState(true)
            started = true
            withTimeout(executionTimeoutMillis) {
                when (authorize(registration, registeredContext)) {
                    ToolAccessDecision.Allowed -> registration.source.execute(call, registeredContext) { _ -> }
                    is ToolAccessDecision.Rejected -> rejected(call.callId, "Tool access is not available.")
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            if (callerJob?.isActive == false) throw timeout
            ToolExecutionResult(call.callId, ToolResultStatus.FAILED, "Tool execution timed out.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ToolExecutionResult(call.callId, ToolResultStatus.FAILED, "Tool execution failed.")
        } finally {
            if (started) {
                try {
                    onExecutionState(false)
                } catch (cancelled: CancellationException) {
                    if (callerJob?.isActive != false) throw cancelled
                }
            }
        }
        if (isTrustedToolResultReader(registration)) {
            return inlineMaterialization(executionResult)
        }
        return try {
            resultMaterializer.materialize(registeredContext, executionResult)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ToolResultMaterialization(
                modelResult = executionResult.copy(
                    content = "The tool result could not be stored. The action may have taken effect; check its state before repeating it.",
                ),
                persistenceStatus = ToolResultPersistenceStatus.FAILED,
                failureCode = ToolResultStoreErrorCode.STORAGE_UNAVAILABLE,
            )
        }
    }

    private fun inlineMaterialization(result: ToolExecutionResult) =
        ToolResultMaterialization(result, ToolResultPersistenceStatus.INLINE)

    private fun isTrustedToolResultReader(registration: ToolRegistration): Boolean =
        registration.owner == ToolRegistrationOwner.Host &&
            registration.source.javaClass == ToolResultReadToolSource::class.java

    private fun validateArguments(definition: ToolDefinition, raw: String): String? {
        val schema = parseSchema(definition.parametersJsonSchema)
            ?: return "Tool schema is invalid."
        val arguments = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return "Tool arguments must be a JSON object."
        return schemaError(arguments, schema, "arguments")
    }

    private fun schemaError(value: JsonElement, schema: JsonObject, path: String): String? {
        val expectedType = (schema["type"] as? JsonPrimitive)?.contentOrNull
        val typeMatches = when (expectedType) {
            null -> true
            "string" -> (value as? JsonPrimitive)?.isString == true
            "integer" -> (value as? JsonPrimitive)?.let { !it.isString && it.longOrNull != null } == true
            "number" -> (value as? JsonPrimitive)?.let { !it.isString && it.doubleOrNull != null } == true
            "boolean" -> (value as? JsonPrimitive)?.let { !it.isString && it.booleanOrNull != null } == true
            "object" -> value is JsonObject
            "array" -> value is JsonArray
            "null" -> value == kotlinx.serialization.json.JsonNull
            else -> false
        }
        if (!typeMatches) return "$path must be ${expectedType ?: "valid"}."
        val enumValues = schema["enum"] as? JsonArray
        if (enumValues != null && !enumValues.contains(value)) return "$path has an unsupported value."
        when (value) {
            is JsonObject -> {
                val properties = schema["properties"] as? JsonObject ?: JsonObject(emptyMap())
                val required = (schema["required"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    .orEmpty()
                required.firstOrNull { it !in value }?.let { return "$path.$it is required." }
                val additional = schema["additionalProperties"]
                if (additional == JsonPrimitive(false) && value.keys.any { it !in properties }) {
                    return "$path contains an unsupported field."
                }
                for ((name, propertyValue) in value) {
                    val propertySchema = properties[name] as? JsonObject
                    if (propertySchema != null) {
                        schemaError(propertyValue, propertySchema, "$path.$name")?.let { return it }
                    }
                    if (name !in properties && additional is JsonObject) {
                        schemaError(propertyValue, additional, "$path.$name")?.let { return it }
                    }
                }
            }

            is JsonArray -> {
                val minimum = schema["minItems"]?.asIntOrNull()
                val maximum = schema["maxItems"]?.asIntOrNull()
                if (minimum != null && value.size < minimum) return "$path must contain at least $minimum item(s)."
                if (maximum != null && value.size > maximum) return "$path contains too many items."
                val itemSchema = schema["items"] as? JsonObject
                if (itemSchema != null) {
                    value.forEachIndexed { index, item ->
                        schemaError(item, itemSchema, "$path[$index]")?.let { return it }
                    }
                }
            }

            is JsonPrimitive -> {
                if (value.isString) {
                    val length = value.content.length
                    val minimum = schema["minLength"]?.asIntOrNull()
                    val maximum = schema["maxLength"]?.asIntOrNull()
                    if (minimum != null && length < minimum) return "$path must contain at least $minimum character(s)."
                    if (maximum != null && length > maximum) return "$path exceeds the character limit."
                } else {
                    val numeric = value.doubleOrNull
                    val minimum = schema["minimum"]?.doubleOrNull()
                    val maximum = schema["maximum"]?.doubleOrNull()
                    if ((minimum != null || maximum != null) && numeric == null) return "$path must be a number."
                    if (numeric != null && minimum != null && numeric < minimum) return "$path must be at least $minimum."
                    if (numeric != null && maximum != null && numeric > maximum) return "$path must be at most $maximum."
                }
            }
        }
        return null
    }

    private fun JsonElement.asIntOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull

    private fun JsonElement.doubleOrNull(): Double? = (this as? JsonPrimitive)?.doubleOrNull

    private fun parseSchema(raw: String): JsonObject? =
        runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()

    private fun canAdvertise(registration: ToolRegistration, context: ToolAccessContext): Boolean = try {
        accessPolicy.canAdvertise(registration.source.definition, registration.owner, context)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private suspend fun authorize(
        registration: ToolRegistration,
        context: ToolExecutionContext,
    ): ToolAccessDecision = try {
        accessPolicy.authorize(
            registration.source.definition,
            registration.owner,
            context.toAccessContext(),
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ToolAccessDecision.Rejected(ToolAccessDenial.HOST_AUTHORITY_REQUIRED)
    }

    private fun ToolRegistration.installationIdentity(): ToolInstallationIdentity? =
        (owner as? ToolRegistrationOwner.Plugin)?.installation

    private fun ToolAccessContext.withInstallation(identity: ToolInstallationIdentity?): ToolAccessContext =
        copy(installationIdentity = identity)

    private fun ToolExecutionContext.toAccessContext(): ToolAccessContext = ToolAccessContext(
        scope = scope,
        sessionId = sessionId,
        executionId = executionId,
        attemptId = attemptId,
        turnSequence = turnSequence,
        historyUpperBoundExclusive = historyUpperBoundExclusive,
        inputMessage = inputMessage,
        installationIdentity = installationIdentity,
    )

    private fun rejected(callId: String, reason: String) = ToolExecutionResult(
        callId = callId,
        status = ToolResultStatus.REJECTED,
        content = reason,
    )

    companion object {
        const val DEFAULT_TOOL_TIMEOUT_MILLIS = 10_000L
        @Deprecated("Tool outputs are bounded by ToolResultPolicy.")
        const val DEFAULT_MAX_RESULT_CHARACTERS = 16_000
    }
}
