package com.elymbot.android.session

import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.ConversationEntity
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.MaterialArchive
import com.elymbot.android.data.MaterialArchiveKey
import com.elymbot.android.data.MaterialCategory
import com.elymbot.android.data.MaterialResult
import com.elymbot.android.data.SessionHistoryMessage
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.core.contract.AuthorizedHistoryMaterialReader
import com.elymbot.core.contract.AuthorizedPublicHistoryImageReader
import com.elymbot.core.contract.HistoryAttachmentInfo
import com.elymbot.core.contract.HistoryAttachmentKey
import com.elymbot.core.contract.HistoryAttachmentPage
import com.elymbot.core.contract.HistoryMaterialPage
import com.elymbot.core.contract.HistoryMaterialSession
import com.elymbot.core.contract.HistoryReadPage
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolScope
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Projects current history facts through the caller's live source and visibility boundary. */
internal class AppHistoryMaterialReader(
    private val base: AuthorizedPublicHistoryImageReader,
    private val history: JsonlSessionHistoryStore,
    private val archive: MaterialArchive,
    private val database: ElymBotDatabase,
    private val authorize: suspend (ToolExecutionContext) -> ToolPermissionSource?,
    private val documents: MaterialDocumentProjection,
) : AuthorizedPublicHistoryImageReader by base, AuthorizedHistoryMaterialReader {
    override suspend fun read(request: HistoryReadRequest): HistoryReadPage = base.read(request)

    override suspend fun listHistorySessions(context: ToolExecutionContext): List<HistoryMaterialSession> {
        val source = authorize(context) ?: return emptyList()
        if (source == ToolPermissionSource.SCHEDULED) return emptyList()
        val sessions = if (canCross(context, source)) {
            listOfNotNull(database.conversationDao().getMain()) + database.conversationDao().getAllDedicated()
        } else listOfNotNull(database.conversationDao().get(context.sessionId))
        if (authorize(context) != source) return emptyList()
        return sessions.sortedWith(compareByDescending<ConversationEntity> { it.lastActivityAt }
            .thenBy { it.id }).map { HistoryMaterialSession(it.id, it.title.takeIf {
                context.publicScopeId == null && source != ToolPermissionSource.PLATFORM_OTHER
            }) }
    }

    override suspend fun readHistoryMaterial(context: ToolExecutionContext, request: HistoryReadRequest): HistoryMaterialPage? {
        val source = authorize(context) ?: return null
        if (!canRead(context, source, request.sessionId) || request.visibilityScopeId != context.publicScopeId) return null
        val bound = upperBound(context, request.sessionId) ?: return null
        val revision = history.materialRevision(request.sessionId)
        val page = history.read(request.copy(upperBoundExclusive = bound, tokenBudget = request.tokenBudget.coerceIn(1, MAX_HISTORY_TOKENS),
            pageSize = request.pageSize.coerceIn(1, MAX_HISTORY_PAGE)))
        val attachments = mutableMapOf<String, List<HistoryAttachmentInfo>>()
        val counts = mutableMapOf<String, Int>()
        val records = page.records.mapNotNull { record ->
            val message = visibleMessage(context, request.sessionId, record.messageId, bound) ?: return@mapNotNull null
            if (message.turnSequence != record.turnSequence || !message.text.startsWith(record.text)) return@mapNotNull null
            if (source != ToolPermissionSource.SCHEDULED) {
                counts[record.messageId] = message.attachments.size
                attachments[record.messageId] = message.attachments.take(8).map { HistoryAttachmentInfo(it.id, it.mediaType, it.byteSize) }
            }
            record
        }
        if (authorize(context) != source || upperBound(context, request.sessionId) != bound ||
            history.materialRevision(request.sessionId) != revision) return null
        return HistoryMaterialPage(page.copy(records = records), bound, attachments, counts)
    }

    override suspend fun listHistoryAttachments(
        context: ToolExecutionContext, sessionId: String, messageId: String, offset: Int, limit: Int,
    ): HistoryAttachmentPage? {
        val source = authorize(context) ?: return null
        if (source == ToolPermissionSource.SCHEDULED || !canRead(context, source, sessionId) || offset !in 0..100_000 || limit !in 1..32) return null
        val bound = upperBound(context, sessionId) ?: return null
        val revision = history.materialRevision(sessionId)
        val attachments = visibleMessage(context, sessionId, messageId, bound)?.attachments ?: return null
        val page = attachments.drop(offset).take(limit).map { HistoryAttachmentInfo(it.id, it.mediaType, it.byteSize) }
        if (authorize(context) != source || upperBound(context, sessionId) != bound || history.materialRevision(sessionId) != revision) return null
        return HistoryAttachmentPage(page, (offset + page.size).takeIf { it < attachments.size })
    }

    override suspend fun readHistoryAttachment(context: ToolExecutionContext, key: HistoryAttachmentKey): ModelContentPart? {
        val source = authorize(context) ?: return null
        if (source == ToolPermissionSource.SCHEDULED || !canRead(context, source, key.sessionId)) return null
        val bound = upperBound(context, key.sessionId) ?: return null
        val revision = history.materialRevision(key.sessionId)
        val message = visibleMessage(context, key.sessionId, key.messageId, bound) ?: return null
        val attachment = message.attachments.singleOrNull { it.id == key.attachmentId } ?: return null
        val mime = attachment.mediaType.lowercase()
        val image = mime.matches(Regex("image/[a-z0-9.+-]{1,64}"))
        val text = mime.startsWith("text/") || mime in setOf("application/json", "application/xml", "application/x-ndjson")
        val archiveKey = MaterialArchiveKey(key.sessionId, MaterialCategory.ATTACHMENT, key.attachmentId, key.messageId)
        val label = (archive.inspect(archiveKey) as? MaterialResult.Success)?.value?.label.orEmpty()
        val document = mime == "application/pdf" || mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ||
            label.endsWith(".pdf", true) || label.endsWith(".docx", true)
        if (key.page != null && !document) return null
        val max = if (image) MAX_IMAGE_BYTES else if (document) MAX_DOCUMENT_BYTES else MAX_TEXT_BYTES
        if (!image && !text && !document) return ModelContentPart.Text("Attachment content is unavailable for this media type.")
        if (attachment.byteSize !in 1..max) return null
        suspend fun stillVisible(): Boolean {
            if (authorize(context) != source || upperBound(context, key.sessionId) != bound || history.materialRevision(key.sessionId) != revision) return false
            return visibleMessage(context, key.sessionId, key.messageId, bound)?.attachments
                ?.singleOrNull { it.id == key.attachmentId } == attachment
        }
        if (document) {
            val requestedPage = key.page
            if (requestedPage != null && mime != "application/pdf" && !label.endsWith(".pdf", true)) return null
            val projected = try {
                archive.read(archiveKey, MAX_DOCUMENT_BYTES, { stillVisible() }) { input ->
                    if (requestedPage != null) {
                        documents.page(input, requestedPage, ::stillVisible)?.let { ModelContentPart.Image(it.bytes, it.mediaType) }
                    } else {
                        val result = documents.project(input, label, mime, ::stillVisible) ?: return@read null
                        if (result.text.isNotEmpty()) ModelContentPart.Text(result.text)
                        else result.frames.firstOrNull()?.let { ModelContentPart.Image(it.bytes, it.mediaType) }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return null }
            return (projected as? MaterialResult.Success)?.value?.takeIf { stillVisible() }
        }
        val bytes = try {
            when (val result = archive.read(archiveKey,
                max, { stillVisible() }) { input -> withContext(Dispatchers.IO) { readBounded(input, max) } }) {
                is MaterialResult.Success -> result.value
                else -> return null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        if (!stillVisible() || bytes.size.toLong() != attachment.byteSize) return null
        return if (image) ModelContentPart.Image(bytes, mime) else try {
            val value = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            ModelContentPart.Text(value)
        } catch (_: Exception) { null }
    }

    private fun canCross(context: ToolExecutionContext, source: ToolPermissionSource): Boolean =
        context.scope == ToolScope.MAIN_SESSION && context.sessionId == "main" && context.publicScopeId == null &&
            source in setOf(ToolPermissionSource.APP_MAIN, ToolPermissionSource.PLATFORM_OWNER)

    private fun canRead(context: ToolExecutionContext, source: ToolPermissionSource, target: String): Boolean =
        target == context.sessionId || canCross(context, source)

    private suspend fun upperBound(context: ToolExecutionContext, session: String): Long? {
        val conversation = database.conversationDao().get(session)?.takeIf { it.historyRestoreCheckpointId == null } ?: return null
        if (session == context.sessionId) return context.historyUpperBoundExclusive
        val latest = database.turnDao().latest(session)
        return if (latest?.status == "RUNNING") minOf(conversation.nextTurnSequence, latest.sequence) else conversation.nextTurnSequence
    }

    private suspend fun visibleMessage(context: ToolExecutionContext, session: String, id: String, bound: Long): SessionHistoryMessage? =
        history.message(session, id)?.takeIf {
            it.category == "HISTORY" && it.historyVisible && it.role in setOf("USER", "ASSISTANT") &&
                it.turnSequence < bound && (context.publicScopeId == null || it.visibilityScopeId == context.publicScopeId)
        }

    private suspend fun readBounded(input: InputStream, limit: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size().toLong() + count > limit) throw IllegalArgumentException("Attachment exceeds limit")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private companion object {
        const val MAX_HISTORY_PAGE = 128
        const val MAX_HISTORY_TOKENS = 4_000
        const val MAX_TEXT_BYTES = 4L * 1024 * 1024
        const val MAX_IMAGE_BYTES = 12L * 1024 * 1024
        const val MAX_DOCUMENT_BYTES = 32L * 1024 * 1024
    }
}
