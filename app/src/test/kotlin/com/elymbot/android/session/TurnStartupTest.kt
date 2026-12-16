package com.elymbot.android.session

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnStartupTest {
    @Test
    fun cancellationAfterDispatchBeforeFirstRunStillFinalizesOnce() {
        val queue = ArrayDeque<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queue.addLast(block)
            }
        }
        val scope = CoroutineScope(Job() + dispatcher)
        val startup = TurnStartup()
        val events = mutableListOf<String>()
        val job = requireNotNull(startup.launch(scope, { events.add("run") }, { events.add("exit") }))
        startup.start()
        assertTrue(queue.isNotEmpty())
        assertTrue(events.isEmpty())
        scope.cancel()
        while (queue.isNotEmpty()) queue.removeFirst().run()
        assertTrue(job.isCompleted)
        assertEquals(listOf("exit"), events)
    }

    @Test
    fun closedScopeLeavesFinalizationToCaller() {
        val scope = CoroutineScope(Job())
        scope.cancel()
        assertNull(TurnStartup().launch(scope, { error("unexpected run") }, { error("duplicate cleanup") }))
    }
}
