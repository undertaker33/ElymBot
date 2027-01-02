package com.elymbot.android.plugins.telegram

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.*

/** The token and polling cursor are encrypted together and replaced atomically. */
internal class TelegramAccount(val token: String, val botId: String, val name: String, val username: String,
    val offset: Long = 0, val ignoreBefore: Long = 0, val resetOnStart: Boolean = true) {
    fun withOffset(value: Long) = TelegramAccount(token, botId, name, username, value, ignoreBefore, resetOnStart)
    fun withBoundary(time: Long, reset: Boolean) = TelegramAccount(token, botId, name, username, offset, time, reset)
    fun withCredential(other: TelegramAccount) = TelegramAccount(other.token, botId, other.name, other.username, offset, ignoreBefore, resetOnStart)
}

internal class TelegramAccountStore(private val directory: File, private val cipher: TelegramSecretCipher) {
    private val file = File(directory, "telegram-account.enc")
    private val directoryFile = File(directory, "telegram-directory.enc")
    fun read(): TelegramAccount? = try {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) || file.length() > 65536) null else {
            val bytes = cipher.decrypt(file.readBytes())
            val obj = try { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject } finally { bytes.fill(0) }
            val token = obj?.string("token")
            val id = obj?.string("id")
            val name = obj?.string("name")
            val username = obj?.string("username")
            if (token == null || !validTelegramToken(token) || id == null || !telegramId(id) || name.isNullOrBlank() || username.isNullOrBlank()) null
            else TelegramAccount(token, id, name, username, obj.string("offset")?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
                obj.string("ignoreBefore")?.toLongOrNull() ?: 0, obj.string("resetOnStart") != "false")
        }
    } catch (_: Exception) { null }

    fun write(account: TelegramAccount) {
        check(directory.isDirectory || directory.mkdirs())
        val bytes = buildJsonObject {
            put("token", account.token); put("id", account.botId); put("name", account.name)
            put("username", account.username); put("offset", account.offset)
            put("ignoreBefore", account.ignoreBefore); put("resetOnStart", account.resetOnStart)
        }.toString().toByteArray()
        val encrypted = try { cipher.encrypt(bytes) } finally { bytes.fill(0) }
        val temp = Files.createTempFile(directory.toPath(), ".telegram-", ".tmp")
        try {
            Files.write(temp, encrypted)
            try { Files.move(temp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        } finally { Files.deleteIfExists(temp) }
    }

    fun readDirectory(botId: String): List<com.elymbot.core.contract.PlatformDirectoryEntry> = try {
        if (!Files.isRegularFile(directoryFile.toPath(), LinkOption.NOFOLLOW_LINKS) || directoryFile.length() > 2_000_000) emptyList()
        else {
            val bytes = cipher.decrypt(directoryFile.readBytes())
            val root = try { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject } finally { bytes.fill(0) }
            if (root?.string("bot") != botId) emptyList() else
                (root?.get("entries") as? JsonArray).orEmpty().mapNotNull { element ->
                    val obj = element as? JsonObject ?: return@mapNotNull null
                    val id = obj.string("id")?.takeIf(::telegramId) ?: return@mapNotNull null
                    val kind = try { com.elymbot.core.contract.PlatformDirectoryKind.valueOf(obj.string("kind") ?: "") } catch (_: Exception) { return@mapNotNull null }
                    val title = obj.string("title")?.take(256) ?: return@mapNotNull null
                    com.elymbot.core.contract.PlatformDirectoryEntry(id, kind, title, obj.string("parent"), obj.string("username"))
                }.take(2000)
        }
    } catch (_: Exception) { emptyList() }

    fun writeDirectory(botId: String, entries: List<com.elymbot.core.contract.PlatformDirectoryEntry>) {
        val bytes = buildJsonObject {
            put("bot", botId)
            put("entries", buildJsonArray { entries.take(2000).forEach { entry -> add(buildJsonObject {
                put("id", entry.id); put("kind", entry.kind.name); put("title", entry.title)
                entry.parentId?.let { put("parent", it) }; entry.username?.let { put("username", it) }
            }) } })
        }.toString().toByteArray()
        val encrypted = try { cipher.encrypt(bytes) } finally { bytes.fill(0) }
        val temp = Files.createTempFile(directory.toPath(), ".telegram-directory-", ".tmp")
        try {
            Files.write(temp, encrypted)
            try { Files.move(temp, directoryFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temp, directoryFile.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        } finally { Files.deleteIfExists(temp) }
    }

    fun clearDirectory() { Files.deleteIfExists(directoryFile.toPath()) }
    fun clear() { Files.deleteIfExists(file.toPath()); clearDirectory(); cipher.deleteKey() }
}

internal fun telegramId(value: String): Boolean =
    value.length in 1..17 && value.toLongOrNull()?.let { it != 0L && it in -4503599627370495L..4503599627370495L } == true
