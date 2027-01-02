package com.elymbot.android.plugins.qq

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.IDN
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException

internal sealed interface QqMediaDownloadResult {
    data class Payload(val bytes: ByteArray, val contentType: String?) : QqMediaDownloadResult
    data class Streamed(val sizeBytes: Long, val contentType: String?) : QqMediaDownloadResult

    data object TooLarge : QqMediaDownloadResult

    data object Unsupported : QqMediaDownloadResult

    data object Failed : QqMediaDownloadResult
}

/** Direct HTTPS transport for QQ media, pinned to DNS answers validated before each connection. */
internal object QqMediaDownloader {
    fun download(rawUrl: String, maxBytes: Long, destination: OutputStream? = null): QqMediaDownloadResult {
        if (maxBytes < 0) return QqMediaDownloadResult.Failed
        val deadlineNanos = System.nanoTime() + MEDIA_TOTAL_TIMEOUT_MILLIS * NANOS_PER_MILLISECOND
        var redirects = 0
        var validatedUrl = validateMediaUri(rawUrl, deadlineNanos) ?: return QqMediaDownloadResult.Unsupported
        while (true) {
            when (val response = fetchMediaResponse(validatedUrl, maxBytes, deadlineNanos, destination)) {
                is MediaHttpResponse.Payload -> return QqMediaDownloadResult.Payload(
                    response.bytes,
                    response.contentType,
                )
                is MediaHttpResponse.Streamed -> return QqMediaDownloadResult.Streamed(response.sizeBytes, response.contentType)
                MediaHttpResponse.TooLarge -> return QqMediaDownloadResult.TooLarge
                MediaHttpResponse.Failed -> return QqMediaDownloadResult.Failed
                MediaHttpResponse.Unsupported -> return QqMediaDownloadResult.Unsupported
                is MediaHttpResponse.Redirect -> {
                    if (redirects >= MAX_MEDIA_REDIRECTS) return QqMediaDownloadResult.Unsupported
                    val nextUri = resolveAllowedRedirect(validatedUrl.uri, response.location)
                        ?: return QqMediaDownloadResult.Unsupported
                    val nextUrl = validateMediaUri(nextUri.toASCIIString(), deadlineNanos)
                        ?: return QqMediaDownloadResult.Unsupported
                    validatedUrl = nextUrl
                    redirects += 1
                }
            }
        }
    }

    /** Allows tests to verify DNS policy without resolving a live upstream hostname. */
    internal fun isAllowedMediaUriForResolvedAddresses(rawUrl: String, addresses: List<InetAddress>): Boolean {
        val host = parseMediaUri(rawUrl)?.asciiHost ?: return false
        return host.isNotEmpty() && addresses.isNotEmpty() && addresses.all(::isPublicQqMediaAddress)
    }

    internal fun isAllowedMediaRedirect(currentUrl: String, location: String): Boolean {
        val current = parseMediaUri(currentUrl)?.uri ?: return false
        return resolveAllowedRedirect(current, location) != null
    }

    internal fun isPublicQqMediaAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) return false
        val bytes = address.address.map { it.toInt() and 0xff }
        return when (address) {
            is Inet4Address -> {
                val first = bytes[0]
                val second = bytes[1]
                val third = bytes[2]
                !(first == 0 || first == 10 || first == 127 || first >= 224 ||
                    (first == 100 && second in 64..127) ||
                    (first == 169 && second == 254) ||
                    (first == 172 && second in 16..31) ||
                    (first == 192 && second == 0) ||
                    (first == 192 && second == 88 && third == 99) ||
                    (first == 192 && second == 168) ||
                    (first == 198 && second in 18..19) ||
                    (first == 198 && second == 51 && third == 100) ||
                    (first == 203 && second == 0 && third == 113))
            }

            is Inet6Address -> {
                val globallyRoutablePrefix = (bytes[0] and 0xe0) == 0x20
                val documentationPrefix = bytes[0] == 0x20 && bytes[1] == 0x01 &&
                    bytes[2] == 0x0d && bytes[3] == 0xb8
                val specialProtocolPrefix = bytes[0] == 0x20 && bytes[1] == 0x01 && bytes[2] <= 1
                val sixToFourPrefix = bytes[0] == 0x20 && bytes[1] == 0x02
                val documentationRange = bytes[0] == 0x3f && (bytes[1] and 0xf0) == 0xf0
                globallyRoutablePrefix && !documentationPrefix && !specialProtocolPrefix &&
                    !sixToFourPrefix && !documentationRange
            }

            else -> false
        }
    }

    private fun validateMediaUri(rawUrl: String, deadlineNanos: Long): ValidatedMediaUri? {
        val parsed = parseMediaUri(rawUrl) ?: return null
        val addresses = runCatching { InetAddress.getAllByName(parsed.asciiHost).toList() }.getOrNull() ?: return null
        if (remainingTimeoutMillis(deadlineNanos) == null ||
            !isAllowedMediaUriForResolvedAddresses(rawUrl, addresses)
        ) return null
        return ValidatedMediaUri(parsed.uri, parsed.asciiHost, addresses)
    }

    private fun parseMediaUri(rawUrl: String): ParsedMediaUri? {
        if (rawUrl.length > MAX_MEDIA_URL_LENGTH) return null
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return null
        val uriHost = uri.host?.takeIf(String::isNotBlank) ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null ||
            uri.fragment != null || uri.port !in setOf(-1, HTTPS_PORT)
        ) return null
        val host = uriHost.removePrefix("[").removeSuffix("]")
        val asciiHost = runCatching {
            if (host.contains(':')) host.lowercase() else IDN.toASCII(host).lowercase()
        }.getOrNull() ?: return null
        if (!isAllowedMediaHost(asciiHost)) return null
        return ParsedMediaUri(uri, asciiHost)
    }

    private fun isAllowedMediaHost(host: String): Boolean =
        host == QQ_MULTIMEDIA_HOST || host == QQ_PIC_ROOT_HOST || host.endsWith(".$QQ_PIC_ROOT_HOST")

    private fun sameHttpsOrigin(first: URI, second: URI): Boolean =
        second.scheme.equals("https", ignoreCase = true) && second.userInfo == null && second.fragment == null &&
            second.host != null && second.port in setOf(-1, HTTPS_PORT) &&
            first.host.equals(second.host, ignoreCase = true) && effectivePort(first) == effectivePort(second)

    private fun resolveAllowedRedirect(current: URI, location: String): URI? {
        val next = runCatching { URI(current.toASCIIString()).resolve(location) }.getOrNull() ?: return null
        return next.takeIf { sameHttpsOrigin(current, it) }
    }

    private fun effectivePort(uri: URI): Int = if (uri.port < 0) HTTPS_PORT else uri.port

    private fun fetchMediaResponse(
        validatedUrl: ValidatedMediaUri,
        maxBytes: Long,
        deadlineNanos: Long,
        destination: OutputStream?,
    ): MediaHttpResponse {
        for (address in validatedUrl.addresses) {
            val rawSocket = Socket()
            var connected = false
            try {
                val connectTimeout = remainingTimeoutMillis(deadlineNanos)
                    ?: return MediaHttpResponse.Failed
                rawSocket.connect(
                    InetSocketAddress(address, effectivePort(validatedUrl.uri)),
                    minOf(MEDIA_CONNECT_TIMEOUT_MILLIS, connectTimeout),
                )
                connected = true
                rawSocket.soTimeout = minOf(
                    MEDIA_READ_TIMEOUT_MILLIS,
                    remainingTimeoutMillis(deadlineNanos) ?: return MediaHttpResponse.Failed,
                )
                val sslFactory = SSLSocketFactory.getDefault() as? SSLSocketFactory
                    ?: return MediaHttpResponse.Failed
                val sslSocket = sslFactory.createSocket(
                    rawSocket,
                    validatedUrl.asciiHost,
                    effectivePort(validatedUrl.uri),
                    true,
                ) as SSLSocket
                sslSocket.soTimeout = remainingTimeoutMillis(deadlineNanos) ?: return MediaHttpResponse.Failed
                val sslParameters = sslSocket.sslParameters
                sslParameters.endpointIdentificationAlgorithm = "HTTPS"
                if (!isIpLiteral(validatedUrl.asciiHost)) {
                    sslParameters.serverNames = listOf(SNIHostName(validatedUrl.asciiHost))
                }
                sslSocket.sslParameters = sslParameters
                sslSocket.startHandshake()
                sslSocket.use { tlsSocket ->
                    val requestTarget = buildString {
                        append(validatedUrl.uri.rawPath?.takeIf(String::isNotEmpty) ?: "/")
                        validatedUrl.uri.rawQuery?.let { append('?').append(it) }
                    }
                    val hostHeader = buildString {
                        append(if (validatedUrl.asciiHost.contains(':')) "[${validatedUrl.asciiHost}]" else validatedUrl.asciiHost)
                        validatedUrl.uri.port.takeIf { it >= 0 }?.let { append(':').append(it) }
                    }
                    tlsSocket.outputStream.write(
                        ("GET $requestTarget HTTP/1.1\r\n" +
                            "Host: $hostHeader\r\n" +
                            "Accept: */*\r\n" +
                            "Accept-Encoding: identity\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
                    )
                    tlsSocket.outputStream.flush()
                    val deadlineInput = DeadlineInputStream(tlsSocket.inputStream, tlsSocket, deadlineNanos)
                    val input = deadlineInput.buffered()
                    return parseHttpResponse(input, maxBytes, destination)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (connected) return MediaHttpResponse.Failed
            } finally {
                runCatching { rawSocket.close() }
            }
        }
        return MediaHttpResponse.Failed
    }

    internal fun parseHttpResponse(input: InputStream, maxBytes: Long, destination: OutputStream? = null): MediaHttpResponse {
        if (maxBytes < 0) return MediaHttpResponse.Failed
        val headers = readHttpHeaders(input) ?: return MediaHttpResponse.Failed
        if (headers.statusCode in REDIRECT_STATUS_RANGE) {
            return headers.header("location")?.let(MediaHttpResponse::Redirect) ?: MediaHttpResponse.Failed
        }
        if (headers.statusCode !in HTTP_SUCCESS_STATUS_RANGE) return MediaHttpResponse.Failed
        return readHttpBody(input, headers, maxBytes, destination)
    }

    private fun readHttpHeaders(input: InputStream): MediaHttpHeaders? {
        val statusLine = readHttpLine(input) ?: return null
        val statusMatch = HTTP_STATUS_PATTERN.matchEntire(statusLine) ?: return null
        var headerBytes = statusLine.length
        val headers = linkedMapOf<String, MutableList<String>>()
        while (true) {
            val line = readHttpLine(input) ?: return null
            headerBytes += line.length + CRLF_BYTES
            if (headerBytes > MAX_MEDIA_RESPONSE_HEADER_BYTES) return null
            if (line.isEmpty()) break
            val separator = line.indexOf(':')
            if (separator <= 0) return null
            val name = line.substring(0, separator).trim().lowercase()
            val value = line.substring(separator + 1).trim()
            if (name.isEmpty()) return null
            headers.getOrPut(name) { mutableListOf() } += value
        }
        return MediaHttpHeaders(statusMatch.groupValues[1].toInt(), headers)
    }

    private fun readHttpLine(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        var previous = -1
        while (bytes.size() <= MAX_MEDIA_HTTP_LINE_BYTES) {
            val next = input.read()
            if (next < 0) return if (bytes.size() == 0) null else throw IOException("HTTP response line ended early")
            if (previous == CR_BYTE && next == LF_BYTE) {
                val line = bytes.toByteArray()
                return String(line, 0, line.size - 1, Charsets.ISO_8859_1)
            }
            bytes.write(next)
            previous = next
        }
        throw IOException("HTTP response line exceeded its limit")
    }

    private fun readHttpBody(
        input: InputStream,
        headers: MediaHttpHeaders,
        maxBytes: Long,
        destination: OutputStream?,
    ): MediaHttpResponse {
        val transferEncoding = headers.header("transfer-encoding")
            ?.split(',')
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            .orEmpty()
        if (transferEncoding.isNotEmpty() &&
            (transferEncoding.size != 1 || !transferEncoding.single().equals("chunked", ignoreCase = true))
        ) return MediaHttpResponse.Unsupported
        if (transferEncoding.isNotEmpty() && headers.header("content-length") != null) {
            return MediaHttpResponse.Failed
        }
        if (!headers.header("content-encoding").isNullOrBlank() &&
            !headers.header("content-encoding").equals("identity", ignoreCase = true)
        ) return MediaHttpResponse.Unsupported

        val bytes = if (destination == null) ByteArrayOutputStream() else null
        val output = CountingOutput(destination ?: checkNotNull(bytes))
        val rawContentLength = headers.header("content-length")
        val contentLength = rawContentLength?.toLongOrNull()
        if (rawContentLength != null && contentLength == null) return MediaHttpResponse.Failed
        if (contentLength != null && contentLength < 0) return MediaHttpResponse.Failed
        if (contentLength != null && (contentLength > maxBytes || contentLength > Int.MAX_VALUE)) {
            return MediaHttpResponse.TooLarge
        }
        if (transferEncoding.isNotEmpty()) {
            while (true) {
                val chunkSizeLine = readHttpLine(input) ?: return MediaHttpResponse.Failed
                val chunkSize = chunkSizeLine.substringBefore(';').trim().toLongOrNull(16)
                    ?: return MediaHttpResponse.Failed
                if (chunkSize == 0L) {
                    var trailerBytes = 0
                    while (true) {
                        val trailer = readHttpLine(input) ?: return MediaHttpResponse.Failed
                        trailerBytes += trailer.length + CRLF_BYTES
                        if (trailerBytes > MAX_MEDIA_TRAILER_BYTES) return MediaHttpResponse.Failed
                        if (trailer.isEmpty()) break
                    }
                    break
                }
                if (chunkSize < 0 || chunkSize > maxBytes - output.count ||
                    bytes != null && chunkSize > Int.MAX_VALUE.toLong() - output.count
                ) return MediaHttpResponse.TooLarge
                if (!readExactBytes(input, output, chunkSize)) return MediaHttpResponse.Failed
                if (input.read() != CR_BYTE || input.read() != LF_BYTE) return MediaHttpResponse.Failed
            }
        } else if (contentLength != null) {
            if (!readExactBytes(input, output, contentLength)) return MediaHttpResponse.Failed
        } else {
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > maxBytes - output.count || bytes != null && count > Int.MAX_VALUE.toLong() - output.count) {
                    return MediaHttpResponse.TooLarge
                }
                output.write(buffer, 0, count)
            }
        }
        return if (bytes != null) MediaHttpResponse.Payload(bytes.toByteArray(), headers.header("content-type"))
        else MediaHttpResponse.Streamed(output.count, headers.header("content-type"))
    }

    private fun readExactBytes(input: InputStream, destination: OutputStream, byteCount: Long): Boolean {
        var remaining = byteCount
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        while (remaining > 0) {
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count < 0) return false
            destination.write(buffer, 0, count)
            remaining -= count
        }
        return true
    }

    private class CountingOutput(private val destination: OutputStream) : OutputStream() {
        var count = 0L
            private set
        override fun write(value: Int) {
            destination.write(value)
            count++
        }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            destination.write(bytes, offset, length)
            count += length
        }
    }

    private fun isIpLiteral(host: String): Boolean =
        host.contains(':') || host.all { it in '0'..'9' || it == '.' }

    private fun remainingTimeoutMillis(deadlineNanos: Long): Int? {
        val remainingNanos = deadlineNanos - System.nanoTime()
        if (remainingNanos <= 0) return null
        val millis = ((remainingNanos + NANOS_PER_MILLISECOND - 1) / NANOS_PER_MILLISECOND)
        return millis.coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
    }

    private data class ParsedMediaUri(val uri: URI, val asciiHost: String)

    private data class ValidatedMediaUri(
        val uri: URI,
        val asciiHost: String,
        val addresses: List<InetAddress>,
    )

    private data class MediaHttpHeaders(
        val statusCode: Int,
        val values: Map<String, List<String>>,
    ) {
        fun header(name: String): String? = values[name.lowercase()]?.firstOrNull()
    }

    internal sealed interface MediaHttpResponse {
        data class Payload(val bytes: ByteArray, val contentType: String?) : MediaHttpResponse
        data class Streamed(val sizeBytes: Long, val contentType: String?) : MediaHttpResponse

        data class Redirect(val location: String) : MediaHttpResponse

        data object TooLarge : MediaHttpResponse

        data object Unsupported : MediaHttpResponse

        data object Failed : MediaHttpResponse
    }

    internal class DeadlineInputStream(
        input: InputStream,
        private val socket: Socket,
        private val deadlineNanos: Long,
    ) : FilterInputStream(input) {
        override fun read(): Int {
            armTimeout()
            return super.read()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            armTimeout()
            return super.read(buffer, offset, length)
        }

        private fun armTimeout() {
            val remaining = remainingTimeoutMillis(deadlineNanos) ?: throw SocketTimeoutException("QQ media request timed out")
            socket.soTimeout = minOf(MEDIA_READ_TIMEOUT_MILLIS, remaining)
        }
    }

    private const val QQ_MULTIMEDIA_HOST = "multimedia.nt.qq.com.cn"
    private const val QQ_PIC_ROOT_HOST = "qpic.cn"
    private const val HTTPS_PORT = 443
    private const val MAX_MEDIA_REDIRECTS = 3
    private const val MAX_MEDIA_URL_LENGTH = 8 * 1024
    private const val MAX_MEDIA_RESPONSE_HEADER_BYTES = 32 * 1024
    private const val MAX_MEDIA_HTTP_LINE_BYTES = 8 * 1024
    private const val MAX_MEDIA_TRAILER_BYTES = 32 * 1024
    private const val MEDIA_CONNECT_TIMEOUT_MILLIS = 10_000
    private const val MEDIA_READ_TIMEOUT_MILLIS = 15_000
    private const val MEDIA_TOTAL_TIMEOUT_MILLIS = 30_000
    private const val NANOS_PER_MILLISECOND = 1_000_000L
    private const val CRLF_BYTES = 2
    private const val CR_BYTE = '\r'.code
    private const val LF_BYTE = '\n'.code
    private const val COPY_BUFFER_BYTES = 16 * 1024
    private val REDIRECT_STATUS_RANGE = 300..399
    private val HTTP_SUCCESS_STATUS_RANGE = 200..299
    private val HTTP_STATUS_PATTERN = Regex("HTTP/1\\.[01] ([1-5][0-9][0-9])(?: .*)?")
}
