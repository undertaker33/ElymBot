package com.elymbot.android.plugins.web

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.elymbot.core.contract.PluginConfigurationField
import com.elymbot.core.contract.PluginConfigurationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal const val TAVILY_KEY = "tavily_key"

/** No files or keystore entries are created until a configuration update is requested. */
internal class WebConfiguration(private val directory: File) {
    private val file get() = File(directory, "tavily-key.enc")
    private val alias by lazy {
        val hash = MessageDigest.getInstance("SHA-256").digest(directory.absolutePath.toByteArray(Charsets.UTF_8))
        "elymbot.web." + hash.joinToString("") { "%02x".format(it) }
    }

    suspend fun fields(): List<PluginConfigurationField> = withContext(Dispatchers.IO) {
        listOf(PluginConfigurationField(TAVILY_KEY, secret = true, configured = readKey() != null))
    }

    suspend fun update(key: String, value: String): PluginConfigurationResult = withContext(Dispatchers.IO) {
        if (key != TAVILY_KEY || value.length > 512 || value.any { it !in '!'..'~' }) {
            return@withContext PluginConfigurationResult.Rejected("invalid_configuration")
        }
        try {
            synchronized(lock) {
                if (value.isEmpty()) {
                    Files.deleteIfExists(file.toPath())
                } else {
                    val secret = encryptionKey(create = true) ?: error("Key unavailable")
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, secret)
                    val encrypted = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
                    if (!directory.isDirectory && !directory.mkdirs()) error("Storage unavailable")
                    val temporary = File.createTempFile("key-", ".tmp", directory)
                    try {
                        temporary.writeBytes(encrypted)
                        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                    } finally {
                        temporary.delete()
                    }
                }
            }
            PluginConfigurationResult.Saved
        } catch (_: Exception) {
            PluginConfigurationResult.Rejected("configuration_storage_failed")
        }
    }

    /** Used only by the service authentication implementation. Never returned as configuration. */
    fun readKey(): String? = synchronized(lock) {
        try {
            if (!file.isFile || file.length() !in 29..540) return@synchronized null
            val secret = encryptionKey(create = false) ?: return@synchronized null
            val encrypted = file.readBytes()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, encrypted.copyOfRange(0, 12)))
            cipher.doFinal(encrypted, 12, encrypted.size - 12).toString(Charsets.UTF_8).takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun encryptionKey(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        val lock = Any()
    }
}
