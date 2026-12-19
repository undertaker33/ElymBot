package com.elymbot.android.plugins.web

/** Reject obvious credentials and links before a search query leaves the device. */
internal object SearchInputPolicy {
    private val assignment = Regex(
        """(?i)\b(?:password|passwd|pwd|api[_ -]?key|access[_ -]?key|access[_ -]?token|refresh[_ -]?token|token|secret|client[_ -]?secret|authorization|credential)\b["']?\s*[:=]\s*["']?\S+""",
    )
    private val bearer = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{8,}""")
    private val token = Regex("""\b(?:tvly-|sk-|gh[pousr]_|github_pat_|xox[baprs]-)[A-Za-z0-9_-]{12,}""")
    private val jwt = Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}""")
    private val link = Regex("""(?i)https?://|\b(?:[a-z0-9-]+\.)+[a-z]{2,}/\S*""")

    fun allows(query: String, key: String): Boolean =
        key.isNotEmpty() && !query.contains(key) && !assignment.containsMatchIn(query) &&
            !bearer.containsMatchIn(query) && !token.containsMatchIn(query) &&
            !jwt.containsMatchIn(query) && !link.containsMatchIn(query) &&
            !query.contains("-----BEGIN ", ignoreCase = true)
}
