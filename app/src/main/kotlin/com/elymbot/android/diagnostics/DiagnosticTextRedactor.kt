package com.elymbot.android.diagnostics

/** Best-effort masking for the user's explicitly supplied symptom before model or report use. */
internal object DiagnosticTextRedactor {
    const val DEFAULT_MAX_CHARACTERS = 2_000
    internal const val MAX_INPUT_CHARACTERS = 8_192

    private val controlCharacters = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")
    private val jsonCredentials = Regex(
        "(?i)[\"'](?:api[_-]?key|token|secret|password|passwd|authorization|cookie|access[_-]?key|refresh[_-]?token|private[_-]?key)[\"']\\s*:\\s*\"(?:\\\\.|[^\"\\\\])*\"",
    )
    private val credentials = Regex(
        "(?i)[\"']?(?:api[_-]?key|token|secret|password|passwd|authorization|cookie|access[_-]?key|refresh[_-]?token|private[_-]?key|client[_-]?secret|令牌|密码|密钥)[\"']?\\s*[:：=]\\s*[^\\r\\n]{1,$MAX_INPUT_CHARACTERS}",
    )
    private val bearerToken = Regex("(?i)\\bbearer\\s+[a-z0-9._~+/=-]{8,}")
    private val basicCredential = Regex("(?i)\\bbasic\\s+[a-z0-9+/]{8,}={0,2}")
    private val prefixedCredential = Regex(
        "(?i)(?<![a-z0-9])(?:sk-[a-z0-9_-]{12,}|sk_(?:live|test)_[a-z0-9_-]{8,}|gh[pousr]_[a-z0-9_-]{12,}|github_pat_[a-z0-9_-]{12,}|xox[baprs]-[a-z0-9-]{12,}|AIza[a-z0-9_-]{20,}|ya29\\.[a-z0-9._-]{20,}|AKIA[A-Z0-9]{16}|ASIA[A-Z0-9]{16}|npm_[a-z0-9_-]{12,}|pypi-[a-z0-9_-]{12,})",
    )
    private val email = Regex("\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b", RegexOption.IGNORE_CASE)
    private val mainlandMobile = Regex("(?<!\\d)(?:\\+?86[- ]?)?1[3-9]\\d{9}(?!\\d)")
    private val ipv4Address = Regex("(?<![\\d.])(?:\\d{1,3}\\.){3}\\d{1,3}(?![\\d.])")
    private val coordinatePair = Regex("(?<!\\d)-?\\d{1,3}\\.\\d{4,}\\s*[,，/]\\s*-?\\d{1,3}\\.\\d{4,}(?!\\d)")
    private val labelledAddress = Regex(
        "(?i)(?:home\\s+address|address|住址|家庭地址|地址)\\s*[:：=]\\s*[^\\r\\n,，;；]{1,160}",
    )
    private val streetAddress = Regex(
        "(?i)\\b\\d{1,6}\\s+[a-z0-9.'-]+(?:\\s+[a-z0-9.'-]+){0,5}\\s+(?:street|st|road|rd|avenue|ave|boulevard|blvd|lane|ln|drive|dr)\\b(?:[^\\r\\n,，;；]{0,48})",
    )
    private val windowsPath = Regex("(?i)\\b[a-z]:\\\\(?:[^\\s\\\\]+\\\\)*[^\\s,;，；]*")
    private val forwardSlashWindowsPath = Regex("(?i)\\b[a-z]:(?:/[^\\s,;，；]*)+")
    private val privateDevicePath = Regex(
        "(?<![\\w])/(?:data/(?:user(?:_de)?|data|misc|app)|storage/emulated|sdcard|mnt/user|Android/data|home|Users)/[^\\s,;，；]*",
        RegexOption.IGNORE_CASE,
    )
    private val url = Regex("(?i)\\b(?:https?|wss?)://[^\\s?#]+(?:\\?[^\\s#]*)?(?:#[^\\s]*)?")

    fun redact(input: String, maxCharacters: Int = DEFAULT_MAX_CHARACTERS): String {
        require(maxCharacters >= 0)
        var result = boundedInputForRedaction(input)
            .replace(controlCharacters, " ")
            // Mask the whole URL before its host/path can be partially rewritten as IPs or paths.
            .replace(url, "[REDACTED URL]")
            .replace(labelledAddress, "[REDACTED ADDRESS]")
            .replace(streetAddress, "[REDACTED ADDRESS]")
            .replace(jsonCredentials, "[REDACTED CREDENTIAL]")
            .replace(credentials, "[REDACTED CREDENTIAL]")
            .replace(bearerToken, "[REDACTED CREDENTIAL]")
            .replace(basicCredential, "[REDACTED CREDENTIAL]")
            .replace(prefixedCredential, "[REDACTED CREDENTIAL]")
            .replace(email, "[REDACTED EMAIL]")
            .replace(mainlandMobile, "[REDACTED PHONE]")
            .replace(ipv4Address, "[REDACTED IP]")
            .replace(coordinatePair, "[REDACTED LOCATION]")
            .replace(windowsPath, "[REDACTED PATH]")
            .replace(forwardSlashWindowsPath, "[REDACTED PATH]")
            .replace(privateDevicePath, "[REDACTED PATH]")
        if (result.length > maxCharacters) result = result.take(maxCharacters)
        return result.trim()
    }

    private fun boundedInputForRedaction(input: String): String {
        if (input.length < MAX_INPUT_CHARACTERS) return input

        val cappedInput = input.take(MAX_INPUT_CHARACTERS)
        val completeLineEnd = maxOf(cappedInput.lastIndexOf('\n'), cappedInput.lastIndexOf('\r'))
        val completeLines = if (completeLineEnd >= 0) cappedInput.substring(0, completeLineEnd + 1) else ""
        return completeLines + TRUNCATION_MARKER
    }

    private const val TRUNCATION_MARKER = "[TRUNCATED]"
}
