package com.elymbot.android.session

import android.graphics.pdf.PdfDocument
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MaterialDocumentProjectionTest {
    @Test fun documentsUseLocalProjectionAndRemoveTemporaryFiles() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cache = File(context.cacheDir, "projection-test-${System.nanoTime()}").apply { mkdirs() }
        val projection = MaterialDocumentProjection(cache)
        val docx = ByteArrayOutputStream().also { output -> ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write("<document><p><t>Local document</t></p></document>".toByteArray())
            zip.closeEntry()
        } }.toByteArray()
        try {
            val result = projection.project(docx.inputStream(), "sample.docx", "application/octet-stream") { true }
            assertEquals("Local document", result?.text)
            assertNull(projection.project(docx.inputStream(), "sample.docx", "application/octet-stream") { false })
            val pdf = PdfDocument()
            try {
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(200, 200, 1).create())
                pdf.finishPage(page)
                val bytes = ByteArrayOutputStream().also(pdf::writeTo).toByteArray()
                val frame = projection.page(bytes.inputStream(), 1) { true }
                assertNotNull(frame)
                assertTrue(requireNotNull(frame).bytes.isNotEmpty())
                assertNull(projection.page(bytes.inputStream(), 1) { false })
            } finally { pdf.close() }
            assertTrue(cache.walkTopDown().none { it.isFile })
        } finally { cache.deleteRecursively() }
    }
}
