package app.rafiq.data.schedule

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.await
import app.rafiq.data.local.ScheduledTaskDao
import app.rafiq.data.local.ScheduledTaskEntity
import app.rafiq.data.local.ScheduledTaskStatus
import kotlinx.coroutines.flow.Flow
import java.util.UUID
import java.util.concurrent.TimeUnit

interface TaskScheduler {
    fun observeAll(): Flow<List<ScheduledTaskEntity>>
    suspend fun listAll(): List<ScheduledTaskEntity>
    suspend fun schedule(
        title: String,
        prompt: String,
        agent: String,
        repo: String,
        runAtEpochMs: Long,
    ): ScheduledTaskEntity

    suspend fun cancel(id: String): ScheduledTaskEntity?
}

class WorkManagerTaskScheduler(
    context: Context,
    private val dao: ScheduledTaskDao,
    private val currentServerId: suspend () -> String?,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val workManagerProvider: () -> WorkManager = { WorkManager.getInstance(context.applicationContext) },
) : TaskScheduler {

    override fun observeAll(): Flow<List<ScheduledTaskEntity>> = dao.observeAll()

    override suspend fun listAll(): List<ScheduledTaskEntity> = dao.getAll()

    override suspend fun schedule(
        title: String,
        prompt: String,
        agent: String,
        repo: String,
        runAtEpochMs: Long,
    ): ScheduledTaskEntity {
        val serverId = checkNotNull(currentServerId()) { "Pair with a server before scheduling a task" }
        val now = nowProvider()
        val id = "sched_${UUID.randomUUID().toString().take(8)}"
        val delayMs = (runAtEpochMs - now).coerceAtLeast(0L)

        val request = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .setInputData(
                Data.Builder()
                    .putString(ScheduledTaskWorker.KEY_SCHEDULE_ID, id)
                    .build(),
            )
            .addTag(WORK_TAG)
            .build()

        val entity = ScheduledTaskEntity(
            id = id,
            title = title.trim(),
            prompt = prompt.trim(),
            agent = agent.trim(),
            repo = repo.trim(),
            runAtEpochMs = runAtEpochMs,
            workManagerId = request.id.toString(),
            status = ScheduledTaskStatus.SCHEDULED,
            createdAtEpochMs = now,
            serverId = serverId,
        )
        dao.upsert(entity)
        workManagerProvider().enqueue(request)
        return entity
    }

    override suspend fun cancel(id: String): ScheduledTaskEntity? {
        val existing = dao.getById(id) ?: return null
        if (existing.status == ScheduledTaskStatus.COMPLETED || existing.status == ScheduledTaskStatus.CANCELLED) {
            return existing
        }
        existing.workManagerId?.let { rawId ->
            runCatching {
                workManagerProvider().cancelWorkById(UUID.fromString(rawId))
            }
        }
        val updated = existing.copy(status = ScheduledTaskStatus.CANCELLED)
        dao.upsert(updated)
        return updated
    }

    /** Drops every scheduled task and its pending work, used when the server is forgotten. */
    suspend fun clearAll() {
        try {
            // Rows first: a worker that is already starting finds nothing to run.
            dao.clear()
        } finally {
            workManagerProvider().cancelAllWorkByTag(WORK_TAG).await()
        }
    }

    companion object {
        const val WORK_TAG = "rafiq_scheduled_task"

        /** Doubles each time: about 7 tries in the hour [ScheduledTaskRunner] keeps trying. */
        private const val RETRY_BACKOFF_SECONDS = 30L
    }
}
