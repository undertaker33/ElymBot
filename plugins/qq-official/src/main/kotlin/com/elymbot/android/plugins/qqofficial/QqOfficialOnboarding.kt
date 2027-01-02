package com.elymbot.android.plugins.qqofficial

import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.elymbot.core.contract.PlatformLoginChallenge
import com.elymbot.core.contract.PlatformQrMatrix
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal data class QqOfficialOnboardCredentials(
    val appId: String,
    val clientSecret: String,
)

internal class QqOfficialOnboarding(
    private val http: QqOfficialHttp = QqOfficialHttp(),
    private val secureRandom: SecureRandom = SecureRandom(),
    private val pollIntervalMillis: Long = DEFAULT_POLL_INTERVAL_MILLIS,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
) {
    suspend fun run(
        onChallenge: suspend (PlatformLoginChallenge) -> Unit,
        onStage: (QqOfficialLoginFailureStage) -> Unit = {},
    ): QqOfficialOnboardCredentials {
        require(pollIntervalMillis in 500..10_000)
        require(timeoutMillis in 60_000..MAX_TIMEOUT_MILLIS)
        val bindKey = ByteArray(BIND_KEY_BYTES).also(secureRandom::nextBytes)
        try {
            onStage(QqOfficialLoginFailureStage.QR_TASK)
            val taskId = createBindTask(bindKey) { onStage(QqOfficialLoginFailureStage.QR_PAYLOAD) }
            val expiresAt = System.currentTimeMillis() + timeoutMillis
            onChallenge(PlatformLoginChallenge(qrMatrix(connectUrl(taskId)), expiresAt))
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            while (System.nanoTime() < deadline) {
                delay(pollIntervalMillis)
                onStage(QqOfficialLoginFailureStage.QR_RESULT)
                val result = pollBindTask(taskId) { onStage(QqOfficialLoginFailureStage.QR_PAYLOAD) }
                when (result.status) {
                    STATUS_NONE, STATUS_PENDING -> Unit
                    STATUS_COMPLETED -> {
                        onStage(QqOfficialLoginFailureStage.QR_PAYLOAD)
                        val appId = result.appId?.takeIf(::validOpaqueId)
                            ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
                        onStage(QqOfficialLoginFailureStage.SECRET_DECRYPTION)
                        val secretBytes = decryptSecret(result.encryptedSecret, bindKey)
                        val clientSecret = try {
                            secretBytes.toString(Charsets.UTF_8)
                        } finally {
                            secretBytes.fill(0)
                        }
                        if (clientSecret.isBlank() || clientSecret.length > MAX_SECRET_CHARS ||
                            clientSecret.any { it.isISOControl() }
                        ) throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
                        return QqOfficialOnboardCredentials(appId, clientSecret)
                    }
                    STATUS_EXPIRED -> throw QqOfficialApiFailure(QqOfficialApiFailureKind.AUTHENTICATION)
                    else -> throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
                }
            }
            throw QqOfficialApiFailure(QqOfficialApiFailureKind.TIMEOUT)
        } finally {
            bindKey.fill(0)
        }
    }

    private suspend fun createBindTask(bindKey: ByteArray, onPayloadReceived: () -> Unit): String {
        val payload = buildJsonObject { put("key", Base64.encodeToString(bindKey, Base64.NO_WRAP)) }
        val response = postPortal(
            listOf("lite", "create_bind_task"),
            payload,
            onResponseReceived = onPayloadReceived,
        )
        ensurePortalSuccess(response)
        return response.obj("data")?.string("task_id")?.takeIf(::validOpaqueId)
            ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
    }

    private suspend fun pollBindTask(
        taskId: String,
        onPayloadReceived: () -> Unit,
    ): QqOfficialPollResult {
        val payload = buildJsonObject { put("task_id", taskId) }
        val response = postPortal(listOf("lite", "poll_bind_result"), payload, onResponseReceived = onPayloadReceived)
        ensurePortalSuccess(response)
        val data = response.obj("data")
            ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
        val status = data.longOrString("status")?.takeIf { it in STATUS_NONE.toLong()..STATUS_EXPIRED.toLong() }?.toInt()
            ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
        return QqOfficialPollResult(
            status = status,
            appId = data.string("bot_appid"),
            encryptedSecret = data.string("bot_encrypt_secret"),
        )
    }

    private suspend fun postPortal(
        pathSegments: List<String>,
        payload: JsonObject,
        onResponseReceived: () -> Unit = {},
    ): JsonObject {
        val url = PORTAL_ORIGIN.newBuilder().apply { pathSegments.forEach { addPathSegment(it) } }.build()
        val request = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("User-Agent", USER_AGENT)
            .build()
        val response = try {
            http.execute(request, JSON_RESPONSE_LIMIT_BYTES, timeoutSeconds = PORTAL_TIMEOUT_SECONDS)
        } catch (e: QqOfficialHttpFailure) {
            throw when (e) {
                QqOfficialHttpFailure.Timeout -> QqOfficialApiFailure(QqOfficialApiFailureKind.TIMEOUT)
                QqOfficialHttpFailure.Network -> QqOfficialApiFailure(QqOfficialApiFailureKind.NETWORK)
                QqOfficialHttpFailure.ResponseTooLarge,
                QqOfficialHttpFailure.InvalidResponse -> QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
            }
        }
        if (response.statusCode !in 200..299) {
            val parsed = try {
                QqOfficialJson.parseObject(response.body)
            } catch (_: Exception) {
                null
            } ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE, response.statusCode)
            val code = parsed.longOrString("retcode")
            val kind = when (response.statusCode) {
                401 -> QqOfficialApiFailureKind.AUTHENTICATION
                403 -> QqOfficialApiFailureKind.ACCESS_DENIED
                429 -> QqOfficialApiFailureKind.RATE_LIMITED
                else -> QqOfficialApiFailureKind.HTTP
            }
            throw QqOfficialApiFailure(kind, response.statusCode, code)
        }
        onResponseReceived()
        val parsed = try {
            QqOfficialJson.parseObject(response.body)
        } catch (_: Exception) {
            null
        } ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE, response.statusCode)
        return parsed
    }

    private fun ensurePortalSuccess(response: JsonObject) {
        val retcode = response.longOrString("retcode")
            ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
        if (retcode != 0L) throw QqOfficialApiFailure(QqOfficialApiFailureKind.BUSINESS, businessCode = retcode)
    }

    private fun connectUrl(taskId: String): HttpUrl = CONNECT_PAGE.newBuilder()
        .addQueryParameter("task_id", taskId)
        .addQueryParameter("_wv", "2")
        .build()

    private fun qrMatrix(url: HttpUrl): PlatformQrMatrix {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to QR_MARGIN,
        )
        val matrix = QRCodeWriter().encode(url.toString(), BarcodeFormat.QR_CODE, QR_SIZE, QR_SIZE, hints)
        val bits = ArrayList<Boolean>(matrix.width * matrix.height)
        for (row in 0 until matrix.height) for (column in 0 until matrix.width) {
            bits += matrix.get(column, row)
        }
        return PlatformQrMatrix.copyOf(matrix.width, bits)
    }

    private fun decryptSecret(encryptedBase64: String?, bindKey: ByteArray): ByteArray {
        val encoded = encryptedBase64?.takeIf { it.length in 1..MAX_ENCRYPTED_SECRET_CHARS }
            ?: throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
        val encrypted = try {
            Base64.decode(encoded, Base64.DEFAULT)
        } catch (_: IllegalArgumentException) {
            throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
        }
        if (encrypted.size < IV_BYTES + TAG_BYTES) throw QqOfficialApiFailure(QqOfficialApiFailureKind.INVALID_RESPONSE)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(bindKey, "AES"),
            GCMParameterSpec(TAG_BITS, encrypted.copyOfRange(0, IV_BYTES)),
        )
        return try {
            cipher.doFinal(encrypted, IV_BYTES, encrypted.size - IV_BYTES)
        } finally {
            encrypted.fill(0)
        }
    }

    private data class QqOfficialPollResult(
        val status: Int,
        val appId: String?,
        val encryptedSecret: String?,
    )

    private companion object {
        val PORTAL_ORIGIN = "https://q.qq.com".toHttpUrl()
        val CONNECT_PAGE = "https://q.qq.com/qqbot/openclaw/connect.html".toHttpUrl()
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val STATUS_NONE = 0
        const val STATUS_PENDING = 1
        const val STATUS_COMPLETED = 2
        const val STATUS_EXPIRED = 3
        const val BIND_KEY_BYTES = 32
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val TAG_BYTES = TAG_BITS / 8
        const val QR_SIZE = PlatformQrMatrix.MAX_DIMENSION
        const val QR_MARGIN = 2
        const val MAX_SECRET_CHARS = 8192
        const val MAX_ENCRYPTED_SECRET_CHARS = 16 * 1024
        const val JSON_RESPONSE_LIMIT_BYTES = 64 * 1024
        const val PORTAL_TIMEOUT_SECONDS = 15L
        const val DEFAULT_POLL_INTERVAL_MILLIS = 2_000L
        const val DEFAULT_TIMEOUT_MILLIS = 5 * 60 * 1_000L
        const val MAX_TIMEOUT_MILLIS = 10 * 60 * 1_000L
        const val USER_AGENT = "ElymBot-QQOfficial"
    }
}

private fun JsonObject.string(key: String): String? = (this[key] as? kotlinx.serialization.json.JsonPrimitive)
    ?.takeIf { it.isString }
    ?.contentOrNull

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

private fun JsonObject.longOrString(key: String): Long? {
    val value = this[key] as? kotlinx.serialization.json.JsonPrimitive ?: return null
    if (value.isString) return value.content.toLongOrNull()
    return value.longOrNull
}
