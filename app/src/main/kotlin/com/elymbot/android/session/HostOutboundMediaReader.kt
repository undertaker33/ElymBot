package com.elymbot.android.session

import com.elymbot.android.data.PrivateAssetStore
import com.elymbot.android.data.SessionHistoryAttachment
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformOutboundMediaReader
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The host supplies an exact, delivery-scoped lookup and rechecks authorization on every read. */
internal class HostOutboundMediaReader(
    private val assets: PrivateAssetStore,
    private val resolve: suspend (MediaResourceReference) -> SessionHistoryAttachment?,
    private val authorized: suspend () -> Boolean,
) : PlatformOutboundMediaReader {
    private val lock = Mutex()
    private val resolved = mutableMapOf<MediaResourceReference, SessionHistoryAttachment>()
    private val copied = mutableSetOf<MediaResourceReference>()

    private suspend fun attachment(reference: MediaResourceReference): SessionHistoryAttachment? = lock.withLock {
        resolved[reference] ?: resolve(reference)?.also { resolved[reference] = it }
    }

    override suspend fun isAuthorized(reference: MediaResourceReference): Boolean {
        if (!authorized() || attachment(reference) == null) return false
        return lock.withLock {
            if (reference !in copied) return@withLock true
            val original = resolve(reference) ?: return@withLock false
            if (original != resolved[reference] || !assets.isAvailable(original.privatePath)) return@withLock false
            true
        }
    }

    override suspend fun copyMedia(
        reference: MediaResourceReference,
        output: OutputStream,
        maxBytes: Long,
    ): PlatformMediaReadResult {
        if (maxBytes <= 0 || !authorized()) return PlatformMediaReadResult.NotFound
        val attachment = attachment(reference) ?: return PlatformMediaReadResult.NotFound
        if (attachment.byteSize !in 1..maxBytes) return PlatformMediaReadResult.TooLarge
        return try {
            assets.withAssetInput(attachment.privatePath, maxBytes) { input ->
                val context = currentCoroutineContext()
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var count = 0L
                var nextAuthorizationCheck = 0L
                while (true) {
                    context.ensureActive()
                    if (count >= nextAuthorizationCheck) {
                        if (!authorized()) return@withAssetInput PlatformMediaReadResult.NotFound
                        nextAuthorizationCheck = count + 4L * 1024 * 1024
                    }
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    if (count > maxBytes - read || count > attachment.byteSize - read) {
                        return@withAssetInput PlatformMediaReadResult.TooLarge
                    }
                    output.write(buffer, 0, read)
                    count += read
                }
                if (count != attachment.byteSize || !authorized()) PlatformMediaReadResult.NotFound
                else {
                    lock.withLock { copied += reference }
                    PlatformMediaReadResult.Copied(attachment.mediaType, count, reference.displayName)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PlatformMediaReadResult.Failed
        }
    }
}
