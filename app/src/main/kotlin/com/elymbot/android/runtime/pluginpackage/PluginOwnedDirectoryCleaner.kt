package com.elymbot.android.runtime.pluginpackage

import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException

/** Deletes only the selected installation or its explicitly requested data directory. */
internal class PluginOwnedDirectoryCleaner(private val filesDirectory: File) {
    fun deletePackage(pluginId: String, packageId: String, recordedDirectory: File): Boolean {
        if (!PLUGIN_ID.matches(pluginId) || !PACKAGE_ID.matches(packageId)) return false
        val parts = listOf("plugin-packages", "installed", pluginId, packageId)
        val expected = try {
            parts.fold(filesDirectory.canonicalFile) { parent, name -> File(parent, name) }
        } catch (_: IOException) {
            return false
        }
        if (recordedDirectory.absoluteFile.normalize() != expected) return false
        return deleteDirectory(parts)
    }

    fun deleteData(pluginId: String): Boolean {
        if (!PLUGIN_ID.matches(pluginId)) return false
        return deleteDirectory(listOf("plugin-packages", "data", pluginId))
    }

    fun deleteInstallationData(pluginId: String, installationId: String): Boolean {
        if (!PLUGIN_ID.matches(pluginId) || !PACKAGE_ID.matches(installationId)) return false
        return deleteDirectory(listOf("plugin-packages", "data", pluginId, installationId))
    }

    private fun deleteDirectory(parts: List<String>): Boolean = try {
        withDirectory(filesDirectory.canonicalPath) { root ->
            deleteRelative(root, parts, 0)
        }
        true
    } catch (_: Exception) {
        false
    }

    private fun deleteRelative(parent: String, parts: List<String>, index: Int) {
        val path = "$parent/${parts[index]}"
        val stat = try {
            Os.lstat(path)
        } catch (failure: ErrnoException) {
            if (failure.errno == OsConstants.ENOENT) return
            throw failure
        }
        if (!OsConstants.S_ISDIR(stat.st_mode)) throw IOException("Plugin directory is invalid")
        if (index < parts.lastIndex) {
            withDirectory(path) { child -> deleteRelative(child, parts, index + 1) }
        } else {
            removeDirectory(parent, parts[index])
        }
    }

    private fun removeDirectory(parent: String, name: String) {
        val path = "$parent/$name"
        // Empty directories can be removed without opening or changing their permissions.
        try {
            Os.remove(path)
            return
        } catch (failure: ErrnoException) {
            if (failure.errno != OsConstants.ENOTEMPTY && failure.errno != OsConstants.EEXIST) throw failure
        }
        withDirectory(path) { directory ->
            val stat = Os.stat(directory)
            if (stat.st_uid != Process.myUid()) throw IOException("Plugin directory is not owned by the app")
            // The proc descriptor pins the directory even when its original name is replaced.
            Os.chmod(directory, stat.st_mode or OWNER_ACCESS)
            val names = File(directory).list() ?: throw IOException("Plugin directory could not be read")
            for (child in names) {
                val childStat = Os.lstat("$directory/$child")
                if (OsConstants.S_ISDIR(childStat.st_mode)) removeDirectory(directory, child)
                else Os.remove("$directory/$child")
            }
        }
        Os.remove(path)
    }

    private fun <T> withDirectory(path: String, action: (String) -> T): T {
        // O_PATH permits opening an unreadable directory. O_NOFOLLOW opens a link
        // itself, which the descriptor's type check rejects before using it.
        val descriptor = Os.open(path, O_PATH or OsConstants.O_NOFOLLOW, 0)
        try {
            val actual = Os.fstat(descriptor)
            if (!OsConstants.S_ISDIR(actual.st_mode)) throw IOException("Plugin directory is invalid")
            ParcelFileDescriptor.dup(descriptor).use { pinned ->
                val procPath = "/proc/self/fd/${pinned.fd}"
                val viaProc = Os.stat(procPath)
                if (actual.st_dev != viaProc.st_dev || actual.st_ino != viaProc.st_ino) {
                    throw IOException("Plugin directory handle is invalid")
                }
                return action(procPath)
            }
        } finally {
            Os.close(descriptor)
        }
    }

    private companion object {
        // Linux O_PATH, available on Android kernels. It is not exposed by OsConstants.
        const val O_PATH = 0x200000
        const val OWNER_ACCESS = 0x1c0
        val PLUGIN_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
        val PACKAGE_ID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    }
}
