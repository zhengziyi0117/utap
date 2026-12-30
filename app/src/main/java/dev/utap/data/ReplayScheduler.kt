package dev.utap.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.random.Random
import kotlin.random.nextLong

data class RepeatConfig(val count: Int = 5, val intervalMs: Long = 1000L,
    val randomJitterMs: Long = 0L, val initialDelayMs: Long = 0L)

enum class ReplayTaskStatus {
    RUNNING, PAUSED, COMPLETED, CANCELLED;

    val label: String get() = when (this) {
        RUNNING -> AppI18n.pick("Running", "运行中", "執行中", "実行中")
        PAUSED -> AppI18n.pick("Paused", "已暂停", "已暫停", "一時停止")
        COMPLETED -> AppI18n.pick("Completed", "已完成", "已完成", "完了")
        CANCELLED -> AppI18n.pick("Cancelled", "已取消", "已取消", "キャンセル")
    }
}

data class ReplayTaskState(val id: String, val title: String, val request: ReplayRequest, val config: RepeatConfig,
    val completed: Int = 0, val succeeded: Int = 0, val failed: Int = 0,
    val status: ReplayTaskStatus = ReplayTaskStatus.RUNNING, val lastStatusCode: Int? = null,
    val lastDurationMs: Long? = null, val lastError: String = "")

class ReplayTaskManager(private val scope: CoroutineScope,
    private val executor: suspend (ReplayRequest, ReplayOptions) -> ReplayResult = { req, opt -> PacketReplay.execute(req, opt) }) {

    companion object {
        val shared: ReplayTaskManager by lazy { ReplayTaskManager(CoroutineScope(SupervisorJob() + Dispatchers.IO)) }
    }

    private data class Control(val paused: MutableStateFlow<Boolean>, val job: Job)
    private val controls = mutableMapOf<String, Control>()
    private val states = MutableStateFlow(emptyList<ReplayTaskState>())
    val tasks: StateFlow<List<ReplayTaskState>> = states.asStateFlow()

    // State and control changes share one lock so completion cannot revive a cancelled or removed task.
    private fun update(id: String, change: (ReplayTaskState) -> ReplayTaskState) {
        states.value = states.value.map { if (it.id == id) change(it) else it }
    }

    fun startTask(title: String, request: ReplayRequest, options: ReplayOptions, config: RepeatConfig): String {
        require(config.count >= 1) { AppI18n.replayRepeatMinOne() }
        require(config.intervalMs >= 0 && config.randomJitterMs >= 0 && config.initialDelayMs >= 0) { AppI18n.replayNegativeDelay() }
        val actual = config.copy(count = config.count.coerceAtMost(1000))
        val id = UUID.randomUUID().toString()
        val paused = MutableStateFlow(false)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            delay(actual.initialDelayMs)
            repeat(actual.count) { index ->
                if (index > 0) {
                    val jitter = Random.nextLong(0L..actual.randomJitterMs)
                    delay(actual.intervalMs + jitter.coerceAtMost(Long.MAX_VALUE - actual.intervalMs))
                }
                while (paused.value) paused.first { !it }
                currentCoroutineContext().ensureActive()
                val result = try {
                    executor(request, options)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ReplayResult(error = e.message ?: e.javaClass.simpleName)
                }
                synchronized(this@ReplayTaskManager) {
                    if (id in controls) update(id) { state ->
                        val ok = result.error.isEmpty() && result.statusCode in 200..299
                        val completed = state.completed + 1
                        state.copy(completed = completed, succeeded = state.succeeded + if (ok) 1 else 0,
                            failed = state.failed + if (ok) 0 else 1,
                            status = if (completed == actual.count) ReplayTaskStatus.COMPLETED else state.status,
                            lastStatusCode = result.statusCode.takeIf { it > 0 }, lastDurationMs = result.durationMs,
                            lastError = result.error)
                    }
                }
            }
        }
        synchronized(this) {
            controls[id] = Control(paused, job)
            states.value += ReplayTaskState(id, title, request, actual)
            job.invokeOnCompletion {
                synchronized(this) {
                    if (controls.remove(id) != null) update(id) { state ->
                        if (state.status == ReplayTaskStatus.COMPLETED) state else state.copy(status = ReplayTaskStatus.CANCELLED)
                    }
                }
            }
        }
        job.start()
        return id
    }

    private fun setPaused(id: String, paused: Boolean) = synchronized(this) {
        val control = controls[id] ?: return@synchronized
        update(id) {
            if (it.status == ReplayTaskStatus.COMPLETED) it
            else it.copy(status = if (paused) ReplayTaskStatus.PAUSED else ReplayTaskStatus.RUNNING)
        }
        control.paused.value = paused
    }

    fun pause(id: String) = setPaused(id, true)
    fun resume(id: String) = setPaused(id, false)

    fun cancel(id: String) {
        val control = synchronized(this) {
            val active = controls.remove(id) ?: return
            update(id) { if (it.status == ReplayTaskStatus.COMPLETED) it else it.copy(status = ReplayTaskStatus.CANCELLED) }
            active
        }
        control.job.cancel()
    }

    fun remove(id: String) {
        val control = synchronized(this) {
            states.value = states.value.filterNot { it.id == id }
            controls.remove(id)
        }
        control?.job?.cancel()
    }

    fun clearFinished() = synchronized(this) {
        states.value = states.value.filter { it.status == ReplayTaskStatus.RUNNING || it.status == ReplayTaskStatus.PAUSED }
    }
}
