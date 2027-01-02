package com.elymbot.android.plugins.wechat

import com.elymbot.core.contract.PlatformLoginChallenge
import com.elymbot.core.contract.PlatformQrMatrix
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun wechatQr(content: String): PlatformLoginChallenge? {
    if (content.isBlank() || content.length > 4096) return null
    val matrix = try {
        QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 1, 1, mapOf(EncodeHintType.MARGIN to 0))
    } catch (_: Exception) {
        return null
    }
    val size = matrix.width
    if (size != matrix.height || size !in 1..PlatformQrMatrix.MAX_DIMENSION) return null
    val modules = ArrayList<Boolean>(size * size)
    for (y in 0 until size) for (x in 0 until size) modules.add(matrix[x, y])
    return PlatformLoginChallenge(PlatformQrMatrix.copyOf(size, modules))
}

internal class WechatLogin(
    private val transport: WechatTransport,
    private val challenge: (PlatformLoginChallenge?) -> Unit,
    private val verification: (Boolean) -> Unit,
    private val codes: Channel<String>,
) {
    suspend fun pair(): WechatAccount? {
        var refreshes = 0
        while (refreshes < 3) {
            val response = transport.api(
                ILINK_BASE, "ilink/bot/get_bot_qrcode", null,
                buildJsonObject {
                    // Previously paired tokens are never sent when requesting a new pairing.
                    put("local_token_list", kotlinx.serialization.json.JsonArray(emptyList()))
                },
                mapOf("bot_type" to "3"),
            )
            requireApiSuccess(response)
            val qr = response.string("qrcode")?.takeIf { it.isNotBlank() && it.length <= 4096 }
                ?: throw WechatHttpFailure()
            val content = response.string("qrcode_img_content") ?: throw WechatHttpFailure()
            challenge(wechatQr(content) ?: throw WechatHttpFailure())
            var base = ILINK_BASE
            var code: String? = null
            val deadline = System.currentTimeMillis() + 5 * 60_000
            while (System.currentTimeMillis() < deadline) {
                val query = mutableMapOf("qrcode" to qr)
                code?.let { query["verify_code"] = it }
                val status = try {
                    transport.api(base, "ilink/bot/get_qrcode_status", null, query = query, timeoutMs = 35_000)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: WechatHttpFailure) {
                    delay(1000)
                    continue
                }
                when (status.string("status")) {
                    "wait" -> Unit
                    "scaned" -> {
                        code = null
                        verification(false)
                        challenge(null)
                    }
                    "need_verifycode" -> {
                        challenge(null)
                        verification(true)
                        code = withTimeoutOrNull((deadline - System.currentTimeMillis()).coerceAtLeast(1)) {
                            codes.receive()
                        } ?: break
                        verification(false)
                    }
                    "scaned_but_redirect" -> {
                        val host = status.string("redirect_host")
                        if (host != null && host.matches(Regex("[A-Za-z0-9.-]{1,253}")) &&
                            trustedWechatUrl("https://$host")
                        ) base = "https://$host" else throw WechatHttpFailure()
                    }
                    "expired", "verify_code_blocked" -> break
                    // No account or peer identity is returned for this status. The caller
                    // may reconnect its saved account, but cannot claim this scan verified it.
                    "binded_redirect" -> return null
                    "confirmed" -> {
                        val bot = status.string("ilink_bot_id")
                        val peer = status.string("ilink_user_id")
                        val token = status.string("bot_token")
                        val endpoint = status.string("baseurl")?.takeIf { it.isNotBlank() } ?: base
                        if (!validId(bot) || !validId(peer) || token.isNullOrBlank() ||
                            token.length > 8192 || !trustedWechatUrl(endpoint)
                        ) throw WechatHttpFailure()
                        return WechatAccount(requireNotNull(bot), requireNotNull(peer), token, endpoint)
                    }
                    else -> throw WechatHttpFailure()
                }
                delay(1000)
            }
            verification(false)
            challenge(null)
            refreshes++
        }
        return null
    }
}
