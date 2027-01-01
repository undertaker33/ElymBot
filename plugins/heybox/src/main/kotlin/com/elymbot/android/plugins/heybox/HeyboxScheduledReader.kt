package com.elymbot.android.plugins.heybox

import com.elymbot.core.contract.ScheduledPlatformReadRequest
import com.elymbot.core.contract.ScheduledPlatformReadResult
import com.elymbot.core.contract.ScheduledPlatformReadStatus
import com.elymbot.core.contract.ScheduledPlatformPost
import com.elymbot.core.contract.ScheduledReadingSections
import com.elymbot.core.contract.ScheduledReadingSource
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.CancellationException

/** Uses the same signed/guest visibility checks and detail binding as interactive reading. */
internal class HeyboxScheduledReader(
    private val handle: HeyboxPlatformHandle,
    private val installation: ToolInstallationIdentity,
) {
    suspend fun sections(accountId: String): ScheduledReadingSections = try {
        handle.withAccountReader(installation, accountId) { _, page, _ ->
            val sections = page.sections()
            ScheduledReadingSections(sections.visibleNames, complete = false)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ScheduledReadingSections(emptyList(), complete = false)
    }

    suspend fun read(request: ScheduledPlatformReadRequest): ScheduledPlatformReadResult {
        if (request.installationIdentity != installation || request.accountId.isBlank() ||
            request.limit !in 1..8 || request.excludedPostIds.size > 100_000
        ) return ScheduledPlatformReadResult(emptyList(), available = false)
        val verifiedIds = linkedSetOf<String>()
        var detailFailed = false
        return try {
            val observed = mutableListOf<HeyboxPost>()
            handle.withAccountReader(installation, request.accountId, onVerified = { account ->
                handle.observe(account.substringAfterLast('/'), observed)
            }) { reader, page, profile ->
                val signed = when (val source = request.source) {
                    is ScheduledReadingSource.Search -> page.listing(
                        HeyboxReadSource.Search(source.theme, source.tag), anonymous = false,
                    )
                    is ScheduledReadingSource.Section -> page.sectionListing(source.name, anonymous = false)
                    is ScheduledReadingSource.Author -> page.listing(
                        HeyboxReadSource.Author(source.profileUrl), anonymous = false,
                    )
                }
                val guest = reader.session(anonymous = true) { listing(signed.source, anonymous = true) }
                val selection = HeyboxReadSelection.select(
                    signed, HeyboxAnonymousListing.fromGuestPage(guest),
                )
                val selected = selection.targets.filterNot { it.candidate.url.substringAfterLast('/') in request.excludedPostIds }
                if (selected.size < request.limit && selection.unverified > 0)
                    return@withAccountReader ScheduledPlatformReadResult(emptyList(), available = false,
                        status = ScheduledPlatformReadStatus.FAILED)
                val posts = selected.take(request.limit).map { target ->
                    val post = try {
                        page.detail(target, comments = false, images = false)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        // Stop the batch immediately. Only earlier, fully validated details
                        // count, and none of the partial content is returned to the task.
                        detailFailed = failure !is HeyboxReadFailure || failure.code !in setOf(
                            HeyboxReadError.LOGIN_REQUIRED, HeyboxReadError.IDENTITY_UNVERIFIED,
                        )
                        throw failure
                    }
                    // Verify the account on this post before counting it. If that
                    // verification fails, the whole batch has no reportable count.
                    if (page.currentAccount() != profile) throw HeyboxReadFailure(HeyboxReadError.IDENTITY_UNVERIFIED)
                    observed += post
                    val id = post.url.substringAfterLast('/')
                    verifiedIds += id
                    ScheduledPlatformPost(id, post.url, post.title, post.body)
                }
                ScheduledPlatformReadResult(posts, available = true, status = if (posts.size == request.limit)
                    ScheduledPlatformReadStatus.COMPLETE else ScheduledPlatformReadStatus.INSUFFICIENT)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ScheduledPlatformReadResult(emptyList(), available = false, status = ScheduledPlatformReadStatus.FAILED,
                verifiedReadCount = if (detailFailed) verifiedIds.size else 0)
        }
    }
}
