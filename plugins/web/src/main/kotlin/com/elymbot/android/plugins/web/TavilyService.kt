package com.elymbot.android.plugins.web

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Provider authentication stays in this adapter. No provider error body is exposed. */
internal class TavilyService(private val transport: WebTransport) {
    suspend fun search(query: String, key: String): JsonObject {
        if (!SearchInputPolicy.allows(query, key)) throw WebFailure("restricted_input")
        return request(
        "search",
        buildJsonObject {
            put("query", query)
            put("search_depth", "basic")
            put("max_results", 5)
            put("include_answer", false)
            put("include_raw_content", false)
        },
        key,
        )
    }

    suspend fun extract(url: String, key: String): JsonObject = request(
        "extract",
        buildJsonObject {
            put("urls", buildJsonArray { add(JsonPrimitive(url)) })
            put("extract_depth", "basic")
            put("format", "markdown")
        },
        key,
    )

    private suspend fun request(endpoint: String, payload: JsonObject, key: String): JsonObject {
        val response = transport.request(
            Request.Builder().url("https://api.tavily.com/" + endpoint)
                .header("Authorization", "Bearer " + key)
                .post(payload.toString().toRequestBody("application/json".toMediaType())).build(),
            2 * 1024 * 1024,
        )
        when (response.status) {
            401, 403 -> throw WebFailure("invalid_key")
            402, 432, 433 -> throw WebFailure("quota_exhausted")
            429 -> throw WebFailure("rate_limited")
            434 -> throw WebFailure("service_unavailable")
        }
        if (response.status !in 200..299) throw WebFailure("service_error")
        val parsed = try { Json.parseToJsonElement(response.body.toString(Charsets.UTF_8)) as? JsonObject }
            catch (_: Exception) { null } ?: throw WebFailure("invalid_service_response")
        // Copy only expected fields and strip the credential even if an upstream response echoes it.
        fun safe(value: String?): String = value.orEmpty().replace(key, "[redacted]").take(100000)
        val results = parsed["results"] as? JsonArray ?: throw WebFailure("invalid_service_response")
        val failed = parsed["failed_results"] as? JsonArray ?: JsonArray(emptyList())
        return buildJsonObject {
            put("status", if (results.isEmpty()) {
                if (failed.isEmpty()) "empty_results" else "partial_failure"
            } else if (failed.isNotEmpty()) "partial_success" else "success")
            put("content_type", if (endpoint == "search") "search_summary" else "full_text")
            put("results", buildJsonArray {
                results.take(if (endpoint == "search") 5 else 1).forEach { item ->
                    val obj = item as? JsonObject ?: return@forEach
                    fun field(name: String, limit: Int) = safe((obj[name] as? JsonPrimitive)?.contentOrNull).take(limit)
                    add(buildJsonObject {
                        put("url", field("url", 2048))
                        if (endpoint == "search") {
                            put("title", field("title", 300))
                            put("summary", field("content", 4000))
                        } else {
                            put("text", field("raw_content", 100000))
                            put("locator", "text lines starting at 1")
                            put("truncated", ((obj["raw_content"] as? JsonPrimitive)?.contentOrNull?.length ?: 0) > 100000)
                        }
                    })
                }
            })
            if (failed.isNotEmpty()) {
                put("failed_urls", buildJsonArray {
                    failed.take(10).forEach { item ->
                        val url = ((item as? JsonObject)?.get("url") as? JsonPrimitive)?.contentOrNull
                        add(JsonPrimitive(safe(url)))
                    }
                })
            }
        }
    }
}
