package com.elymbot.android.runtime.media

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Xml
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.ZipFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser

internal object MediaDocuments {
    private val textExtensions = setOf("txt", "md", "markdown", "csv", "json", "srt", "vtt", "log", "xml", "yaml", "yml")

    suspend fun project(
        request: MediaProcessingRequest,
        stillAuthorized: suspend () -> Boolean,
        addText: (String?, MediaProjectionSource, MediaTimeRange?) -> Unit,
        parts: MutableList<MediaProjectionPart>,
        issues: MutableSet<MediaProcessingIssue>,
    ) {
        val extension = request.displayName?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
            ?: request.file.extension.lowercase(Locale.ROOT)
        val mime = request.mediaType.substringBefore(';').trim().lowercase(Locale.ROOT)
        when {
            extension == "pdf" || mime == "application/pdf" -> pdf(request, stillAuthorized, addText, parts, issues)
            extension == "docx" || mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> {
                val text = docx(request, stillAuthorized)
                addText(text, MediaProjectionSource.DOCUMENT, null)
            }
            extension in textExtensions || mime.startsWith("text/") || mime == "application/json" -> {
                val text = request.file.inputStream().use { readText(it, request.maxTextChars, stillAuthorized) }
                if ('\u0000' in text) issues += MediaProcessingIssue.UNSUPPORTED
                else addText(text, MediaProjectionSource.DOCUMENT, null)
            }
            else -> issues += MediaProcessingIssue.UNSUPPORTED
        }
    }

    private suspend fun readText(input: InputStream, maxChars: Int, stillAuthorized: suspend () -> Boolean): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val reader = InputStreamReader(input, decoder)
        val result = StringBuilder()
        val buffer = CharArray(2048)
        val limit = maxChars.coerceIn(0, MediaProcessingLimits.TEXT_CHARS) + 2
        while (result.length < limit) {
            requireMediaAccess(stillAuthorized)
            val count = reader.read(buffer, 0, minOf(buffer.size, limit - result.length))
            if (count < 0) break
            result.append(buffer, 0, count)
        }
        return result.toString().removePrefix("\uFEFF")
    }

    private suspend fun docx(request: MediaProcessingRequest, stillAuthorized: suspend () -> Boolean): String {
        ZipFile(request.file).use { zip ->
            if (zip.size() > 4096) throw IllegalArgumentException("Document has too many entries")
            val entry = zip.getEntry("word/document.xml") ?: throw IllegalArgumentException("Document body missing")
            val limit = MediaProcessingLimits.FILE_BYTES
            if (entry.size > limit) throw IllegalArgumentException("Document body exceeds limit")
            BoundedDocumentInput(zip.getInputStream(entry), limit).use { input ->
                val parser = Xml.newPullParser()
                parser.setInput(input, null)
                val text = StringBuilder()
                val limitChars = request.maxTextChars.coerceIn(0, MediaProcessingLimits.TEXT_CHARS)
                var inText = false
                var paragraphBreak = false
                var tokens = 0
                fun appendContent(value: String) {
                    if (value.isEmpty()) return
                    if (paragraphBreak && text.isNotEmpty()) text.append('\n')
                    paragraphBreak = false
                    text.append(value.take(maxOf(0, limitChars + 1 - text.length)))
                }
                while (text.length <= limitChars) {
                    currentCoroutineContext().ensureActive()
                    if (tokens++ % 128 == 0) requireMediaAccess(stillAuthorized)
                    when (parser.nextToken()) {
                        XmlPullParser.END_DOCUMENT -> break
                        XmlPullParser.DOCDECL -> throw IllegalArgumentException("Document declarations are unsupported")
                        XmlPullParser.START_TAG -> when (parser.name.substringAfter(':')) {
                            "t" -> inText = true
                            "tab" -> appendContent("\t")
                            "br" -> appendContent("\n")
                        }
                        XmlPullParser.END_TAG -> when (parser.name.substringAfter(':')) {
                            "t" -> inText = false
                            "p" -> paragraphBreak = true
                        }
                        XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> if (inText) {
                            val value = parser.text ?: throw IllegalArgumentException("Unknown document entity")
                            appendContent(value)
                        }
                    }
                }
                return text.toString()
            }
        }
    }

    private suspend fun pdf(
        request: MediaProcessingRequest,
        stillAuthorized: suspend () -> Boolean,
        addText: (String?, MediaProjectionSource, MediaTimeRange?) -> Unit,
        parts: MutableList<MediaProjectionPart>,
        issues: MutableSet<MediaProcessingIssue>,
    ) {
        ParcelFileDescriptor.open(request.file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { pdf ->
                var chars = 0
                var rendered = 0
                val limitChars = request.maxTextChars.coerceIn(0, MediaProcessingLimits.TEXT_CHARS)
                val pages = minOf(pdf.pageCount, 64)
                if (pdf.pageCount > pages) issues += MediaProcessingIssue.TRUNCATED
                for (index in 0 until pages) {
                    if (chars >= limitChars) {
                        issues += MediaProcessingIssue.TRUNCATED
                        break
                    }
                    requireMediaAccess(stillAuthorized)
                    pdf.openPage(index).use { page ->
                        val text = if (Build.VERSION.SDK_INT >= 35) {
                            buildString {
                                for (item in page.textContents) {
                                    if (length > limitChars - chars) break
                                    if (isNotEmpty()) append('\n')
                                    append(item.text.take(maxOf(0, limitChars + 1 - chars - length)))
                                }
                            }
                        } else ""
                        if (text.length > limitChars - chars) issues += MediaProcessingIssue.TRUNCATED
                        if (text.isNotBlank()) {
                            val value = "Page ${index + 1}\n$text"
                            val available = limitChars + 1 - chars
                            if (available <= 0) {
                                issues += MediaProcessingIssue.TRUNCATED
                                return
                            }
                            val bounded = value.take(available)
                            addText(bounded, MediaProjectionSource.DOCUMENT, null)
                            chars += bounded.length
                        } else if (rendered < minOf(3, request.maxFrames.coerceAtLeast(0)) && page.width > 0 && page.height > 0) {
                            val scale = 1024.0 / maxOf(page.width, page.height)
                            val width = maxOf(1, (page.width * scale).toInt())
                            val height = maxOf(1, (page.height * scale).toInt())
                            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                            try {
                                bitmap.eraseColor(Color.WHITE)
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val output = java.io.ByteArrayOutputStream()
                                if (bitmap.compress(Bitmap.CompressFormat.JPEG, 80, output)) {
                                    parts += MediaProjectionPart.Frame(output.toByteArray(), "image/jpeg", page = index + 1)
                                    rendered++
                                }
                            } finally {
                                bitmap.recycle()
                            }
                        } else {
                            issues += MediaProcessingIssue.TRUNCATED
                        }
                    }
                    if (chars > limitChars) {
                        issues += MediaProcessingIssue.TRUNCATED
                        break
                    }
                }
            }
        }
    }

    private class BoundedDocumentInput(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var count = 0L
        private fun record(amount: Int) {
            if (amount > 0) {
                count += amount
                require(count <= limit) { "Document body exceeds limit" }
            }
        }
        override fun read(): Int = super.read().also { if (it >= 0) record(1) }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            `in`.read(buffer, offset, length).also(::record)
        override fun skip(n: Long): Long {
            val skipped = `in`.skip(n)
            count += skipped
            require(count <= limit) { "Document body exceeds limit" }
            return skipped
        }
    }
}
