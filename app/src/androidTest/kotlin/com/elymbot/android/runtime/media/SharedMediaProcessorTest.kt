package com.elymbot.android.runtime.media

import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.core.contract.ModelAudioFormat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

class SharedMediaProcessorTest {
    @Test
    fun documentsAreBoundedAndAuthorizationIsRechecked() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("t04-document-", ".txt", context.cacheDir)
        try {
            file.writeText("x".repeat(MediaProcessingLimits.TEXT_CHARS + 100))
            val request = MediaProcessingRequest(file, "text/plain", "sample.txt", SharedMediaKind.FILE)
            val result = SharedMediaProcessor.process(request, { true }) { _, _ -> error("Unexpected transcription") }
            assertEquals(MediaProcessingLimits.TEXT_CHARS, (result.parts.single() as MediaProjectionPart.Text).text.length)
            assertTrue(MediaProcessingIssue.TRUNCATED in result.issues)
            val denied = SharedMediaProcessor.process(request, { false }) { _, _ -> error("Unexpected transcription") }
            assertTrue(denied.parts.isEmpty())
            assertEquals(setOf(MediaProcessingIssue.UNAUTHORIZED), denied.issues)
        } finally {
            file.delete()
        }
    }

    @Test
    fun docxExtractsBodyTextAndRejectsDeclarations() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("t04-document-", ".docx", context.cacheDir)
        fun writeBody(body: String) {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("word/document.xml"))
                zip.write(body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        try {
            val request = MediaProcessingRequest(file, "application/octet-stream", "sample.docx", SharedMediaKind.FILE)
            writeBody("""<w:document xmlns:w="urn:test"><w:body><w:p><w:r><w:t>Sample &amp; &#65;</w:t><w:tab/><w:t>text</w:t></w:r></w:p></w:body></w:document>""")
            val result = SharedMediaProcessor.process(request, { true }) { _, _ -> error("Unexpected transcription") }
            assertEquals("Sample & A\ttext", (result.parts.single() as MediaProjectionPart.Text).text)
            writeBody("""<!DOCTYPE document [<!ENTITY x "hidden">]><document><t>&x;</t></document>""")
            val rejected = SharedMediaProcessor.process(request, { true }) { _, _ -> error("Unexpected transcription") }
            assertTrue(rejected.parts.isEmpty())
            assertTrue(MediaProcessingIssue.FAILED in rejected.issues)
        } finally {
            file.delete()
        }
    }

    @Test
    fun docxCountsParagraphSeparatorsOnlyBetweenContent() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("t04-docx-budget-", ".docx", context.cacheDir)
        fun writeBody(body: String) {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("word/document.xml"))
                zip.write("<document>$body</document>".toByteArray())
                zip.closeEntry()
            }
        }
        try {
            val request = MediaProcessingRequest(file, "application/octet-stream", "sample.docx",
                SharedMediaKind.FILE, maxTextChars = 3)
            writeBody("<p><t>abc</t></p>")
            val exact = SharedMediaProcessor.process(request, { true }) { _, _ -> error("Unexpected transcription") }
            assertEquals("abc", (exact.parts.single() as MediaProjectionPart.Text).text)
            assertFalse(MediaProcessingIssue.TRUNCATED in exact.issues)
            writeBody("<p><t>abc</t></p><p><t>d</t></p>")
            val longer = SharedMediaProcessor.process(request, { true }) { _, _ -> error("Unexpected transcription") }
            assertTrue(MediaProcessingIssue.TRUNCATED in longer.issues)
        } finally {
            file.delete()
        }
    }

    @Test
    fun pdfStopsBeforeRenderingAfterTextBudget() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 35)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("t04-pdf-budget-", ".pdf", context.cacheDir)
        try {
            val pdf = PdfDocument()
            try {
                val first = pdf.startPage(PdfDocument.PageInfo.Builder(200, 200, 1).create())
                first.canvas.drawText("abc", 20f, 40f, Paint().apply { textSize = 20f })
                pdf.finishPage(first)
                val second = pdf.startPage(PdfDocument.PageInfo.Builder(200, 200, 2).create())
                pdf.finishPage(second)
                file.outputStream().use(pdf::writeTo)
            } finally {
                pdf.close()
            }
            val result = SharedMediaProcessor.process(
                MediaProcessingRequest(file, "application/pdf", file.name, SharedMediaKind.FILE, maxTextChars = 1), { true },
            ) { _, _ -> error("Unexpected transcription") }
            assertTrue(result.parts.any { it is MediaProjectionPart.Text })
            assertFalse(result.parts.any { it is MediaProjectionPart.Frame })
            assertTrue(MediaProcessingIssue.TRUNCATED in result.issues)
        } finally {
            file.delete()
        }
    }

    @Test
    fun lowRateAudioIsResampledAndBudgetPreventsTranscription() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("t04-audio-", ".wav", context.cacheDir)
        try {
            val samples = 16_000
            val wav = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
            fun tag(value: String) { wav.put(value.toByteArray(Charsets.US_ASCII)) }
            tag("RIFF"); wav.putInt(36 + samples * 2); tag("WAVE"); tag("fmt ")
            wav.putInt(16); wav.putShort(1); wav.putShort(1); wav.putInt(8_000)
            wav.putInt(16_000); wav.putShort(2); wav.putShort(16)
            tag("data"); wav.putInt(samples * 2)
            repeat(samples) { wav.putShort((if (it % 20 < 10) 1000 else -1000).toShort()) }
            file.writeBytes(wav.array())
            val request = MediaProcessingRequest(file, "audio/wav", file.name, SharedMediaKind.AUDIO)
            var blocks = 0
            val result = SharedMediaProcessor.process(request, { true }) { bytes, _ ->
                val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals(16_000, data.getInt(24))
                assertTrue((bytes.size - 44) / 2 in 31_500..32_100)
                blocks++
                "Resampled"
            }
            assertEquals(1, blocks)
            assertTrue(result.parts.any { it is MediaProjectionPart.Text && it.text == "Resampled" })
            assertTrue(result.analyzedMillis in 1_900L..2_100L)
            val bounded = SharedMediaProcessor.process(request.copy(maxTextChars = 0), { true }) { _, _ ->
                error("Text budget exhausted")
            }
            assertTrue(MediaProcessingIssue.TRUNCATED in bounded.issues)
            val limited = SharedMediaProcessor.process(
                request.copy(range = MediaTimeRange(0, 2_000), maxAnalysisMs = 1_000), { true },
            ) { _, _ -> error("Explicit range exceeds remaining budget") }
            assertTrue(MediaProcessingIssue.RANGE_INVALID in limited.issues)
        } finally {
            file.delete()
        }
    }

    @Test
    fun transcriptionStopsOnFailureAndPreservesSuccessfulSilence() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("t04-silence-", ".wav", context.cacheDir)
        try {
            val samples = 8_000 * 61
            val wav = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
            fun tag(value: String) { wav.put(value.toByteArray(Charsets.US_ASCII)) }
            tag("RIFF"); wav.putInt(36 + samples * 2); tag("WAVE"); tag("fmt ")
            wav.putInt(16); wav.putShort(1); wav.putShort(1); wav.putInt(8_000)
            wav.putInt(16_000); wav.putShort(2); wav.putShort(16)
            tag("data"); wav.putInt(samples * 2)
            file.writeBytes(wav.array())
            val request = MediaProcessingRequest(file, "audio/wav", file.name, SharedMediaKind.AUDIO)
            var calls = 0
            val failed = SharedMediaProcessor.process(request, { true }) { _, _ -> calls++; null }
            assertEquals(1, calls)
            assertTrue(MediaProcessingIssue.TRANSCRIPT_UNAVAILABLE in failed.issues)
            calls = 0
            val exception = SharedMediaProcessor.process(request, { true }) { _, _ ->
                calls++
                throw IllegalStateException("Unavailable")
            }
            assertEquals(1, calls)
            assertTrue(MediaProcessingIssue.TRANSCRIPT_UNAVAILABLE in exception.issues)
            calls = 0
            val silent = SharedMediaProcessor.process(request, { true }) { _, _ -> calls++; "" }
            assertEquals(2, calls)
            assertFalse(MediaProcessingIssue.TRANSCRIPT_UNAVAILABLE in silent.issues)
            val platform = SharedMediaProcessor.process(
                request.copy(platformTranscript = "Untimed transcript", maxAnalysisMs = 1_000), { true },
            ) { _, _ -> error("An over-limit platform transcript must not trigger a model request") }
            assertTrue(platform.parts.isEmpty())
            assertTrue(MediaProcessingIssue.TRUNCATED in platform.issues)
            try {
                SharedMediaProcessor.process(request, { true }) { _, _ -> throw CancellationException("cancelled") }
                fail("Cancellation must propagate")
            } catch (_: CancellationException) {
                // Expected.
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun whitespaceAtTextBoundaryStillReportsTruncation() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("t04-text-", ".txt", context.cacheDir)
        try {
            file.writeText("abc def")
            val result = SharedMediaProcessor.process(
                MediaProcessingRequest(file, "text/plain", file.name, SharedMediaKind.FILE, maxTextChars = 3), { true },
            ) { _, _ -> error("Unexpected transcription") }
            assertEquals("abc", (result.parts.single() as MediaProjectionPart.Text).text)
            assertTrue(MediaProcessingIssue.TRUNCATED in result.issues)
            file.writeText("abc ")
            val whitespace = SharedMediaProcessor.process(
                MediaProcessingRequest(file, "text/plain", file.name, SharedMediaKind.FILE, maxTextChars = 3), { true },
            ) { _, _ -> error("Unexpected transcription") }
            assertTrue(MediaProcessingIssue.TRUNCATED in whitespace.issues)
        } finally {
            file.delete()
        }
    }

    @Test
    fun invalidAndOversizedInputsAreRejected() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("t04-budget-", ".bin", context.cacheDir)
        try {
            val request = MediaProcessingRequest(file, "application/octet-stream", "sample.bin", SharedMediaKind.FILE)
            suspend fun process() = SharedMediaProcessor.process(request, { true }) { _, _ -> error("Unexpected transcription") }
            assertTrue(MediaProcessingIssue.FAILED in process().issues)
            file.writeBytes(byteArrayOf(1, 2, 3))
            assertTrue(MediaProcessingIssue.UNSUPPORTED in process().issues)
            val invalid = SharedMediaProcessor.process(
                request.copy(kind = SharedMediaKind.AUDIO, range = MediaTimeRange(10_000, 5_000)), { true },
            ) { _, _ -> error("Unexpected transcription") }
            assertTrue(MediaProcessingIssue.RANGE_INVALID in invalid.issues)
            RandomAccessFile(file, "rw").use { it.setLength(MediaProcessingLimits.FILE_BYTES + 1) }
            assertTrue(MediaProcessingIssue.TOO_LARGE in process().issues)
            try {
                SharedMediaProcessor.process(request, { throw CancellationException("cancelled") }) { _, _ -> null }
                fail("Cancellation must propagate")
            } catch (_: CancellationException) {
                // Expected.
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun syntheticVideoProjectsRequestedInterval() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("t04MediaFixture") == "true")
        val file = File(instrumentation.targetContext.cacheDir, "t04-media-fixtures/colors-speech.mp4")
        assertTrue("Synthetic fixture must be staged in the target cache", file.isFile)
        var blocks = 0
        val result = SharedMediaProcessor.process(
            MediaProcessingRequest(file, "video/mp4", file.name, SharedMediaKind.VIDEO, MediaTimeRange(2_000, 4_000)),
            { true },
        ) { bytes, format ->
            assertEquals(ModelAudioFormat.WAV, format)
            assertTrue(bytes.size in 45..(4 * 1024 * 1024))
            assertEquals("RIFF", bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII))
            val wav = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(16_000, wav.getInt(24))
            val sampleCount = (bytes.size - 44) / 2
            assertTrue("Expected approximately two seconds of audio", sampleCount in 30_000..34_000)
            assertTrue("Expected non-silent PCM", (0 until sampleCount).any { kotlin.math.abs(wav.getShort(44 + it * 2).toInt()) > 100 })
            blocks++
            "Synthetic transcript"
        }
        val frames = result.parts.filterIsInstance<MediaProjectionPart.Frame>()
        assertTrue(frames.isNotEmpty())
        assertTrue(frames.size <= MediaProcessingLimits.VIDEO_FRAMES)
        assertTrue(frames.all { it.timeMs != null && it.timeMs in 2_000L until 4_000L })
        assertTrue(blocks > 0)
        assertTrue(result.parts.filterIsInstance<MediaProjectionPart.Text>().any {
            it.source == MediaProjectionSource.SUBTITLE && it.text.contains("Green square")
        })
        val frame = SharedMediaProcessor.readFrame(file, 3_000, null) { true }
        assertFalse(frame == null)
        assertEquals(3_000L, frame?.timeMs)
        val jpeg = requireNotNull(frame).bytes
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
        try {
            val color = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
            val red = android.graphics.Color.red(color)
            val green = android.graphics.Color.green(color)
            val blue = android.graphics.Color.blue(color)
            assertTrue("Expected green frame, got $red,$green,$blue", green > red + 50 && green > blue + 50)
        } finally {
            bitmap.recycle()
        }
        assertEquals(null, SharedMediaProcessor.readFrame(file, 3_000, null) { false })
        val limited = SharedMediaProcessor.process(
            MediaProcessingRequest(file, "video/mp4", file.name, SharedMediaKind.VIDEO,
                maxFrames = 2, maxAnalysisMs = 1_000), { true },
        ) { _, _ -> "Synthetic transcript" }
        assertTrue(limited.parts.filterIsInstance<MediaProjectionPart.Frame>().size <= 2)
        assertEquals(1_000L, limited.analyzedMillis)
        assertTrue(MediaProcessingIssue.TRUNCATED in limited.issues)
    }
}
