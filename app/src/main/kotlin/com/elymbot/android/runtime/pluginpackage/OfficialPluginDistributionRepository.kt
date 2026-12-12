package com.elymbot.android.runtime.pluginpackage

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import com.elymbot.android.BuildConfig
import com.elymbot.android.diagnostics.CacheCleanupOwner
import com.elymbot.android.diagnostics.CacheCleanupResult
import com.elymbot.android.diagnostics.CacheOwnerUsage
import com.elymbot.android.ui.ArtifactTransferProgress
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class PluginDistributionConfiguration(
    val trustedDirectoryKey: PublicKey,
    val hostApi: String,
    val supportedAbis: Set<String>,
    val hostVersionCode: Long = BuildConfig.VERSION_CODE.toLong(),
    internal val allowInsecureLocalhostForTests: Boolean = false,
) {
    init {
        require(trustedDirectoryKey is RSAPublicKey)
        require(trustedDirectoryKey.modulus.bitLength() in MIN_RSA_BITS..MAX_RSA_BITS)
        require(hostApi.matches(TOKEN_PATTERN))
        require(supportedAbis.isNotEmpty() && supportedAbis.all(ABI_PATTERN::matches))
        require(hostVersionCode > 0L)
    }

    internal companion object {
        const val MIN_RSA_BITS = 2048
        const val MAX_RSA_BITS = 4096
        val TOKEN_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,79}")
        val ABI_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,39}")
    }
}

internal enum class PluginDirectoryStatus {
    NOT_CONFIGURED,
    READY,
    DIRECTORY_MISSING,
    NETWORK_ERROR,
    INVALID_DIRECTORY,
}

internal enum class PluginDirectoryFailure {
    TRANSFER,
    INVALID_METADATA,
    PRIVATE_STORAGE,
    INTERNAL,
}

internal data class PluginDirectorySnapshot(
    val status: PluginDirectoryStatus,
    val releases: List<PluginReleaseSummary> = emptyList(),
    val usingLastGoodDirectory: Boolean = false,
    val failure: PluginDirectoryFailure? = null,
)

private enum class DistributionSourceKind { GITHUB, GITEE }

internal data class PluginReleaseSummary(
    val pluginId: String,
    val publisherId: String,
    val version: String,
    val compatible: Boolean,
    val minHostVersionCode: Long? = null,
    val minHostVersionName: String? = null,
    val requiresHostUpdate: Boolean = false,
    val packageSizeBytes: Long? = null,
)

internal sealed interface PluginInstallExpectationResolution {
    data class Ready(val expectation: PluginPackageExpectation) : PluginInstallExpectationResolution
    data object Incompatible : PluginInstallExpectationResolution
    data object NotFound : PluginInstallExpectationResolution
}

internal fun isPluginReleaseCompatible(
    releaseHostApi: String,
    releaseAbis: Set<String>,
    minHostVersionCode: Long?,
    hostApi: String,
    supportedAbis: Set<String>,
    hostVersionCode: Long,
): Boolean = releaseHostApi == hostApi &&
    releaseAbis.any(supportedAbis::contains) &&
    (minHostVersionCode == null || hostVersionCode >= minHostVersionCode)

internal class VerifiedPluginDownload internal constructor(
    val packageFile: File,
) : Closeable {
    override fun close() {
        packageFile.delete()
    }
}

/** Reads only a root-signed directory from ElymBot's official GitHub release and downloads its exact artifacts. */
internal class OfficialPluginDistributionRepository(
    context: Context,
    private val configuration: PluginDistributionConfiguration?,
    releaseIndexProvider: OfficialReleaseIndexProvider? = null,
) {
    private val appContext = context.applicationContext
    private val releaseIndexProvider = releaseIndexProvider ?: OfficialReleaseIndexProvider(
        context = appContext,
        trustedRootKey = configuration?.trustedDirectoryKey,
        settings = OfficialReleaseIndexSettings(
            allowInsecureLocalhostForTests = configuration?.allowInsecureLocalhostForTests == true,
        ),
        pluginDirectoryValidator = if (configuration == null) null else ::validateDirectoryForIndex,
    )

    private val directoryCacheMutex = Mutex()

    @Volatile
    private var currentDirectory: VerifiedDirectory? = null

    internal fun directoryIndexCacheCleanupOwner(): CacheCleanupOwner = object : CacheCleanupOwner {
        override val cleanupOwnerId: String = DIRECTORY_CACHE_OWNER_ID

        override suspend fun inspect(protectedResourceIds: Set<String>): CacheOwnerUsage =
            inspectLegacyDirectoryCache()

        override suspend fun clean(protectedResourceIds: Set<String>): CacheCleanupResult =
            cleanLegacyDirectoryCache()
    }

    suspend fun refreshPluginDirectory(forceRefresh: Boolean = true): PluginDirectorySnapshot {
        val config = configuration ?: return PluginDirectorySnapshot(PluginDirectoryStatus.NOT_CONFIGURED)
        return withContext(Dispatchers.IO) {
            directoryCacheMutex.withLock {
                if (currentDirectory == null) currentDirectory = readLastGoodDirectory(config)
            }
            val result = releaseIndexProvider.load(forceRefresh)
            val directoryJson = result.index?.pluginDirectoryJson
            if (directoryJson != null) {
                try {
                    val verified = VerifiedDirectory(parseDirectory(directoryJson, config))
                    directoryCacheMutex.withLock { currentDirectory = verified }
                } catch (_: Exception) {
                    return@withContext snapshot(
                        PluginDirectoryStatus.INVALID_DIRECTORY,
                        usingCache = currentDirectory != null,
                        failure = PluginDirectoryFailure.INVALID_METADATA,
                    )
                }
            }
            when (result.failure) {
                OfficialReleaseIndexFailure.NOT_CONFIGURED -> PluginDirectorySnapshot(PluginDirectoryStatus.NOT_CONFIGURED)
                OfficialReleaseIndexFailure.TRANSFER -> snapshot(
                    PluginDirectoryStatus.NETWORK_ERROR,
                    usingCache = currentDirectory != null,
                    failure = PluginDirectoryFailure.TRANSFER,
                )
                OfficialReleaseIndexFailure.INVALID -> snapshot(
                    PluginDirectoryStatus.INVALID_DIRECTORY,
                    usingCache = currentDirectory != null,
                    failure = PluginDirectoryFailure.INVALID_METADATA,
                )
                null -> if (directoryJson == null) {
                    snapshot(PluginDirectoryStatus.DIRECTORY_MISSING, usingCache = result.usingLastGood)
                } else {
                    snapshot(PluginDirectoryStatus.READY, usingCache = result.usingLastGood)
                }
            }
        }
    }

    suspend fun resolveExpectation(reference: PluginPackageReference): PluginPackageExpectation? =
        (resolveInstallExpectation(reference) as? PluginInstallExpectationResolution.Ready)?.expectation

    suspend fun resolveInstallExpectation(reference: PluginPackageReference): PluginInstallExpectationResolution {
        val config = configuration ?: return PluginInstallExpectationResolution.NotFound
        val directory = verifiedDirectory(config) ?: return PluginInstallExpectationResolution.NotFound
        val release = directory.plugins.singleOrNull {
            it.pluginId == reference.pluginId && it.publisherId == reference.publisherId && it.version == reference.version
        } ?: return PluginInstallExpectationResolution.NotFound
        if (!isCompatible(release, config)) return PluginInstallExpectationResolution.Incompatible
        return PluginInstallExpectationResolution.Ready(
            PluginPackageExpectation(
                publisherId = release.publisherId,
                pluginId = release.pluginId,
                version = release.version,
                hostApi = release.hostApi,
                supportedAbis = config.supportedAbis,
                trustedPublisherKey = release.publisherKey,
            ),
        )
    }

    suspend fun downloadPlugin(
        reference: PluginPackageReference,
        onProgress: (ArtifactTransferProgress) -> Unit = {},
    ): VerifiedPluginDownload {
        val config = configuration ?: throw PluginDistributionException("Plugin directory trust is not configured")
        val directory = verifiedDirectory(config)
            ?: throw PluginDistributionException("No verified plugin directory is available")
        val release = directory.plugins.singleOrNull {
            it.pluginId == reference.pluginId && it.publisherId == reference.publisherId && it.version == reference.version
        } ?: throw PluginDistributionException("Requested plugin release is not in the verified directory")
        if (!isCompatible(release, config)) throw PluginDistributionException("Plugin release is not compatible with this host")

        val pendingFile = AtomicReference<File?>(null)
        return try {
            val sources = buildList {
                add(
                    ArtifactTransferSource(release.githubUrl) { value ->
                        isAllowedUrl(value, config.allowInsecureLocalhostForTests, DistributionSourceKind.GITHUB)
                    },
                )
                release.giteeUrl?.let { url ->
                    add(
                        ArtifactTransferSource(url) { value ->
                            isAllowedUrl(value, config.allowInsecureLocalhostForTests, DistributionSourceKind.GITEE)
                        },
                    )
                }
            }
            val file = ResumableArtifactTransfer.download(
                context = appContext,
                kind = ArtifactTransferKind.PLUGIN_PACKAGE,
                familyId = "${release.publisherId}:${release.pluginId}",
                signedVersion = release.version,
                signedSha256 = release.packageSha256,
                expectedSize = release.packageSize,
                maxBytes = MAX_PLUGIN_PACKAGE_BYTES,
                sources = sources,
                destinationDirectoryName = PLUGIN_DOWNLOAD_DIRECTORY,
                destinationPrefix = "verified-plugin-",
                destinationSuffix = ".elymplug",
                onProgress = onProgress,
                onHandoff = pendingFile::set,
            )
            currentCoroutineContext().ensureActive()
            if (!file.setReadOnly() || file.canWrite()) invalid("Verified plugin download could not be made read-only")
            pendingFile.set(null)
            VerifiedPluginDownload(file)
        } catch (failure: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { pendingFile.getAndSet(null)?.delete() }
            throw failure
        } catch (failure: ArtifactIntegrityFailure) {
            pendingFile.getAndSet(null)?.delete()
            invalid("Downloaded plugin package failed its signed size or digest check", failure)
        } catch (failure: ArtifactTransferFailure) {
            pendingFile.getAndSet(null)?.delete()
            throw PluginDistributionException("Plugin package transfer failed", failure)
        } catch (failure: Throwable) {
            pendingFile.getAndSet(null)?.delete()
            throw failure
        }
    }

    private suspend fun verifiedDirectory(config: PluginDistributionConfiguration): VerifiedDirectory? {
        directoryCacheMutex.withLock { currentDirectory?.let { return it } }
        val cachedFromIndex = releaseIndexProvider.loadVerifiedCache()
            ?.index?.pluginDirectoryJson
            ?.let { raw -> runCatching { VerifiedDirectory(parseDirectory(raw, config)) }.getOrNull() }
        val directory = cachedFromIndex ?: withContext(Dispatchers.IO) {
            directoryCacheMutex.withLock { readLastGoodDirectory(config) }
        }
        return directoryCacheMutex.withLock {
            (currentDirectory ?: directory)?.also { currentDirectory = it }
        }
    }

    internal fun validateDirectoryForIndex(bytes: ByteArray) {
        val config = configuration ?: throw IllegalStateException("Plugin distribution is not configured")
        parseDirectory(bytes, config)
    }

    private fun parseDirectory(bytes: ByteArray, config: PluginDistributionConfiguration): List<DirectoryPluginRelease> {
        val plugins = mutableListOf<DirectoryPluginRelease>()
        val identities = mutableSetOf<String>()
        var formatVersion: Long? = null
        var hasPlugins = false
        JsonReader(StringReader(bytes.toString(Charsets.UTF_8))).use { reader ->
            reader.beginObject()
            val seenFields = mutableSetOf<String>()
            while (reader.hasNext()) {
                val field = reader.nextName()
                if (!seenFields.add(field)) invalid("Directory repeats a field")
                when (field) {
                    "formatVersion" -> formatVersion = readLong(reader)
                    "plugins" -> {
                        hasPlugins = true
                        reader.beginArray()
                        while (reader.hasNext()) {
                            plugins += parsePluginRelease(reader, config)
                            if (plugins.size > MAX_DIRECTORY_PLUGINS) invalid("Directory has too many plugin releases")
                        }
                        reader.endArray()
                    }
                    else -> invalid("Directory contains an unknown field")
                }
            }
            reader.endObject()
        }
        if (formatVersion != DIRECTORY_FORMAT_VERSION.toLong() || !hasPlugins || plugins.isEmpty()) {
            invalid("Directory format or plugin list is invalid")
        }
        for (release in plugins) {
            val identity = "${release.publisherId}\u0000${release.pluginId}\u0000${release.version}"
            if (!identities.add(identity)) invalid("Directory repeats a plugin release")
        }
        val ordered = plugins.sortedWith(compareBy(DirectoryPluginRelease::publisherId, DirectoryPluginRelease::pluginId, DirectoryPluginRelease::version))
        if (plugins != ordered) invalid("Directory plugin releases are not in deterministic order")
        return plugins.toList()
    }

    private fun parsePluginRelease(reader: JsonReader, config: PluginDistributionConfiguration): DirectoryPluginRelease {
        var publisherId: String? = null
        var pluginId: String? = null
        var version: String? = null
        var hostApi: String? = null
        var abis: Set<String>? = null
        var minHostVersionCode: Long? = null
        var minHostVersionName: String? = null
        var publisherKey: PublicKey? = null
        var size: Long? = null
        var sha256: String? = null
        var githubUrl: String? = null
        var giteeUrl: String? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            if (!seen.add(field)) invalid("Plugin release repeats a field")
            when (field) {
                "publisherId" -> publisherId = readString(reader)
                "pluginId" -> pluginId = readString(reader)
                "version" -> version = readString(reader)
                "hostApi" -> hostApi = readString(reader)
                "abis" -> abis = readStringSet(reader, MAX_DIRECTORY_ABIS)
                "minHostVersionCode" -> minHostVersionCode = readIntegerLong(reader)
                "minHostVersionName" -> minHostVersionName = readOptionalString(reader)
                "publisherPublicKey" -> publisherKey = parsePublisherKey(readString(reader))
                "package" -> {
                    reader.beginObject()
                    val packageFields = mutableSetOf<String>()
                    while (reader.hasNext()) {
                        val packageField = reader.nextName()
                        if (!packageFields.add(packageField)) invalid("Plugin package repeats a field")
                        when (packageField) {
                            "size" -> size = readLong(reader)
                            "sha256" -> sha256 = readString(reader)
                            "githubUrl" -> githubUrl = readString(reader)
                            "giteeUrl" -> giteeUrl = readOptionalString(reader)
                            else -> invalid("Plugin package contains an unknown field")
                        }
                    }
                    reader.endObject()
                }
                else -> invalid("Plugin release contains an unknown field")
            }
        }
        reader.endObject()
        val publisher = publisherId ?: invalid("Plugin publisher is missing")
        val plugin = pluginId ?: invalid("Plugin id is missing")
        val releaseVersion = version ?: invalid("Plugin version is missing")
        val api = hostApi ?: invalid("Plugin host API is missing")
        val supportedAbis = abis ?: invalid("Plugin ABI list is missing")
        val key = publisherKey ?: invalid("Plugin signing key is missing")
        val packageSize = size ?: invalid("Plugin package size is missing")
        val digest = sha256 ?: invalid("Plugin package digest is missing")
        val primaryUrl = githubUrl ?: invalid("Plugin package GitHub URL is missing")
        if (!IDENTIFIER_PATTERN.matches(publisher) || !IDENTIFIER_PATTERN.matches(plugin) ||
            !TOKEN_PATTERN.matches(releaseVersion) || !TOKEN_PATTERN.matches(api) ||
            supportedAbis.isEmpty() || supportedAbis.any { !ABI_PATTERN.matches(it) } ||
            (minHostVersionCode != null && minHostVersionCode <= 0L) ||
            (seen.contains("minHostVersionName") && minHostVersionCode == null) ||
            (minHostVersionName != null && (minHostVersionName.isBlank() ||
                minHostVersionName.length > MAX_VERSION_NAME_LENGTH || minHostVersionName.any(Char::isISOControl))) ||
            packageSize !in 1..MAX_PLUGIN_PACKAGE_BYTES || !SHA256_PATTERN.matches(digest) ||
            !isAllowedUrl(primaryUrl, config.allowInsecureLocalhostForTests, DistributionSourceKind.GITHUB) ||
            (giteeUrl != null && !isAllowedUrl(giteeUrl, config.allowInsecureLocalhostForTests, DistributionSourceKind.GITEE))
        ) {
            invalid("Plugin release metadata is invalid")
        }
        return DirectoryPluginRelease(
            publisherId = publisher,
            pluginId = plugin,
            version = releaseVersion,
            hostApi = api,
            abis = supportedAbis,
            minHostVersionCode = minHostVersionCode,
            minHostVersionName = minHostVersionName,
            publisherKey = key,
            packageSize = packageSize,
            packageSha256 = digest.lowercase(Locale.ROOT),
            githubUrl = primaryUrl,
            giteeUrl = giteeUrl,
        )
    }

    private fun verifyRootSignature(bytes: ByteArray, signatureBytes: ByteArray, key: PublicKey) {
        if (signatureBytes.isEmpty() || signatureBytes.size > MAX_SIGNATURE_BYTES) invalid("Directory signature size is invalid")
        val verifier = Signature.getInstance(SIGNATURE_ALGORITHM)
        verifier.initVerify(key)
        verifier.update(bytes)
        if (!verifier.verify(signatureBytes)) invalid("Directory signature is invalid")
    }

    private fun parsePublisherKey(encodedKey: String): PublicKey {
        val encoded = try {
            Base64.getDecoder().decode(encodedKey)
        } catch (failure: IllegalArgumentException) {
            throw InvalidDistribution("Plugin signing key is not valid base64", failure)
        }
        if (encoded.size > MAX_PUBLISHER_KEY_BYTES) invalid("Plugin signing key is too large")
        val key = try {
            java.security.KeyFactory.getInstance("RSA").generatePublic(java.security.spec.X509EncodedKeySpec(encoded))
        } catch (failure: Exception) {
            throw InvalidDistribution("Plugin signing key is invalid", failure)
        }
        if (
            key !is RSAPublicKey ||
            key.modulus.bitLength() !in PluginDistributionConfiguration.MIN_RSA_BITS..PluginDistributionConfiguration.MAX_RSA_BITS
        ) {
            invalid("Plugin signing key size is invalid")
        }
        return key
    }

    private fun readLastGoodDirectory(config: PluginDistributionConfiguration): VerifiedDirectory? {
        val file = try {
            existingDirectoryCacheFile()
        } catch (_: IOException) {
            return null
        } ?: return null
        if (file.sizeBytes !in 1..MAX_CACHE_BYTES) return null
        return try {
            DataInputStream(
                Files.newInputStream(file.path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS),
            ).use { input ->
                if (input.readInt() != CACHE_MAGIC || input.readInt() != DIRECTORY_FORMAT_VERSION) return null
                val rawLength = input.readInt()
                val signatureLength = input.readInt()
                if (rawLength !in 1..MAX_DIRECTORY_BYTES || signatureLength !in 1..MAX_SIGNATURE_BYTES) return null
                val raw = ByteArray(rawLength)
                val signature = ByteArray(signatureLength)
                input.readFully(raw)
                input.readFully(signature)
                if (input.read() != -1) return null
                verifyRootSignature(raw, signature, config.trustedDirectoryKey)
                VerifiedDirectory(parseDirectory(raw, config))
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun inspectLegacyDirectoryCache(): CacheOwnerUsage = withContext(Dispatchers.IO) {
        val coroutineContext = currentCoroutineContext()
        directoryCacheMutex.withLock {
            coroutineContext.ensureActive()
            val file = existingDirectoryCacheFile()
                ?: return@withLock CacheOwnerUsage(0, 0, 0, 0)
            val config = configuration
                ?: return@withLock CacheOwnerUsage(0, 0, 1, file.sizeBytes)

            releaseIndexProvider.withPersistedPluginDirectoryFallback(config.trustedDirectoryKey) { directoryJson ->
                coroutineContext.ensureActive()
                val replacement = directoryJson?.let { parseVerifiedDirectory(it, config) }
                if (replacement == null) {
                    CacheOwnerUsage(0, 0, 1, file.sizeBytes)
                } else {
                    CacheOwnerUsage(1, file.sizeBytes, 0, 0)
                }
            }
        }
    }

    private suspend fun cleanLegacyDirectoryCache(): CacheCleanupResult = withContext(Dispatchers.IO) {
        val coroutineContext = currentCoroutineContext()
        directoryCacheMutex.withLock {
            coroutineContext.ensureActive()
            val file = existingDirectoryCacheFile()
                ?: return@withLock CacheCleanupResult()
            val config = configuration
                ?: return@withLock CacheCleanupResult(protectedItems = 1)

            releaseIndexProvider.withPersistedPluginDirectoryFallback(config.trustedDirectoryKey) { directoryJson ->
                coroutineContext.ensureActive()
                val replacement = directoryJson?.let { parseVerifiedDirectory(it, config) }
                    ?: return@withPersistedPluginDirectoryFallback CacheCleanupResult(protectedItems = 1)
                val attributes = readLegacyDirectoryAttributes(file.path)
                    ?: return@withPersistedPluginDirectoryFallback CacheCleanupResult()
                coroutineContext.ensureActive()
                if (!Files.deleteIfExists(file.path)) return@withPersistedPluginDirectoryFallback CacheCleanupResult()

                currentDirectory = replacement
                CacheCleanupResult(removedItems = 1, reclaimedBytes = attributes.size())
            }
        }
    }

    private fun parseVerifiedDirectory(
        bytes: ByteArray,
        config: PluginDistributionConfiguration,
    ): VerifiedDirectory? = try {
        VerifiedDirectory(parseDirectory(bytes, config))
    } catch (_: Exception) {
        null
    }

    private fun existingDirectoryCacheFile(): ExistingDirectoryCacheFile? {
        val root = appContext.filesDir.canonicalFile.toPath()
        val directory = root.resolve(DIRECTORY_CACHE_DIRECTORY)
        val directoryAttributes = try {
            Files.readAttributes(directory, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        if (!directoryAttributes.isDirectory || directoryAttributes.isSymbolicLink) {
            throw IOException("Private plugin cache directory is unsafe")
        }
        val canonicalDirectory = directory.toRealPath(LinkOption.NOFOLLOW_LINKS)
        if (!canonicalDirectory.startsWith(root)) throw IOException("Private plugin cache directory escaped its root")

        val path = canonicalDirectory.resolve(DIRECTORY_CACHE_FILE)
        val attributes = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        if (!attributes.isRegularFile || attributes.isSymbolicLink) {
            throw IOException("Private plugin directory cache file is unsafe")
        }
        return ExistingDirectoryCacheFile(path, attributes.size())
    }

    private fun readLegacyDirectoryAttributes(path: Path): BasicFileAttributes? = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).takeIf {
            it.isRegularFile && !it.isSymbolicLink
        }
    } catch (_: NoSuchFileException) {
        null
    }

    private data class ExistingDirectoryCacheFile(val path: Path, val sizeBytes: Long)

    private fun snapshot(
        status: PluginDirectoryStatus,
        usingCache: Boolean,
        failure: PluginDirectoryFailure? = null,
    ): PluginDirectorySnapshot {
        val current = currentDirectory
        return PluginDirectorySnapshot(
            status = status,
            releases = current?.plugins?.map { release ->
                val config = configuration
                PluginReleaseSummary(
                    pluginId = release.pluginId,
                    publisherId = release.publisherId,
                    version = release.version,
                    compatible = config?.let { isCompatible(release, it) } == true,
                    minHostVersionCode = release.minHostVersionCode,
                    minHostVersionName = release.minHostVersionName,
                    requiresHostUpdate = config != null &&
                        release.minHostVersionCode != null &&
                        config.hostVersionCode < release.minHostVersionCode,
                    packageSizeBytes = release.packageSize,
                )
            }.orEmpty(),
            usingLastGoodDirectory = usingCache,
            failure = failure,
        )
    }

    private fun isCompatible(release: DirectoryPluginRelease, config: PluginDistributionConfiguration): Boolean =
        isPluginReleaseCompatible(
            releaseHostApi = release.hostApi,
            releaseAbis = release.abis,
            minHostVersionCode = release.minHostVersionCode,
            hostApi = config.hostApi,
            supportedAbis = config.supportedAbis,
            hostVersionCode = config.hostVersionCode,
        )

    private fun readStringSet(reader: JsonReader, maximumCount: Int): Set<String> {
        val values = LinkedHashSet<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            if (values.size >= maximumCount) invalid("Directory list has too many entries")
            val value = readString(reader)
            if (!values.add(value)) invalid("Directory list contains a duplicate")
        }
        reader.endArray()
        return values
    }

    private fun readString(reader: JsonReader): String {
        if (reader.peek() != JsonToken.STRING) invalid("Distribution field has the wrong type")
        return reader.nextString()
    }

    private fun readOptionalString(reader: JsonReader): String? = when (reader.peek()) {
        JsonToken.STRING -> reader.nextString()
        JsonToken.NULL -> { reader.nextNull(); null }
        else -> invalid("Distribution optional field has the wrong type")
    }

    private fun readLong(reader: JsonReader): Long {
        if (reader.peek() != JsonToken.NUMBER) invalid("Distribution number has the wrong type")
        return reader.nextLong()
    }

    private fun readIntegerLong(reader: JsonReader): Long {
        if (reader.peek() != JsonToken.NUMBER) invalid("Distribution number has the wrong type")
        val value = reader.nextString()
        if (!INTEGER_PATTERN.matches(value)) invalid("Distribution number must use integer syntax")
        return value.toLongOrNull() ?: invalid("Distribution number is outside the supported range")
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance(SHA256_ALGORITHM).digest(bytes).toHex()

    private fun ByteArray.toHex(): String {
        val digits = "0123456789abcdef"
        val chars = CharArray(size * 2)
        forEachIndexed { index, byte ->
            val value = byte.toInt() and 0xff
            chars[index * 2] = digits[value ushr 4]
            chars[index * 2 + 1] = digits[value and 0x0f]
        }
        return String(chars)
    }

    private fun invalid(message: String, cause: Throwable? = null): Nothing = throw InvalidDistribution(message, cause)

    private data class VerifiedDirectory(val plugins: List<DirectoryPluginRelease>)
    private data class DirectoryPluginRelease(
        val publisherId: String,
        val pluginId: String,
        val version: String,
        val hostApi: String,
        val abis: Set<String>,
        val minHostVersionCode: Long?,
        val minHostVersionName: String?,
        val publisherKey: PublicKey,
        val packageSize: Long,
        val packageSha256: String,
        val githubUrl: String,
        val giteeUrl: String?,
    )

    private class InvalidDistribution(message: String, cause: Throwable? = null) : IOException(message, cause)

    private companion object {
        const val DIRECTORY_CACHE_OWNER_ID = "plugin-directory-index"
        const val DIRECTORY_CACHE_DIRECTORY = "plugin-distribution"
        const val DIRECTORY_CACHE_FILE = "verified-directory.bin"
        const val PLUGIN_DOWNLOAD_DIRECTORY = "plugin-downloads"
        const val DIRECTORY_FORMAT_VERSION = 1
        const val CACHE_MAGIC = 0x454C5044
        const val MAX_DIRECTORY_BYTES = 512 * 1024L
        const val MAX_SIGNATURE_BYTES = 1024L
        const val MAX_PUBLISHER_KEY_BYTES = 1024
        const val MAX_CACHE_BYTES = MAX_DIRECTORY_BYTES + MAX_SIGNATURE_BYTES + 32L
        const val MAX_DIRECTORY_PLUGINS = 128
        const val MAX_DIRECTORY_ABIS = 16
        const val MAX_VERSION_NAME_LENGTH = 80
        const val MAX_PLUGIN_PACKAGE_BYTES = 128 * 1024 * 1024L
        const val SIGNATURE_ALGORITHM = "SHA256withRSA"
        const val SHA256_ALGORITHM = "SHA-256"
        val IDENTIFIER_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
        val TOKEN_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,79}")
        val ABI_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,39}")
        val INTEGER_PATTERN = Regex("-?(0|[1-9][0-9]*)")
        val ASSET_NAME_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,119}")
        val SHA256_PATTERN = Regex("[0-9a-fA-F]{64}")
    }
}

internal class PluginDistributionException(message: String, cause: Throwable? = null) : IOException(message, cause)

private fun isAllowedUrl(value: String, allowInsecureLocalhost: Boolean, kind: DistributionSourceKind): Boolean {
    val uri = try { URI(value) } catch (_: Exception) { return false }
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    val host = uri.host?.lowercase(Locale.ROOT) ?: return false
    if (uri.userInfo != null || uri.fragment != null) return false
    val local = allowInsecureLocalhost && scheme == "http" && host in setOf("localhost", "127.0.0.1", "::1")
    if (local) return true
    if (scheme != "https" || uri.port !in setOf(-1, 443)) return false
    return when (kind) {
        DistributionSourceKind.GITHUB ->
            host == "github.com" || host.endsWith(".github.com") || host == "githubusercontent.com" || host.endsWith(".githubusercontent.com")
        DistributionSourceKind.GITEE -> host == "gitee.com" || host.endsWith(".gitee.com")
    }
}
