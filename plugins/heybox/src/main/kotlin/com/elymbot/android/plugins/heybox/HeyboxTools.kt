package com.elymbot.android.plugins.heybox

import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolDeclaration
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolResultImageSource
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

internal class HeyboxTools(
    private val installation: ToolInstallationIdentity,
    private val imageFetcher: HeyboxImageFetcher,
    private val imageStore: HeyboxImageStore = HeyboxImageStore(),
) {
    private val candidates = HeyboxCandidateStore()
    private lateinit var handle: HeyboxPlatformHandle

    // The handle is attached before the sources are made visible to the host.
    fun attach(owner: HeyboxPlatformHandle) { handle = owner }

    val declarations = listOf(SECTIONS, SEARCH, LIST, READ).map {
        PluginToolDeclaration(it, PluginToolAccess.PUBLIC_READ, requiresAccount = true)
    } + PluginToolDeclaration(COMMENT, PluginToolAccess.PLATFORM_ACTION, requiresAccount = true, requiresTarget = true)
    val sources: List<ToolSource> = declarations.map {
        when (it.toolId) {
            READ -> ImageSource()
            COMMENT -> HeyboxCommentTool(installation) { handle }
            else -> Source(it.toolId)
        }
    }

    private open inner class Source(private val id: String) : ReadOnlyToolSource {
        override val definition = ToolDefinition(
            id, id, when (id) {
                SECTIONS -> "列出当前可见的小黑盒分区。列表可能不完整。"
                SEARCH -> "按主题搜索小黑盒公开帖子，可用标签在结果中近似匹配。先选候选，再读详情。"
                LIST -> "从一个真实分区或指定用户的公开主页列出帖子候选。指定 section 或 author。"
                else -> "读取本次会话中已列出的不同小黑盒帖子。可选评论和图片。"
            }, when (id) {
                SECTIONS -> """{"type":"object","properties":{},"additionalProperties":false}"""
                SEARCH -> """{"type":"object","properties":{"theme":{"type":"string"},"tag":{"type":"string"}},"additionalProperties":false}"""
                LIST -> """{"type":"object","properties":{"section":{"type":"string"},"author":{"type":"string"}},"additionalProperties":false}"""
                else -> """{"type":"object","properties":{"urls":{"type":"array","items":{"type":"string"},"minItems":1,"maxItems":8},"comments":{"type":"boolean"},"images":{"type":"boolean"}},"required":["urls"],"additionalProperties":false}"""
            }, setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
        )

        override fun isReadOnly(call: ModelToolCall): Boolean = call.name == id

        override suspend fun execute(
            call: ModelToolCall,
            context: ToolExecutionContext,
            onProgress: suspend (ToolProgress) -> Unit,
        ): ToolExecutionResult {
            fun result(status: ToolResultStatus, content: JsonObject) = ToolExecutionResult(call.callId, status, content.toString())
            fun error(code: HeyboxReadError) = result(
                if (code in setOf(HeyboxReadError.INVALID, HeyboxReadError.PRIVATE, HeyboxReadError.TARGET_MISMATCH,
                        HeyboxReadError.AUTHOR_MISMATCH, HeyboxReadError.SCAN_LIMIT,
                        HeyboxReadError.LOGIN_REQUIRED, HeyboxReadError.IDENTITY_UNVERIFIED)
                ) ToolResultStatus.REJECTED else ToolResultStatus.FAILED,
                buildJsonObject { put("status", code.name.lowercase(Locale.ROOT)) },
            )
            if (call.name != id || context.installationIdentity != installation ||
                context.sessionId.isBlank() || context.attemptId.isBlank() || context.executionId.isBlank()
            ) return error(HeyboxReadError.INVALID)
            return try {
                val args = arguments(call.argumentsJson)
                val successful = mutableListOf<String>()
                val observed = mutableListOf<HeyboxPost>()
                onProgress(ToolProgress("正在读取小黑盒公开内容"))
                val content = handle.withReader(context, onVerified = { account ->
                    val scope = HeyboxCandidateScope.of(context, account)
                    successful.forEach { candidates.finish(scope, it, true) }
                    handle.observe(account.substringAfterLast('/'), observed)
                }) { reader, page, account ->
                    val scope = HeyboxCandidateScope.of(context, account)
                    when (id) {
                        SECTIONS -> {
                            requireKeys(args, emptySet())
                            val sections = page.sections()
                            buildJsonObject {
                                put("status", "ok")
                                put("visibleSections", buildJsonArray { sections.visibleNames.forEach { add(JsonPrimitive(it)) } })
                                put("truncated", sections.truncated)
                                put("completeCatalogue", false)
                            }
                        }
                        SEARCH, LIST -> {
                            val signed: HeyboxListing
                            val guest: HeyboxListing
                            if (id == SEARCH) {
                                requireKeys(args, setOf("theme", "tag"))
                                val source = HeyboxReadSource.Search(args.string("theme").orEmpty(), args.string("tag"))
                                signed = page.listing(source, anonymous = false)
                                guest = reader.session(anonymous = true) { listing(source, anonymous = true) }
                            } else {
                                requireKeys(args, setOf("section", "author"))
                                val section = args.string("section")?.takeIf(String::isNotBlank)
                                val author = args.string("author")?.takeIf(String::isNotBlank)
                                if ((section == null) == (author == null)) invalid()
                                if (section != null) {
                                    signed = page.sectionListing(section, anonymous = false)
                                    val source = signed.source as? HeyboxReadSource.Section ?: invalid()
                                    guest = reader.session(anonymous = true) { listing(source, anonymous = true) }
                                } else {
                                    val url = HeyboxSite.profile(author) ?: author?.let(HeyboxSite::profileForId) ?: invalid()
                                    val source = HeyboxReadSource.Author(url)
                                    signed = page.listing(source, anonymous = false)
                                    guest = reader.session(anonymous = true) { listing(source, anonymous = true) }
                                }
                            }
                            val selected = HeyboxReadSelection.select(signed, HeyboxAnonymousListing.fromGuestPage(guest))
                            val issued = candidates.record(scope, signed, guest, selected.targets)
                            buildJsonObject {
                                put("status", if (selected.targets.isEmpty() && selected.unverified > 0) "visibility_unverified" else "ok")
                                put("candidates", buildJsonArray { issued.forEach { add(it.json()) } })
                                put("restricted", selected.restricted)
                                put("unverified", selected.unverified)
                                put("tagMismatch", selected.tagMismatch)
                                put("duplicates", selected.duplicates)
                                put("truncated", selected.truncated || guest.truncated)
                                put("completeCatalogue", false)
                            }
                        }
                        READ -> {
                            requireKeys(args, setOf("urls", "comments", "images"))
                            val urls = args.urls()
                            val includeComments = args.bool("comments")
                            val includeImages = args.bool("images")
                            val targets = candidates.targets(scope, urls) ?: invalid()
                            val batch = readHeyboxBatch(targets,
                                begin = { candidates.begin(scope, it) },
                                read = { page.detail(it, includeComments, includeImages) },
                                failed = { candidates.finish(scope, it, false) })
                            val round = batch.round
                            observed += round.posts
                            val skipped = batch.skipped
                            successful += round.posts.map { it.url }
                            val projected = mutableListOf<ModelContentPart.Image>()
                            var imageLimited = false
                            var imageUnavailable = 0
                            var imageBytes = 0L
                            val imageUrls = if (includeImages) round.posts.flatMap { it.imageUrls }.distinct() else emptyList()
                            // After a target mismatch, return verified text without starting image fetches.
                            if (includeImages && batch.failure == null) {
                                for (url in imageUrls.take(4)) {
                                    when (val fetched = imageFetcher.fetch(url)) {
                                        is HeyboxImageResult.Available -> {
                                            val size = fetched.image.bytes.size.toLong()
                                            if (size > 0 && size <= 12L * 1024 * 1024 && imageBytes + size <= 20L * 1024 * 1024) {
                                                projected += fetched.image
                                                imageBytes += size
                                            } else imageUnavailable++
                                        }
                                        HeyboxImageResult.Unavailable -> imageUnavailable++
                                        HeyboxImageResult.RateLimited -> { imageLimited = true; break }
                                    }
                                }
                            }
                            imageStore.put(account, call, context, projected)
                            projected.forEach { it.bytes.fill(0) }
                            buildJsonObject {
                                put("status", when {
                                    skipped == targets.size -> "already_attempted"
                                    round.remaining == 0 -> "complete"
                                    else -> "partial"
                                })
                                put("requested", round.requestedCount)
                                put("read", round.posts.size)
                                put("totalRead", candidates.completedCount(scope) + successful.size)
                                put("alreadyAttempted", skipped)
                                put("posts", buildJsonArray { round.posts.forEach { add(it.json(includeComments)) } })
                                put("errors", buildJsonArray {
                                    batch.failure?.let { add(JsonPrimitive(it.name.lowercase(Locale.ROOT))) }
                                })
                                if (includeImages) {
                                    put("preparedImageCount", projected.size)
                                    put("imageUnavailable", imageUnavailable)
                                    put("imageRateLimited", imageLimited)
                                    put("imageStatus", when {
                                        skipped == targets.size -> "not_read_again"
                                        imageLimited -> "rate_limited"
                                        imageUrls.isEmpty() && round.posts.any { it.imageState == HeyboxImageState.NOT_READY } -> "image_not_ready"
                                        imageUrls.isEmpty() && round.posts.any { it.imageState == HeyboxImageState.REJECTED } -> "image_rejected"
                                        imageUrls.isEmpty() -> "no_visible_image"
                                        projected.isEmpty() -> "unavailable"
                                        imageUnavailable > 0 || imageUrls.size > 4 ||
                                            round.posts.any { it.imageState == HeyboxImageState.NOT_READY } -> "partial"
                                        else -> "prepared"
                                    })
                                }
                            }
                        }
                        else -> invalid()
                    }
                }
                result(ToolResultStatus.SUCCESS, content)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: HeyboxReadFailure) {
                error(failure.code)
            } catch (_: Exception) {
                error(HeyboxReadError.UNAVAILABLE)
            }
        }

    }

    private inner class ImageSource : Source(READ), ToolResultImageSource {
        override fun hasToolImages(call: ModelToolCall, context: ToolExecutionContext): Boolean {
            if (call.name != READ || context.installationIdentity != installation) return false
            val account = handle.imageAccount() ?: return false
            return imageStore.contains(account, call, context)
        }

        override suspend fun readToolImages(call: ModelToolCall, context: ToolExecutionContext): List<ModelContentPart.Image> {
            if (call.name != READ || context.installationIdentity != installation) return emptyList()
            val account = handle.imageAccount() ?: return emptyList()
            return imageStore.get(account, call, context)
        }
    }

    fun clear() { candidates.clear(); imageStore.clear() }
    fun invalidateCandidates() { candidates.invalidate(); imageStore.clear() }
    fun close() { candidates.clear(); imageStore.close() }

    private fun arguments(raw: String): JsonObject {
        if (raw.length > 8192) invalid()
        return runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: invalid()
    }
    private fun requireKeys(obj: JsonObject, allowed: Set<String>) {
        if (!allowed.containsAll(obj.keys)) invalid()
    }
    private fun JsonObject.string(key: String): String? {
        val value = this[key] ?: return null
        return (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.length <= 200 } ?: invalid()
    }
    private fun JsonObject.bool(key: String): Boolean {
        val value = this[key] ?: return false
        return (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: invalid()
    }
    private fun JsonObject.urls(): List<String> {
        val array = this["urls"] as? JsonArray ?: invalid()
        if (array.size !in 1..8) invalid()
        val urls = array.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.let(HeyboxSite::post) ?: invalid() }
        if (urls.distinct().size != urls.size) invalid()
        return urls
    }
    private fun HeyboxReadTarget.json(): JsonObject = buildJsonObject {
        put("url", candidate.url)
        put("title", candidate.title)
        put("excerpt", candidate.excerpt)
        put("tags", buildJsonArray { candidate.tags.forEach { add(JsonPrimitive(it)) } })
        if (candidate.hasPostImage) put("hasPostImage", true)
        expectedAuthor?.let { put("authorUrl", it) }
    }
    private fun HeyboxPost.json(includeComments: Boolean): JsonObject = buildJsonObject {
        put("url", url); put("authorUrl", authorUrl); put("title", title); put("body", body)
        put("bodyPartial", bodyPartial)
        if (includeComments) {
            put("commentsLoaded", commentsLoaded)
            put("comments", buildJsonArray {
                comments.forEach { comment ->
                    add(buildJsonObject {
                        put("id", comment.id); put("rootId", comment.rootId); put("text", comment.text)
                        comment.parentId?.let { put("parentId", it) }
                        comment.authorUrl?.let { put("authorUrl", it) }
                    })
                }
            })
        }
    }
    private fun invalid(): Nothing = throw HeyboxReadFailure(HeyboxReadError.INVALID)

    companion object {
        const val SECTIONS = "heybox_sections"
        const val SEARCH = "heybox_search"
        const val LIST = "heybox_list"
        const val READ = "heybox_read"
        const val COMMENT = "heybox_comment"
    }
}

internal data class HeyboxReadBatch(val round: HeyboxReadRound, val skipped: Int, val failure: HeyboxReadError?)

/** A failed detail ends the batch before any further post navigation. */
internal suspend fun readHeyboxBatch(
    targets: List<HeyboxReadTarget>,
    begin: (String) -> Boolean,
    read: suspend (HeyboxReadTarget) -> HeyboxPost,
    failed: (String) -> Unit,
): HeyboxReadBatch {
    val round = HeyboxReadRound(targets.size)
    var skipped = 0
    for (target in targets) {
        val url = target.candidate.url
        if (!begin(url)) { skipped++; continue }
        if (!round.begin(target)) throw HeyboxReadFailure(HeyboxReadError.INVALID)
        try {
            if (!round.finish(read(target))) throw HeyboxReadFailure(HeyboxReadError.TARGET_MISMATCH)
        } catch (failure: HeyboxReadFailure) {
            round.finish(null)
            failed(url)
            // The caller still verifies the account before publishing this prefix.
            if (round.posts.isNotEmpty() && failure.code in setOf(
                    HeyboxReadError.TARGET_MISMATCH, HeyboxReadError.AUTHOR_MISMATCH,
                )
            ) return HeyboxReadBatch(round, skipped, failure.code)
            throw failure
        }
    }
    return HeyboxReadBatch(round, skipped, null)
}

/** Candidates cannot cross an installation, account, session, turn, attempt, or public scope. */
internal data class HeyboxCandidateScope(
    val installation: ToolInstallationIdentity?,
    val account: String,
    val session: String,
    val turn: Long,
    val attempt: String,
    val execution: String,
    val scope: ToolScope,
    val publicScope: String?,
    val publicTools: Set<String>?,
    val messageId: String?,
) {
    companion object {
        fun of(context: ToolExecutionContext, account: String) = HeyboxCandidateScope(
            context.installationIdentity, account, context.sessionId, context.turnSequence, context.attemptId,
            context.executionId, context.scope, context.publicScopeId, context.publicAllowedToolIds?.toSet(),
            context.inputMessage?.messageId,
        )
    }
}

internal class HeyboxCandidateStore(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class Cached(val source: HeyboxReadSource, val target: HeyboxReadTarget)
    private data class Entry(
        var expires: Long,
        val targets: MutableMap<String, Cached>,
        val blocked: MutableSet<String>,
        val attempted: MutableMap<String, Boolean>,
        var rejected: Boolean = false,
    )
    private val entries = linkedMapOf<HeyboxCandidateScope, Entry>()

    @Synchronized fun record(
        scope: HeyboxCandidateScope,
        signed: HeyboxListing,
        guest: HeyboxListing,
        targets: List<HeyboxReadTarget>,
    ): List<HeyboxReadTarget> {
        if (signed.source != guest.source || !signed.visibilityScanComplete || !guest.visibilityScanComplete) {
            throw HeyboxReadFailure(HeyboxReadError.SCAN_LIMIT)
        }
        // Keep attempt history for the whole execution even when candidate metadata expires.
        entries.entries.removeAll { (key, value) ->
            (value.expires <= now() && value.attempted.isEmpty() && !value.rejected) ||
                (key.session == scope.session && key.turn < scope.turn)
        }
        if (entries.keys.any { it.session == scope.session && it.turn > scope.turn }) {
            throw HeyboxReadFailure(HeyboxReadError.INVALID)
        }
        if (scope !in entries && entries.size >= 64) throw HeyboxReadFailure(HeyboxReadError.SCAN_LIMIT)
        val entry = entries.getOrPut(scope) { Entry(now() + 120_000, linkedMapOf(), linkedSetOf(), linkedMapOf()) }
        if (entry.rejected) throw HeyboxReadFailure(HeyboxReadError.SCAN_LIMIT)
        if (entry.expires <= now()) entry.targets.clear()
        entry.expires = now() + 120_000
        val restricted = signed.restrictedUrls + guest.restrictedUrls +
            (signed.candidates + guest.candidates).filter { it.visibility == HeyboxVisibility.RESTRICTED }.map { it.url }
        entry.blocked.addAll(restricted.mapNotNull(HeyboxSite::post))
        if (entry.blocked.size > 512) reject(entry)
        entry.blocked.forEach { entry.targets.remove(it) }
        for (target in targets) {
            val url = target.candidate.url
            if (url in entry.blocked) continue
            val previous = entry.targets[url]
            if (previous != null && previous.target.expectedAuthor != target.expectedAuthor) {
                entry.targets.remove(url); entry.blocked.add(url)
            } else entry.targets[url] = Cached(signed.source, target)
        }
        if (entry.blocked.size > 512) reject(entry)
        while (entry.targets.size > 128) entry.targets.remove(entry.targets.keys.first())
        return targets.filter { entry.targets[it.candidate.url]?.target == it && it.candidate.url !in entry.attempted }
    }

    @Synchronized fun targets(scope: HeyboxCandidateScope, urls: List<String>): List<HeyboxReadTarget>? {
        val entry = entries[scope] ?: return null
        if (entry.expires <= now() || entry.rejected) return null
        return urls.map { entry.targets[it]?.target ?: return null }
    }

    @Synchronized fun begin(scope: HeyboxCandidateScope, url: String): Boolean {
        val entry = entries[scope] ?: return false
        if (entry.expires <= now() || entry.rejected || url !in entry.targets || url in entry.attempted) return false
        if (entry.attempted.size >= 128) throw HeyboxReadFailure(HeyboxReadError.SCAN_LIMIT)
        // Mark before navigation. Cancellation and failure must not cause an automatic re-read.
        entry.attempted[url] = false
        return true
    }

    @Synchronized fun finish(scope: HeyboxCandidateScope, url: String, success: Boolean) {
        val entry = entries[scope] ?: return
        if (url in entry.attempted) entry.attempted[url] = success
    }

    @Synchronized fun completedCount(scope: HeyboxCandidateScope): Int =
        entries[scope]?.attempted?.values?.count { it } ?: 0

    @Synchronized fun invalidate() { entries.values.forEach { it.targets.clear() } }
    @Synchronized fun clear() { entries.clear() }

    private fun reject(entry: Entry): Nothing {
        entry.rejected = true
        entry.targets.clear()
        entry.blocked.clear()
        throw HeyboxReadFailure(HeyboxReadError.SCAN_LIMIT)
    }
}
