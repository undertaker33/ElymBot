package com.elymbot.android.session

import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/** The two workers never share a WebView data directory. */
internal enum class PlatformWebMode(val process: String, val marker: String) {
    AUTH(":platform_web_auth", "auth"),
    PUBLIC(":platform_web_public", "public"),
}

internal object PlatformWebProtocol {
    const val HELLO = 1
    const val OPEN = 2
    const val NAVIGATE = 3
    const val EVALUATE = 4
    const val LOGIN = 5
    const val SHUTDOWN = 6
    const val CLEAR = 7
    const val PREPARE_LOGIN = 8

    const val PROFILE = "profile"
    const val SESSION = "session"
    const val ORIGIN = "origin"
    const val URL = "url"
    const val OPERATION = "operation"
    const val ARGUMENTS = "arguments"
    const val OPERATIONS = "operations"
    const val RESULT = "result"
    const val VALUE = "value"
    const val TOKEN = "token"

    const val READY = "ready"
    const val DATA = "data"
    const val UNAVAILABLE = "unavailable"
    const val DENIED = "denied"
    const val FAILED = "failed"
    const val AUTHENTICATION = "authentication"
    const val VERIFICATION = "verification"
    const val RATE_LIMITED = "rate_limited"

    const val MAX_SCRIPT_CHARS = 64_000
    const val MAX_SCRIPTS_CHARS = 128_000
    const val MAX_ARGUMENT_CHARS = 16_000
    const val MAX_RESULT_CHARS = 128_000
    private val operationName = Regex("[A-Za-z][A-Za-z0-9_.-]{0,79}")
    val profileName = Regex("[a-f0-9]{64}")

    fun validOperations(operations: Map<String, String>): Boolean =
        operations.size in 1..32 && operations.all { (key, script) ->
            operationName.matches(key) && script.isNotBlank() && script.length <= MAX_SCRIPT_CHARS
        } && operations.values.distinct().sumOf { it.length.toLong() } <= MAX_SCRIPTS_CHARS

    /** Accept an HTTPS origin only. Page URLs must have exactly the same authority. */
    fun origin(raw: String): String? {
        val uri = parse(raw) ?: return null
        if (uri.rawPath !in listOf("", "/") || uri.rawQuery != null || uri.rawFragment != null) return null
        return authority(uri)
    }

    fun permits(origin: String, raw: String): Boolean {
        val uri = parse(raw) ?: return false
        return authority(uri) == origin && raw.length <= 8_192
    }

    private fun parse(raw: String): URI? = try {
        URI(raw).takeIf { it.scheme.equals("https", ignoreCase = true) && it.rawUserInfo == null &&
            it.host != null && (it.port == -1 || it.port == 443) }
    } catch (_: Exception) {
        null
    }

    private fun authority(uri: URI): String? {
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (host.length > 253 || !host.contains('.') || host.startsWith('.') || host.endsWith('.') ||
            host.any { !it.isLetterOrDigit() && it != '.' && it != '-' } ||
            host.all { it.isDigit() || it == '.' }) return null
        return "https://$host"
    }

    fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun profile(pluginId: String, installationId: String): String = digest(pluginId + "\u0000" + installationId)

    fun obsoleteProfiles(registered: List<String>, pluginId: String, installationId: String): List<String> {
        val current = profile(pluginId, installationId)
        return registered.filter { it != current }
    }
}
