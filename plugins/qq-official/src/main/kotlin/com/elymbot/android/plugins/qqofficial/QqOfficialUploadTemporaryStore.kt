package com.elymbot.android.plugins.qqofficial

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Owns only short-lived files created for one outbound media operation. */
internal class QqOfficialUploadTemporaryStore(dataDirectory: File) {
    private val dataRoot = dataDirectory.canonicalFile
    private val root = File(dataRoot, TEMP_DIRECTORY_NAME)

    @Synchronized
    fun create(): File {
        check(root.isDirectory || root.mkdirs())
        check(Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS))
        check(root.canonicalFile.parentFile == dataRoot)
        return File.createTempFile(TEMP_PREFIX, ".bin", root)
    }

    @Synchronized
    fun delete(file: File) {
        if (!belongsToStore(file)) return
        Files.deleteIfExists(file.toPath())
    }

    @Synchronized
    fun cleanup() {
        val directory = root.canonicalFile
        if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS) || root.canonicalFile != directory) return
        root.listFiles()?.forEach { file -> if (belongsToStore(file)) Files.deleteIfExists(file.toPath()) }
        if (root.listFiles()?.isEmpty() == true) root.delete()
    }

    private fun belongsToStore(file: File): Boolean = try {
        file.name.startsWith(TEMP_PREFIX) && file.canonicalFile.parentFile == root.canonicalFile &&
            Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)
    } catch (_: Exception) {
        false
    }

    private companion object {
        const val TEMP_DIRECTORY_NAME = "qq-official-upload-temp"
        const val TEMP_PREFIX = "upload-"
    }
}
