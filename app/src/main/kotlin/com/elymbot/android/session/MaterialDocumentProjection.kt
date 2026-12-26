package com.elymbot.android.session

import com.elymbot.android.runtime.media.MediaDocuments
import com.elymbot.android.runtime.media.MediaProcessingLimits
import com.elymbot.android.runtime.media.MediaProcessingRequest
import com.elymbot.android.runtime.media.MediaProjectionPart
import com.elymbot.android.runtime.media.SharedMediaKind
import com.elymbot.android.runtime.media.SharedMediaProcessor
import com.elymbot.android.runtime.media.requireMediaAccess
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Uses the existing local document projection. Temporary files never leave the private cache. */
internal class MaterialDocumentProjection(private val cache: File) {
    data class Projection(val text: String, val frames: List<MediaProjectionPart.Frame>, val truncated: Boolean) {
        val imagePages: List<Int> get() = frames.mapNotNull { it.page }
    }

    suspend fun project(input: InputStream, name: String, mime: String, authorized: suspend () -> Boolean): Projection? =
        withFile(input, authorized) { file ->
            val parts = mutableListOf<MediaProjectionPart>()
            val issues = mutableSetOf<com.elymbot.android.runtime.media.MediaProcessingIssue>()
            val text = StringBuilder()
            var truncated = false
            MediaDocuments.project(MediaProcessingRequest(file, mime, name, SharedMediaKind.FILE,
                maxTextChars = MediaProcessingLimits.TEXT_CHARS, maxFrames = 3), authorized,
                { value, _, _ -> if (value != null) {
                    val remaining = (MediaProcessingLimits.TEXT_CHARS - text.length).coerceAtLeast(0)
                    if (value.length > remaining) truncated = true
                    text.append(value.take(remaining))
                } },
                parts, issues)
            requireMediaAccess(authorized)
            Projection(text.toString(), parts.filterIsInstance<MediaProjectionPart.Frame>(), truncated || issues.isNotEmpty())
        }

    suspend fun page(input: InputStream, page: Int, authorized: suspend () -> Boolean): MediaProjectionPart.Frame? =
        withFile(input, authorized) { file -> SharedMediaProcessor.readFrame(file, null, page, authorized) }

    private suspend fun <T> withFile(input: InputStream, authorized: suspend () -> Boolean, block: suspend (File) -> T): T? =
        withContext(Dispatchers.IO) {
            var file: File? = null
            try {
                requireMediaAccess(authorized)
                val directory = File(cache, "material-projection")
                if (!directory.isDirectory && !directory.mkdirs()) return@withContext null
                val created = File.createTempFile("document-", ".tmp", directory)
                file = created
                created.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        requireMediaAccess(authorized)
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MediaProcessingLimits.FILE_BYTES) return@withContext null
                        output.write(buffer, 0, count)
                    }
                }
                requireMediaAccess(authorized)
                block(created)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } finally {
                file?.delete()
            }
        }
}
