package com.elymbot.android.session

import com.elymbot.core.contract.CommunityDispatchAuthorization
import com.elymbot.core.contract.CommunityDispatchResult
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Page holders yield before waiting because an authority writer can be draining platform operations. */
internal suspend fun Mutex.tryCommunityDispatch(
    authorized: suspend () -> Boolean,
    dispatch: suspend () -> Boolean,
): CommunityDispatchResult {
    if (!tryLock()) return CommunityDispatchResult.Busy { withLock {} }
    return try {
        if (authorized() && dispatch()) CommunityDispatchResult.Submitted else CommunityDispatchResult.Rejected
    } finally {
        unlock()
    }
}

/** A busy barrier never consumes the authorization. Every definitive attempt does. */
internal fun singleCommunityDispatch(authorization: CommunityDispatchAuthorization): CommunityDispatchAuthorization {
    val claimed = AtomicBoolean(false)
    return CommunityDispatchAuthorization { dispatch ->
        if (!claimed.compareAndSet(false, true)) return@CommunityDispatchAuthorization CommunityDispatchResult.Rejected
        authorization.dispatch(dispatch).also {
            if (it is CommunityDispatchResult.Busy) claimed.set(false)
        }
    }
}
