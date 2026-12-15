package com.elymbot.android.runtime.background

import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.diagnostics.DiagnosticComponent
import com.elymbot.android.diagnostics.DiagnosticEventCode
import com.elymbot.android.diagnostics.DiagnosticSeverity
import com.elymbot.android.diagnostics.RuntimeDiagnosticLogStore
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlatformForegroundRejectionTest {
    @Test
    fun rejectedStartIsRecordedAndOnlyExplicitRetryStartsAgain() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "foreground-rejection-test-${System.nanoTime()}")
        val log = RuntimeDiagnosticLogStore(directory)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val state = PlatformForegroundRuntimeState()
        val attempts = AtomicInteger()
        val controller = PlatformForegroundRuntimeController(context, log, scope, state) { intent ->
            check(intent.component?.className == PlatformForegroundService::class.java.name)
            attempts.incrementAndGet()
            throw IllegalStateException("Injected background start restriction")
        }
        try {
            controller.update(ForegroundRuntimeRequirement.REQUIRED)
            withTimeout(5_000) { while (log.readRecent().size < 1) delay(10) }
            val first = log.readRecent().single()
            assertEquals(DiagnosticSeverity.WARNING, first.severity)
            assertEquals(DiagnosticComponent.NOTIFICATION, first.component)
            assertEquals(DiagnosticEventCode.FOREGROUND_SERVICE_START_REJECTED, first.event)
            assertNull(state.beginStartRequest())
            controller.update(ForegroundRuntimeRequirement.REQUIRED)
            delay(100)
            assertEquals(1, attempts.get())
            controller.retryLatest()
            withTimeout(5_000) { while (log.readRecent().size < 2) delay(10) }
            assertEquals(2, attempts.get())
        } finally {
            scope.cancel()
            directory.deleteRecursively()
        }
    }
}
