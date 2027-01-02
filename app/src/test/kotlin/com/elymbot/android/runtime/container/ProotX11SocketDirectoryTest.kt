package com.elymbot.android.runtime.container

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProotX11SocketDirectoryTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun socketDirectoriesArePerLeaseAndSeparateFromGuestAndMarker() {
        val cache = temporaryFolder.newFolder("cache")
        val rootfs = temporaryFolder.newFolder("rootfs")
        assertTrue(File(rootfs, "tmp").mkdir())
        val first = ProotTemporaryDirectoryLease.create(cache)
        val second = ProotTemporaryDirectoryLease.create(cache)
        try {
            val firstSocket = prepareProotX11SocketDirectory(first.directory, rootfs)
            val secondSocket = prepareProotX11SocketDirectory(second.directory, rootfs)
            assertEquals(File(first.directory, "x"), firstSocket)
            assertEquals(File(second.directory, "x"), secondSocket)
            assertTrue(firstSocket.isDirectory && secondSocket.isDirectory)
            assertTrue(File(rootfs, "tmp/.X11-unix").isDirectory)
            assertFalse(File(firstSocket, ".active").exists())
            assertTrue(File(first.directory, ".active").isFile)
            assertTrue(File(second.directory, ".active").isFile)
        } finally {
            first.close()
            second.close()
            ProotTemporaryDirectoryCleaner.deleteOwnedDirectory(first.directory, cache)
            ProotTemporaryDirectoryCleaner.deleteOwnedDirectory(second.directory, cache)
        }
        assertFalse(first.directory.exists())
        assertFalse(second.directory.exists())
    }

    @Test
    fun rejectsOverlongUtf8SocketPathBeforeCreatingDirectories() {
        val rootfs = temporaryFolder.newFolder("rootfs")
        assertTrue(File(rootfs, "tmp").mkdir())
        val longLease = File(temporaryFolder.root, "界".repeat(50))
        assertTrue(longLease.mkdir())
        assertTrue(File(longLease, "x/X1").absolutePath.toByteArray(StandardCharsets.UTF_8).size > 107)
        val failure = runCatching { prepareProotX11SocketDirectory(longLease, rootfs) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(File(longLease, "x").exists())
        assertFalse(File(rootfs, "tmp/.X11-unix").exists())
    }

    @Test
    fun missingGuestTemporaryDirectoryFailsAndLeaseCanBeCleaned() {
        val cache = temporaryFolder.newFolder("cache")
        val rootfs = temporaryFolder.newFolder("rootfs")
        val lease = ProotTemporaryDirectoryLease.create(cache)
        try {
            assertTrue(runCatching { prepareProotX11SocketDirectory(lease.directory, rootfs) }.exceptionOrNull() is IOException)
        } finally {
            lease.close()
            ProotTemporaryDirectoryCleaner.deleteOwnedDirectory(lease.directory, cache)
        }
        assertFalse(lease.directory.exists())
    }
}
