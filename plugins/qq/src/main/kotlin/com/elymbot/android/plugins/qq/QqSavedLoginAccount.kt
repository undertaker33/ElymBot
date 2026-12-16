package com.elymbot.android.plugins.qq

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Private selection of an account previously verified by the live QQ connection. */
internal class QqSavedLoginAccount(directory: File) {
    private val file = File(directory, "selected-login-account")
    private val legacyDirectory = File(directory, "qq-account-directory.json")

    fun read(): String? = runCatching {
        if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) || file.length() > 20) return null
            return file.readText(Charsets.UTF_8).takeIf(::isValid)
        }
        readLegacySelection()
    }.getOrNull()

    fun requiresManual(): Boolean = read() == null && (
        Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            Files.exists(legacyDirectory.toPath(), LinkOption.NOFOLLOW_LINKS)
        )

    /** Read only the explicitly selected legacy record. */
    private fun readLegacySelection(): String? {
        if (!Files.isRegularFile(legacyDirectory.toPath(), LinkOption.NOFOLLOW_LINKS) || legacyDirectory.length() > 1024 * 1024) return null
        val root = Json.parseToJsonElement(legacyDirectory.readText(Charsets.UTF_8)) as? JsonObject ?: return null
        val manual = root["manual"] as? JsonPrimitive ?: return null
        if (manual.isString || manual.contentOrNull != "false") return null
        val selected = (root["selected"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        if (runCatching { UUID.fromString(selected).toString() }.getOrNull() != selected) return null
        val records = root["accounts"] as? JsonArray ?: return null
        val matches = records.asSequence().mapNotNull { it as? JsonObject }.filter {
            (it["recordId"] as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull == selected
        }.take(2).toList()
        val record = matches.singleOrNull() ?: return null
        return (record["accountId"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf(::isValid)
    }

    fun save(accountId: String) {
        if (!isValid(accountId) || (file.isFile && read() == accountId)) return
        write(accountId)
    }

    private fun write(value: String) {
        val parent = file.parentFile ?: return
        val temporary = Files.createTempFile(parent.toPath(), ".selected-login-", ".tmp")
        try {
            Files.write(temporary, value.toByteArray(Charsets.UTF_8))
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
        // An empty selection prevents automatic login after an explicit logout.
        write("")
    }

    companion object {
        private val pattern = Regex("[1-9][0-9]{0,19}")
        fun isValid(value: String): Boolean = pattern.matches(value)
    }
}
