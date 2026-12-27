package com.elymbot.android.plugins.qqofficial

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal interface QqOfficialSecretCipher {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(encrypted: ByteArray): ByteArray
    fun deleteKey()
}

internal class AndroidQqOfficialSecretCipher(directory: File) : QqOfficialSecretCipher {
    private val alias = "elymbot.qqofficial." + MessageDigest.getInstance("SHA-256")
        .digest(directory.absolutePath.toByteArray(Charsets.UTF_8)).toHex()

    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, requireNotNull(key(create = true)))
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun decrypt(encrypted: ByteArray): ByteArray {
        require(encrypted.size >= IV_BYTES + TAG_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            requireNotNull(key(create = false)),
            GCMParameterSpec(TAG_BITS, encrypted.copyOfRange(0, IV_BYTES)),
        )
        return cipher.doFinal(encrypted, IV_BYTES, encrypted.size - IV_BYTES)
    }

    override fun deleteKey() = synchronized(lock) {
        KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(alias)
    }

    private fun key(create: Boolean): SecretKey? = synchronized(lock) {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return@synchronized it }
        if (!create) return@synchronized null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        generator.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val TAG_BYTES = TAG_BITS / 8
        val lock = Any()
    }
}

internal data class QqOfficialAccount(
    val appId: String,
    val clientSecret: String,
    val botName: String,
    val sessionId: String? = null,
    val lastSequence: Long? = null,
)

internal class QqOfficialAccountStore(
    private val directory: File,
    private val cipher: QqOfficialSecretCipher = AndroidQqOfficialSecretCipher(directory),
) {
    private val file = File(directory, "qq-official-account.enc")

    @Synchronized
    fun read(): QqOfficialAccount? = try {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) || file.length() > MAX_FILE_BYTES) {
            null
        } else {
            val plain = cipher.decrypt(file.readBytes())
            val data = try {
                Json.parseToJsonElement(plain.toString(Charsets.UTF_8)) as? JsonObject
            } finally {
                plain.fill(0)
            } ?: return null
            val appId = data.string("appId") ?: return null
            val secret = data.string("clientSecret") ?: return null
            val name = data.string("botName") ?: return null
            val session = data.string("sessionId")?.takeIf(::validOpaqueId)
            val sequence = data.long("lastSequence")?.takeIf { it >= 0 }
            QqOfficialAccount(appId, secret, name, session, sequence)
                .takeIf(::validAccount)
        }
    } catch (_: Exception) {
        null
    }

    @Synchronized
    fun write(account: QqOfficialAccount) {
        require(validAccount(account))
        check(directory.isDirectory || directory.mkdirs())
        val plain = buildJsonObject {
            put("appId", account.appId)
            put("clientSecret", account.clientSecret)
            put("botName", account.botName)
            account.sessionId?.let { put("sessionId", it) }
            account.lastSequence?.let { put("lastSequence", it) }
        }.toString().toByteArray(Charsets.UTF_8)
        require(plain.size <= MAX_FILE_BYTES - MIN_ENVELOPE_BYTES)
        val encrypted = try {
            cipher.encrypt(plain)
        } finally {
            plain.fill(0)
        }
        val temporary = Files.createTempFile(directory.toPath(), ".qq-official-", ".tmp")
        try {
            Files.write(temporary, encrypted)
            try {
                Files.move(
                    temporary,
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temporary, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
            encrypted.fill(0)
        }
    }

    @Synchronized
    fun clear() {
        Files.deleteIfExists(file.toPath())
        cipher.deleteKey()
    }

    companion object {
        private const val MAX_FILE_BYTES = 64 * 1024
        private const val MIN_ENVELOPE_BYTES = 28
    }
}

internal fun validOpaqueId(value: String): Boolean =
    value.length in 1..512 && value.none { it.isISOControl() || it.isWhitespace() }

private fun validAccount(account: QqOfficialAccount): Boolean =
    validOpaqueId(account.appId) && account.clientSecret.isNotBlank() &&
        account.clientSecret.length <= 8192 && account.clientSecret.none { it.isISOControl() } &&
        account.botName.length <= 128 && account.botName.none { it.isISOControl() } &&
        (account.sessionId == null || validOpaqueId(account.sessionId)) &&
        (account.lastSequence == null || account.lastSequence >= 0)

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
