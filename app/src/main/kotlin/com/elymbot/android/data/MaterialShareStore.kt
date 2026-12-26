package com.elymbot.android.data

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** A temporary read-only content URI. The UI grants it only to the chosen share target. */
data class MaterialShare(val uri: Uri, val displayName: String, val mimeType: String)

class MaterialShareFileProvider : FileProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (!MaterialVideoUris.isVideoUri(uri)) {
            return super.openFile(uri, mode) ?: throw FileNotFoundException("File unavailable")
        }
        if (mode != "r") throw FileNotFoundException("Read access only")
        return MaterialVideoUris.open(uri)
    }

    override fun getType(uri: Uri): String? = if (MaterialVideoUris.isVideoUri(uri)) {
        MaterialVideoUris.metadata(uri)?.mimeType
    } else super.getType(uri)

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor {
        if (!MaterialVideoUris.isVideoUri(uri)) return super.query(uri, projection, selection, selectionArgs, sortOrder)
        val columns = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            .filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }.toTypedArray()
        val cursor = MatrixCursor(columns, 1)
        val item = MaterialVideoUris.metadata(uri) ?: return cursor
        cursor.addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) item.displayName else item.size })
        return cursor
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        if (MaterialVideoUris.isVideoUri(uri)) throw SecurityException("Read access only")
        return super.delete(uri, selection, selectionArgs)
    }
}

/** Short lived, process local grants for single videos. Every open rechecks the original document. */
internal object MaterialVideoUris {
    private const val PATH = "video"
    private const val LIFETIME_MS = 10 * 60 * 1000L
    private const val MAX_GRANTS = 32

    data class Metadata(val displayName: String, val mimeType: String, val size: Long?)
    private data class Grant(
        val uri: Uri, val metadata: Metadata, val expires: Long,
        val validate: suspend () -> Unit, val open: suspend () -> ParcelFileDescriptor,
    )

    private val grants = LinkedHashMap<Uri, Grant>()
    private var generation = 0L

    fun isVideoUri(uri: Uri): Boolean = uri.pathSegments.firstOrNull() == PATH

    @Synchronized fun generation(): Long = generation

    @Synchronized fun revokeAll() {
        generation++
        grants.clear()
    }

    @Synchronized fun issue(
        context: Context, expectedGeneration: Long, metadata: Metadata,
        validate: suspend () -> Unit, open: suspend () -> ParcelFileDescriptor,
    ): MaterialShare? {
        if (generation != expectedGeneration) return null
        val now = SystemClock.elapsedRealtime()
        grants.entries.removeAll { it.value.expires <= now }
        while (grants.size >= MAX_GRANTS) grants.remove(grants.keys.first())
        val uri = Uri.Builder().scheme("content").authority(context.packageName + ".materials")
            .appendPath(PATH).appendPath(UUID.randomUUID().toString()).build()
        grants[uri] = Grant(uri, metadata, now + LIFETIME_MS, validate, open)
        return MaterialShare(uri, metadata.displayName, metadata.mimeType)
    }

    @Synchronized private fun grant(uri: Uri): Grant? {
        val grant = grants[uri] ?: return null
        if (grant.expires <= SystemClock.elapsedRealtime()) {
            grants.remove(uri)
            return null
        }
        return grant
    }

    @Synchronized private fun stillGranted(grant: Grant): Boolean = grant(grant.uri) === grant

    @Synchronized private fun revoke(uri: Uri) { grants.remove(uri) }

    fun metadata(uri: Uri): Metadata? {
        val grant = grant(uri) ?: return null
        return try {
            runBlocking(Dispatchers.IO) { grant.validate() }
            grant.metadata.takeIf { stillGranted(grant) }
        } catch (_: Exception) {
            revoke(uri)
            null
        }
    }

    fun open(uri: Uri): ParcelFileDescriptor {
        val grant = grant(uri) ?: throw FileNotFoundException("Video access unavailable")
        try {
            val descriptor = runBlocking(Dispatchers.IO) { grant.open() }
            if (!stillGranted(grant)) {
                descriptor.close()
                throw FileNotFoundException("Video access expired")
            }
            return descriptor
        } catch (_: Exception) {
            revoke(uri)
            throw FileNotFoundException("Video access unavailable")
        }
    }
}

internal fun materialVideoMimeType(mime: String, name: String): String? {
    val normalized = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
    if (normalized.startsWith("video/") && normalized != "video/*" && normalized.length > 6) return normalized
    return when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "mp4" -> "video/mp4"
        "m4v" -> "video/x-m4v"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        "3gp" -> "video/3gpp"
        else -> null
    }
}

/** Bounded samples from the same read-only descriptor without changing its position. */
internal fun materialVideoFingerprint(descriptor: ParcelFileDescriptor): String {
    val size = descriptor.statSize
    if (size < 0) throw FileNotFoundException("Video descriptor is not seekable")
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(size.toString().toByteArray())
    val buffer = ByteArray(32 * 1024)
    fun sample(start: Long, length: Long) {
        var offset = 0L
        while (offset < length) {
            val count = Os.pread(descriptor.fileDescriptor, buffer, 0, minOf(buffer.size.toLong(), length - offset).toInt(), start + offset)
            if (count <= 0) throw FileNotFoundException("Video descriptor changed")
            digest.update(buffer, 0, count)
            offset += count
        }
    }
    val length = minOf(size, buffer.size.toLong())
    sample(0, length)
    if (size > length) sample(size - length, length)
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** Version of the actual seekable file, independent of the document provider's metadata. */
internal data class MaterialVideoVersion(
    val device: Long, val inode: Long, val size: Long,
    val changedSeconds: Long, val changedNanos: Long?, val modifiedSeconds: Long, val modifiedNanos: Long?,
)

internal data class MaterialVideoStamp(val version: MaterialVideoVersion, val sample: String)

@Suppress("DEPRECATION")
internal fun materialVideoVersion(descriptor: ParcelFileDescriptor): MaterialVideoVersion {
    val stat = Os.fstat(descriptor.fileDescriptor)
    if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_ino == 0L || stat.st_size < 0) {
        throw FileNotFoundException("Video descriptor has no stable file identity")
    }
    return if (Build.VERSION.SDK_INT >= 27) {
        MaterialVideoVersion(stat.st_dev, stat.st_ino, stat.st_size,
            stat.st_ctim.tv_sec, stat.st_ctim.tv_nsec, stat.st_mtim.tv_sec, stat.st_mtim.tv_nsec)
    } else {
        MaterialVideoVersion(stat.st_dev, stat.st_ino, stat.st_size, stat.st_ctime, null, stat.st_mtime, null)
    }
}

/** Honor a preexisting full content fingerprint when the caller supplied one. */
internal suspend fun materialVideoContentFingerprint(descriptor: ParcelFileDescriptor, limit: Long): String {
    val size = descriptor.statSize
    if (size < 0 || size > limit) throw FileNotFoundException("Video exceeds fingerprint budget")
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var offset = 0L
    while (offset < size) {
        currentCoroutineContext().ensureActive()
        val count = Os.pread(descriptor.fileDescriptor, buffer, 0, minOf(buffer.size.toLong(), size - offset).toInt(), offset)
        if (count <= 0) throw FileNotFoundException("Video descriptor changed")
        digest.update(buffer, 0, count)
        offset += count
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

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
