package com.skipflow.capture

import java.util.ArrayDeque

/**
 * V4 CollectionScheduler：单一、有界、可取消的采集调度状态机。
 *
 * 所有自动事件/轮询/恢复与手动即时采集都必须经过此入口。
 * 调度器自身不访问 Android API，时间由调用方以 elapsedRealtime 毫秒传入。
 * 同一时刻最多只有一个任务处于 READING/EVALUATING/WRITING 状态。
 */
enum class SchedulerState { STOPPED, IDLE, SCHEDULED, READING, EVALUATING, WRITING, BACKOFF }

enum class TaskKind { EVENT, POLL, RESUME, POLICY, PENDING, MANUAL }

data class CollectionTask(
    val taskId: Long,
    val kind: TaskKind,
    val reason: String,
    val pkg: String?,
    val sceneId: String?,
    val sceneGeneration: Long,
    val requestedAtElapsedMs: Long,
    val deadlineElapsedMs: Long,
    val manualLabel: String? = null,
    val manualToken: Long? = null,
    var cancelled: Boolean = false,
)

/**
 * @param metrics V4 指标聚合器（只记录计数，不保存页面内容）。
 * @param maxManualQueue 有界手动任务队列；满了明确拒绝而不是无限排队。
 */
class CollectionScheduler(
    private val metrics: MetricsAggregator,
    private val maxManualQueue: Int = 4,
) {
    private var state: SchedulerState = SchedulerState.STOPPED
    private var nextTaskId = 1L
    private var current: CollectionTask? = null
    private var pendingAuto: CollectionTask? = null
    private var pendingAutoDueElapsedMs: Long = Long.MAX_VALUE
    private var backoffUntilElapsedMs: Long = Long.MAX_VALUE
    private val manualQueue = ArrayDeque<CollectionTask>()
    private var lastTransition: String = "STOPPED"
    /** 停止时若 worker 仍在执行旧任务，重新 start 不能并发启动新读取，先挂起重启。 */
    private var restartRequested = false

    @Synchronized
    fun start(now: Long) {
        restartRequested = true
        if (current == null) {
            restartRequested = false
            if (state == SchedulerState.STOPPED || state == SchedulerState.IDLE) {
                transition(SchedulerState.IDLE, "start")
            }
        }
    }

    @Synchronized
    fun stop() {
        // 立刻进入 STOPPED，拒绝任何新任务；正在进行的读取只标记取消，
        // 等 worker 结束时的 finishTask 收尾，状态机不会启动并发读取。
        pendingAuto = null
        pendingAutoDueElapsedMs = Long.MAX_VALUE
        manualQueue.clear()
        backoffUntilElapsedMs = Long.MAX_VALUE
        current?.let { task ->
            if (!task.cancelled) {
                task.cancelled = true
                metrics.taskCancelled()
            }
        }
        restartRequested = false
        transition(SchedulerState.STOPPED, "stop")
    }

    @Synchronized
    fun isStopped(): Boolean = state == SchedulerState.STOPPED

    @Synchronized
    fun stateName(): String = state.name

    @Synchronized
    fun currentTask(): CollectionTask? = current

    @Synchronized
    fun queueDepth(): Int = manualQueue.size + if (pendingAuto != null) 1 else 0

    /** 事件适配器入口：只作为“可能变化”提示，按去抖窗口合并。 */
    @Synchronized
    fun onEvent(now: Long, eventType: String, debounceMs: Long) {
        metrics.eventReceived()
        if (state == SchedulerState.STOPPED && !restartRequested) return
        val due = now + debounceMs.coerceAtLeast(0L)
        val existing = pendingAuto
        if (existing != null && existing.kind == TaskKind.EVENT) {
            metrics.eventCoalesced()
            metrics.eventDebounceSuppressed()
            // 去抖窗口内的重复事件不再创建新任务；只保留更早的到期时间。
            if (due < pendingAutoDueElapsedMs) {
                pendingAutoDueElapsedMs = due
                pendingAuto = existing.copy(deadlineElapsedMs = due + DEADLINE_MS)
            }
            activeConflictIfReading()
            return
        }
        scheduleAutoLocked(
            kind = TaskKind.EVENT,
            reason = "event:$eventType",
            dueAtElapsedMs = due,
            now = now,
            conflictOnActive = true,
        )
    }

    /** 定时轮询：与事件共用同一 pending 槽位和状态机。 */
    @Synchronized
    fun schedulePoll(now: Long, intervalMs: Long) {
        if (state == SchedulerState.STOPPED && !restartRequested) return
        val due = now + intervalMs.coerceAtLeast(0L)
        if (pendingAuto != null) {
            // 已有事件/更早的检查，不额外生成第二个定时器或任务。
            if (due < pendingAutoDueElapsedMs) {
                pendingAutoDueElapsedMs = due
                pendingAuto?.let { pendingAuto = it.copy(deadlineElapsedMs = due + DEADLINE_MS) }
            }
            return
        }
        scheduleAutoLocked(
            kind = TaskKind.POLL,
            reason = "poll",
            dueAtElapsedMs = due,
            now = now,
            conflictOnActive = true,
        )
    }

    @Synchronized
    fun requestAuto(now: Long, kind: TaskKind, reason: String, delayMs: Long) {
        if (state == SchedulerState.STOPPED && !restartRequested) return
        val due = now + delayMs.coerceAtLeast(0L)
        val existing = pendingAuto
        if (existing != null) {
            if (due < pendingAutoDueElapsedMs) {
                pendingAutoDueElapsedMs = due
                pendingAuto = existing.copy(deadlineElapsedMs = due + DEADLINE_MS)
            }
            activeConflictIfReading()
            return
        }
        scheduleAutoLocked(kind, reason, due, now, conflictOnActive = true)
    }

    private fun scheduleAutoLocked(
        kind: TaskKind,
        reason: String,
        dueAtElapsedMs: Long,
        now: Long,
        conflictOnActive: Boolean,
    ) {
        val task = CollectionTask(
            taskId = nextTaskId++,
            kind = kind,
            reason = reason,
            pkg = null,
            sceneId = null,
            sceneGeneration = 0L,
            requestedAtElapsedMs = now,
            deadlineElapsedMs = dueAtElapsedMs + DEADLINE_MS,
        )
        pendingAuto = task
        pendingAutoDueElapsedMs = dueAtElapsedMs
        metrics.taskEnqueued(queueDepth())
        if (conflictOnActive && isActiveState()) {
            // 明确语义：任务到达时已有节点树读取/评估/写入在进行，
            // 本次请求合并为 pending，而不是并发启动第二个读取。
            metrics.taskConflict()
        }
        if (state == SchedulerState.IDLE || state == SchedulerState.BACKOFF) {
            transition(SchedulerState.SCHEDULED, "auto_scheduled")
        }
    }

    /** 为自动任务绑定当前 Scene/pkg 快照，便于执行时做代次校验。 */
    @Synchronized
    fun bindSceneToPending(sceneId: String, pkg: String, generation: Long) {
        pendingAuto?.let { task ->
            pendingAuto = task.copy(sceneId = sceneId, pkg = pkg, sceneGeneration = generation)
        }
    }

    @Synchronized
    fun enqueueManual(
        now: Long,
        label: String,
        token: Long,
        pkg: String?,
        sceneId: String?,
        generation: Long,
    ): Boolean {
        if (state == SchedulerState.STOPPED && !restartRequested) return false
        if (manualQueue.size >= maxManualQueue) return false
        val task = CollectionTask(
            taskId = nextTaskId++,
            kind = TaskKind.MANUAL,
            reason = "manual:$label",
            pkg = pkg,
            sceneId = sceneId,
            sceneGeneration = generation,
            requestedAtElapsedMs = now,
            deadlineElapsedMs = now + MANUAL_DEADLINE_MS,
            manualLabel = label,
            manualToken = token,
        )
        manualQueue.addLast(task)
        metrics.taskEnqueued(queueDepth())
        if (isActiveState()) {
            metrics.taskConflict()
            // 手动标注优先：正在执行的自动读取在下一次节点/窗口检查处停止，
            // 不把半截节点树写入快照；worker 结束当前任务后立即执行手动任务。
            current?.let { active ->
                if (active.kind != TaskKind.MANUAL && !active.cancelled) {
                    active.cancelled = true
                    metrics.taskCancelled()
                }
            }
        }
        if (state == SchedulerState.BACKOFF) transition(SchedulerState.SCHEDULED, "manual_priority")
        return true
    }

    /** 取出下一个到期任务；没有到期任务时返回 null 并切换到正确的等待状态。 */
    @Synchronized
    fun pollTask(now: Long): CollectionTask? {
        if (state == SchedulerState.STOPPED) return null
        if (current != null || isActiveState()) return null
        val manual = manualQueue.peekFirst()
        if (manual != null) {
            manualQueue.removeFirst()
            return begin(manual, now)
        }
        val auto = pendingAuto
        if (auto == null) {
            if (state != SchedulerState.BACKOFF || now >= backoffUntilElapsedMs) {
                if (state == SchedulerState.SCHEDULED || state == SchedulerState.BACKOFF) {
                    transition(SchedulerState.IDLE, "queue_empty")
                }
            }
            return null
        }
        val backoffBlocks = state == SchedulerState.BACKOFF && now < backoffUntilElapsedMs
        if (pendingAutoDueElapsedMs > now || backoffBlocks) {
            if (state == SchedulerState.IDLE) transition(SchedulerState.SCHEDULED, "waiting")
            return null
        }
        pendingAuto = null
        pendingAutoDueElapsedMs = Long.MAX_VALUE
        return begin(auto, now)
    }

    private fun begin(task: CollectionTask, now: Long): CollectionTask {
        current = task
        transition(SchedulerState.READING, "task_${task.kind.name.lowercase()}")
        metrics.taskStarted(now - task.requestedAtElapsedMs)
        return task
    }

    @Synchronized
    fun markEvaluating(taskId: Long) {
        if (current?.taskId == taskId && state == SchedulerState.READING) {
            transition(SchedulerState.EVALUATING, "read_complete")
        }
    }

    @Synchronized
    fun markWriting(taskId: Long) {
        if (current?.taskId == taskId && (state == SchedulerState.EVALUATING || state == SchedulerState.READING)) {
            transition(SchedulerState.WRITING, "persist")
        }
    }

    @Synchronized
    fun finishTask(taskId: Long) {
        val task = current ?: return
        if (task.taskId != taskId) return
        current = null
        if (!task.cancelled && state != SchedulerState.STOPPED) {
            metrics.taskCompleted()
        }
        if (state == SchedulerState.STOPPED && restartRequested) {
            restartRequested = false
            transition(SchedulerState.IDLE, "restart_after_stop")
            return
        }
        transition(
            if (state == SchedulerState.STOPPED) SchedulerState.STOPPED else SchedulerState.IDLE,
            if (!task.cancelled) "task_complete" else "task_cancelled",
        )
    }

    @Synchronized
    fun backoff(now: Long, delayMs: Long) {
        if (state == SchedulerState.STOPPED) return
        backoffUntilElapsedMs = now + delayMs.coerceAtLeast(0L)
        if (state != SchedulerState.READING && state != SchedulerState.EVALUATING && state != SchedulerState.WRITING) {
            transition(SchedulerState.BACKOFF, "backoff")
        }
    }

    @Synchronized
    fun clearBackoff() {
        backoffUntilElapsedMs = Long.MAX_VALUE
    }

    /** 取消所有尚未执行的任务，并返回需要由调用方通知失败的手动任务。 */
    @Synchronized
    fun cancelQueued(reason: String): List<CollectionTask> {
        restartRequested = false
        val cancelled = ArrayList<CollectionTask>()
        val manual = ArrayList(manualQueue)
        manualQueue.clear()
        cancelled.addAll(manual)
        manual.forEach { if (!it.cancelled) { it.cancelled = true; metrics.taskCancelled() } }
        pendingAuto?.let { task ->
            if (!task.cancelled) {
                task.cancelled = true
                metrics.taskCancelled()
            }
        }
        pendingAuto = null
        pendingAutoDueElapsedMs = Long.MAX_VALUE
        current?.let { task ->
            if (!task.cancelled) {
                task.cancelled = true
                metrics.taskCancelled()
            }
        }
        if (state == SchedulerState.IDLE || state == SchedulerState.SCHEDULED || state == SchedulerState.BACKOFF) {
            transition(SchedulerState.IDLE, "cancel_queued:$reason")
        }
        return cancelled
    }

    @Synchronized
    fun markExpired(taskId: Long, reason: String) {
        val task = current ?: return
        if (task.taskId != taskId) return
        if (!task.cancelled) {
            task.cancelled = true
            metrics.taskExpired()
        }
    }

    /** 下一次需要唤醒的最早 elapsedRealtime；null 表示当前无需定时唤醒。 */
    @Synchronized
    fun nextDueElapsedMs(now: Long): Long? {
        if (state == SchedulerState.STOPPED) return null
        if (current != null || isActiveState()) return null
        if (manualQueue.isNotEmpty()) return now
        val auto = pendingAuto ?: return null
        val due = pendingAutoDueElapsedMs
        val blockedUntil = if (state == SchedulerState.BACKOFF) backoffUntilElapsedMs else Long.MIN_VALUE
        return maxOf(due, blockedUntil)
    }

    @Synchronized
    fun snapshotForMetrics(): Map<String, Any> = mapOf(
        "state" to state.name,
        "queueDepth" to queueDepth(),
        "lastTransition" to lastTransition,
    )

    private fun activeConflictIfReading() {
        if (isActiveState()) metrics.taskConflict()
    }

    private fun isActiveState(): Boolean =
        state == SchedulerState.READING || state == SchedulerState.EVALUATING || state == SchedulerState.WRITING

    private fun transition(next: SchedulerState, reason: String) {
        if (state == next) return
        state = next
        lastTransition = "$reason"
    }

    companion object {
        const val DEADLINE_MS = 12_000L
        const val MANUAL_DEADLINE_MS = 25_000L
    }
}
