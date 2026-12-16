package com.elymbot.android.runtime.pluginpackage

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginOwnedDirectoryCleanerTest {
    private lateinit var fixture: File
    private lateinit var cleaner: PluginOwnedDirectoryCleaner

    @Before
    fun setUp() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        fixture = Files.createTempDirectory(cache.toPath(), "plugin-cleaner-test-").toFile().canonicalFile
        cleaner = PluginOwnedDirectoryCleaner(fixture)
    }

    @After
    fun tearDown() {
        if (!::fixture.isInitialized) return
        Files.walkFileTree(fixture.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.setPosixFilePermissions(dir, Files.getPosixFilePermissions(dir) + OWNER_ACCESS)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, failure: java.io.IOException?): FileVisitResult {
                if (failure != null) throw failure
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    @Test
    fun packageRemovalDoesNotFollowLinksOrRemoveRetainedData() {
        val packageDirectory = File(fixture, "plugin-packages/installed/alpha/$PACKAGE_ID").apply { mkdirs() }
        val rootfs = File(packageDirectory, "rootfs/bin").apply { mkdirs() }
        File(rootfs, "tool").writeText("owned")
        val other = File(fixture, "plugin-packages/data/beta").apply { mkdirs() }
        val sentinel = File(other, "keep").apply { writeText("other") }
        val retained = File(fixture, "plugin-packages/data/alpha").apply { mkdirs() }
        File(retained, "keep").writeText("retained")
        val permissions = Files.getPosixFilePermissions(other.toPath())
        Files.createSymbolicLink(File(rootfs, "other").toPath(), other.toPath())
        Files.createSymbolicLink(File(rootfs, "broken").toPath(), File(fixture, "missing").toPath())
        Files.setPosixFilePermissions(rootfs.toPath(), setOf(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE,
        ))

        assertTrue(cleaner.deletePackage("alpha", PACKAGE_ID, packageDirectory))
        assertFalse(packageDirectory.exists())
        assertEquals("other", sentinel.readText())
        assertEquals(permissions, Files.getPosixFilePermissions(other.toPath()))
        assertEquals("retained", File(retained, "keep").readText())
        assertTrue(cleaner.deleteData("alpha"))
        assertFalse(retained.exists())
        assertTrue(sentinel.isFile)
        assertTrue(cleaner.deleteData("alpha"))
    }

    @Test
    fun rejectsRedirectedRootsAndMismatchedOwnership() {
        val other = File(fixture, "outside").apply { mkdirs() }
        val sentinel = File(other, "keep").apply { writeText("other") }
        val data = File(fixture, "plugin-packages/data").apply { mkdirs() }
        Files.createSymbolicLink(File(data, "alpha").toPath(), other.toPath())
        assertFalse(cleaner.deleteData("alpha"))
        assertFalse(cleaner.deleteData("../outside"))

        val packageDirectory = File(fixture, "plugin-packages/installed/alpha/$PACKAGE_ID").apply { mkdirs() }
        assertFalse(cleaner.deletePackage("alpha", PACKAGE_ID, other))
        assertFalse(cleaner.deletePackage("beta", PACKAGE_ID, packageDirectory))
        assertTrue(packageDirectory.isDirectory)
        assertEquals("other", sentinel.readText())
    }

    @Test
    fun rejectsLinkedAncestor() {
        val other = File(fixture, "outside").apply { mkdirs() }
        val alpha = File(other, "alpha").apply { mkdirs() }
        File(alpha, "keep").writeText("other")
        val packages = File(fixture, "plugin-packages").apply { mkdirs() }
        Files.createSymbolicLink(File(packages, "data").toPath(), other.toPath())
        assertFalse(cleaner.deleteData("alpha"))
        assertEquals("other", File(alpha, "keep").readText())
    }

    @Test
    fun removesEmptyAndNonemptyUnreadableDirectoriesWithoutFollowingLinks() {
        val data = File(fixture, "plugin-packages/data/alpha").apply { mkdirs() }
        val rootfs = File(data, "runtime/rootfs").apply { mkdirs() }
        val empty = File(rootfs, "empty").apply { mkdir() }
        val unreadable = File(rootfs, "unreadable").apply { mkdir() }
        val outside = File(fixture, "outside").apply { mkdir() }
        val sentinel = File(outside, "keep").apply { writeText("other") }
        File(unreadable, "owned").writeText("owned")
        Files.createSymbolicLink(File(unreadable, "outside").toPath(), outside.toPath())
        Files.setPosixFilePermissions(empty.toPath(), emptySet())
        Files.setPosixFilePermissions(unreadable.toPath(), emptySet())
        try {
            assertTrue(cleaner.deleteData("alpha"))
            assertFalse(data.exists())
            assertEquals("other", sentinel.readText())
        } finally {
            for (directory in listOf(empty, unreadable)) {
                if (directory.exists()) Files.setPosixFilePermissions(directory.toPath(), OWNER_ACCESS)
            }
        }
    }

    private companion object {
        const val PACKAGE_ID = "12345678-1234-1234-1234-123456789abc"
        val OWNER_ACCESS = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
    }
}
