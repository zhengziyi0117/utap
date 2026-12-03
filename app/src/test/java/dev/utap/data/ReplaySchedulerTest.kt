package dev.utap.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext

class ReplaySchedulerTest {
    // Tests advance runnable work explicitly. No sleeps, network or test dispatcher dependency.
    private class QueuedDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue.addLast(block) }
        fun drain() {
            while (queue.isNotEmpty()) queue.removeFirst().run()
        }
    }

    private val dispatcher = QueuedDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val request = ReplayRequest("GET", "https://example.test/", "", "")
    private val options = ReplayOptions(timeoutSec = 7)

    @After fun close() {
        scope.cancel()
        dispatcher.drain()
    }

    @Test fun completionCountsResponsesAndExceptions() {
        var calls = 0
        val manager = ReplayTaskManager(scope) { req, opt ->
            assertEquals(request, req)
            assertEquals(options, opt)
            when (++calls) {
                1 -> ReplayResult(statusCode = 204)
                2 -> ReplayResult(statusCode = 500)
                3 -> throw IllegalStateException("offline")
                else -> ReplayResult(statusCode = 200, durationMs = 15, error = "truncated")
            }
        }
        val id = manager.startTask("repeat", request, options, RepeatConfig(4, 0))
        dispatcher.drain()
        val state = manager.tasks.value.single()
        assertEquals(id, state.id)
        assertEquals(ReplayTaskStatus.COMPLETED, state.status)
        assertEquals(4, state.completed)
        assertEquals(1, state.succeeded)
        assertEquals(3, state.failed)
        assertEquals(200, state.lastStatusCode)
        assertEquals(15L, state.lastDurationMs)
        assertEquals("truncated", state.lastError)
        manager.clearFinished()
        assertTrue(manager.tasks.value.isEmpty())
    }

    @Test fun pauseBeforeDispatchAndDuringRequest() {
        val first = CompletableDeferred<Unit>()
        var calls = 0
        val manager = ReplayTaskManager(scope) { _, _ ->
            if (++calls == 1) first.await()
            ReplayResult(statusCode = 200)
        }
        val id = manager.startTask("pause", request, options, RepeatConfig(2, 0))
        manager.pause(id)
        dispatcher.drain()
        assertEquals(0, calls)
        manager.resume(id)
        dispatcher.drain()
        assertEquals(1, calls)
        manager.pause(id)
        first.complete(Unit)
        dispatcher.drain()
        val paused = manager.tasks.value.single()
        assertEquals(ReplayTaskStatus.PAUSED, paused.status)
        assertEquals(1, paused.completed)
        assertEquals(1, calls)
        manager.clearFinished()
        assertEquals(paused, manager.tasks.value.single())
        manager.resume(id)
        dispatcher.drain()
        assertEquals(2, calls)
        assertEquals(ReplayTaskStatus.COMPLETED, manager.tasks.value.single().status)
    }

    @Test fun cancelAndRemoveStopInFlightWork() {
        var stopped = 0
        val manager = ReplayTaskManager(scope) { _, _ ->
            try { awaitCancellation() } finally { stopped++ }
        }
        val cancelled = manager.startTask("cancel", request, options, RepeatConfig())
        val active = manager.startTask("active", request, options, RepeatConfig())
        dispatcher.drain()
        manager.cancel(cancelled)
        dispatcher.drain()
        assertEquals(1, stopped)
        val state = manager.tasks.value.first { it.id == cancelled }
        assertEquals(ReplayTaskStatus.CANCELLED, state.status)
        assertEquals(0, state.completed)
        manager.clearFinished()
        assertEquals(active, manager.tasks.value.single().id)
        manager.remove(active)
        dispatcher.drain()
        assertEquals(2, stopped)
        assertTrue(manager.tasks.value.isEmpty())
    }

    @Test fun countLimitsAndCancelledScope() {
        val manager = ReplayTaskManager(scope) { _, _ -> ReplayResult(statusCode = 200) }
        assertThrows(IllegalArgumentException::class.java) {
            manager.startTask("", request, options, RepeatConfig(count = 0))
        }
        manager.startTask("", request, options, RepeatConfig(1001, 0))
        dispatcher.drain()
        assertEquals(1000, manager.tasks.value.single().completed)
        scope.cancel()
        val id = manager.startTask("", request, options, RepeatConfig())
        dispatcher.drain()
        assertEquals(ReplayTaskStatus.CANCELLED, manager.tasks.value.single { it.id == id }.status)
    }
}
