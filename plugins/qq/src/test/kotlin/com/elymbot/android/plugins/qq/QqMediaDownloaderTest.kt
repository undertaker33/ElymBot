package com.elymbot.android.plugins.qq

import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QqMediaDownloaderTest {
    @Test
    fun allowsObservedTencentMediaHostsOnlyWhenAllResolvedAddressesArePublic() {
        val publicAddress = InetAddress.getByName("8.8.8.8")
        val privateAddress = InetAddress.getByName("10.1.2.3")
        val observedUrls = listOf(
            "https://gchat.qpic.cn/download?fileid=x&rkey=y",
            "https://multimedia.nt.qq.com.cn/download?fileid=x&rkey=y",
        )

        observedUrls.forEach { url ->
            assertTrue(QqMediaDownloader.isAllowedMediaUriForResolvedAddresses(url, listOf(publicAddress)))
            assertFalse(QqMediaDownloader.isAllowedMediaUriForResolvedAddresses(url, listOf(privateAddress)))
            assertFalse(
                QqMediaDownloader.isAllowedMediaUriForResolvedAddresses(url, listOf(publicAddress, privateAddress)),
            )
        }
        assertFalse(
            QqMediaDownloader.isAllowedMediaUriForResolvedAddresses(
                "https://media.example.test/image.png",
                listOf(publicAddress),
            ),
        )
    }

    @Test
    fun limitsContentLengthChunkedBodiesAndTrailerBytes() {
        val declaredTooLarge = "HTTP/1.1 200 OK\r\nContent-Length: 5\r\nContent-Type: image/png\r\n\r\n"
        assertTrue(
            QqMediaDownloader.parseHttpResponse(declaredTooLarge.byteInput(), maxBytes = 4) ===
                QqMediaDownloader.MediaHttpResponse.TooLarge,
        )

        val chunkedTooLarge = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n"
        assertTrue(
            QqMediaDownloader.parseHttpResponse(chunkedTooLarge.byteInput(), maxBytes = 4) ===
                QqMediaDownloader.MediaHttpResponse.TooLarge,
        )

        val oversizedTrailers = buildString {
            append("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n")
            repeat(5) { append("X-Test: ").append("a".repeat(7_000)).append("\r\n") }
            append("\r\n")
        }
        assertTrue(
            QqMediaDownloader.parseHttpResponse(oversizedTrailers.byteInput(), maxBytes = 4) ===
                QqMediaDownloader.MediaHttpResponse.Failed,
        )
    }

    @Test
    fun parsesRedirectsAndRejectsCrossOriginOrDowngradeTargets() {
        val redirect = "HTTP/1.1 302 Found\r\nLocation: /fresh-image\r\n\r\n"
        val parsed = QqMediaDownloader.parseHttpResponse(redirect.byteInput(), maxBytes = 64)
        assertEquals(QqMediaDownloader.MediaHttpResponse.Redirect("/fresh-image"), parsed)

        val current = "https://gchat.qpic.cn/download?fileid=x&rkey=y"
        assertTrue(QqMediaDownloader.isAllowedMediaRedirect(current, "/fresh-image"))
        assertTrue(QqMediaDownloader.isAllowedMediaRedirect(current, "https://gchat.qpic.cn/next"))
        assertFalse(QqMediaDownloader.isAllowedMediaRedirect(current, "https://multimedia.nt.qq.com.cn/next"))
        assertFalse(QqMediaDownloader.isAllowedMediaRedirect(current, "http://gchat.qpic.cn/next"))
    }

    @Test
    fun appliesOneOverallDeadlineAcrossSlowDripReads() {
        val server = ServerSocket(0)
        val sender = Thread {
            runCatching {
                server.accept().use { connection ->
                    repeat(8) {
                        connection.getOutputStream().write('x'.code)
                        connection.getOutputStream().flush()
                        Thread.sleep(100)
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        val client = Socket("127.0.0.1", server.localPort)
        val input = QqMediaDownloader.DeadlineInputStream(
            client.getInputStream(),
            client,
            System.nanoTime() + 250_000_000L,
        )
        val received = ByteArray(8)
        var receivedCount = 0
        try {
            try {
                while (receivedCount < received.size) {
                    val value = input.read()
                    if (value < 0) break
                    received[receivedCount++] = value.toByte()
                }
                throw AssertionError("Slow drip exceeded the overall deadline without timing out")
            } catch (_: SocketTimeoutException) {
                assertTrue(receivedCount in 1..3)
            }
        } finally {
            client.close()
            server.close()
            sender.join(500)
        }
    }

    private fun String.byteInput() = ByteArrayInputStream(toByteArray(Charsets.ISO_8859_1))
}
