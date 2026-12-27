package com.elymbot.android.plugins.qqofficial

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

internal object QqOfficialJson {
    private val parser = Json { ignoreUnknownKeys = true; isLenient = false }

    fun parseObject(bytes: ByteArray): JsonObject? = try {
        parser.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
    } catch (_: Exception) {
        null
    }
}
