package com.elymbot.android.plugins.qq

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/** Private selection of an account previously verified by the live QQ connection. */
internal class QqSavedLoginAccount(directory: File) {
    private val file = File(directory, "selected-login-account")

    fun read(): String? = runCatching {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) || file.length() > 20) return null
        file.readText(Charsets.UTF_8).takeIf(::isValid)
    }.getOrNull()

    fun save(accountId: String) {
        if (!isValid(accountId) || read() == accountId) return
        val parent = file.parentFile ?: return
        val temporary = Files.createTempFile(parent.toPath(), ".selected-login-", ".tmp")
        try {
            Files.write(temporary, accountId.toByteArray(Charsets.UTF_8))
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
    }

    companion object {
        private val pattern = Regex("[1-9][0-9]{0,19}")
        fun isValid(value: String): Boolean = pattern.matches(value)
    }
}
