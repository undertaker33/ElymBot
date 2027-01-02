package com.elymbot.android.session

import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.ReplyMediaOption
import com.elymbot.core.contract.ReplyMediaSource
import com.elymbot.core.contract.ReplySubmissionContext
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal fun appReplyMediaRoute(sessionId: String) = com.elymbot.core.contract.MessageRoute("app", sessionId, actorId = "local-user")

internal data class ReplyMediaCandidate(val media: ResolvedReplyMedia, val source: ReplyMediaSource)

internal fun unquotedRequestProse(text: String): String =
    text.lineSequence().filterNot { it.trimStart().startsWith(">") }
        .joinToString("\n").take(4096)

/** Returns the user's explicit media-return clause, excluding quotations and other requests. */
internal fun requestedMediaClause(text: String): String? {
    val prose = unquotedRequestProse(text).replace(Regex("“[^”]*”|「[^」]*」|\"[^\"]*\""), "")
    val negation = Regex("不要|不用|无需|不必|不能|禁止|别(?:再|把|发|传|转)|不发|不想|不许|(?i)\\b(?:do not|don't|never|without)\\b")
    val reported = Regex("他说|她说|有人说|用户说|对方说|据说|转述|(?i)\\b(?:he said|she said|they said|someone said)\\b")
    if (negation.containsMatchIn(prose) || reported.containsMatchIn(prose)) return null
    val clauses = prose.split(Regex(
        "[。！？!?；;\\n]+|[，,]\\s*(?=(?:(?:并(?:且)?|然后|再)\\s*)?(?:请|麻烦|帮我|把|将|发|传|转|还给|please\\b|send\\b|return\\b|forward\\b))",
        RegexOption.IGNORE_CASE,
    )).map { it.trim().replace(Regex("^(?:并(?:且)?|然后)\\s*"), "") }.filter(String::isNotEmpty)
    val media = Regex("图片|照片|原图|那张|这张|视频|音频|语音|文件|文档|附件|这个|那个|它|(?i)\\b(?:image|photo|picture|video|audio|file|attachment|it)s?\\b")
    val imperative = Regex(
        "(?i)(?:^|[，。！？,!?\\n])\\s*(?:请|麻烦|帮我|你把|把|将|原图|这张|那张|图片|照片|视频|音频|语音|文件|文档|附件|发回来|发回|发给我|再发|传回来|还给我|please\\b|could you\\b|can you\\b|send\\b|return\\b|forward\\b)",
    )
    val actionPattern = Regex(
        "发回来|发回|发送|转发|再发|发给|发我|发过来|发一下|传给|传回来|还给|(?i)\\b(?:send|return|forward)\\b",
    )
    val question = Regex("了吗|了没|是否|有没有|什么|为什么|如何|怎么|解释|教程|方法|步骤|请问|已经|(?i)\\b(?:what|why|how|did you)\\b")
    val selfRecipient = Regex("^(?:我(?:$|[，。！？,!?\\s]|一下|看看|吧|好吗|谢谢|这里|这儿|发|传)|本人(?:$|[，。！？,!?\\s]))")
    var requested: String? = null
    for (clause in clauses) {
        if (!imperative.containsMatchIn(clause) || question.containsMatchIn(clause)) continue
        val action = actionPattern.findAll(clause).lastOrNull() ?: continue
        val verb = action.value
        val tail = clause.substring(action.range.last + 1).trimStart()
        if (verb.equals("send", true) || verb.equals("return", true) || verb.equals("forward", true)) {
            if (!Regex("(?i)^(?:me|the|this|that|my|an?|it|back)\\b").containsMatchIn(tail) ||
                Regex("(?i)\\bto\\s+(?!me\\b)").containsMatchIn(tail)) return null
        } else {
            val recipient = when {
                verb.endsWith("给") -> tail
                verb == "发我" -> "我$tail"
                else -> Regex("[给到至]").find(tail)?.let { tail.substring(it.range.last + 1).trimStart() }
            }
            if (recipient != null && !selfRecipient.containsMatchIn(recipient)) return null
        }
        if (media.containsMatchIn(clause)) requested = clause
    }
    return requested
}

internal fun requestsExistingMedia(text: String): Boolean = requestedMediaClause(text) != null

/** A missing quote is a host observation, independent of media transcription or download. */
internal fun needsMissingQuoteHint(
    text: String,
    hasReference: Boolean,
    hasInlineQuote: Boolean,
    hasCandidate: Boolean,
): Boolean {
    if (hasReference || hasInlineQuote || hasCandidate) return false
    val request = requestedMediaClause(text) ?: return false
    if (requestsPriorMedia(request)) return false
    return Regex("引用|(?i)\\b(?:quoted|referenced)\\b").containsMatchIn(request)
}

internal fun requestsPriorMedia(text: String): Boolean =
    Regex("刚才|刚刚|上一|上次|之前|历史|(?i)\\b(?:earlier|previous|last)\\b").containsMatchIn(unquotedRequestProse(text))

/** Tokens are short lived and are never persisted with the delivery. */
internal class AppReplyMediaAuthority(
    private val candidates: suspend (AgentExecutionKey) -> List<ReplyMediaCandidate>,
    private val submissionAuthorized: suspend (AgentExecutionKey) -> Boolean,
    private val available: suspend (ResolvedReplyMedia) -> Boolean,
) {
    private val secret = ByteArray(32).also(SecureRandom()::nextBytes)

    private fun token(key: AgentExecutionKey, candidate: ReplyMediaCandidate): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        val value = listOf(key.sessionId, key.executionId, key.attemptId, key.turnSequence.toString(),
            candidate.media.resource.resourceId).joinToString("\u0000")
        return mac.doFinal(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    suspend fun availableMedia(key: AgentExecutionKey): List<ReplyMediaOption> {
        if (!submissionAuthorized(key)) return emptyList()
        val values = candidates(key).distinctBy { it.media.resource.resourceId }.take(64)
        if (!submissionAuthorized(key)) return emptyList()
        return values.map { ReplyMediaOption(token(key, it), it.media.kind, it.media.resource.displayName, it.source) }
    }

    suspend fun resolveForSubmission(context: ReplySubmissionContext, token: String): ResolvedReplyMedia? {
        if (!token.matches(Regex("[A-Za-z0-9_-]{1,128}"))) return null
        val key = AgentExecutionKey(context.sessionId, context.executionId, context.attemptId, context.turnSequence)
        if (!submissionAuthorized(key)) return null
        val result = candidates(key).distinctBy { it.media.resource.resourceId }.take(64)
            .singleOrNull { token(key, it) == token }?.media ?: return null
        return result.takeIf { available(it) && submissionAuthorized(key) }
    }
}
