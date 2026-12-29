package com.mobiagent.ai.tasks

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest

/** Pure retry/backoff and dedupe rules for the durable task queue. */
object TaskQueuePolicy {
    const val DEFAULT_MAX_ATTEMPTS = 3
    const val BASE_BACKOFF_MS = 1_000L
    const val MAX_BACKOFF_MS = 60_000L
    private const val MAX_BACKOFF_EXPONENT = 6

    /** Exponential backoff after the given failed attempt count: attempt 1 -> 1s, 2 -> 2s, ... capped. */
    fun backoffMs(attempts: Int): Long {
        val exponent = (attempts.coerceAtLeast(1) - 1).coerceAtMost(MAX_BACKOFF_EXPONENT)
        return (BASE_BACKOFF_MS * (1L shl exponent)).coerceAtMost(MAX_BACKOFF_MS)
    }

    /** Stable dedupe key so whitespace/case variants of the same queued goal cannot duplicate. */
    fun dedupeKey(goal: String): String {
        val normalized = goal.trim().lowercase().replace(Regex("\\s+"), " ")
        return MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}

data class EnqueueOutcome(val id: Long, val duplicate: Boolean)
data class QueueExecutionOutcome(
    val taskId: Long,
    val status: String,
    val attempts: Int,
    val nextRunAt: Long = 0L,
    val error: String? = null
)

/**
 * Persistent local task queue backed by Room:
 * - dedupe prevention for active goals (same normalized goal returns the existing task),
 * - retry with exponential backoff and max attempts,
 * - recovery of interrupted "running" tasks back to queued on app start,
 * - user cancellation (also honoured if a task finishes after cancellation),
 * - bounded parallelism via a mutex claiming one due task at a time,
 * - best-effort local notification on completion/failure when notification permission is granted.
 */
class TaskQueueManager(
    private val dao: TaskDao,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val notifier: (title: String, text: String) -> Unit = { _, _ -> },
    private val appContext: Context? = null
) {
    constructor(context: Context) : this(
        dao = TaskDatabase.get(context.applicationContext).taskDao(),
        appContext = context.applicationContext
    )

    private val claimMutex = Mutex()

    fun observeAll(): Flow<List<TaskEntity>> = dao.observeAll()

    suspend fun enqueue(
        goal: String,
        priority: Int = 0,
        dedupeKey: String = TaskQueuePolicy.dedupeKey(goal),
        maxAttempts: Int = TaskQueuePolicy.DEFAULT_MAX_ATTEMPTS
    ): EnqueueOutcome? {
        val clean = goal.trim()
        if (clean.isEmpty() || clean.length > 4000) return null
        return claimMutex.withLock {
            val existing = dao.findActiveByDedupe(dedupeKey)
            if (existing != null) {
                return@withLock EnqueueOutcome(existing.id, duplicate = true)
            }
            val timestamp = now()
            val id = dao.insert(
                TaskEntity(
                    goal = clean,
                    status = TaskEntity.STATUS_QUEUED,
                    priority = priority.coerceIn(-1000, 1000),
                    dedupeKey = dedupeKey,
                    maxAttempts = maxAttempts.coerceIn(1, 10),
                    nextRunAt = timestamp,
                    createdAt = timestamp,
                    lastUpdate = timestamp
                )
            )
            EnqueueOutcome(id, duplicate = false)
        }
    }

    suspend fun running(): List<TaskEntity> = dao.byStatus(TaskEntity.STATUS_RUNNING)
    suspend fun queued(): List<TaskEntity> = dao.byStatus(TaskEntity.STATUS_QUEUED)
    suspend fun all(): List<TaskEntity> = dao.all()
    suspend fun get(id: Long): TaskEntity? = dao.byId(id)

    /**
     * Claims the highest-priority due queued task, executes [executor], and records success,
     * retry-with-backoff, or terminal failure. Returns null if no task is due.
     */
    suspend fun executeNext(
        executor: suspend (TaskEntity) -> TaskQueueExecution
    ): QueueExecutionOutcome? {
        val task = claimMutex.withLock {
            val due = dao.dueQueued(now()).firstOrNull() ?: return@withLock null
            if (due.attempts >= due.maxAttempts) {
                val failed = due.copy(
                    status = TaskEntity.STATUS_FAILED,
                    errorMessage = "Retry limit reached (${due.maxAttempts} attempts).",
                    lastUpdate = now(),
                    nextRunAt = 0L
                )
                dao.update(failed)
                notifyBestEffort("Task failed", due.goal.take(80))
                return@withLock null
            }
            val claimed = due.copy(
                status = TaskEntity.STATUS_RUNNING,
                attempts = due.attempts + 1,
                lastUpdate = now(),
                errorMessage = ""
            )
            dao.update(claimed)
            claimed
        } ?: return null

        val outcome = try {
            executor(task)
        } catch (e: CancellationException) {
            // Release the claim so another coroutine/app start can retry; rethrow cancellation.
            val current = dao.byId(task.id)
            if (current != null && current.status == TaskEntity.STATUS_RUNNING) {
                dao.update(
                    current.copy(
                        status = TaskEntity.STATUS_QUEUED,
                        nextRunAt = now() + TaskQueuePolicy.backoffMs(current.attempts),
                        lastUpdate = now()
                    )
                )
            }
            throw e
        } catch (e: Exception) {
            TaskQueueExecution(success = false, summary = "", error = e.javaClass.simpleName)
        }

        val timestamp = now()
        val current = dao.byId(task.id) ?: return QueueExecutionOutcome(task.id, "deleted", task.attempts)
        if (current.status == TaskEntity.STATUS_CANCELLED) {
            return QueueExecutionOutcome(task.id, current.status, current.attempts)
        }
        return if (outcome.success) {
            val completed = current.copy(
                status = TaskEntity.STATUS_COMPLETED,
                resultSummary = outcome.summary.take(800),
                checkpoint = "done",
                errorMessage = "",
                nextRunAt = 0L,
                lastUpdate = timestamp
            )
            dao.update(completed)
            notifyBestEffort("Task completed", current.goal.take(80))
            QueueExecutionOutcome(task.id, TaskEntity.STATUS_COMPLETED, current.attempts)
        } else {
            val error = outcome.error?.take(300) ?: "Task failed."
            if (current.attempts < current.maxAttempts) {
                val next = timestamp + TaskQueuePolicy.backoffMs(current.attempts)
                val retried = current.copy(
                    status = TaskEntity.STATUS_QUEUED,
                    errorMessage = error,
                    nextRunAt = next,
                    lastUpdate = timestamp
                )
                dao.update(retried)
                QueueExecutionOutcome(task.id, TaskEntity.STATUS_QUEUED, current.attempts, next, error)
            } else {
                val failed = current.copy(
                    status = TaskEntity.STATUS_FAILED,
                    errorMessage = error,
                    nextRunAt = 0L,
                    lastUpdate = timestamp
                )
                dao.update(failed)
                notifyBestEffort("Task failed", current.goal.take(80))
                QueueExecutionOutcome(task.id, TaskEntity.STATUS_FAILED, current.attempts, error = error)
            }
        }
    }

    /** Executes up to [maxTasks] due tasks; stops early if a task fails and asks to back off. */
    suspend fun drain(
        maxTasks: Int = 5,
        executor: suspend (TaskEntity) -> TaskQueueExecution
    ): List<QueueExecutionOutcome> {
        val outcomes = mutableListOf<QueueExecutionOutcome>()
        repeat(maxTasks.coerceAtLeast(1)) {
            val due = dao.dueQueued(now()).firstOrNull() ?: return outcomes
            // Skip due tasks that already exceeded retries.
            if (due.attempts >= due.maxAttempts) {
                executeNext(executor)
                return@repeat
            }
            val outcome = executeNext(executor) ?: return outcomes
            outcomes += outcome
            if (outcome.status == TaskEntity.STATUS_FAILED) {
                // continue other tasks, failure is isolated
            }
        }
        return outcomes
    }

    suspend fun cancel(id: Long): Boolean {
        val current = dao.byId(id) ?: return false
        if (current.status == TaskEntity.STATUS_COMPLETED ||
            current.status == TaskEntity.STATUS_FAILED ||
            current.status == TaskEntity.STATUS_CANCELLED
        ) {
            return false
        }
        dao.update(
            current.copy(
                status = TaskEntity.STATUS_CANCELLED,
                errorMessage = "Cancelled by user",
                nextRunAt = 0L,
                lastUpdate = now()
            )
        )
        return true
    }

    suspend fun cancelAll() {
        dao.all().forEach { task ->
            if (task.status == TaskEntity.STATUS_QUEUED ||
                task.status == TaskEntity.STATUS_RUNNING ||
                task.status == TaskEntity.STATUS_BLOCKED
            ) {
                dao.update(
                    task.copy(
                        status = TaskEntity.STATUS_CANCELLED,
                        errorMessage = "Stopped by user",
                        nextRunAt = 0L,
                        lastUpdate = now()
                    )
                )
            }
        }
    }

    suspend fun delete(id: Long) = dao.delete(id)
    suspend fun clearAll() = dao.clearAll()

    /** Running tasks from a previous process are re-queued; approvals are re-requested on rerun. */
    suspend fun recoverInterrupted(): Int {
        var recovered = 0
        dao.byStatus(TaskEntity.STATUS_RUNNING).forEach { task ->
            val updated = if (task.attempts >= task.maxAttempts) {
                task.copy(
                    status = TaskEntity.STATUS_FAILED,
                    errorMessage = "Interrupted after maximum attempts.",
                    lastUpdate = now()
                )
            } else {
                task.copy(
                    status = TaskEntity.STATUS_QUEUED,
                    checkpoint = workloadCheckpoint(),
                    nextRunAt = now(),
                    lastUpdate = now()
                )
            }
            dao.update(updated)
            recovered++
        }
        return recovered
    }

    private fun workloadCheckpoint(): String = "recovered-after-interruption"

    private fun notifyBestEffort(title: String, text: String) {
        runCatching { notifier(title, text) }
        val ctx = appContext ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "MobiAgent Tasks",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply { description = "Background task queue results" }
                )
            }
            val notification: Notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_notify_more)
                .setAutoCancel(true)
                .build()
            manager.notify(notificationId++, notification)
        }
    }

    companion object {
        const val CHANNEL_ID = "mobiagent_tasks"
        private var notificationId = 200
    }
}

data class TaskQueueExecution(
    val success: Boolean,
    val summary: String = "",
    val error: String? = null
)
