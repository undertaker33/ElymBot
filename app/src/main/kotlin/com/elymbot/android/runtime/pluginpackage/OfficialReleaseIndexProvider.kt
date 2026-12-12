package com.elymbot.android.runtime.pluginpackage

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import com.elymbot.android.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.StringReader
import java.io.StringWriter
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.PublicKey
import java.security.Signature
import java.util.Base64
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class OfficialReleaseChannel(val wireName: String) {
    STABLE("stable"),
    ALPHA("alpha");

    companion object {
        fun fromWireName(value: String): OfficialReleaseChannel = when (value) {
            "stable" -> STABLE
            "alpha" -> ALPHA
            else -> throw IllegalArgumentException("Unsupported release channel")
        }

        fun currentBuild(): OfficialReleaseChannel = fromWireName(BuildConfig.RELEASE_CHANNEL)
    }
}

internal enum class OfficialReleaseIndexSource { GITHUB, GITEE }

internal data class OfficialReleaseIndexSettings(
    val channel: OfficialReleaseChannel = OfficialReleaseChannel.currentBuild(),
    val githubIndexUrl: String = OFFICIAL_GITHUB_INDEX_URL,
    val giteeIndexUrl: String = OFFICIAL_GITEE_INDEX_URL,
    internal val allowInsecureLocalhostForTests: Boolean = false,
) {
    init {
        require(isAllowedIndexUrl(githubIndexUrl, allowInsecureLocalhostForTests, OfficialReleaseIndexSource.GITHUB))
        require(
            isAllowedIndexUrl(
                giteeIndexUrl,
                allowInsecureLocalhostForTests,
                OfficialReleaseIndexSource.GITEE,
                allowGiteeusercontentHost = true,
            ),
        )
        require(
            allowInsecureLocalhostForTests ||
                (githubIndexUrl == OFFICIAL_GITHUB_INDEX_URL && giteeIndexUrl == OFFICIAL_GITEE_INDEX_URL),
        )
    }

    internal companion object {
        const val OFFICIAL_GITHUB_INDEX_URL =
            "https://raw.githubusercontent.com/undertaker33/ElymBot/release-index/release-index.json"
        const val OFFICIAL_GITEE_INDEX_URL =
            "https://gitee.com/untarz/elymbot-plugin-download/raw/main/release-index.json"
    }
}

internal data class OfficialReleaseArtifact(
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val size: Long,
    val sha256: String,
    val githubUrl: String,
    val giteeUrl: String?,
)

internal data class VerifiedReleaseIndex(
    val app: OfficialReleaseArtifact?,
    val pluginDirectoryJson: ByteArray?,
    val debugApp: OfficialReleaseArtifact? = null,
)

internal enum class OfficialReleaseIndexFailure { NOT_CONFIGURED, TRANSFER, INVALID }

internal data class OfficialReleaseIndexResult(
    val index: VerifiedReleaseIndex?,
    val source: OfficialReleaseIndexSource? = null,
    val usingLastGood: Boolean = false,
    val failure: OfficialReleaseIndexFailure? = null,
)

/** Fetches and verifies one signed index shared by plugin discovery and App updates. */
internal class OfficialReleaseIndexProvider(
    context: Context,
    private val trustedRootKey: PublicKey?,
    private val settings: OfficialReleaseIndexSettings = OfficialReleaseIndexSettings(),
    private val pluginDirectoryValidator: ((ByteArray) -> Unit)? = null,
    private val connectionFactory: (URL) -> HttpURLConnection = { url ->
        url.openConnection() as HttpURLConnection
    },
) {
    private val appContext = context.applicationContext
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateMutex = Mutex()

    @Volatile
    private var cached: CachedIndex? = null
    private var cacheLoaded = false
    private var inFlightRefresh: Deferred<OfficialReleaseIndexResult>? = null

    suspend fun load(forceRefresh: Boolean = false): OfficialReleaseIndexResult {
        if (trustedRootKey == null) {
            return OfficialReleaseIndexResult(null, failure = OfficialReleaseIndexFailure.NOT_CONFIGURED)
        }

        var immediateResult: OfficialReleaseIndexResult? = null
        val refresh = stateMutex.withLock {
            if (!cacheLoaded) {
                cached = withContextIo { readLastGoodIndex() }
                cacheLoaded = true
            }
            val current = cached
            if (!forceRefresh && current != null &&
                System.currentTimeMillis() - current.verifiedAtMillis in 0..CACHE_FRESHNESS_MS
            ) {
                immediateResult = OfficialReleaseIndexResult(current.index)
                return@withLock null
            }
            inFlightRefresh ?: refreshScope.async(start = CoroutineStart.LAZY) {
                try {
                    fetchAndCache()
                } finally {
                    val thisJob = currentCoroutineContext()[Job]
                    stateMutex.withLock {
                        if (inFlightRefresh === thisJob) inFlightRefresh = null
                    }
                }
            }.also { deferred ->
                inFlightRefresh = deferred
                deferred.start()
            }
        }
        immediateResult?.let { return it }
        checkNotNull(refresh)
        return refresh.await()
    }

    /** Reads only the persisted, root-signature-verified payload and never starts a network request. */
    suspend fun loadVerifiedCache(): OfficialReleaseIndexResult? {
        if (trustedRootKey == null) return null
        return stateMutex.withLock {
            if (!cacheLoaded) {
                cached = withContextIo { readLastGoodIndex() }
                cacheLoaded = true
            }
            cached?.let { OfficialReleaseIndexResult(it.index, usingLastGood = true) }
        }
    }

    /**
     * Runs a non-suspending action while the persisted index is stable and no refresh can replace it.
     * A null directory means the matching configured fallback could not be proven.
     */
    internal suspend fun <T> withPersistedPluginDirectoryFallback(
        expectedTrustedRootKey: PublicKey,
        action: (ByteArray?) -> T,
    ): T = stateMutex.withLock {
        val configuredRootKey = trustedRootKey
        if (inFlightRefresh != null || configuredRootKey == null ||
            !configuredRootKey.encoded.contentEquals(expectedTrustedRootKey.encoded)
        ) {
            return@withLock action(null)
        }

        val persisted = readLastGoodIndex(existingIndexCacheFile())
        action(persisted?.index?.pluginDirectoryJson?.takeIf(ByteArray::isNotEmpty))
    }

    private suspend fun fetchAndCache(): OfficialReleaseIndexResult {
        var sawInvalidResponse = false
        val sources = listOf(
            OfficialReleaseIndexSource.GITHUB to settings.githubIndexUrl,
            OfficialReleaseIndexSource.GITEE to settings.giteeIndexUrl,
        )
        for ((source, url) in sources) {
            try {
                val envelope = fetch(url, source)
                val signed = parseEnvelope(envelope)
                verifySignature(signed.payload, signed.signature)
                val index = parsePayload(signed.payload)
                persistLastGoodIndex(signed.payload, signed.signature)
                val refreshed = CachedIndex(signed.payload, signed.signature, index, System.currentTimeMillis())
                cached = refreshed
                return OfficialReleaseIndexResult(index = index, source = source)
            } catch (failure: IndexTransferFailure) {
                // A transfer failure can be recovered from the alternate published index.
            } catch (_: InvalidReleaseIndex) {
                sawInvalidResponse = true
            } catch (_: IOException) {
                sawInvalidResponse = true
            } catch (_: Exception) {
                sawInvalidResponse = true
            }
        }

        val lastGood = cached ?: withContextIo { readLastGoodIndex() }?.also { cached = it }
        return OfficialReleaseIndexResult(
            index = lastGood?.index,
            usingLastGood = lastGood != null,
            failure = if (sawInvalidResponse) OfficialReleaseIndexFailure.INVALID else OfficialReleaseIndexFailure.TRANSFER,
        )
    }

    private fun fetch(initialUrl: String, source: OfficialReleaseIndexSource): ByteArray {
        var current = URI(initialUrl)
        var redirects = 0
        while (true) {
            if (!isAllowedIndexUrl(
                    current.toString(),
                    settings.allowInsecureLocalhostForTests,
                    source,
                    allowGiteeusercontentHost = source == OfficialReleaseIndexSource.GITEE,
                )
            ) {
                throw InvalidReleaseIndex("Release index URL is not allowed")
            }
            val connection = connectionFactory(URL(current.toString())).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "ElymBot-Android")
            }
            try {
                val status = connection.responseCode
                if (status in 300..399) {
                    if (++redirects > MAX_REDIRECTS) throw IndexTransferFailure("Too many release index redirects")
                    val location = connection.getHeaderField("Location")
                        ?: throw IndexTransferFailure("Release index redirect has no target")
                    current = current.resolve(location)
                    continue
                }
                if (status !in 200..299) throw IndexTransferFailure("Release index request failed with HTTP $status")
                val contentLength = connection.getHeaderFieldLong("Content-Length", -1L)
                if (contentLength > MAX_INDEX_ENVELOPE_BYTES) throw InvalidReleaseIndex("Release index is too large")
                return connection.inputStream.use { readBounded(it, MAX_INDEX_ENVELOPE_BYTES) }
            } catch (failure: IndexTransferFailure) {
                throw failure
            } catch (failure: InvalidReleaseIndex) {
                throw failure
            } catch (failure: IOException) {
                throw IndexTransferFailure("Release index transfer failed", failure)
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun parseEnvelope(bytes: ByteArray): SignedPayload {
        val encoded = strictUtf8(bytes)
        var payload: String? = null
        var signature: String? = null
        val seen = mutableSetOf<String>()
        JsonReader(StringReader(encoded)).use { reader ->
            reader.isLenient = false
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                if (!seen.add(field)) invalid("Index envelope repeats a field")
                when (field) {
                    "payload" -> payload = readString(reader)
                    "signature" -> signature = readString(reader)
                    else -> invalid("Index envelope contains an unknown field")
                }
            }
            reader.endObject()
            if (reader.peek() != JsonToken.END_DOCUMENT) invalid("Index envelope has trailing data")
        }
        val rawPayload = decodeCanonicalBase64(payload ?: invalid("Index payload is missing"), MAX_INDEX_PAYLOAD_BYTES)
        val rawSignature = decodeCanonicalBase64(signature ?: invalid("Index signature is missing"), MAX_SIGNATURE_BYTES)
        if (rawPayload.isEmpty() || rawSignature.isEmpty()) invalid("Index envelope is empty")
        return SignedPayload(rawPayload, rawSignature)
    }

    private fun parsePayload(bytes: ByteArray): VerifiedReleaseIndex {
        val encoded = strictUtf8(bytes)
        var formatVersion: Long? = null
        var channels: Map<String, VerifiedReleaseIndex>? = null
        var hasChannels = false
        val seen = mutableSetOf<String>()
        JsonReader(StringReader(encoded)).use { reader ->
            reader.isLenient = false
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                if (!seen.add(field)) invalid("Index payload repeats a field")
                when (field) {
                    "formatVersion" -> formatVersion = readLong(reader)
                    "channels" -> {
                        hasChannels = true
                        channels = parseChannels(reader)
                    }
                    else -> invalid("Index payload contains an unknown field")
                }
            }
            reader.endObject()
            if (reader.peek() != JsonToken.END_DOCUMENT) invalid("Index payload has trailing data")
        }
        if (formatVersion != INDEX_FORMAT_VERSION.toLong() || !hasChannels) invalid("Index format is invalid")
        val parsedChannels = channels.orEmpty()
        parsedChannels.values.forEach { channelIndex ->
            channelIndex.pluginDirectoryJson?.let(::validatePluginDirectory)
        }
        return parsedChannels[settings.channel.wireName] ?: VerifiedReleaseIndex(app = null, pluginDirectoryJson = null)
    }

    private fun validatePluginDirectory(directory: ByteArray) {
        val validate = pluginDirectoryValidator ?: invalid("Plugin directory validator is unavailable")
        try {
            validate(directory)
        } catch (failure: InvalidReleaseIndex) {
            throw failure
        } catch (failure: Exception) {
            throw InvalidReleaseIndex("Signed plugin directory is invalid", failure)
        }
    }

    private fun parseChannels(reader: JsonReader): Map<String, VerifiedReleaseIndex> {
        val channels = LinkedHashMap<String, VerifiedReleaseIndex>()
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val channel = reader.nextName()
            if (!seen.add(channel)) invalid("Index repeats a release channel")
            when (channel) {
                OfficialReleaseChannel.STABLE.wireName,
                OfficialReleaseChannel.ALPHA.wireName -> {
                    val channelIndex = parseChannel(reader, channel)
                    channels[channel] = channelIndex
                }
                else -> invalid("Index contains an unknown release channel")
            }
        }
        reader.endObject()
        return channels
    }

    private fun parseChannel(reader: JsonReader, channel: String): VerifiedReleaseIndex {
        var app: OfficialReleaseArtifact? = null
        var pluginDirectory: ByteArray? = null
        var debugApp: OfficialReleaseArtifact? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            if (!seen.add(field)) invalid("Channel repeats a field")
            when (field) {
                "app" -> app = parseArtifact(reader)
                "debugApp" -> {
                    if (channel != OfficialReleaseChannel.STABLE.wireName) {
                        invalid("Debug App is supported only for the stable channel")
                    }
                    val artifact = parseArtifact(reader)
                    if (artifact.packageName != "com.elymbot.android.debug") {
                        invalid("Debug App package name is invalid")
                    }
                    debugApp = artifact
                }
                "pluginDirectory" -> {
                    if (reader.peek() != JsonToken.BEGIN_OBJECT) invalid("Plugin directory must be an object")
                    pluginDirectory = captureJsonObject(reader)
                }
                else -> invalid("Channel contains an unknown field")
            }
        }
        reader.endObject()
        return VerifiedReleaseIndex(app, pluginDirectory, debugApp)
    }

    private fun parseArtifact(reader: JsonReader): OfficialReleaseArtifact {
        var packageName: String? = null
        var versionCode: Long? = null
        var versionName: String? = null
        var size: Long? = null
        var sha256: String? = null
        var githubUrl: String? = null
        var giteeUrl: String? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            if (!seen.add(field)) invalid("Release record repeats a field")
            when (field) {
                "packageName" -> packageName = readString(reader)
                "versionCode" -> versionCode = readLong(reader)
                "versionName" -> versionName = readString(reader)
                "size" -> size = readLong(reader)
                "sha256" -> sha256 = readString(reader).lowercase(Locale.ROOT)
                "githubUrl" -> githubUrl = readString(reader)
                "giteeUrl" -> giteeUrl = readNullableString(reader)
                else -> invalid("Release record contains an unknown field")
            }
        }
        reader.endObject()
        val declaredPackage = packageName ?: invalid("Release package name is missing")
        val code = versionCode ?: invalid("Release version code is missing")
        val name = versionName ?: invalid("Release version name is missing")
        val declaredSize = size ?: invalid("Release size is missing")
        val digest = sha256 ?: invalid("Release SHA-256 is missing")
        val primaryUrl = githubUrl ?: invalid("Release GitHub URL is missing")
        if (!PACKAGE_NAME_PATTERN.matches(declaredPackage) || code <= 0L || name.isBlank() ||
            name.length > MAX_VERSION_NAME_LENGTH || name.any(Char::isISOControl) ||
            declaredSize !in 1..MAX_APP_PACKAGE_BYTES || !SHA256_PATTERN.matches(digest) ||
            !isAllowedIndexUrl(primaryUrl, settings.allowInsecureLocalhostForTests, OfficialReleaseIndexSource.GITHUB) ||
            (giteeUrl != null && !isAllowedIndexUrl(giteeUrl, settings.allowInsecureLocalhostForTests, OfficialReleaseIndexSource.GITEE))
        ) {
            invalid("Release record is invalid")
        }
        return OfficialReleaseArtifact(declaredPackage, code, name, declaredSize, digest, primaryUrl, giteeUrl)
    }

    private fun captureJsonObject(reader: JsonReader): ByteArray {
        val output = StringWriter()
        JsonWriter(output).use { writer ->
            writer.isLenient = false
            copyJsonValue(reader, writer)
        }
        val bytes = output.toString().toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > MAX_PLUGIN_DIRECTORY_BYTES) invalid("Plugin directory is too large")
        return bytes
    }

    private fun copyJsonValue(reader: JsonReader, writer: JsonWriter) {
        when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                val seen = mutableSetOf<String>()
                reader.beginObject()
                writer.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (!seen.add(name)) invalid("Plugin directory repeats a field")
                    writer.name(name)
                    copyJsonValue(reader, writer)
                }
                reader.endObject()
                writer.endObject()
            }
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                writer.beginArray()
                while (reader.hasNext()) copyJsonValue(reader, writer)
                reader.endArray()
                writer.endArray()
            }
            JsonToken.STRING -> writer.value(reader.nextString())
            JsonToken.NUMBER -> writer.value(reader.nextLong())
            JsonToken.BOOLEAN -> writer.value(reader.nextBoolean())
            JsonToken.NULL -> { reader.nextNull(); writer.nullValue() }
            else -> invalid("Plugin directory has invalid JSON")
        }
    }

    private fun verifySignature(payload: ByteArray, signatureBytes: ByteArray) {
        val verifier = Signature.getInstance(SIGNATURE_ALGORITHM)
        verifier.initVerify(trustedRootKey)
        verifier.update(payload)
        if (!verifier.verify(signatureBytes)) invalid("Index signature is invalid")
    }

    private fun persistLastGoodIndex(payload: ByteArray, signature: ByteArray) {
        val directory = cacheDirectory() ?: throw IOException("Private release-index cache is unavailable")
        val destination = File(directory, INDEX_CACHE_FILE)
        val temporary = File.createTempFile("release-index-", ".pending", directory)
        try {
            val fileOutput = FileOutputStream(temporary)
            DataOutputStream(fileOutput).use { output ->
                output.writeInt(INDEX_CACHE_MAGIC)
                output.writeInt(INDEX_FORMAT_VERSION)
                output.writeInt(payload.size)
                output.writeInt(signature.size)
                output.write(payload)
                output.write(signature)
                output.flush()
                fileOutput.fd.sync()
            }
            if (!temporary.setReadable(false, false) || !temporary.setReadable(true, true) ||
                !temporary.setWritable(false, false) || !temporary.setWritable(true, true)
            ) throw IOException("Release-index cache permissions could not be applied")
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temporary.delete()
        }
    }

    private fun readLastGoodIndex(): CachedIndex? = readLastGoodIndex(indexCacheFile())

    private fun readLastGoodIndex(file: File?): CachedIndex? {
        val path = file?.toPath() ?: return null
        return try {
            val attributes = try {
                Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                return null
            }
            if (!attributes.isRegularFile || attributes.isSymbolicLink || attributes.size() !in 1..MAX_INDEX_CACHE_BYTES) return null
            DataInputStream(Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { input ->
                if (input.readInt() != INDEX_CACHE_MAGIC || input.readInt() != INDEX_FORMAT_VERSION) return null
                val payloadLength = input.readInt()
                val signatureLength = input.readInt()
                if (payloadLength !in 1..MAX_INDEX_PAYLOAD_BYTES || signatureLength !in 1..MAX_SIGNATURE_BYTES) return null
                val payload = ByteArray(payloadLength)
                val signature = ByteArray(signatureLength)
                input.readFully(payload)
                input.readFully(signature)
                if (input.read() != -1) return null
                verifySignature(payload, signature)
                val index = parsePayload(payload)
                CachedIndex(payload, signature, index, 0L)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun existingIndexCacheFile(): File? {
        val parent = appContext.filesDir.canonicalFile.toPath()
        val directory = parent.resolve(INDEX_CACHE_DIRECTORY)
        val directoryAttributes = try {
            Files.readAttributes(directory, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        if (!directoryAttributes.isDirectory || directoryAttributes.isSymbolicLink) return null
        val canonicalDirectory = directory.toRealPath(LinkOption.NOFOLLOW_LINKS)
        if (!canonicalDirectory.startsWith(parent)) return null

        val file = canonicalDirectory.resolve(INDEX_CACHE_FILE)
        val attributes = try {
            Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        if (!attributes.isRegularFile || attributes.isSymbolicLink) return null
        return file.toFile()
    }

    private fun indexCacheFile(): File? = cacheDirectory()?.let { File(it, INDEX_CACHE_FILE) }

    private fun cacheDirectory(): File? {
        val parent = appContext.filesDir.canonicalFile
        val directory = File(parent, INDEX_CACHE_DIRECTORY)
        if (!directory.exists() && !directory.mkdir() && !directory.isDirectory) return null
        if (!directory.isDirectory || Files.isSymbolicLink(directory.toPath()) ||
            !directory.canonicalFile.toPath().startsWith(parent.toPath())
        ) return null
        return directory.canonicalFile
    }

    private fun decodeCanonicalBase64(value: String, maximumBytes: Int): ByteArray {
        if (value.length > maxBase64TextLength(maximumBytes)) invalid("Index base64 field is too large")
        val decoded = try {
            Base64.getDecoder().decode(value)
        } catch (failure: IllegalArgumentException) {
            throw InvalidReleaseIndex("Index base64 field is invalid", failure)
        }
        if (decoded.size > maximumBytes || Base64.getEncoder().encodeToString(decoded) != value) {
            invalid("Index base64 field is not canonical")
        }
        return decoded
    }

    private fun readBounded(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > maxBytes) invalid("Release index is too large")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun readString(reader: JsonReader): String {
        if (reader.peek() != JsonToken.STRING) invalid("Index field has the wrong type")
        return reader.nextString()
    }

    private fun readNullableString(reader: JsonReader): String? = when (reader.peek()) {
        JsonToken.STRING -> reader.nextString()
        JsonToken.NULL -> { reader.nextNull(); null }
        else -> invalid("Index optional field has the wrong type")
    }

    private fun readLong(reader: JsonReader): Long {
        if (reader.peek() != JsonToken.NUMBER) invalid("Index number has the wrong type")
        return try {
            reader.nextLong()
        } catch (failure: NumberFormatException) {
            throw InvalidReleaseIndex("Index number is invalid", failure)
        }
    }

    private fun strictUtf8(bytes: ByteArray): String = try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (failure: Exception) {
        throw InvalidReleaseIndex("Release index is not valid UTF-8", failure)
    }

    private suspend fun <T> withContextIo(block: () -> T): T = kotlinx.coroutines.withContext(Dispatchers.IO) { block() }

    private fun invalid(message: String): Nothing = throw InvalidReleaseIndex(message)

    private data class SignedPayload(val payload: ByteArray, val signature: ByteArray)
    private data class CachedIndex(
        val payloadBytes: ByteArray,
        val signatureBytes: ByteArray,
        val index: VerifiedReleaseIndex,
        val verifiedAtMillis: Long,
    )

    private class IndexTransferFailure(message: String, cause: Throwable? = null) : IOException(message, cause)
    private class InvalidReleaseIndex(message: String, cause: Throwable? = null) : IOException(message, cause)
    private companion object {
        const val INDEX_CACHE_DIRECTORY = "plugin-distribution"
        const val INDEX_CACHE_FILE = "verified-release-index-v1.bin"
        const val INDEX_CACHE_MAGIC = 0x454C5249
        const val INDEX_FORMAT_VERSION = 1
        const val MAX_INDEX_ENVELOPE_BYTES = 4 * 1024 * 1024
        const val MAX_INDEX_PAYLOAD_BYTES = 2 * 1024 * 1024
        const val MAX_SIGNATURE_BYTES = 1024
        const val MAX_INDEX_CACHE_BYTES = MAX_INDEX_PAYLOAD_BYTES + MAX_SIGNATURE_BYTES + 32L
        const val MAX_PLUGIN_DIRECTORY_BYTES = 1024 * 1024
        const val MAX_APP_PACKAGE_BYTES = 256L * 1024L * 1024L
        const val MAX_VERSION_NAME_LENGTH = 80
        const val MAX_REDIRECTS = 5
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        const val COPY_BUFFER_BYTES = 16 * 1024
        const val CACHE_FRESHNESS_MS = 5 * 60 * 1000L
        const val SIGNATURE_ALGORITHM = "SHA256withRSA"
        val PACKAGE_NAME_PATTERN = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        val SHA256_PATTERN = Regex("[0-9a-fA-F]{64}")
        fun maxBase64TextLength(maxBytes: Int): Int = ((maxBytes + 2) / 3) * 4
    }
}

private fun isAllowedIndexUrl(
    value: String,
    allowInsecureLocalhost: Boolean,
    source: OfficialReleaseIndexSource,
    allowGiteeusercontentHost: Boolean = false,
): Boolean {
    val uri = try { URI(value) } catch (_: Exception) { return false }
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    val host = uri.host?.lowercase(Locale.ROOT) ?: return false
    if (uri.userInfo != null || uri.fragment != null) return false
    val local = allowInsecureLocalhost && scheme == "http" && host in setOf("localhost", "127.0.0.1", "::1")
    if (local) return true
    if (scheme != "https" || uri.port !in setOf(-1, 443)) return false
    return when (source) {
        OfficialReleaseIndexSource.GITHUB ->
            host == "github.com" || host.endsWith(".github.com") || host == "githubusercontent.com" || host.endsWith(".githubusercontent.com")
        OfficialReleaseIndexSource.GITEE ->
            host == "gitee.com" || host.endsWith(".gitee.com") ||
                (allowGiteeusercontentHost &&
                    (host == "giteeusercontent.com" || host.endsWith(".giteeusercontent.com")))
    }
}
