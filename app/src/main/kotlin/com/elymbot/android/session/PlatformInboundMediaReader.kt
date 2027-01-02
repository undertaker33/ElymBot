package com.elymbot.android.session

import com.elymbot.android.data.PlatformAssetImportResult
import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.StoredAsset
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal sealed interface PlatformInboundMediaResult {
    data class Stored(val asset: StoredAsset, val mediaType: String) : PlatformInboundMediaResult

    data object Unauthorized : PlatformInboundMediaResult

    data class Rejected(val status: Status) : PlatformInboundMediaResult

    enum class Status {
        TOO_LARGE,
        UNSUPPORTED,
        UNAVAILABLE,
    }
}

/** Copies a normalized attachment only while the host's route and installation check remains valid. */
internal class PlatformInboundMediaReader(private val assets: PrivateAssetStore) {
    suspend fun copyMedia(
        handle: PlatformPluginHandle,
        reference: MediaResourceReference,
        runtimeIdentity: ToolInstallationIdentity,
        sessionId: String,
        expectedPrefix: String?,
        maxBytes: Long,
        stillAuthorized: suspend () -> Boolean,
    ): PlatformInboundMediaResult {
        if (maxBytes <= 0 || reference.scope == null ||
            expectedPrefix != null && !reference.mediaType.startsWith(expectedPrefix, ignoreCase = true)
        ) {
            return PlatformInboundMediaResult.Rejected(PlatformInboundMediaResult.Status.UNSUPPORTED)
        }
        if (!stillAuthorized()) return PlatformInboundMediaResult.Unauthorized

        var pendingAsset: StoredAsset? = null
        try {
            var authorizedBeforeCopy = true
            val imported = assets.importPlatformMedia(sessionId, reference.displayName ?: reference.resourceId, maxBytes, reference.mediaType) { output ->
                if (!stillAuthorized()) {
                    authorizedBeforeCopy = false
                    PlatformMediaReadResult.Failed
                } else {
                    val runtimeReference = reference.copy(scope = reference.scope?.copy(installationIdentity = runtimeIdentity))
                    handle.copyMedia(runtimeReference, output, maxBytes)
                }
            }
            if (imported is PlatformAssetImportResult.Stored) {
                pendingAsset = imported.asset
            }
            if (!authorizedBeforeCopy || !stillAuthorized()) return PlatformInboundMediaResult.Unauthorized

            return when (imported) {
                is PlatformAssetImportResult.Stored -> {
                    val mediaType = if (expectedPrefix == "image/") {
                        assets.withAssetFile(imported.asset.relativePath, maxBytes) { detectPlatformImageMimeType(it) }
                    } else imported.contentType.takeIf {
                        expectedPrefix == null || it.startsWith(expectedPrefix, ignoreCase = true)
                    }
                    if (mediaType == null) {
                        PlatformInboundMediaResult.Rejected(PlatformInboundMediaResult.Status.UNSUPPORTED)
                    } else {
                        pendingAsset = null
                        PlatformInboundMediaResult.Stored(imported.asset, mediaType)
                    }
                }
                is PlatformAssetImportResult.Rejected -> PlatformInboundMediaResult.Rejected(
                    when (imported.result) {
                        PlatformMediaReadResult.TooLarge -> PlatformInboundMediaResult.Status.TOO_LARGE
                        PlatformMediaReadResult.Unsupported -> PlatformInboundMediaResult.Status.UNSUPPORTED
                        else -> PlatformInboundMediaResult.Status.UNAVAILABLE
                    },
                )
            }
        } finally {
            withContext(NonCancellable) {
                pendingAsset?.let { assets.discardImport(it) }
            }
        }
    }
}
