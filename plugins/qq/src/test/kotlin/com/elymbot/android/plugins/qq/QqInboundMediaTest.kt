package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformMediaReadResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QqInboundMediaTest {
    @Test
    fun copiesSafeRootfsFileBeforeCallingImageResolver() = runBlocking {
        withAssets { directory, assets ->
            val payload = byteArrayOf(1, 2, 3, 4)
            File(directory, "runtime/rootfs/ubuntu/root/media/photo.png").apply {
                checkNotNull(parentFile).mkdirs()
                writeBytes(payload)
            }
            val output = ByteArrayOutputStream()
            var resolverCalls = 0

            val result = assets.copyMedia(
                source = mediaSource(fileToken = "/root/media/photo.png", downloadUrl = "https://127.0.0.1/image"),
                destination = output,
                maxBytes = 16,
            ) {
                resolverCalls += 1
                null
            }

            assertEquals(PlatformMediaReadResult.Copied("image/png", payload.size.toLong(), "photo.png"), result)
            assertArrayEquals(payload, output.toByteArray())
            assertEquals(0, resolverCalls)
        }
    }

    @Test
    fun resolvesImageThroughOneBotGetImageFilePathAndHonorsByteLimit() = runBlocking {
        withAssets { directory, assets ->
            val payload = ByteArray(32) { it.toByte() }
            File(directory, "runtime/rootfs/ubuntu/root/cache/from-get-image.jpg").apply {
                checkNotNull(parentFile).mkdirs()
                writeBytes(payload)
            }
            val output = ByteArrayOutputStream()
            var resolverCalls = 0

            val result = assets.copyMedia(
                source = mediaSource(fileToken = "onebot-image-token"),
                destination = output,
                maxBytes = 31,
            ) {
                resolverCalls += 1
                mediaSource(fileToken = "file:///root/cache/from-get-image.jpg")
            }

            assertEquals(PlatformMediaReadResult.TooLarge, result)
            assertTrue(output.size() == 0)
            assertEquals(1, resolverCalls)
        }
    }

    @Test
    fun deniesHttpPrivateAndCredentialBearingImageUrlsWithoutWritingBytes() = runBlocking {
        withAssets { _, assets ->
            val urls = listOf(
                "http://8.8.8.8/image.png",
                "https://127.0.0.1/image.png",
                "https://10.0.0.1/image.png",
                "https://user@example.com/image.png",
            )
            urls.forEach { url ->
                val output = ByteArrayOutputStream()
                val result = assets.copyMedia(
                    source = mediaSource(fileToken = null, downloadUrl = url),
                    destination = output,
                    maxBytes = 128,
                ) { null }

                assertEquals("Rejected $url", PlatformMediaReadResult.Unsupported, result)
                assertTrue(output.size() == 0)
            }
        }
    }

    @Test
    fun rejectsTraversalAndNonPublicResolvedAddresses() = runBlocking {
        withAssets { _, assets ->
            val output = ByteArrayOutputStream()
            val result = assets.copyMedia(
                source = mediaSource(fileToken = "/root/../etc/passwd"),
                destination = output,
                maxBytes = 128,
            ) { null }
            assertEquals(PlatformMediaReadResult.NotFound, result)
            assertTrue(output.size() == 0)

            assertTrue(QqMediaDownloader.isPublicQqMediaAddress(java.net.InetAddress.getByName("8.8.8.8")))
            listOf(
                "0.0.0.0",
                "10.0.0.1",
                "100.64.0.1",
                "127.0.0.1",
                "169.254.1.1",
                "192.0.2.1",
                "192.168.1.1",
                "224.0.0.1",
                "::1",
                "fd00::1",
                "2001:db8::1",
            ).forEach { address ->
                assertFalse(
                    "Allowed non-public address $address",
                    QqMediaDownloader.isPublicQqMediaAddress(java.net.InetAddress.getByName(address)),
                )
            }
            assertTrue(QqMediaDownloader.isPublicQqMediaAddress(java.net.InetAddress.getByName("2001:4860:4860::8888")))
        }
    }

    @Test
    fun rejectsRuntimeSecretsEvenWhenPresentedAsAnAttachment() = runBlocking {
        withAssets { directory, assets ->
            File(directory, "runtime/rootfs/ubuntu/root/.elymbot/runtime/config/runtime-secrets.env").apply {
                checkNotNull(parentFile).mkdirs()
                writeText("synthetic")
            }
            val output = ByteArrayOutputStream()
            val result = assets.copyMedia(
                mediaSource(fileToken = "/root/.elymbot/runtime/config/runtime-secrets.env").copy(segmentType = "file"),
                output,
                128,
            ) { null }
            assertEquals(PlatformMediaReadResult.NotFound, result)
            assertEquals(0, output.size())
        }
    }

    private suspend fun withAssets(block: suspend (File, QqRuntimeAssets) -> Unit) {
        val directory = Files.createTempDirectory("qq-inbound-media-test").toFile()
        try {
            val assets = QqRuntimeAssets(directory, checkNotNull(javaClass.classLoader))
            File(directory, "runtime/rootfs/ubuntu").mkdirs()
            block(directory, assets)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun mediaSource(
        fileToken: String?,
        downloadUrl: String? = null,
    ) = OneBotMediaSource(
        resourceId = "qq:1000:2000:0",
        segmentType = "image",
        fileToken = fileToken,
        downloadUrl = downloadUrl,
        displayName = "photo.png",
    )
}
