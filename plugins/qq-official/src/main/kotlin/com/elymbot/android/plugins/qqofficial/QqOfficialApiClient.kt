package com.elymbot.android.plugins.qqofficial

import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal enum class QqOfficialApiFailureKind {
    NETWORK,
    TIMEOUT,
    HTTP,
    BUSINESS,
    INVALID_RESPONSE,
    AUTHENTICATION,
    ACCESS_DENIED,
    RATE_LIMITED,
    INVALID_TARGET,
    UNSUPPORTED,
}

internal class QqOfficialApiFailure(
    val kind: QqOfficialApiFailureKind,
    val httpStatus: Int? = null,
    val businessCode: Long? = null,
    val retryAfterMillis: Long? = null,
) : IOException()

internal data class QqOfficialBotIdentity(
    val appId: String,
    val userId: String,
    val displayName: String,
    val botFlag: Boolean?,
)

internal data class QqOfficialGateway(
    val url: HttpUrl,
    val shards: Int,
    val remainingSessions: Int,
)

internal data class QqOfficialAccessToken(
    val value: String,
    val expiresAtNanos: Long,
)

internal class QqOfficialApiClient(
    private val appId: String,
    private val clientSecret: String,
    private val http: QqOfficialHttp = QqOfficialHttp(),
    private val apiOrigin: HttpUrl = API_ORIGIN,
    private val nowNanos: () -> Long = System::nanoTime,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = false },
) {
    private val tokenMutex = Mutex()
    @Volatile private var cachedToken: QqOfficialAccessToken? = null

    init {
        require(validOpaqueId(appId))
        require(clientSecret.isNotBlank() && clientSecret.length <= MAX_SECRET_CHARS)
    }

    suspend fun accessToken(forceRefresh: Boolean = false): QqOfficialAccessToken {
        cachedToken?.takeIf { !forceRefresh && it.expiresAtNanos - nowNanos() > TOKEN_REFRESH_MARGIN_NANOS }
            ?.let { return it }
        return tokenMutex.withLock {
            cachedToken?.takeIf { !forceRefresh && it.expiresAtNanos - nowNanos() > TOKEN_REFRESH_MARGIN_NANOS }
                ?.let { return@withLock it }
            val body = buildJsonObject {
                put("appId", appId)
                put("clientSecret", clientSecret)
            }
            val requestStartedNanos = nowNanos()
            val data = requestJson("POST", listOf("app", "getAppAccessToken"), body, token = null)
            val value = data.string("access_token")?.takeIf { it.isNotBlank() && it.length <= MAX_TOKEN_CHARS }
                ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
            val expiresIn = data.longOrString("expires_in")
                ?.takeIf { it in MIN_TOKEN_LIFETIME_SECONDS..MAX_TOKEN_LIFETIME_SECONDS }
                ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
            val candidate = QqOfficialAccessToken(
                value = value,
                expiresAtNanos = requestStartedNanos + TimeUnit.SECONDS.toNanos(expiresIn),
            )
            cachedToken = candidate
            candidate
        }
    }

    fun invalidateToken() {
        cachedToken = null
    }

    suspend fun currentBot(): QqOfficialBotIdentity = currentBot(accessToken().value)

    suspend fun currentBot(token: String): QqOfficialBotIdentity {
        val data = requestJson("GET", listOf("users", "@me"), token = token)
        val id = data.string("id")?.takeIf(::validOpaqueId)
            ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
        val botElement = data["bot"]
        val bot = data.boolean("bot")
        if (botElement != null && bot == null) throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
        if (bot == false) throw QqOfficialApiFailure(QqOfficialApiFailureKind.AUTHENTICATION)
        val name = data.string("username")?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_DISPLAY_NAME_CHARS }
            ?: appId
        return QqOfficialBotIdentity(appId, id, name, bot)
    }

    suspend fun gateway(): QqOfficialGateway = gateway(accessToken().value)

    suspend fun gateway(token: String): QqOfficialGateway {
        val data = requestJson("GET", listOf("gateway", "bot"), token = token)
        val rawUrl = data.string("url") ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
        val url = trustedGatewayUrl(rawUrl)
            ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
        val shards = data.longOrString("shards")?.takeIf { it in 1..MAX_SHARDS.toLong() }?.toInt()
            ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
        val remaining = data.obj("session_start_limit")?.longOrString("remaining")
            ?.takeIf { it in 1..MAX_GATEWAY_SESSIONS.toLong() }?.toInt()
            ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.RATE_LIMITED)
        return QqOfficialGateway(url, shards, remaining)
    }

    suspend fun userInfo(userOpenId: String): JsonObject {
        requireValidId(userOpenId)
        return requestJson("GET", listOf("v2", "users", userOpenId, "info"), token = accessToken().value)
    }

    suspend fun groupBotState(groupOpenId: String): JsonObject {
        requireValidId(groupOpenId)
        return requestJson("GET", listOf("v2", "groups", groupOpenId, "bot_state"), token = accessToken().value)
    }

    suspend fun sendC2C(userOpenId: String, payload: JsonObject): JsonObject {
        requireValidId(userOpenId)
        return requestJson("POST", listOf("v2", "users", userOpenId, "messages"), payload, accessToken().value)
    }

    suspend fun sendGroup(groupOpenId: String, payload: JsonObject): JsonObject {
        requireValidId(groupOpenId)
        return requestJson("POST", listOf("v2", "groups", groupOpenId, "messages"), payload, accessToken().value)
    }

    suspend fun uploadC2C(userOpenId: String, payload: JsonObject): JsonObject {
        requireValidId(userOpenId)
        return requestJson("POST", listOf("v2", "users", userOpenId, "files"), payload, accessToken().value,
            timeoutSeconds = FILE_UPLOAD_TIMEOUT_SECONDS)
    }

    suspend fun uploadGroup(groupOpenId: String, payload: JsonObject): JsonObject {
        requireValidId(groupOpenId)
        return requestJson("POST", listOf("v2", "groups", groupOpenId, "files"), payload, accessToken().value,
            timeoutSeconds = FILE_UPLOAD_TIMEOUT_SECONDS)
    }

    suspend fun uploadPrepareC2C(userOpenId: String, payload: JsonObject): JsonObject {
        requireValidId(userOpenId)
        return requestJson("POST", listOf("v2", "users", userOpenId, "upload_prepare"), payload, accessToken().value,
            timeoutSeconds = FILE_UPLOAD_TIMEOUT_SECONDS)
    }

    suspend fun uploadPrepareGroup(groupOpenId: String, payload: JsonObject): JsonObject {
        requireValidId(groupOpenId)
        return requestJson("POST", listOf("v2", "groups", groupOpenId, "upload_prepare"), payload, accessToken().value,
            timeoutSeconds = FILE_UPLOAD_TIMEOUT_SECONDS)
    }

    suspend fun uploadPartFinishC2C(userOpenId: String, payload: JsonObject): JsonObject {
        requireValidId(userOpenId)
        return requestJson("POST", listOf("v2", "users", userOpenId, "upload_part_finish"), payload, accessToken().value,
            timeoutSeconds = FILE_UPLOAD_TIMEOUT_SECONDS)
    }

    suspend fun uploadPartFinishGroup(groupOpenId: String, payload: JsonObject): JsonObject {
        requireValidId(groupOpenId)
        return requestJson("POST", listOf("v2", "groups", groupOpenId, "upload_part_finish"), payload, accessToken().value,
            timeoutSeconds = FILE_UPLOAD_TIMEOUT_SECONDS)
    }

    suspend fun uploadCompleteC2C(userOpenId: String, payload: JsonObject): JsonObject {
        requireValidId(userOpenId)
        return requestJson("POST", listOf("v2", "users", userOpenId, "files"), payload, accessToken().value,
            timeoutSeconds = FILE_UPLOAD_TIMEOUT_SECONDS)
    }

    suspend fun uploadCompleteGroup(groupOpenId: String, payload: JsonObject): JsonObject {
        requireValidId(groupOpenId)
        return requestJson("POST", listOf("v2", "groups", groupOpenId, "files"), payload, accessToken().value,
            timeoutSeconds = FILE_UPLOAD_TIMEOUT_SECONDS)
    }

    private suspend fun requestJson(
        method: String,
        pathSegments: List<String>,
        body: JsonObject? = null,
        token: String?,
        timeoutSeconds: Long = DEFAULT_API_TIMEOUT_SECONDS,
    ): JsonObject {
        val url = apiOrigin.newBuilder().apply { pathSegments.forEach { addPathSegment(it) } }.build()
        val requestBody = body?.toString()?.toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url(url)
            .method(method, if (method == "GET") null else requestBody ?: EMPTY_BODY)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("User-Agent", USER_AGENT)
            .apply { token?.let { header("Authorization", "QQBot $it") } }
            .build()
        val response = try {
            http.execute(request, JSON_RESPONSE_LIMIT_BYTES, timeoutSeconds)
        } catch (e: QqOfficialHttpFailure) {
            throw when (e) {
                QqOfficialHttpFailure.Timeout -> QqOfficialApiFailure(QqOfficialApiFailureKind.TIMEOUT)
                QqOfficialHttpFailure.Network -> QqOfficialApiFailure(QqOfficialApiFailureKind.NETWORK)
                QqOfficialHttpFailure.ResponseTooLarge,
                QqOfficialHttpFailure.InvalidResponse -> QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
            }
        }
        val data = if (response.body.isEmpty()) JsonObject(emptyMap()) else try {
            json.parseToJsonElement(response.body.toString(Charsets.UTF_8)) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE, response.statusCode)
        if (response.statusCode !in 200..299) {
            if (response.statusCode == 401) invalidateToken()
            val code = data.longOrString("code") ?: data.longOrString("err_code")
            val kind = when (response.statusCode) {
                401 -> QqOfficialApiFailureKind.AUTHENTICATION
                403 -> QqOfficialApiFailureKind.ACCESS_DENIED
                429 -> QqOfficialApiFailureKind.RATE_LIMITED
                else -> QqOfficialApiFailureKind.HTTP
            }
            throw QqOfficialApiFailure(kind, response.statusCode, code, response.headers["Retry-After"]?.toLongOrNull()?.coerceIn(1, 3600)?.times(1000))
        }
        val code = data.longOrString("code")
        val errCode = data.longOrString("err_code")
        if ((code != null && code != 0L) || (errCode != null && errCode != 0L)) {
            val businessCode = code?.takeIf { it != 0L } ?: errCode
            throw QqOfficialApiFailure(QqOfficialApiFailureKind.BUSINESS, response.statusCode, businessCode)
        }
        return data
    }

    private fun requireValidId(id: String) {
        if (!validOpaqueId(id)) throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_TARGET)
    }

    private fun trustedGatewayUrl(raw: String): HttpUrl? = try {
        val uri = URI(raw)
        val host = uri.host?.lowercase() ?: return null
        if (!uri.scheme.equals("wss", ignoreCase = true) || host !in GATEWAY_HOSTS ||
            uri.port !in setOf(-1, 443) || uri.rawPath !in GATEWAY_PATHS ||
            uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null
        ) return null
        "https://${uri.rawAuthority}${uri.rawPath}".toHttpUrl()
    } catch (_: Exception) {
        null
    }

    private companion object {
        val API_ORIGIN = "https://api.bot.qq.com".toHttpUrl()
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val EMPTY_BODY = ByteArray(0).toRequestBody(JSON_MEDIA_TYPE)
        val GATEWAY_HOSTS = setOf("api.bot.qq.com", "api.sgroup.qq.com")
        val GATEWAY_PATHS = setOf("/websocket", "/websocket/")
        const val USER_AGENT = "ElymBot-QQOfficial"
        const val MAX_SECRET_CHARS = 8192
        const val MAX_TOKEN_CHARS = 16384
        const val MAX_DISPLAY_NAME_CHARS = 128
        const val MIN_TOKEN_LIFETIME_SECONDS = 61L
        const val MAX_TOKEN_LIFETIME_SECONDS = 7_200L
        const val TOKEN_REFRESH_MARGIN_SECONDS = 60L
        const val FILE_UPLOAD_TIMEOUT_SECONDS = 120L
        const val DEFAULT_API_TIMEOUT_SECONDS = 15L
        const val MAX_SHARDS = 1_024
        const val MAX_GATEWAY_SESSIONS = 1_000_000
        const val JSON_RESPONSE_LIMIT_BYTES = 1024 * 1024
        val TOKEN_REFRESH_MARGIN_NANOS = TimeUnit.SECONDS.toNanos(TOKEN_REFRESH_MARGIN_SECONDS)
    }
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)
    ?.takeIf { it.isString }
    ?.contentOrNull

private fun JsonObject.boolean(key: String): Boolean? = (this[key] as? JsonPrimitive)
    ?.takeUnless { it.isString }
    ?.booleanOrNull

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

private fun JsonObject.longOrString(key: String): Long? {
    val value = this[key] as? JsonPrimitive ?: return null
    if (value.isString) return value.content.toLongOrNull()
    return value.longOrNull
}
