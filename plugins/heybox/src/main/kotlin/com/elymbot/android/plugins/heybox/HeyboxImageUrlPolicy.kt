package com.elymbot.android.plugins.heybox

import java.net.URI
import java.net.URLDecoder

/** Validates the exact URL supplied by the visible post image. */
internal object HeyboxImageUrlPolicy {
    enum class Reason { MALFORMED, SCHEME, CREDENTIALS, HOST, TRAVERSAL, SEPARATOR, CONTROL, NESTED_URL, SIGNED, FRAGMENT, LENGTH, IMAGE_PATH }
    enum class Flag {
        OTHER_PREFIX, ENCODED, SEPARATORS, QUERY, THUMBNAIL,
        HOST_MAX_C, HOST_XIAOHEIHE, HOST_OTHER, HOST_IMAGE_LABEL, HOST_STATIC_LABEL, HOST_NON_443
    }
    data class Inspection(val reason: Reason?, val flags: Set<Flag>)

    private val imageHostDomain = Regex("""(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+max-c\.com""")
    private val nonPostImagePath = Regex(
        """(?:^|/)(?:api|app|account|auth|login|oauth|users?|profile|private|personal|avatars?|comments?|covers?)(?=/|[.;]|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val imageLabel = Regex("(img|image|images|pic|pics|photo|photos)(heybox)?(-?[0-9]+)?")
    private val staticLabel = Regex("(static|cdn)(-?[0-9]+)?")
    private val escape = Regex("%[0-9a-fA-F]{2}")
    private val separators = Regex("%(?:2f|5c|3f|23)", RegexOption.IGNORE_CASE)
    private val sensitive = Regex(
        "(^|[-_])(sig(nature)?|sign|token|auth(orization)?|credential|key|session|cookie|policy|expires?|secret|jwt)(\u0024|[-_])" +
            "|^x-(amz|goog)-|^x-oss-(?!process\u0024)|access.?key|^(wssecret|wstime|hdnts|hdnea)\u0024",
        RegexOption.IGNORE_CASE,
    )
    private val querySeparators = Regex("[&;|?]")
    private val nestedUrl = Regex("""[a-z][a-z0-9+.-]*://|(?:^|[=,;&|?])\s*(?://|(?:https?|data|blob|file|javascript):)""",
        RegexOption.IGNORE_CASE)
    private val pathUrl = Regex("[a-z][a-z0-9+.-]*://", RegexOption.IGNORE_CASE)
    private val queryTraversal = Regex("""(?:^|[=/,;&|?])\.\.?(?=[/,;&|?]|$)""")

    private fun controls(value: String): Boolean = value.any { it.code < 32 || it.code == 127 }

    private fun decode(s: String): String? = runCatching {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    }.getOrNull()?.takeUnless { '\uFFFD' in it }

    // Check safety at each encoding layer. Display transform names and values are opaque.
    private fun query(raw: String): Reason? {
        var value = raw
        repeat(5) {
            if (controls(value)) return Reason.CONTROL
            if ('\\' in value) return Reason.SEPARATOR
            if (nestedUrl.containsMatchIn(value)) return Reason.NESTED_URL
            if (queryTraversal.containsMatchIn(value)) return Reason.TRAVERSAL
            if (value.split(querySeparators).any { part ->
                    val key = part.substringBefore('=').substringBefore('/').trim()
                    sensitive.containsMatchIn(key)
                }) return Reason.SIGNED
            if (!escape.containsMatchIn(value)) return null
            value = decode(value) ?: return Reason.MALFORMED
        }
        return Reason.MALFORMED
    }

    fun inspect(raw: String): Inspection {
        val flags = mutableSetOf<Flag>()
        fun reject(reason: Reason) = Inspection(reason, flags)
        if (raw.length > 2048) return reject(Reason.LENGTH)
        if (controls(raw)) return reject(Reason.CONTROL)
        val uri = runCatching { URI(raw) }.getOrNull() ?: return reject(Reason.MALFORMED)
        val path = uri.rawPath.orEmpty()
        if (!path.startsWith("/bbs/")) flags.add(Flag.OTHER_PREFIX)
        if ('%' in path) flags.add(Flag.ENCODED)
        if ("//" in path || separators.containsMatchIn(path)) flags.add(Flag.SEPARATORS)
        if (uri.rawQuery != null) flags.add(Flag.QUERY)
        if (path.contains("thumb", ignoreCase = true)) flags.add(Flag.THUMBNAIL)
        val displayQuery = uri.rawQuery?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        if (displayQuery?.contains("thumbnail", ignoreCase = true) == true) flags.add(Flag.THUMBNAIL)
        if (uri.scheme != "https") return reject(Reason.SCHEME)
        if (uri.rawUserInfo != null || uri.rawAuthority?.contains('@') == true) return reject(Reason.CREDENTIALS)
        val hostname = uri.host.orEmpty().lowercase()
        val nonStandardPort = uri.port != -1 && uri.port != 443
        val label = hostname.substringBefore('.')
        val imageService = imageLabel.matches(label)
        if (nonStandardPort || !imageHostDomain.matches(hostname) || !imageService) {
            flags += when {
                hostname == "max-c.com" || hostname.endsWith(".max-c.com") -> Flag.HOST_MAX_C
                hostname == "xiaoheihe.cn" || hostname.endsWith(".xiaoheihe.cn") -> Flag.HOST_XIAOHEIHE
                else -> Flag.HOST_OTHER
            }
            if (imageService) flags += Flag.HOST_IMAGE_LABEL
            if (staticLabel.matches(label)) flags += Flag.HOST_STATIC_LABEL
            if (nonStandardPort) flags += Flag.HOST_NON_443
            return reject(Reason.HOST)
        }
        if (!path.startsWith("/") || path.isEmpty()) return reject(Reason.MALFORMED)
        var decoded = path
        repeat(5) {
            if (pathUrl.containsMatchIn(decoded)) return reject(Reason.NESTED_URL)
            if ('\\' in decoded || separators.containsMatchIn(decoded)) return reject(Reason.SEPARATOR)
            if (controls(decoded)) return reject(Reason.CONTROL)
            if (decoded.split('/').any { it == "." || it == ".." }) return reject(Reason.TRAVERSAL)
            if (!escape.containsMatchIn(decoded)) {
                if (decoded.contains("thumb", ignoreCase = true)) flags.add(Flag.THUMBNAIL)
                if (uri.rawFragment != null) return reject(Reason.FRAGMENT)
                uri.rawQuery?.let { query(it)?.let { reason -> return reject(reason) } }
                if (nonPostImagePath.containsMatchIn(decoded)) return reject(Reason.IMAGE_PATH)
                return Inspection(null, flags)
            }
            decoded = decode(decoded) ?: return reject(Reason.MALFORMED)
        }
        return reject(Reason.MALFORMED)
    }
}
