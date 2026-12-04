package com.elymbot.core.model

import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelMessage
import com.elymbot.core.contract.ModelProbeFailureKind
import com.elymbot.core.contract.ModelProbeTarget
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelRequestException
import com.elymbot.core.contract.ModelRole
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ModelToolDefinition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

class OpenAiCompatibleModelGatewayTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun listModelsUsesBearerAuthenticationAndDeduplicatesIds() = runBlocking {
        server.enqueue(jsonResponse("""{"data":[{"id":"gpt-a"},{"id":"gpt-a"},{"id":"  "},{"name":"missing-id"},{"id":"gpt-b"}]}"""))

        assertEquals(listOf("gpt-a", "gpt-b"), gateway().listModels(SERVICE_ID))
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("GET", request.method)
        assertEquals("/v1/models", request.url.encodedPath)
        assertEquals("Bearer $API_KEY", request.headers["Authorization"])
        assertFalse(request.body?.utf8().orEmpty().contains(API_KEY))
    }

    @Test
    fun completePreservesWhitespaceAndSerializesImagesAndToolHistory() = runBlocking {
        server.enqueue(jsonResponse(completionJson("  done\n ", "stop")))
        val request = ModelRequest(
            model = MODEL,
            messages = listOf(
                ModelMessage(ModelRole.SYSTEM, listOf(ModelContentPart.Text("Be concise."))),
                ModelMessage(
                    ModelRole.USER,
                    listOf(ModelContentPart.Text("Describe this: "), ModelContentPart.Image(byteArrayOf(1, 2, 3), "image/png")),
                ),
                ModelMessage(
                    ModelRole.ASSISTANT,
                    content = emptyList(),
                    toolCallId = null,
                    toolCalls = listOf(ModelToolCall("call-1", "lookup", """{"q":"x"}""")),
                    reasoningContent = "private same-turn reasoning",
                ),
                ModelMessage(ModelRole.TOOL, listOf(ModelContentPart.Text("found")), toolCallId = "call-1"),
            ),
            tools = listOf(ModelToolDefinition("lookup", "Search", """{"type":"object","properties":{"q":{"type":"string"}}}""")),
            maxOutputTokens = 321,
        )

        val response = gateway().complete(request)

        assertEquals("  done\n ", response.text)
        assertEquals(ModelFinishReason.STOP, response.finishReason)
        assertTrue(response.toolCalls.isEmpty())
        val recorded = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", recorded.method)
        assertEquals("/v1/chat/completions", recorded.url.encodedPath)
        assertEquals("Bearer $API_KEY", recorded.headers["Authorization"])
        assertEquals("application/json", recorded.headers["Accept"])
        val body = Json.parseToJsonElement(recorded.body?.utf8().orEmpty()).jsonObject
        assertEquals("model-a", body.getValue("model").jsonPrimitive.content)
        assertEquals(false, body.getValue("stream").jsonPrimitive.content.toBoolean())
        assertEquals(321, body.getValue("max_completion_tokens").jsonPrimitive.content.toInt())
        val messages = body.getValue("messages").jsonArray
        val imageParts = messages[1].jsonObject.getValue("content").jsonArray
        val imageUrl = imageParts[1].jsonObject.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content
        assertTrue(imageUrl.startsWith("data:image/png;base64,"))
        assertTrue(imageUrl.endsWith("AQID"))
        val assistantCall = messages[2].jsonObject.getValue("tool_calls").jsonArray.single().jsonObject
        assertEquals("call-1", assistantCall.getValue("id").jsonPrimitive.content)
        assertEquals("{\"q\":\"x\"}", assistantCall.getValue("function").jsonObject.getValue("arguments").jsonPrimitive.content)
        assertEquals(
            "private same-turn reasoning",
            messages[2].jsonObject.getValue("reasoning_content").jsonPrimitive.content,
        )
        assertEquals("call-1", messages[3].jsonObject.getValue("tool_call_id").jsonPrimitive.content)
        assertFalse(recorded.body?.utf8().orEmpty().contains(API_KEY))
    }

    @Test
    fun completeReturnsOneValidatedToolBatchAndPreservesArgumentsForRegistryValidation() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"choices":[{"index":0,"message":{"role":"assistant","content":null,"tool_calls":[{"id":"call-a","type":"function","function":{"name":"lookup","arguments":"{broken"}},{"id":"call-b","type":"function","function":{"name":"other","arguments":[]}}]},"finish_reason":"tool_calls"}]}""",
            ),
        )

        val response = gateway().complete(request())

        assertEquals(ModelFinishReason.TOOL_CALLS, response.finishReason)
        assertEquals(
            listOf(ModelToolCall("call-a", "lookup", "{broken"), ModelToolCall("call-b", "other", "[]")),
            response.toolCalls,
        )
    }

    @Test
    fun stopWithValidToolCallsPreservesSameTurnReasoningAsToolCalls() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"choices":[{"index":0,"message":{"role":"assistant","content":null,"reasoning_content":"check the result before replying","tool_calls":[{"id":"call-a","type":"function","function":{"name":"lookup","arguments":"{}"}}]},"finish_reason":"stop"}]}""",
            ),
        )

        val response = gateway().complete(request())

        assertEquals(ModelFinishReason.TOOL_CALLS, response.finishReason)
        assertEquals(listOf(ModelToolCall("call-a", "lookup", "{}")), response.toolCalls)
        assertEquals("check the result before replying", response.reasoningContent)
    }

    @Test
    fun stopWithExplicitNullToolCallsRemainsNormalStop() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"choices":[{"index":0,"message":{"role":"assistant","content":"done","tool_calls":null},"finish_reason":"stop"}]}""",
            ),
        )

        val response = gateway().complete(request())

        assertEquals("done", response.text)
        assertEquals(ModelFinishReason.STOP, response.finishReason)
        assertTrue(response.toolCalls.isEmpty())
        assertNull(response.reasoningContent)
    }

    @Test
    fun outputLimitDropsIncompleteToolCallsAndKeepsPartialText() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"choices":[{"index":0,"message":{"role":"assistant","content":"partial","tool_calls":[{"id":"call-1","type":"function","function":{"name":"lookup"}}]},"finish_reason":"length"}]}""",
            ),
        )

        val response = gateway().complete(request())

        assertEquals("partial", response.text)
        assertEquals(ModelFinishReason.OUTPUT_LIMIT, response.finishReason)
        assertTrue(response.toolCalls.isEmpty())
    }

    @Test
    fun malformedCompletionIsRejectedBeforeAnyPartialResponseCanEscape() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"choices":[{"index":0,"message":{"role":"assistant","content":null,"tool_calls":[{"type":"function","function":{"name":"lookup","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""",
            ),
        )

        val failure = runCatching { gateway().complete(request()) }.exceptionOrNull()

        assertTrue(failure is ModelRequestException.Protocol)
        assertTrue(failure?.message.orEmpty().contains("missing its ID"))
    }

    @Test
    fun probesOnlyAvailabilityVisionAndStructuredCalls() = runBlocking {
        server.enqueue(jsonResponse(completionJson("OK", "stop")))
        server.enqueue(jsonResponse(completionJson("red blue green yellow", "stop")))
        server.enqueue(
            jsonResponse(
                """{"choices":[{"index":0,"message":{"role":"assistant","content":null,"tool_calls":[{"id":"probe-call","type":"function","function":{"name":"capability_probe","arguments":"{\"probe\":\"elymbot\"}"}}]},"finish_reason":"tool_calls"}]}""",
            ),
        )

        val report = gateway().probe(MODEL)

        assertEquals(CapabilityStatus.SUPPORTED, report.availability)
        assertEquals(CapabilityStatus.SUPPORTED, report.vision)
        assertEquals(CapabilityStatus.SUPPORTED, report.structuredToolCalls)
        assertTrue(report.failuresByTarget.isEmpty())
        val availability = server.takeRequest(1, TimeUnit.SECONDS)!!
        val vision = server.takeRequest(1, TimeUnit.SECONDS)!!
        val tools = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("false", body(availability).getValue("stream").jsonPrimitive.content)
        val visionBody = body(vision)
        val imagePart = visionBody.getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonArray[1].jsonObject
        assertTrue(imagePart.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content.startsWith("data:image/png;base64,"))
        assertEquals("application/json", vision.headers["Accept"])
        val toolBody = body(tools)
        assertFalse(toolBody.containsKey("tool_choice"))
        assertEquals("capability_probe", toolBody.getValue("tools").jsonArray.single()
            .jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content)
        assertEquals("Bearer $API_KEY", tools.headers["Authorization"])
        assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
    }

    @Test
    fun quotaProbeReturnsItsFailureWithoutRunningFollowupProbes() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"error":{"code":"insufficient_quota","type":"invalid_request_error","message":"Quota is unavailable."}}""",
                402,
            ),
        )

        val report = gateway().probe(MODEL)

        val failure = report.failuresByTarget.getValue(ModelProbeTarget.AVAILABILITY)
        assertEquals(CapabilityStatus.UNKNOWN, report.availability)
        assertEquals(ModelProbeFailureKind.HTTP, failure.kind)
        assertEquals(402, failure.httpStatusCode)
        assertFalse(failure.retryable)
        assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
    }

    @Test
    fun targetedVisionProbeSendsOnlyItsSyntheticImageRequest() = runBlocking {
        server.enqueue(jsonResponse(completionJson("red blue green yellow", "stop")))

        val report = gateway().probeVision(MODEL)

        assertEquals(CapabilityStatus.UNKNOWN, report.availability)
        assertEquals(CapabilityStatus.SUPPORTED, report.vision)
        assertEquals(CapabilityStatus.UNKNOWN, report.structuredToolCalls)
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        val body = body(request)
        assertEquals(MODEL.modelId, body.getValue("model").jsonPrimitive.content)
        assertEquals("false", body.getValue("stream").jsonPrimitive.content)
        val content = body.getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonArray
        assertTrue(content[0].jsonObject.getValue("text").jsonPrimitive.content.contains("four block colors"))
        assertTrue(content[1].jsonObject.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content.startsWith("data:image/png;base64,"))
        assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
    }

    @Test
    fun capabilityProbeClassifiesUnsupportedVisionAndTransientQuotaSeparately() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"error":{"code":"image_not_supported","type":"invalid_request_error","message":"Images are not supported by this model."}}""",
                400,
            ),
        )
        val unsupported = gateway().probeVision(MODEL)
        assertEquals(CapabilityStatus.UNSUPPORTED, unsupported.vision)
        assertEquals(ModelProbeFailureKind.HTTP, unsupported.failuresByTarget.getValue(ModelProbeTarget.VISION).kind)
        assertEquals(400, unsupported.failuresByTarget.getValue(ModelProbeTarget.VISION).httpStatusCode)
        assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))

        server.enqueue(
            jsonResponse(
                """{"error":{"code":"rate_limit_exceeded","type":"rate_limit_error","message":"Vision input is not supported. Try again later."}}""",
                429,
            ),
        )
        val rateLimited = gateway().probeVision(MODEL)
        val failure = rateLimited.failuresByTarget.getValue(ModelProbeTarget.VISION)
        assertEquals(CapabilityStatus.UNKNOWN, rateLimited.vision)
        assertEquals(ModelProbeFailureKind.HTTP, failure.kind)
        assertTrue(failure.retryable)
        assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
    }

    @Test
    fun targetedVisionProbePropagatesCancellationAndReportsTimeout() = runBlocking {
        val cancelledGateway = OpenAiCompatibleModelGateway(
            connectionProvider = ModelServiceConnectionProvider { throw CancellationException("synthetic cancellation") },
        )
        assertTrue(runCatching { cancelledGateway.probeVision(MODEL) }.exceptionOrNull() is CancellationException)

        val timeoutGateway = OpenAiCompatibleModelGateway(
            connectionProvider = ModelServiceConnectionProvider { ModelServiceConnection("http://model.invalid/v1", API_KEY) },
            client = OkHttpClient.Builder().addInterceptor { throw InterruptedIOException("timeout") }.build(),
        )
        val report = timeoutGateway.probeVision(MODEL)
        assertEquals(CapabilityStatus.UNKNOWN, report.vision)
        assertEquals(ModelProbeFailureKind.TIMED_OUT, report.failuresByTarget.getValue(ModelProbeTarget.VISION).kind)
    }

    @Test
    fun callerTimeoutCancelsTheCompleteResponseRead() = runBlocking {
        server.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "application/json")
                .body(completionJson("x".repeat(2_000), "stop"))
                .throttleBody(1, 50, TimeUnit.MILLISECONDS)
                .build(),
        )

        val failure = runCatching { withTimeout(150) { gateway().complete(request()) } }.exceptionOrNull()

        assertTrue(failure is kotlinx.coroutines.TimeoutCancellationException)
    }

    @Test
    fun apiErrorsAreTypedSanitizedAndContextLimitRemainsDistinct() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"error":{"code":"$API_KEY/provider-private-code","type":"permission_error","message":"Rejected credential $API_KEY."}}""",
                403,
            ),
        )
        val apiFailure = runCatching { gateway().complete(request()) }.exceptionOrNull() as ModelRequestException.ApiRejected
        assertEquals("permission_denied", apiFailure.code)
        assertEquals(403, apiFailure.httpStatusCode)
        assertFalse(apiFailure.message.orEmpty().contains(API_KEY))

        server.enqueue(
            jsonResponse(
                """{"error":{"type":"invalid_request_error","code":"context_length_exceeded","message":"Maximum context length exceeded."}}""",
                400,
            ),
        )
        val contextLimit = runCatching { gateway().complete(request()) }.exceptionOrNull() as ModelRequestException.ContextLimit
        assertTrue(contextLimit.message.orEmpty().contains("Maximum context length"))
        assertEquals(400, contextLimit.httpStatusCode)

        server.enqueue(jsonResponse(completionJson("filtered", "content_filter")))
        val filtered = runCatching { gateway().complete(request()) }.exceptionOrNull() as ModelRequestException.ApiRejected
        assertEquals("content_filter", filtered.code)
    }

    @Test
    fun connectionFailureLeavesAvailabilityUnknown() = runBlocking {
        val unavailablePort = java.net.ServerSocket(0).use { it.localPort }
        val unavailableGateway = OpenAiCompatibleModelGateway(
            connectionProvider = ModelServiceConnectionProvider { ModelServiceConnection("http://127.0.0.1:$unavailablePort/v1", null) },
            probeTimeoutMillis = 2_000,
        )

        val report = unavailableGateway.probe(MODEL)

        assertEquals(CapabilityStatus.UNKNOWN, report.availability)
        assertEquals(CapabilityStatus.UNKNOWN, report.vision)
        assertEquals(ModelProbeFailureKind.NETWORK, report.failuresByTarget.getValue(ModelProbeTarget.AVAILABILITY).kind)
    }

    private fun gateway(): OpenAiCompatibleModelGateway = OpenAiCompatibleModelGateway(
        connectionProvider = ModelServiceConnectionProvider { serviceId ->
            if (serviceId == SERVICE_ID) ModelServiceConnection(server.url("/v1").toString().trimEnd('/'), API_KEY) else null
        },
        probeTimeoutMillis = 2_000,
    )

    private fun request() = ModelRequest(
        model = MODEL,
        messages = listOf(ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("hello")))),
    )

    private fun jsonResponse(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun body(request: mockwebserver3.RecordedRequest) = Json.parseToJsonElement(request.body?.utf8().orEmpty()).jsonObject

    private fun completionJson(text: String, finishReason: String): String =
        """{"choices":[{"index":0,"message":{"role":"assistant","content":"${text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")}"},"finish_reason":"$finishReason"}]}"""

    private companion object {
        const val SERVICE_ID = "service-a"
        const val API_KEY = "private-token"
        val MODEL = ModelReference(SERVICE_ID, "model-a")
    }
}
