package com.elymbot.android.plugins.heybox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal enum class HeyboxReadError {
    NAVIGATION, CHALLENGE, LOGIN_REQUIRED, RATE_LIMITED, PRIVATE, INVALID, STRUCTURE, LOADING, SCAN_LIMIT,
    IDENTITY_UNVERIFIED, MENU_CLOSED, WEBVIEW_UNAVAILABLE, UNAVAILABLE, AUTHOR_MISMATCH,
    TARGET_MISMATCH,
}

internal class HeyboxReadFailure(val code: HeyboxReadError) : Exception(code.name)

/**
 * Builds commands for the official page and checks their returned data. The host owns
 * navigation and evaluation. It must bind a section URL to the preceding button click,
 * and must never label a signed-in page as an anonymous page.
 */
internal object HeyboxDom {
    const val OPERATION_ID = "heybox.read"
    val operationScript: String by lazy {
        requireNotNull(HeyboxDom::class.java.getResourceAsStream("/heybox/read.js"))
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
    private val commentId = Regex("[A-Za-z0-9_-]{1,80}")

    fun sectionsArguments(): String = command("sections")
    fun accountArguments(): String = command("account")
    fun openAccountMenuArguments(): String = command("openAccountMenu")
    fun sectionLocationArguments(): String = command("sectionLocation")

    fun openSearchArguments(source: HeyboxReadSource.Search): String =
        command("openSearch", "query" to searchQuery(source))

    fun openSectionArguments(name: String): String {
        if (name.isBlank() || name.length > 80) fail(HeyboxReadError.INVALID)
        return command("openSection", "name" to name)
    }

    /** Set anonymous only for a host-confirmed, isolated guest session. */
    fun listingArguments(source: HeyboxReadSource, anonymous: Boolean = false): String = when (source) {
        is HeyboxReadSource.Search -> command("search", "query" to searchQuery(source), anonymous = anonymous)
        is HeyboxReadSource.Section -> {
            val url = HeyboxSite.topic(source.url) ?: fail(HeyboxReadError.INVALID)
            command("section", "url" to url, anonymous = anonymous)
        }
        is HeyboxReadSource.Author -> {
            val url = HeyboxSite.profile(source.profileUrl) ?: fail(HeyboxReadError.INVALID)
            command("profile", "url" to url, anonymous = anonymous)
        }
    }

    fun detailArguments(
        target: HeyboxReadTarget, comments: Boolean = false, images: Boolean = false, scrollImage: Boolean = false,
        rootId: String? = null, commentId: String? = null, history: Boolean = false,
    ): String {
        val url = HeyboxSite.post(target.candidate.url) ?: fail(HeyboxReadError.INVALID)
        val author = target.expectedAuthor?.let { HeyboxSite.profile(it) ?: fail(HeyboxReadError.INVALID) }
        return buildJsonObject {
            put("op", "detail")
            put("url", url)
            if (author != null) put("authorUrl", author)
            if (target.candidate.title.isNotBlank()) put("expectedTitle", target.candidate.title)
            put("comments", comments)
            put("images", images)
            if (scrollImage) put("scrollImage", true)
            if (rootId != null && commentId != null) {
                if (!commentIdPattern.matches(rootId) || !commentIdPattern.matches(commentId)) fail(HeyboxReadError.INVALID)
                put("rootId", rootId)
                put("commentId", commentId)
                if (history) put("history", true)
            }
        }.toString()
    }

    private val commentIdPattern = Regex("[1-9][0-9]{0,19}")

    fun account(result: JsonObject): String {
        if (result.string("kind") != "account") fail(HeyboxReadError.IDENTITY_UNVERIFIED)
        return HeyboxSite.profile(result.string("profileUrl")) ?: fail(HeyboxReadError.IDENTITY_UNVERIFIED)
    }

    fun sectionLocation(result: JsonObject): String {
        if (result.string("kind") != "sectionLocation") fail(HeyboxReadError.STRUCTURE)
        return HeyboxSite.topic(result.string("url")) ?: fail(HeyboxReadError.STRUCTURE)
    }

    fun searchQuery(source: HeyboxReadSource.Search): String {
        val theme = source.theme.trim()
        val tag = source.tag?.trim().orEmpty()
        if (theme.length > 100 || tag.length > 50 || (theme.isEmpty() && tag.isEmpty())) {
            fail(HeyboxReadError.INVALID)
        }
        return theme.ifEmpty { tag }
    }

    private fun command(op: String, vararg fields: Pair<String, String>, anonymous: Boolean = false): String {
        val json = buildJsonObject {
            put("op", op)
            fields.forEach { (key, value) -> put(key, value) }
            if (anonymous) put("anonymous", true)
        }.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        return json
    }

    /** Accepts the JSON result of evaluation, including one WebView string wrapper. */
    fun result(raw: String): JsonObject {
        if (raw.length > 256_000) fail(HeyboxReadError.STRUCTURE)
        var element = runCatching { Json.parseToJsonElement(raw) }.getOrNull()
            ?: fail(HeyboxReadError.STRUCTURE)
        if (element is JsonPrimitive && element.isString) {
            element = runCatching { Json.parseToJsonElement(element.content) }.getOrNull()
                ?: fail(HeyboxReadError.STRUCTURE)
        }
        val obj = element as? JsonObject ?: fail(HeyboxReadError.STRUCTURE)
        obj.string("error")?.let { error ->
            fail(HeyboxReadError.entries.firstOrNull { it.name == error } ?: HeyboxReadError.STRUCTURE)
        }
        return obj
    }

    fun sections(result: JsonObject): HeyboxSections {
        if (result.string("kind") != "sections") fail(HeyboxReadError.STRUCTURE)
        val names = result.array("sections").take(40).mapNotNull { it.textOrNull()?.trim() }
            .filter { it.isNotEmpty() && it.length <= 80 }.distinct()
        return HeyboxSections(names, result.boolean("truncated") ?: true)
    }

    fun navigation(result: JsonObject) {
        if (result.string("kind") != "navigation") fail(HeyboxReadError.STRUCTURE)
    }

    fun listing(source: HeyboxReadSource, result: JsonObject): HeyboxListing {
        // Validate the source even when an empty listing is returned.
        when (source) {
            is HeyboxReadSource.Search -> searchQuery(source)
            is HeyboxReadSource.Section -> if (HeyboxSite.topic(source.url) == null) fail(HeyboxReadError.INVALID)
            is HeyboxReadSource.Author -> if (HeyboxSite.profile(source.profileUrl) == null) fail(HeyboxReadError.INVALID)
        }
        if (result.string("kind") != "listing") fail(HeyboxReadError.STRUCTURE)
        if (result.boolean("scanComplete") != true) fail(HeyboxReadError.SCAN_LIMIT)
        val rawPosts = result.array("posts")
        val rawRestricted = result.array("restrictedUrls")
        if (rawPosts.size > 64 || rawRestricted.size > 256) fail(HeyboxReadError.SCAN_LIMIT)
        val restricted = rawRestricted.map { element ->
            HeyboxSite.post(element.textOrNull()) ?: fail(HeyboxReadError.STRUCTURE)
        }.toSet()
        val candidates = rawPosts.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val url = HeyboxSite.post(item.string("url")) ?: return@mapNotNull null
            val visibility = HeyboxVisibility.entries.firstOrNull { it.name == item.string("visibility") }
                ?: HeyboxVisibility.UNKNOWN
            val tags = (item["tags"] as? JsonArray).orEmpty().take(12).mapNotNull { it.textOrNull() }
                .map(String::trim).filter { it.isNotEmpty() && it.length <= 50 }.distinct()
            val author = item.string("authorUrl")?.let {
                HeyboxSite.profile(it) ?: return@mapNotNull null
            }
            HeyboxCandidate(url, item.string("title").orEmpty().take(200),
                item.string("excerpt").orEmpty().take(300), tags, author, visibility,
                item.boolean("hasPostImage") == true)
        }
        return HeyboxListing(source, candidates, result.boolean("truncated") ?: true, restricted)
    }

    fun post(target: HeyboxReadTarget, result: JsonObject): HeyboxPost {
        if (result.string("kind") != "detail") fail(HeyboxReadError.STRUCTURE)
        val expected = HeyboxSite.post(target.candidate.url) ?: fail(HeyboxReadError.INVALID)
        val url = HeyboxSite.post(result.string("url")) ?: fail(HeyboxReadError.TARGET_MISMATCH)
        if (url != expected) fail(HeyboxReadError.TARGET_MISMATCH)
        val author = HeyboxSite.profile(result.string("authorUrl")) ?: fail(HeyboxReadError.AUTHOR_MISMATCH)
        if (target.expectedAuthor != null && HeyboxSite.profile(target.expectedAuthor) != author) {
            fail(HeyboxReadError.AUTHOR_MISMATCH)
        }
        val title = result.string("title").orEmpty().take(200)
        val body = result.string("body").orEmpty().take(12000)
        if (title.isBlank() || body.isBlank() ||
            (target.candidate.title.isNotBlank() && title.heyboxTitleKey() != target.candidate.title.heyboxTitleKey())
        ) fail(HeyboxReadError.TARGET_MISMATCH)
        val comments = mutableListOf<HeyboxComment>()
        val byId = mutableMapOf<String, HeyboxComment>()
        val roots = mutableSetOf<String>()
        for (entry in result.array("comments").take(24)) {
            val item = entry as? JsonObject ?: continue
            val id = item.string("id")?.takeIf(commentId::matches) ?: continue
            val root = item.string("rootId")?.takeIf(commentId::matches) ?: continue
            val text = item.string("text").orEmpty().take(800)
            if (text.isBlank()) continue
            val parent = item.string("parentId")?.takeIf(commentId::matches)?.takeUnless { it == id }
            val mentioned = (item["mentionedAccounts"] as? JsonArray).orEmpty().take(20)
                .mapNotNull { it.textOrNull() }.filter { it.matches(Regex("[A-Za-z0-9_-]{1,80}")) }.toSet()
            val comment = HeyboxComment(id, root, parent, HeyboxSite.profile(item.string("authorUrl")), text,
                item.string("authorName").safeDisplayName(), mentioned)
            val previous = byId[id]
            if (previous != null) {
                if (previous != comment) fail(HeyboxReadError.TARGET_MISMATCH)
                continue
            }
            if (id == root) roots.add(root) else if (root !in roots) continue
            byId[id] = comment
            comments += comment
        }
        val normalizedComments = comments.map { comment ->
            val parent = comment.parentId?.takeIf { id ->
                comments.any { it.id == id && it.rootId == comment.rootId }
            }
            comment.copy(parentId = parent)
        }
        val images = result.array("images").mapNotNull { it.textOrNull() }
            .filter { HeyboxImageUrlPolicy.inspect(it).reason == null }.distinct().take(4)
        val imageState = when (result.string("imageState")) {
            "not_ready" -> HeyboxImageState.NOT_READY
            "rejected", "ready" -> if (images.isNotEmpty()) HeyboxImageState.READY else HeyboxImageState.REJECTED
            else -> if (images.isNotEmpty()) HeyboxImageState.READY else HeyboxImageState.NONE
        }
        return HeyboxPost(url, author, title, body, result.boolean("bodyPartial") ?: true,
            result.boolean("commentsLoaded") ?: false, normalizedComments, images, imageState,
            result.string("authorName").safeDisplayName())
    }

    private fun String?.safeDisplayName(): String? = this?.trim()?.takeIf {
        it.isNotEmpty() && it.length <= 80 && it.none(Char::isISOControl)
    }

    private fun JsonObject.string(key: String): String? = this[key]?.textOrNull()
    private fun JsonElement.textOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.boolean(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
    private fun JsonObject.array(key: String): List<JsonElement> =
        this[key] as? JsonArray ?: fail(HeyboxReadError.STRUCTURE)
    private fun fail(code: HeyboxReadError): Nothing = throw HeyboxReadFailure(code)
}
