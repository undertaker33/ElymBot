package com.elymbot.android.plugins.wechat

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.obj(key: String): JsonObject? = get(key) as? JsonObject
internal fun validId(value: String?): Boolean =
    value != null && value.length in 1..256 && value.none { it.isISOControl() || it.isWhitespace() }

/** All credentials and context tokens stay in the host-provided plugin-private directory. */
internal class WechatAccount(
    val botId: String,
    val peerId: String,
    val token: String,
    val baseUrl: String,
    val cursor: String = "",
    val contexts: Map<String, String> = emptyMap(),
) {
    fun updated(cursor: String = this.cursor, contexts: Map<String, String> = this.contexts) =
        WechatAccount(botId, peerId, token, baseUrl, cursor, contexts)
}

internal class WechatAccountStore(
    private val directory: File,
    private val cipher: WechatSecretCipher = AndroidWechatSecretCipher(directory),
) {
    private val file = File(directory, "wechat-account.enc")

    fun read(): WechatAccount? = try {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) || file.length() > MAX_FILE_BYTES) {
            null
        } else {
            val plain = cipher.decrypt(file.readBytes())
            val data = try {
                Json.parseToJsonElement(plain.toString(Charsets.UTF_8)) as? JsonObject
            } finally {
                plain.fill(0)
            }
            val bot = data?.string("botId")
            val peer = data?.string("peerId")
            val token = data?.string("token")
            val base = data?.string("baseUrl")
            if (!validId(bot) || !validId(peer) || token.isNullOrBlank() || token.length > 8192 ||
                base == null || !trustedWechatUrl(base)
            ) null else {
                val contexts = data?.obj("contexts")?.entries?.toList()?.takeLast(MAX_CONTEXTS)?.mapNotNull { (id, value) ->
                    val text = (value as? JsonPrimitive)?.contentOrNull
                    if (validId(id) && !text.isNullOrBlank() && text.length <= 8192) id to text else null
                }?.toMap().orEmpty()
                WechatAccount(requireNotNull(bot), requireNotNull(peer), token, base,
                    data.string("cursor")?.takeIf { it.length <= 65536 }.orEmpty(), contexts)
            }
        }
    } catch (_: Exception) {
        null
    }

    fun write(account: WechatAccount) {
        require(validId(account.botId) && validId(account.peerId) && account.token.isNotBlank())
        require(trustedWechatUrl(account.baseUrl))
        check(directory.isDirectory || directory.mkdirs())
        val plain = buildJsonObject {
            put("botId", account.botId)
            put("peerId", account.peerId)
            put("token", account.token)
            put("baseUrl", account.baseUrl)
            put("cursor", account.cursor)
            put("contexts", buildJsonObject {
                account.contexts.entries.toList().takeLast(MAX_CONTEXTS).forEach { (id, value) -> put(id, value) }
            })
        }.toString().toByteArray(Charsets.UTF_8)
        require(plain.size <= MAX_FILE_BYTES - 28)
        val data = try { cipher.encrypt(plain) } finally { plain.fill(0) }
        val temporary = Files.createTempFile(directory.toPath(), ".wechat-", ".tmp")
        try {
            Files.write(temporary, data)
            try {
                Files.move(temporary, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    fun clear() {
        Files.deleteIfExists(file.toPath())
        cipher.deleteKey()
    }

    companion object {
        const val MAX_CONTEXTS = 256
        private const val MAX_FILE_BYTES = 4 * 1024 * 1024
    }
}
