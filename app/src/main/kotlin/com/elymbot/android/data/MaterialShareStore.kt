package com.elymbot.android.data

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A temporary read-only content URI. The UI grants it only to the chosen share target. */
data class MaterialShare(val uri: Uri, val displayName: String, val mimeType: String)

class MaterialShareFileProvider : FileProvider()

internal class MaterialShareStore(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.cacheDir, "material-shares")

    suspend fun prepare(
        name: String, mime: String, write: suspend (OutputStream) -> MaterialResult<Unit>,
    ): MaterialResult<MaterialShare> = withContext(Dispatchers.IO) {
        val directory = File(root, UUID.randomUUID().toString())
        val file = File(directory, MediaSpaceStore.safeName(name))
        try {
            prune()
            if (!directory.mkdirs()) return@withContext MaterialResult.Failed
            when (val result = file.outputStream().use { write(it) }) {
                is MaterialResult.Success -> {
                    val uri = FileProvider.getUriForFile(app, app.packageName + ".materials", file)
                    MaterialResult.Success(MaterialShare(uri, file.name, mime))
                }
                else -> {
                    file.delete()
                    directory.delete()
                    @Suppress("UNCHECKED_CAST")
                    (result as MaterialResult<MaterialShare>)
                }
            }
        } catch (cancelled: CancellationException) {
            file.delete(); directory.delete()
            throw cancelled
        } catch (_: Exception) {
            file.delete(); directory.delete()
            MaterialResult.Failed
        }
    }

    private fun prune() {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        root.listFiles()?.filter { it.isDirectory && it.lastModified() < cutoff &&
            runCatching { UUID.fromString(it.name) }.isSuccess }?.forEach { dir ->
            dir.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
            dir.delete()
        }
    }
}
