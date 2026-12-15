package com.elymbot.android.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class TurnStartup {
    private val published = CompletableDeferred<Unit>()

    fun launch(scope: CoroutineScope, run: suspend () -> Unit, onExit: suspend () -> Unit): Job? {
        if (!scope.isActive) return null
        // Install finally before dispatch. Cancellation must wait for publication outside startupLock.
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) { published.await() }
                ensureActive()
                run()
            } finally {
                onExit()
            }
        }
    }

    fun start() {
        published.complete(Unit)
    }
}
